// scripts/smoke-torrent.mjs — valida o torrent streaming real com um torrent
// pequeno e conhecido (Sintel), sem passar pelos addons.
//
// Uso: node scripts/smoke-torrent.mjs

import { TorrentServer } from "../src/serve.js";

const INFO_HASH = process.env.SMOKE_HASH || "08ada5a7a6183aae1e09d831df6748d566095a10"; // Sintel (WeTransfer)
const FILE_IDX = 0;

const server = new TorrentServer(11470);

console.log("→ Adicionando torrent...");
const started = Date.now();

server.client.on("error", (err) => console.error("client error:", err.message));
server.client.on("warning", (w) => console.warn("client warning:", w?.message ?? w));

try {
  const { url } = await server.addTorrent({ infoHash: INFO_HASH, fileIdx: FILE_IDX });
  const torrent = server.torrents.get(`${INFO_HASH}:${FILE_IDX}`);
  console.log("→ metadata:", torrent.name, `(${torrent.length} bytes)`);
  console.log("→ URL local:", url);

  await server.serve();
  console.log("→ servidor HTTP no ar");

  // pede os primeiros bytes com Range
  const res = await fetch(`${url}`, { headers: { Range: "bytes=0-1023" } });
  console.log("→ GET status:", res.status, "| content-range:", res.headers.get("content-range"));
  const buf = Buffer.from(await res.arrayBuffer());
  console.log("→ bytes recebidos:", buf.length);
  if (buf.length > 0) {
    console.log("→ VALIDAÇÃO OK: torrent streaming funcionando!");
  } else {
    console.log("→ ⚠ resposta vazia (ainda baixando? tente de novo em alguns segundos)");
  }
} catch (err) {
  console.error("→ FALHA:", err.message);
} finally {
  server.destroy();
  process.exit(0);
}
