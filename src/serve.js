// serve.js — torrent streaming local (modo "igual ao stremio-server").
//
// Recebe um par de streams (que podem ser infoHash de torrent) e expõe URLs HTTP
// locais para o mpv tocar. Baixa só as peças necessárias (streaming sob demanda).
//
// Uso (via index.js --serve):
//   node src/index.js movie tt1375666 --serve
//
// Com --serve, em vez de imprimir um comando mpv com URLs externos, imprime um
// comando apontando para http://127.0.0.1:<porta>/<infoHash>/<fileIdx>.

import WebTorrent from "webtorrent";
import { createServer } from "node:http";

/**
 * Classe do servidor de torrent local.
 * - `addTorrent(stream)`: começa a baixar um infoHash e registra a rota HTTP.
 * - `getUrl(infoHash, fileIdx)`: URL local para tocar.
 * - `serve(port)`: HTTP server com Range requests (seek no mpv).
 */
export class TorrentServer {
  /**
   * @param {number} port
   * @param {object} [options]
   * @param {object} [options.client] WebTorrent client injetado (testes evitam conectar na rede)
   */
  constructor(port = 11470, { client } = {}) {
    this.port = port;
    this.client = client ?? new WebTorrent();
    this.torrents = new Map(); // infoHash -> torrent
    this.server = null;
  }

  /**
   * Registra um torrent a partir de um stream do addon (infoHash + fileIdx).
   * @returns {Promise<{url: string}>} URL local
   */
  async addTorrent(stream) {
    if (!stream?.infoHash) throw new Error("stream não é torrent (falta infoHash)");
    const key = `${stream.infoHash}:${stream.fileIdx ?? 0}`;
    if (this.torrents.has(key)) return { url: this.localUrl(stream.infoHash, stream.fileIdx ?? 0) };

    const torrent = await new Promise((resolve, reject) => {
      const t = this.client.add(stream.infoHash, {
        // idempotente: mesmo infohash já carregado reutiliza
        path: this.cacheDir(),
      });
      t.once("ready", () => resolve(t));
      t.once("error", reject);
      // não espera metadata completa para responder
      t.on("metadata", () => {});
    });
    this.torrents.set(key, torrent);
    return { url: this.localUrl(stream.infoHash, stream.fileIdx ?? 0) };
  }

  localUrl(infoHash, fileIdx) {
    return `http://127.0.0.1:${this.port}/${infoHash}/${fileIdx}`;
  }

  cacheDir() {
    return process.env.DUAL_AUDIO_CACHE || `${process.cwd()}/.cache`;
  }

  /**
   * Sobe o HTTP server. Rotas:
   *   GET /<infoHash>/<fileIdx>  → stream com Range requests
   */
  serve() {
    this.server = createServer((req, res) => {
      const m = req.url?.match(/^\/([a-f0-9]{40})\/(\d+)$/i);
      if (!m) {
        res.writeHead(400).end("use /<infoHash>/<fileIdx>");
        return;
      }
      const [, infoHash, fileIdx] = m;
      const torrent = [...this.torrents.values()].find(
        (t) => (t.infoHash ?? "").toLowerCase() === infoHash.toLowerCase()
      );
      if (!torrent) {
        res.writeHead(404).end("torrent não carregado");
        return;
      }
      const file = torrent.files[Number(fileIdx)];
      if (!file) {
        res.writeHead(404).end("fileIdx inválido");
        return;
      }

      // Range requests (essencial para seek)
      const range = req.headers.range;
      const size = file.length;
      let start = 0, end = size - 1;
      if (range) {
        const match = /bytes=(\d*)-(\d*)/.exec(range);
        if (match) {
          start = match[1] ? parseInt(match[1], 10) : 0;
          end = match[2] ? parseInt(match[2], 10) : size - 1;
        }
      }
      res.writeHead(206, {
        "Content-Type": "video/mp4",
        "Content-Length": end - start + 1,
        "Content-Range": `bytes ${start}-${end}/${size}`,
        "Accept-Ranges": "bytes",
        "Connection": "keep-alive",
      });

      const stream = file.createReadStream({ start, end });
      stream.on("error", () => res.destroy());
      stream.pipe(res);
    });
    return new Promise((resolve) => {
      this.server.listen(this.port, () => resolve(this.port));
    });
  }

  /**
   * Encerra tudo (torrents + servidor).
   */
  destroy() {
    this.client.destroy(() => {});
    this.server?.close();
  }
}
