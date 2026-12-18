// index.js — protótipo multi-addon (Passo 1 do plano).
//
// Uso:
//   node src/index.js <movie|series> <imdbId> [addonBaseUrl ...] [--json] [--play]
//   node src/index.js movie tt1375666
//   node src/index.js movie tt1375666 --json
//   node src/index.js movie tt1375666 "https://mediafusion.elfhosted.com" --play
//
// Comportamento:
//   1. consulta TODOS os addons listados (padrão: catálogo DEFAULT_ADDONS)
//   2. para cada um: descoberta de tipos suportados + resumo da entrega (url vs infoHash)
//   3. agrupa os streams de todos os addons e sugere o melhor par vídeo+áudio
//   4. monta o comando mpv; com --play, executa de fato
//
// Ideia central (seção 7.1): qualquer addon Stremio é um cliente HTTP/JSON.
// O vídeo pode vir de um addon e o áudio de outro.

import { fetchManifest, fetchStreams, DEFAULT_ADDONS, deliverySummary } from "./addons.js";
import { organizeStreams } from "./classify.js";
import { buildMpvCommand, findMpvBinary } from "./mpv.js";
import { bestPair, describeDelivery } from "./pair.js";
import { choosePair } from "./choose.js";
import { healthOfUrl, healthOfTorrent } from "./health.js";

const args = process.argv.slice(2);

const FLAGS = new Set(["--json", "--play", "--help", "-h", "--serve", "--choose", "--health"]);
const positional = args.filter((a) => !FLAGS.has(a));

const asJson = args.includes("--json");
const doPlay = args.includes("--play");
const doHelp = args.includes("--help") || args.includes("-h");
const doServe = args.includes("--serve");
const doChoose = args.includes("--choose");
const doHealth = args.includes("--health");

const [typeArg = "movie", imdbId, ...extraAddons] = positional;
const TYPE = typeArg === "series" || typeArg === "tv" ? "series" : "movie";

const addonList =
  extraAddons.length > 0
    ? extraAddons.map((u) => ({ baseUrl: u }))
    : DEFAULT_ADDONS;

function usage() {
  console.error(
    [
      "Uso: node src/index.js <movie|series> <imdbId> [addonBaseUrl ...] [--json] [--play] [--health]",
      "  Ex: node src/index.js movie tt1375666",
      '  Ex: node src/index.js movie tt1375666 "https://torrentio.strem.fun" "https://mediafusion.elfhosted.com"',
      "  Ex: node src/index.js movie tt1375666 --json   → saída JSON para scripts",
      "  Ex: node src/index.js movie tt1375666 --play   → abre o mpv com o par escolhido",
      "  Ex: node src/index.js movie tt1375666 --health → testa a saúde do par (torrent ou url)",
      "",
    ].join("\n")
  );
}

function requireImdbId() {
  if (!imdbId || !/^tt\d+$/.test(imdbId)) {
    usage();
    process.exit(1);
  }
}

function pickType(types) {
  if (types.includes(TYPE)) return TYPE;
  if (types.includes("movie")) return "movie";
  return types[0] ?? "movie";
}

async function queryAddon(addon) {
  try {
    const manifest = await fetchManifest(addon.baseUrl);
    const type = pickType(manifest.types);
    const { streams } = await fetchStreams(addon, type, imdbId);
    return {
      addon,
      manifest,
      type,
      streams,
      delivery: deliverySummary(streams),
      error: null,
    };
  } catch (err) {
    return { addon, manifest: null, type: null, streams: [], delivery: "erro", error: err.message };
  }
}

function logAddonResult(r) {
  const id = r.manifest?.name ?? r.addon.baseUrl;
  const types = r.manifest?.types?.length ? `[${r.manifest.types.join(",")}]` : "";
  const status =
    r.error
      ? `✗ erro: ${r.error}`
      : r.streams.length
        ? `✓ ${r.streams.length} streams — entrega: ${r.delivery}`
        : "⚠ 0 streams (precisa configurar/token?)";
  console.log(`  • ${id} ${types} — ${status}`);
}

function logGroup(label, items) {
  console.log(`\n${label} (${items.length})`);
  if (!items.length) {
    console.log("  — nenhum —");
    return;
  }
  for (const [i, it] of items.entries()) {
    const kind = it.stream.url ? "url" : it.stream.infoHash ? "torrent" : "?";
    const size = it.stream.behaviorHints?.videoSize
      ? ` ${(it.stream.behaviorHints.videoSize / 1e9).toFixed(1)}GB`
      : "";
    console.log(`  ${String(i + 1).padStart(2)}. [${kind}] ${it.title}${size}`);
  }
}

