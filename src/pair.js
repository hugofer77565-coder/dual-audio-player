// pair.js — escolha do par vídeo+áudio.
//
// Prioridade de entrega: url (tocável no mpv) > torrent (infoHash).
// Dentro do mesmo nível, escolhe pela SAÚDE DA FONTE:
//   - mais seeders (torrent vivo/rápido)
//   - menor tamanho (menos para baixar no streaming)
//   - depois, qualidade da resolução.

/**
 * Score de saúde de um item (0..~100).
 * Qualidade da resolução + seeders (log, satura em ~50) + penalidade por tamanho grande.
 */
function healthScore(it) {
  let s = it.score ?? 0;
  const seeders = it.seeders ?? 0;
  s += Math.min(50, seeders / 4); // seeders vivos
  if (it.size) {
    const gb = it.size / 1e9;
    if (gb > 30) s -= 25; // REMUX gigante demora a carregar
    else if (gb > 10) s -= 12;
    else if (gb > 4) s -= 4;
    else s += 8; // pequeno carrega rápido
  }
  return s;
}

function byHealth(arr) {
  return arr.slice().sort((a, b) => healthScore(b) - healthScore(a));
}

/**
 * Para o papel de ÁUDIO, o ideal é um arquivo pequeno (0.3-4GB): carrega rápido
 * e dublagem não precisa de 4K. Penaliza fortemente >10GB.
 */
function audioHealth(it) {
  let s = healthScore(it);
  if (it.size) {
    const gb = it.size / 1e9;
    if (gb > 10) s -= 20;
    else if (gb > 4) s -= 6;
  } else {
    s -= 5; // sem info de tamanho = incerto
  }
  return s;
}

function byAudioHealth(arr) {
  return arr.slice().sort((a, b) => audioHealth(b) - audioHealth(a));
}

const hasUrl = (it) => !!it.stream?.url;

/**
 * Encontra o melhor par [vídeo, áudio] entre os grupos classificados.
 * Combinações testadas em ordem de preferência de papel (4K+PT, 4K+outro, ...),
 * depois ordena por: par 100% url > misto > 100% torrent; e dentro do nível,
 * pela saúde da fonte (seeders + tamanho).
 * @param {object} groups { video4k, audioPt, audioOther, unknowable } — cada item: { stream, title, score, seeders, size }
 * @returns {{video, audio}|null}
 */
export function bestPair(groups) {
  // Cada combinação tem um "nível" de preferência de papel:
  // nível 0: 4K + algo (4K é o melhor vídeo possível)
  // nível 1: HD + PT-BR
  // nível 2: HD/não-classificado + algo (sem 4K real)
  const combos = [];
  const push = (vArr, aArr, level) => {
    for (const v of byHealth(vArr)) {
      for (const a of byAudioHealth(aArr)) {
        if (v && a && v !== a) combos.push({ level, v, a });
      }
    }
  };

  push(groups.video4k, groups.audioPt, 0);
  push(groups.video4k, groups.audioOther, 0);
  push(groups.video4k, groups.unknowable, 0);
  push(groups.audioOther, groups.audioPt, 1);
  push(groups.unknowable, groups.audioPt, 1);
  push(groups.audioOther, groups.audioOther, 2);
  push(groups.unknowable, groups.audioOther, 2);
  push(groups.unknowable, groups.unknowable, 2);

  combos.sort((x, y) => {
    // 1. prioridade de entrega: ambos-url > misto > ambos-torrent
    const xBothUrl = hasUrl(x.v) && hasUrl(x.a);
    const yBothUrl = hasUrl(y.v) && hasUrl(y.a);
    if (xBothUrl !== yBothUrl) return yBothUrl - xBothUrl;

    const xUrlCount = hasUrl(x.v) + hasUrl(x.a);
    const yUrlCount = hasUrl(y.v) + hasUrl(y.a);
    if (xUrlCount !== yUrlCount) return yUrlCount - xUrlCount;

    // 2. papel: 4K antes de HD
    if (x.level !== y.level) return x.level - y.level;

    // 3. dentro do mesmo nível, saúde da fonte
    const xHealth = healthScore(x.v) + audioHealth(x.a);
    const yHealth = healthScore(y.v) + audioHealth(y.a);
    return yHealth - xHealth;
  });

  const best = combos[0];
  return best ? { video: best.v, audio: best.a } : null;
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
