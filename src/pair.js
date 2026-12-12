// pair.js — escolha do par vídeo+áudio.
//
// Prioridade de entrega: url (tocável no mpv) > torrent (infoHash).
// Qualidade (4K/1080p) decide dentro do mesmo nível de entrega.

function byQuality(arr) {
  return arr.slice().sort((a, b) => b.score - a.score);
}

const hasUrl = (it) => !!it.stream?.url;

/**
 * Encontra o melhor par [vídeo, áudio] entre os grupos classificados.
 * Combinações testadas em ordem de preferência de papel (4K+PT, 4K+outro, ...),
 * depois ordena por: par 100% url > par 100% torrent > misto; e dentro do nível,
 * pela qualidade do vídeo.
 * @param {object} groups { video4k, audioPt, audioOther, unknowable } — cada item: { stream, title, score }
 * @returns {{video, audio}|null}
 */
export function bestPair(groups) {
  const combos = [
    ...byQuality(groups.video4k).flatMap((v) => byQuality(groups.audioPt).map((a) => [v, a])),
    ...byQuality(groups.video4k).flatMap((v) => byQuality(groups.audioOther).map((a) => [v, a])),
    ...byQuality(groups.video4k).flatMap((v) => byQuality(groups.unknowable).map((a) => [v, a])),
    ...byQuality(groups.audioOther).flatMap((v) => byQuality(groups.audioPt).map((a) => [v, a])),
    ...byQuality(groups.unknowable).flatMap((v) => byQuality(groups.audioPt).map((a) => [v, a])),
    ...byQuality(groups.audioOther).flatMap((v) => byQuality(groups.audioOther).map((a) => [v, a])),
    ...byQuality(groups.unknowable).flatMap((v) => byQuality(groups.audioOther).map((a) => [v, a])),
    ...byQuality(groups.unknowable).flatMap((v) => byQuality(groups.unknowable).map((a) => [v, a])),
  ]
    .filter(([v, a]) => v && a && v !== a)
    .sort((x, y) => {
      const xBothUrl = hasUrl(x[0]) && hasUrl(x[1]);
      const yBothUrl = hasUrl(y[0]) && hasUrl(y[1]);
      if (xBothUrl !== yBothUrl) return yBothUrl - xBothUrl;

      const xUrlCount = hasUrl(x[0]) + hasUrl(x[1]);
      const yUrlCount = hasUrl(y[0]) + hasUrl(y[1]);
      if (xUrlCount !== yUrlCount) return yUrlCount - xUrlCount;
      return y[0].score - x[0].score;
    });

  return combos[0] ? { video: combos[0][0], audio: combos[0][1] } : null;
}

/**
 * Descrição curta do tipo de entrega de um item.
 * @param {object} item { stream }
 */
export function describeDelivery(item) {
  if (item.stream.url) return "url HTTP";
  if (item.stream.infoHash) return "torrent (infoHash)";
  return "desconhecido";
}
