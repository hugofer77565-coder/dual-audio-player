// classify.js — classificação heurística de streams.
//
// O Torrentio retorna ~30 resultados e NENHUM diz "esta faixa é PT-BR" (seção 7.5 do plano).
// A classificação é por parsing de título + hints, nunca por metadata garantida.
// Estratégia de saída: o usuário SEMPRE pode corrigir na escolha manual.

/**
 * Marcadores de áudio em português (Brasil). Ordem importa: primeiros têm prioridade.
 * Cada entrada: { label, re } — `re` é testado contra o título inteiro (case-insensitive).
 */
const PT_MARKERS = [
  { label: "dual pt-br", re: /(?:dual|áudio|audio)[\s._-]*(?:pt|br|portugues|português|brasil|brazil)/i },
  // "BRRip" casa o padrão acima? Não: este exige "dual/audio" antes de pt/br.
  // Exige "dublado|legendado|nacional|portugues" explícito OU pt/br separado:
  { label: "pt-br", re: /(?:pt[\s._-]?br|portugues|português|brazilian|brasileiro|dublado|dubbed|legendado\s*pt|nacional|origem)/i },
];

/** Marcadores de resolução 4K (exclui upscales fake como DS4K / 4KLight). */
const RES_4K_MARKERS = [
  /(?:^|[\s._-])(?:2160p|4k|uhd)(?:[\s._-]|$)/i,
];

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
 * Retorna o marcador de PT-BR que bateu (ou null).
 * @param {string} title
 */
function matchPt(title) {
  for (const m of PT_MARKERS) {
    if (m.re.test(title)) return m.label;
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
  const is4k = RES_4K_MARKERS.some((re) => re.test(title));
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
