import { test } from "node:test";
import assert from "node:assert/strict";
import { Readable } from "node:stream";

// Testa o servidor HTTP do TorrentServer com um fake de WebTorrent
// (sem rede) — valida o endpoint /<infoHash>/<fileIdx> e Range requests.

async function makeServer() {
  const { TorrentServer } = await import("../src/serve.js");

  // fake: um "client" com um único torrent de 100 bytes
  const data = Buffer.alloc(100, 7);
  const fakeTorrent = {
    infoHash: "a".repeat(40),
    files: [
      {
        length: data.length,
        createReadStream: ({ start = 0, end = data.length - 1 } = {}) =>
          Readable.from([data.subarray(start, end + 1)]),
      },
    ],
  };

  const server = new TorrentServer(0, { client: { add: async () => fakeTorrent, destroy: () => {} } });
  server.torrents.set("a".repeat(40) + ":0", fakeTorrent);
  await server.serve();
  return { server, data };
}

async function closeServer(server) {
  await new Promise((resolve) => server.server.close(resolve));
}

test("GET /<infoHash>/<fileIdx> retorna o arquivo", async () => {
  const { server, data } = await makeServer();
  const port = server.server.address().port;
  const res = await fetch(`http://127.0.0.1:${port}/${"a".repeat(40)}/0`);
  assert.equal(res.status, 206);
  const body = Buffer.from(await res.arrayBuffer());
  assert.deepEqual(body, data);
  await closeServer(server);
});

test("Range request retorna só o trecho pedido", async () => {
  const { server, data } = await makeServer();
  const port = server.server.address().port;
  const res = await fetch(`http://127.0.0.1:${port}/${"a".repeat(40)}/0`, {
    headers: { Range: "bytes=10-19" },
  });
  assert.equal(res.status, 206);
  assert.equal(res.headers.get("content-range"), "bytes 10-19/100");
  const body = Buffer.from(await res.arrayBuffer());
  assert.deepEqual(body, data.subarray(10, 20));
  await closeServer(server);
});

test("rota inválida retorna 400", async () => {
  const { server } = await makeServer();
  const port = server.server.address().port;
  const res = await fetch(`http://127.0.0.1:${port}/errado`);
  assert.equal(res.status, 400);
  await closeServer(server);
});
