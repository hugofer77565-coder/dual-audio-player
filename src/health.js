// health.js — verificação de saúde de uma fonte (torrent OU url direta).
//
// Funciona como a "🩺 Testar" do app Android:
//  - url: GET com Range mínima (bytes=0-0) e verifica status + Content-Type.
//  - torrent (infoHash): sobe o servidor local de streaming (serve.js/WebTorrent),
//    adiciona o torrent, espera metadata/peers e reporta peers + velocidade.
//
// Uso:
//   node src/index.js movie tt1375666 --health
//   node src/health.js <infoHash> <fileIdx>         (torrent)
//   node src/health.js --url <url>                 (url direta)

import { createServer } from "node:http";
import WebTorrent from "webtorrent";

const DEFAULT_TIMEOUT_MS = 15_000;

/**
 * Verifica uma URL direta (GET com Range mínima).
 * @param {string} url
 * @param {{ timeoutMs?: number, headers?: Record<string,string> }} [opts]
 * @returns {Promise<{ok: boolean, kind: string, status: string, detail: string, latencyMs: number}>}
 */
export async function healthOfUrl(url, { timeoutMs = DEFAULT_TIMEOUT_MS, headers = {} } = {}) {
  const start = Date.now();
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: controller.signal,
      redirect: "follow",
      headers: {
        Range: "bytes=0-0",
        "User-Agent": "DualAudioPlayer/0.3",
        // BestCine fica atrás do Cloudflare: sem Accept o servidor responde 403
        // (mesmo com UA/Range corretos). O fetch do Node já manda Accept, mas
        // deixamos explícito para o comportamento ser igual ao do app Android.
        Accept: "*/*",
        ...headers,
      },
    });
    const code = res.status;
    const type = res.headers.get("content-type") ?? "";
    const mediaOk =
      type === "" ||
      /video|audio|mpegurl|mp4|matroska|webm|ogg|dash|octet-stream/i.test(type);
    const ok = (code === 200 || code === 206) && mediaOk;
    return {
      ok,
      kind: "url",
      status: ok ? `URL acessível (HTTP ${code})` : `URL falhou (HTTP ${code})`,
      detail: type || "sem Content-Type",
      latencyMs: Date.now() - start,
    };
  } catch (err) {
    return {
      ok: false,
      kind: "url",
      status: `URL inacessível — ${err.name === "AbortError" ? "timeout" : err.message}`,
      detail: err.message ?? "",
      latencyMs: Date.now() - start,
    };
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Sobe um servidor WebTorrent local e verifica um infoHash.
 * @param {string} infoHash
 * @param {number} [fileIdx]
 * @param {{ timeoutMs?: number, port?: number }} [opts]
 * @returns {Promise<{ok: boolean, kind: string, status: string, detail: string, latencyMs: number}>}
 */
export async function healthOfTorrent(infoHash, fileIdx = 0, { timeoutMs = 30_000, port = 11470 } = {}) {
  const start = Date.now();
  const client = new WebTorrent();
  const server = createServer((req, res) => {
    const m = req.url?.match(/^\/([a-f0-9]{40})\/(\d+)$/i);
    if (!m) {
      res.writeHead(400).end("use /<infoHash>/<fileIdx>");
      return;
    }
    const torrent = client.torrents.find((t) => (t.infoHash ?? "").toLowerCase() === m[1].toLowerCase());
    if (!torrent) {
      res.writeHead(404).end("torrent não carregado");
      return;
    }
    const file = torrent.files[Number(m[2])];
    if (!file) {
      res.writeHead(404).end("fileIdx inválido");
      return;
    }
    const range = req.headers.range;
    const size = file.length;
    let startB = 0, endB = size - 1;
    if (range) {
      const mm = /bytes=(\d*)-(\d*)/.exec(range);
      if (mm) {
        startB = mm[1] ? parseInt(mm[1], 10) : 0;
        endB = mm[2] ? parseInt(mm[2], 10) : size - 1;
      }
    }
    res.writeHead(206, {
      "Content-Type": "video/mp4",
      "Content-Length": endB - startB + 1,
      "Content-Range": `bytes ${startB}-${endB}/${size}`,
      "Accept-Ranges": "bytes",
    });
    file.createReadStream({ start: startB, end: endB }).pipe(res);
  });

  const cleanup = () => {
    server.close();
    client.destroy(() => {});
  };

  try {
    await new Promise((resolve) => server.listen(port, resolve));
    const torrent = await new Promise((resolve, reject) => {
      const t = client.add(infoHash);
      t.once("ready", () => resolve(t));
      t.once("error", reject);
      setTimeout(() => reject(new Error("timeout esperando metadata")), timeoutMs).unref?.();
    });
    const files = torrent.files.length;
    const peers = torrent.numPeers ?? 0;
    const speed = torrent.downloadSpeed ?? 0;
    const speedTxt = speed >= 1024 * 1024
      ? `${(speed / 1024 / 1024).toFixed(1)} MB/s`
      : speed > 0 ? `${Math.round(speed / 1024)} KB/s` : "0 KB/s";
    return {
      ok: files > 0,
      kind: "torrent",
      status: files > 0 ? `Torrent OK — ${peers} peer(s), ${speedTxt}` : "Torrent sem peers",
      detail: `${files} arquivo(s), ${speedTxt}`,
      latencyMs: Date.now() - start,
    };
  } catch (err) {
    return {
      ok: false,
      kind: "torrent",
      status: `Torrent falhou — ${err.message ?? err}`,
      detail: err.message ?? "",
      latencyMs: Date.now() - start,
    };
  } finally {
    cleanup();
  }
}

/** Interface de linha de comando: `node src/health.js ...` */
async function main() {
  const args = process.argv.slice(2);
  if (args.includes("--url")) {
    const url = args[args.indexOf("--url") + 1];
    if (!url) {
      console.error("Uso: node src/health.js --url <url>");
      process.exit(1);
    }
    console.log(await healthOfUrl(url));
    return;
  }
  const infoHash = args[0];
  const fileIdx = args[1] ? parseInt(args[1], 10) : 0;
  if (!infoHash || !/^[a-f0-9]{40}$/i.test(infoHash)) {
    console.error("Uso: node src/health.js <infoHash> [fileIdx]  |  --url <url>");
    process.exit(1);
  }
  console.log(await healthOfTorrent(infoHash, fileIdx));
}

if (process.argv[1]?.endsWith("health.js")) main();
