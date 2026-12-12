// classify.js — classificação heurística de streams.
//
// O Torrentio retorna ~30 resultados e NENHUM diz "esta faixa é PT-BR" (seção 7.5 do plano).
// A classificação é por parsing de título + hints, nunca por metadata garantida.
// Estratégia de saída: o usuário SEMPRE pode corrigir na escolha manual.

/**
 * Marcadores de áudio em português (Brasil). Ordem importa: primeiros têm prioridade.
 * Cada entrada: { label, re } — `re` é testado contra o título inteiro (case-insensitive).
 *
 * Regra central: só marcamos PT-BR quando há indicação EXPLÍCITA de idioma de áudio.
 * "A Origem", "Dual Audio" ou "Legenda" sozinhos NÃO bastam (o release pode ser
 * EN+ES, EN+IT etc. com o título BR). Isso evita falsos positivos.
 */
const PT_MARKERS = [
  { label: "pt-br", re: /(?:pt[\s._-]?br|portugues|português|brazilian|brasileiro|nacional)/i },
  // "Dublado" (BR) ou "dubbed" só contam se não vierem de outra língua com força igual.
  { label: "dublado", re: /(?:dublado|dubbed|legendado\s*pt)/i },
  // Indícios "prováveis" de release BR: "dual audio" sem outro idioma, ou título BR ("A Origem").
  // Não são garantia — o usuário confirma na escolha manual (--choose).
  { label: "provavel-br", re: /(?:dual[\s._-]*audio|áudio\s*dual|a\s*origem)/i },
];

/** Indica outro idioma com força — se presente, o stream NÃO é PT-BR. */
const OTHER_LANG_MARKERS = [
  /hindi|tamil|telugu/i,
  /castellano|español|spanish|latino|\blat\b/i,
  /cinecalidad|newpct|descargas2020|mexican|riiftrax|rifftrax/i,
  /french|français|vff|vf2|vostfr/i,
  /italian|italiano|ita\b/i,
  /german|deutsch|ger\b/i,
  /russian|рус|ukr\b/i,
  /chinese|chin|jap\b|korean/i,
  /polish|cz|hun\b/i,
];

/** Retorna true se o título indica 4K real (2160p/4k, ou uhd junto de 2160p/4k). */
function isReal4k(title) {
  if (/(?:^|[\s._-])(?:2160p|4k)(?:[\s._-]|$)/i.test(title)) return true;
  return /uhd/i.test(title) && /2160p|4k/i.test(title);
}

/** Marcadores de resolução HD (abaixo de 4K). */
const RES_HD_MARKERS = [
  /1080p/i,
  /720p/i,
  /bluray|web-?dl|webrip|hdtv/i,
];

/** Detecção grosseira de qualidade de release (para ordenar por fonte). */
function qualityScore(title = "") {
  let score = 0;
  if (/2160p|4k|uhd/i.test(title)) score += 40;
  if (/1080p/i.test(title)) score += 30;
  if (/720p/i.test(title)) score += 20;
  if (/bluray|remux|uhd/i.test(title)) score += 10;
  if (/x264|h\.?264/i.test(title)) score -= 2;
  if (/x265|h\.?265|hevc/i.test(title)) score += 5;
  if (/web-?dl|webrip/i.test(title)) score -= 5;
  if (/hdr|dolby/i.test(title)) score += 3;
  return score;
}

/**
 * Extrai o número de seeders do title do Torrentio (formato "👤 323 💾 8.91 GB ⚙️ tracker").
 * Os seeders/tamanho ficam no campo `title` do stream, não no `filename`.
 * @returns {number|null}
 */
export function seedersOf(s) {
  const title = s?.title ?? s?.name ?? "";
  const m = title.match(/👤\s*(\d+)/);
  return m ? parseInt(m[1], 10) : null;
}

/**
 * Extrai o tamanho do arquivo do title (formato "💾 8.91 GB" / "💾 850 MB").
 * @returns {number|null} bytes
 */
export function sizeOf(s) {
  const title = s?.title ?? s?.name ?? "";
  const m = title.match(/💾\s*([\d.]+)\s*(GB|MB|KB)/i);
  if (!m) return null;
  const v = parseFloat(m[1]);
  const unit = m[2].toUpperCase();
  return unit === "GB" ? v * 1e9 : unit === "MB" ? v * 1e6 : v * 1e3;
}

/**
 * Retorna o marcador de PT-BR que bateu (ou null).
 * Aplica a regra de idiomas concorrentes: se o título indica outro idioma
 * com força, não marca como PT-BR (ex: "Dual Audio Hindi+English").
 * @param {string} title
 */
function matchPt(title) {
  const hasOtherLang = OTHER_LANG_MARKERS.some((re) => re.test(title));
  for (const m of PT_MARKERS) {
    if (!m.re.test(title)) continue;
    // Marcadores fracos (dublado/provável) exigem ausência de outro idioma.
    if (m.label !== "pt-br" && hasOtherLang) continue;
    return m.label;
  }
  return null;
}

/**
 * Nome exibível do stream: dá prioridade ao filename real do release
 * (o Torrentio usa `behaviorHints.filename`; `name` é só "Torrentio\n4k HDR").
 */
export function streamTitle(s) {
  return (
    s?.behaviorHints?.filename ??
    s?.title ??
    s?.name ??
    ""
  );
}

/**
 * Classifica um stream em um dos grupos.
 * @param {object} s objeto da resposta /stream
 * @returns {object} { group: 'video4k'|'audioPt'|'audioOther'|'unknowable', pt: boolean, is4k: boolean, score: number }
 */
export function classifyStream(s) {
  const title = streamTitle(s);
  const pt = matchPt(title);
  const is4k = isReal4k(title);
  const isHd = RES_HD_MARKERS.some((re) => re.test(title));

  let group;
  if (is4k) group = "video4k";
  else if (pt) group = "audioPt";
  else if (isHd) group = "audioOther";
  else group = "unknowable";

  return {
    group,
    pt: !!pt,
    is4k,
    score: qualityScore(title),
    seeders: seedersOf(s),
    size: sizeOf(s),
    title,
  };
}

/**
 * Streams-placeholder: alguns addons (ex: Jackettio) retornam um único item com
 * título tipo "Kindly configure this addon to access streams." em vez de um
 * stream real. Estes devem ser ignorados.
 * @param {object} s
 */
export function isPlaceholder(s) {
  const title = streamTitle(s);
  return /configure|access streams|kindly|setup|set up|api key|token|login/i.test(title);
}

/**
 * Agrupa e ordena os streams para a escolha dual.
 * Deduplica por identidade real do stream (url ou infoHash) — o mesmo release
 * pode aparecer em vários addons. Remove placeholders de configuração.
 * @param {Array} streams
 */
export function organizeStreams(streams) {
  const seen = new Set();
  const unique = [];
  for (const s of streams) {
    if (isPlaceholder(s)) continue;
    const key = s.url ? `u:${s.url}` : s.infoHash ? `h:${s.infoHash}:${s.fileIdx ?? 0}` : `n:${streamTitle(s)}`;
    if (seen.has(key)) continue;
    seen.add(key);
    unique.push(s);
  }

  const groups = { video4k: [], audioPt: [], audioOther: [], unknowable: [] };
  for (const s of unique) {
    const c = classifyStream(s);
    groups[c.group].push({ stream: s, ...c });
  }
  for (const key of Object.keys(groups)) {
    groups[key].sort((a, b) => b.score - a.score);
  }
  return groups;
}