function toJson(groups, pair) {
  return {
    type: TYPE,
    imdbId,
    addons: [],
    groups: Object.fromEntries(
      Object.entries(groups).map(([k, items]) => [
        k,
        items.map((it) => ({
          title: it.title,
          group: it.group,
          pt: it.pt,
          is4k: it.is4k,
          score: it.score,
          seeders: it.seeders ?? null,
          size: it.size ?? null,
          url: it.stream.url ?? null,
          infoHash: it.stream.infoHash ?? null,
          fileIdx: it.stream.fileIdx ?? null,
          behaviorHints: it.stream.behaviorHints ?? null,
        })),
      ])
    ),
    pair: pair
      ? {
          video: { title: pair.video.title, url: pair.video.stream.url ?? null, infoHash: pair.video.stream.infoHash ?? null, fileIdx: pair.video.stream.fileIdx ?? null, seeders: pair.video.seeders ?? null, size: pair.video.size ?? null },
          audio: { title: pair.audio.title, url: pair.audio.stream.url ?? null, infoHash: pair.audio.stream.infoHash ?? null, fileIdx: pair.audio.stream.fileIdx ?? null, seeders: pair.audio.seeders ?? null, size: pair.audio.size ?? null },
          playable: !!(pair.video.stream.url && pair.audio.stream.url),
        }
      : null,
  };
}

async function main() {
  if (doHelp) {
    usage();
    process.exit(0);
  }
  requireImdbId();

  if (asJson && doChoose) {
    console.error("✗ --json e --choose não combinam (escolha manual é interativa).");
    process.exit(1);
  }

  const mpvBin = findMpvBinary();
  if (doPlay && !mpvBin) {
    console.error("✗ mpv não encontrado. Instale mpv ou mpv.net (winget install mpv.net).");
    process.exit(1);
  }

  const doServe = args.includes("--serve");
  if (doServe && !process.env.NODE_OPTIONS) {
    // webtorrent usa top-level await; ok em ESM
  }

  const results = [];
  for (const addon of addonList) {
    results.push(await queryAddon(addon));
  }

  const allStreams = results.flatMap((r) => r.streams);
  if (!allStreams.length) {
    if (asJson) {
      console.log(JSON.stringify({ type: TYPE, imdbId, addons: [], error: "nenhum stream" }, null, 2));
    } else {
      console.log(
        `\nNenhum stream de nenhum addon. Lembre: vários addons exigem configuração/token\n` +
          `(MediaFusion, Comet, Jackettio). Veja --help do README.`
      );
    }
    process.exit(1);
  }

  const groups = organizeStreams(allStreams);
  const pair = doChoose ? await choosePair(groups) : bestPair(groups);

  if (asJson) {
    const out = toJson(groups, pair);
    out.addons = results.map((r) => ({
      name: r.manifest?.name ?? r.addon.baseUrl,
      baseUrl: r.addon.baseUrl,
      type: r.type,
      delivery: r.delivery,
      error: r.error,
      streams: r.streams.length,
    }));
    console.log(JSON.stringify(out, null, 2));
    process.exit(0);
  }

  for (const r of results) logAddonResult(r);

  logGroup("◉ VÍDEO (4K)", groups.video4k);
  logGroup("◎ ÁUDIO PT-BR", groups.audioPt);
  logGroup("◎ Outros (HD)", groups.audioOther);
  logGroup("? Não classificado", groups.unknowable);

  if (!pair) {
    console.log("\nNão consegui montar um par automaticamente — escolha manualmente.");
    process.exit(1);
  }

  console.log("\n── Sugestão de par ─────────────────────────────────────");
  console.log(`  VÍDEO: ${pair.video.title}`);
  console.log(`  ÁUDIO: ${pair.audio.title}`);
  console.log(`  VÍDEO: entrega = ${describeDelivery(pair.video)}`);
  console.log(`  ÁUDIO: entrega = ${describeDelivery(pair.audio)}`);
  if (pair.video.stream.behaviorHints?.proxyHeaders) {
    console.log(`  (este addon exige proxyHeaders — serão passados ao mpv)`);
  }

  // --health: verifica a saúde de CADA lado do par (torrent OU url),
  // igual à "🩺 Testar" do app Android. Não toca; só reporta.
  if (doHealth) {
    console.log(`\n── Verificação de saúde (--health) ───────────────────`);
    const check = async (role, s) => {
      const label = role === "vídeo" ? "VÍDEO" : "ÁUDIO";
      const r = s.url
        ? await healthOfUrl(s.url)
        : await healthOfTorrent(s.infoHash, s.fileIdx ?? 0, { timeoutMs: 30_000 });
      const emoji = r.ok ? "✅" : "❌";
      console.log(`  ${emoji} ${label}: ${r.status} (${r.latencyMs}ms)`);
      if (r.detail) console.log(`      → ${r.detail}`);
      return r.ok;
    };
    const vOk = await check("vídeo", pair.video.stream);
    const aOk = await check("áudio", pair.audio.stream);
    const ok = vOk && aOk;
    console.log(ok ? "\n  ✅ Par saudável — pronto para tocar." : "\n  ⚠️ Uma das fontes falhou no teste.");
    process.exit(ok ? 0 : 2);
  }

  const cmd = buildMpvCommand({
    video: pair.video.stream,
    audio: pair.audio.stream,
    delaySeconds: 0,
    binary: mpvBin ?? "mpv",
  });
  console.log(`\n── Comando mpv ─────────────────────────────────────────`);
  console.log(`  ${cmd}`);
  console.log(`\nDica: ajuste o delay com --audio-delay=<seg> (positivo atrasa o áudio).`);

  if (!pair.video.stream.url || !pair.audio.stream.url) {
    if (doServe) {
      await servePair(pair);
    } else {
      console.log(
        `\n⚠️ Sem URL HTTP para tocar direto (streams em infoHash).\n` +
          `   Para o fluxo 'url' (mpv toca direto), use um addon com Debrid autenticado\n` +
          `   (Torrentio/realdebrid, MediaFusion configurado) — ver seções 7.3-7.4 do plano.\n` +
          `   Ou rode com --serve para o torrent streaming local (como o stremio-server).`
      );
      process.exit(0);
    }
  }

  if (doPlay) {
    console.log(`\n→ Abrindo mpv...`);
    const { spawn } = await import("node:child_process");
    const child = spawn(mpvBin, cmdPartsFromString(cmd, mpvBin), { detached: true, stdio: "ignore" });
    child.unref();
    console.log(`  PID ${child.pid}`);
  }
}

