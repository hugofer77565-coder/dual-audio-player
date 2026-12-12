import { test } from "node:test";
import assert from "node:assert/strict";
import { buildMpvCommand, findMpvBinary } from "../src/mpv.js";

test("buildMpvCommand monta comando básico com binário custom", () => {
  const cmd = buildMpvCommand({
    video: { url: "https://a.example/video.mkv" },
    audio: { url: "https://b.example/audio.mkv" },
    binary: "mpvnet",
  });
  assert.ok(cmd.startsWith("mpvnet "));
  assert.ok(cmd.includes("https://a.example/video.mkv"));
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

test("encontra binário mpv na máquina (mpv.net instalado)", () => {
  const bin = findMpvBinary();
  // pode ser null em CI, mas nesta máquina deve achar mpvnet
  if (process.env.CI) return; // não falha em CI
  assert.ok(bin, "esperava encontrar mpv/mpvnet");
  assert.ok(/mpv/i.test(bin));
});
