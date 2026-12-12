import { test } from "node:test";
import assert from "node:assert/strict";
import { classifyStream, organizeStreams } from "../src/classify.js";
import { buildMpvCommand } from "../src/mpv.js";

test("classifica 4K legendado como video4k (sem PT)", () => {
  const c = classifyStream({ name: "Movie.2026.2160p.UHD.BluRay.REMUX.HEVC.HDR.mkv" });
  assert.equal(c.group, "video4k");
  assert.equal(c.pt, false);
  assert.equal(c.is4k, true);
});

test("classifica 1080p dublado como audioPt", () => {
  const c = classifyStream({ name: "Movie.2026.1080p.BluRay.DUAL.PT-BR.x264.mkv" });
  assert.equal(c.group, "audioPt");
  assert.equal(c.pt, true);
});

test("classifica 1080p sem PT como audioOther", () => {
  const c = classifyStream({ name: "Movie.2026.1080p.WEB-DL.x264.mkv" });
  assert.equal(c.group, "audioOther");
});

test("BRRip NÃO é PT-BR (evita falso positivo)", () => {
  const c = classifyStream({ name: "Movie.2026.BRRip.x264.mkv" });
  assert.equal(c.pt, false);
});

test("reconhece variantes de PT-BR: dublado, brazilian, nacional, pt-br", () => {
  for (const t of [
    "Movie.DUBLADO.1080p.mkv",
    "Movie.2026.1080p.BRAZILIAN.x264",
    "Movie.NACIONAL.720p",
    "Movie.2026.1080p.PT-BR.mkv",
  ]) {
    const c = classifyStream({ name: t });
    assert.equal(c.pt, true, `esperava PT para: ${t}`);
  }
});

test("prioriza behaviorHints.filename sobre name (formato real Torrentio)", () => {
  const c = classifyStream({
    name: "Torrentio\n4k HDR",
    behaviorHints: { filename: "Inception.2010.PROPER.Bluray.2160p.AV1.HDR10.OPUS.5.1-UH.mkv" },
  });
  assert.equal(c.group, "video4k");
  assert.equal(c.title, "Inception.2010.PROPER.Bluray.2160p.AV1.HDR10.OPUS.5.1-UH.mkv");
});

test("usar filename de behaviorHints quando name/title faltam", () => {
  const c = classifyStream({ behaviorHints: { filename: "Filme.2026.4K.UHD.mkv" } });
  assert.equal(c.group, "video4k");
});

test("organizeStreams agrupa e ordena por qualidade", () => {
  const streams = [
    { name: "Low.720p.x264.mkv" },
    { name: "Movie.2026.1080p.BluRay.DUAL.PT-BR.x264.mkv" },
    { name: "Movie.2026.2160p.UHD.BluRay.REMUX.HEVC.mkv" },
  ];
  const groups = organizeStreams(streams);
  assert.equal(groups.video4k.length, 1);
  assert.equal(groups.audioPt.length, 1);
  // o 4K vem antes do 1080p no ranking do grupo
  assert.equal(groups.audioPt[0].title.includes("1080p"), true);
});

test("organizeStreams deduplica o mesmo release entre addons", () => {
  const streams = [
    { name: "A", infoHash: "hash1", fileIdx: 0 },
    { name: "A", infoHash: "hash1", fileIdx: 0 },
    { name: "B", url: "https://a/b.mkv" },
    { name: "B", url: "https://a/b.mkv" },
  ];
  const groups = organizeStreams(streams);
  const total = groups.video4k.length + groups.audioPt.length + groups.audioOther.length + groups.unknowable.length;
  assert.equal(total, 2);
});

test("organizeStreams remove placeholder de configuração (Jackettio)", () => {
  const streams = [
    { name: "Jackettio | ElfHosted", title: "☹ Kindly configure this addon to access streams.", url: "https://jackettio/playback/token" },
    { name: "Movie.2026.1080p.BluRay.DUAL.PT-BR.x264.mkv" },
  ];
  const groups = organizeStreams(streams);
  const total = groups.video4k.length + groups.audioPt.length + groups.audioOther.length + groups.unknowable.length;
  assert.equal(total, 1); // só o filme real sobrou
});

test("buildMpvCommand monta comando básico", () => {
  const cmd = buildMpvCommand({
    video: { url: "https://a.example/video.mkv" },
    audio: { url: "https://b.example/audio.mkv" },
  });
  assert.ok(cmd.includes("mpv https://a.example/video.mkv"));
  assert.ok(cmd.includes("--audio-file=https://b.example/audio.mkv"));
});

test("buildMpvCommand inclui audio-delay e proxyHeaders", () => {
  const cmd = buildMpvCommand({
    video: {
      url: "https://a.example/video.mkv",
      behaviorHints: { proxyHeaders: { Authorization: "Bearer xyz" } },
    },
    audio: { url: "https://b.example/audio.mkv" },
    delaySeconds: 0.35,
  });
  assert.ok(cmd.includes("--audio-delay=0.35"));
  assert.ok(cmd.includes("--http-header-fields"));
  assert.ok(cmd.includes("Authorization: Bearer xyz"));
});

test("sem audio-file quando só há vídeo", () => {
  const cmd = buildMpvCommand({ video: { url: "https://a.example/v.mkv" } });
  assert.ok(!cmd.includes("--audio-file"));
});