async function servePair(pair) {
  console.log(`\n→ Subindo torrent streaming local (modo stremio-server)...`);
  const { TorrentServer } = await import("./serve.js");
  const server = new TorrentServer(11470);

  // registra os dois torrents e pega URLs locais
  const [v, a] = await Promise.all([
    server.addTorrent(pair.video.stream),
    server.addTorrent(pair.audio.stream),
  ]);
  await server.serve();

  const mpvBin = findMpvBinary() ?? "mpv";
  const videoUrl = v.url;
  const audioUrl = a.url;

  const cmd = buildMpvCommand({
    video: { url: videoUrl, behaviorHints: pair.video.stream.behaviorHints },
    audio: { url: audioUrl, behaviorHints: pair.audio.stream.behaviorHints },
    delaySeconds: 0,
    binary: mpvBin,
  });

  console.log(`  vídeo → ${videoUrl}`);
  console.log(`  áudio → ${audioUrl}`);
  console.log(`\n── Comando mpv ─────────────────────────────────────────`);
  console.log(`  ${cmd}`);

  if (doPlay) {
    console.log(`\n→ Abrindo mpv...`);
    const { spawn } = await import("node:child_process");
    const child = spawn(mpvBin, cmdPartsFromString(cmd, mpvBin), { detached: true, stdio: "ignore" });
    child.unref();
    console.log(`  PID ${child.pid}`);
  } else {
    console.log(`\nServidor no ar em http://127.0.0.1:11470 (Ctrl+C para parar).`);
    console.log(`Para tocar, cole o comando acima em um terminal OU rode com --play.`);
    // mantém o processo vivo até Ctrl+C
    await new Promise(() => {});
  }
}

/**
 * Converte a string de comando (gerada por buildMpvCommand) em array de args
 * para o spawn. Trata aspas simples/duplas e URLs com caracteres especiais.
 */
function cmdPartsFromString(cmd, binary) {
  // remove o binário no início e quebra respeitando aspas
  const rest = cmd.slice(binary.length).trim();
  const parts = [];
  let current = "";
  let inQuote = null;
  for (const ch of rest) {
    if (inQuote) {
      if (ch === inQuote) inQuote = null;
      else current += ch;
    } else if (ch === '"' || ch === "'") {
      inQuote = ch;
    } else if (ch === " ") {
      if (current) { parts.push(current); current = ""; }
    } else {
      current += ch;
    }
  }
  if (current) parts.push(current);
  return parts;
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
