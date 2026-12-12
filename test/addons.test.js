import { test } from "node:test";
import assert from "node:assert/strict";
import { deliverySummary, DEFAULT_ADDONS } from "../src/addons.js";

test("deliverySummary: só url", () => {
  assert.equal(deliverySummary([{ url: "https://a" }, { url: "https://b" }]), "url");
});

test("deliverySummary: só infoHash", () => {
  assert.equal(deliverySummary([{ infoHash: "abc" }]), "infoHash");
});

test("deliverySummary: misto", () => {
  assert.equal(deliverySummary([{ url: "https://a" }, { infoHash: "abc" }]), "misto");
});

test("deliverySummary: vazio e desconhecido", () => {
  assert.equal(deliverySummary([]), "vazio");
  assert.equal(deliverySummary([{ externalUrl: "x" }]), "outro");
});

test("catálogo padrão tem addons conhecidos", () => {
  const ids = DEFAULT_ADDONS.map((a) => a.id);
  assert.ok(ids.includes("torrentio"));
  assert.ok(ids.includes("mediafusion"));
  assert.ok(ids.includes("comet"));
});
