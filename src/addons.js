// addons.js — catálogo e descoberta de addons do Stremio.
//
// Cada addon é só HTTP/JSON público (seção 7.1 do plano): "qualquer app que fale
// esse protocolo é um Stremio". Diferentes addons têm formatos ligeiramente
// diferentes de manifest — aqui normalizamos isso.

import { fetchJson } from "./http.js";

/**
 * Catálogo padrão de addons (URLs de manifest). O usuário pode passar os próprios.
 * Alguns exigem configuração/token (MediaFusion, Comet, Jackettio) — detectamos isso
 * em runtime pela resposta de /stream.
 */
export const DEFAULT_ADDONS = [
  { id: "torrentio", baseUrl: "https://torrentio.strem.fun", requiresConfig: false, notes: "sem Debrid: só infoHash (torrent)" },
  { id: "torrentio-rd", baseUrl: "https://torrentio.strem.fun/realdebrid", requiresConfig: true, notes: "com Real-Debrid: retorna url" },
  { id: "mediafusion", baseUrl: "https://mediafusion.elfhosted.com", requiresConfig: true, notes: "precisa configurar; suporta tv/events" },
  { id: "comet", baseUrl: "https://comet.elfhosted.com", requiresConfig: true, notes: "protegido (403 sem config)" },
  { id: "jackettio", baseUrl: "https://jackettio.elfhosted.com", requiresConfig: true, notes: "retorna url com token de playback" },
];

/**
 * Busca e normaliza o manifest de um addon.
 * @param {string} baseUrl
 * @returns {Promise<{id: string, baseUrl: string, name: string, types: string[]}>}
 */
export async function fetchManifest(baseUrl) {
  const manifestUrl = `${baseUrl.replace(/\/+$/, "")}/manifest.json`;
  const manifest = await fetchJson(manifestUrl);

  // recursos do tipo "stream" e os types que eles atendem
  const streamResources = (manifest.resources ?? []).filter(
    (r) => typeof r === "object" && r.name === "stream"
  );
  const types = new Set();
  for (const r of streamResources) {
    for (const t of r.types ?? []) types.add(t);
  }

  const name = manifest.name ?? baseUrl;
  return {
    id: baseUrl.replace(/^https?:\/\//, "").replace(/[^a-z0-9]+/gi, "-"),
    baseUrl,
    name,
    types: [...types],
  };
}

/**
 * Busca os streams de um addon para um item.
 * @param {object} addon { baseUrl }
 * @param {string} type  'movie' | 'series' | ... (conforme suportado pelo addon)
 * @param {string} imdbId  ex: tt1375666
 * @returns {Promise<{addon, type, imdbId, streams: Array}>}
 */
export async function fetchStreams(addon, type, imdbId) {
  const url = `${addon.baseUrl.replace(/\/+$/, "")}/stream/${type}/${imdbId}.json`;
  const data = await fetchJson(url);
  const streams = data?.streams ?? [];
  return { addon, type, imdbId, streams };
}

/**
 * Resume a "entrega" dos streams de um addon (para o usuário saber o que esperar).
 * @returns {string} 'url' | 'infoHash' | 'misto' | 'vazio'
 */
export function deliverySummary(streams) {
  if (!streams.length) return "vazio";
  const withUrl = streams.filter((s) => s.url).length;
  const withInfo = streams.filter((s) => s.infoHash).length;
  if (withUrl && withInfo) return "misto";
  if (withUrl) return "url";
  if (withInfo) return "infoHash";
  return "outro";
}
