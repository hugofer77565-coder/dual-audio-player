import { test } from "node:test";
import assert from "node:assert/strict";
import { bestPair, describeDelivery } from "../src/pair.js";

function item(name, opts = {}) {
  return {
    stream: { name, url: opts.url, infoHash: opts.infoHash },
    title: name,
    score: opts.score ?? 0,
  };
}

test("prioriza par 4K + PT-BR quando ambos têm url", () => {
  const groups = {
    video4k: [item("4k.mkv", { url: "https://v/4k.mkv", score: 50 })],
    audioPt: [item("pt.mkv", { url: "https://a/pt.mkv", score: 30 })],
    audioOther: [item("other.mkv", { url: "https://a/other.mkv", score: 20 })],
    unknowable: [],
  };
  const pair = bestPair(groups);
  assert.equal(pair.video.title, "4k.mkv");
  assert.equal(pair.audio.title, "pt.mkv");
});

test("prefere url no áudio mesmo com vídeo 4K torrent", () => {
  const groups = {
    video4k: [item("4k-torrent.mkv", { infoHash: "h1", score: 50 })],
    audioPt: [item("pt-url.mkv", { url: "https://a/pt.mkv", score: 30 }), item("pt-torrent.mkv", { infoHash: "h2", score: 40 })],
    audioOther: [],
    unknowable: [],
  };
  const pair = bestPair(groups);
  assert.equal(pair.video.title, "4k-torrent.mkv");
  assert.equal(pair.audio.title, "pt-url.mkv");
});

test("nenhum stream: retorna null", () => {
  const groups = { video4k: [], audioPt: [], audioOther: [], unknowable: [] };
  assert.equal(bestPair(groups), null);
});

test("não usa o mesmo objeto como vídeo e áudio", () => {
  const only = item("solo.mkv", { url: "https://a/solo.mkv" });
  const groups = { video4k: [only], audioPt: [only], audioOther: [], unknowable: [] };
  assert.equal(bestPair(groups), null);
});

test("prefere par ambos-url sobre par misto url+torrent", () => {
  const groups = {
    video4k: [item("4k-torrent.mkv", { infoHash: "h1", score: 60 })],
    audioPt: [item("pt-url.mkv", { url: "https://a/pt.mkv", score: 10 })],
    audioOther: [item("hd-url.mkv", { url: "https://a/hd.mkv", score: 40 })],
    unknowable: [],
  };
  // hd-url (url) + pt-url (url) = par ambos-url > misto 4k-torrent + pt-url
  const pair = bestPair(groups);
  assert.equal(pair.video.title, "hd-url.mkv");
  assert.equal(pair.audio.title, "pt-url.mkv");
});

test("par ambos-url tem prioridade máxima mesmo com 4K torrent disponível", () => {
  const groups = {
    video4k: [item("4k-torrent.mkv", { infoHash: "h1", score: 60 })],
    audioPt: [],
    audioOther: [
      item("hd-url-v.mkv", { url: "https://a/hd-v.mkv", score: 30 }),
      item("hd-url-a.mkv", { url: "https://a/hd-a.mkv", score: 29 }),
    ],
    unknowable: [],
  };
  const pair = bestPair(groups);
  assert.equal(pair.video.title, "hd-url-v.mkv");
  assert.equal(pair.audio.title, "hd-url-a.mkv");
});

test("describeDelivery", () => {
  assert.equal(describeDelivery(item("a", { url: "u" })), "url HTTP");
  assert.equal(describeDelivery(item("a", { infoHash: "h" })), "torrent (infoHash)");
  assert.equal(describeDelivery(item("a")), "desconhecido");
});
