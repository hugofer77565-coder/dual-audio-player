// mpv.js — monta o comando mpv com áudio externo.
//
// mpv suporta nativamente (seção 3 do plano):
//   --audio-file=<url>   → toca áudio de outra fonte junto do vídeo
//   --audio-delay=<s>    → ajusta delay A/V (também em runtime via set_property)
// Como no Android o mpv fala HTTP, passamos os URLs direto. Para Debrid, os
// proxyHeaders vão junto via --http-header-fields.

import { existsSync } from "node:fs";
import { join } from "node:path";

/**
 * Localiza o binário do mpv nesta máquina.
 * Procura: mpv no PATH, depois mpv.net (Windows) em caminhos comuns.
 * @returns {string|null}
 */
export function findMpvBinary() {
  const candidates = ["mpv", "mpvnet"];
  for (const c of candidates) {
    const found = process.env.PATH?.split(";").find((dir) => {
      try {
        return existsSync(join(dir, `${c}.exe`));
      } catch {
        return false;
      }
    });
    if (found) return join(found, `${c}.exe`);
  }
  // mpv.net instalado via winget
  const local = process.env.LOCALAPPDATA;
  if (local) {
    const p = join(local, "Programs", "mpv.net", "mpvnet.exe");
    if (existsSync(p)) return p;
  }
  return null;
}

/**
 * Escapa um valor para ser um argumento único na linha de comando.
 * @param {string} v
 */
function quoteArg(v) {
  const s = String(v);
  if (/^[a-zA-Z0-9_\-:/?.=&%]+$/.test(s)) return s; // simples, sem aspas
  return '"' + s.replace(/(["\\$`])/g, "\\$1") + '"';
}

/**
 * Monta o comando mpv.
 * @param {object} opts { video, audio, delaySeconds, extraHeaderFields, binary }
 * @returns {string} comando para copiar/colar
 */
export function buildMpvCommand({ video, audio, delaySeconds = 0, extraHeaderFields = [], binary = "mpv" }) {
  const parts = [binary];
  if (video?.url) parts.push(quoteArg(video.url));
  if (audio?.url) parts.push("--audio-file=" + quoteArg(audio.url));
  if (delaySeconds !== 0) parts.push("--audio-delay=" + delaySeconds);

  const headers = [...extraHeaderFields];
  if (video?.behaviorHints?.proxyHeaders) {
    for (const [k, v] of Object.entries(video.behaviorHints.proxyHeaders)) {
      headers.push(`${k}: ${v}`);
    }
  }
  if (headers.length) {
    parts.push("--http-header-fields=" + quoteArg(headers.join(", ")));
  }
  return parts.join(" ");
}
