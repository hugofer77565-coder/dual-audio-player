// choose.js — seleção manual interativa do par vídeo+áudio.
//
// A heurística de classificação não é 100% (seção 7.5 do plano): a escolha
// final deve ser do usuário. Este módulo lista os streams e pede 2 números.

import { createInterface } from "node:readline";
import { streamTitle } from "./classify.js";

/**
 * Mostra uma lista numerada e pede o número escolhido.
 * @param {string} prompt texto do prompt
 * @param {number} max índice máximo
 * @param {import("node:readline").Interface} rl
 */
function askNumber(rl, prompt, max) {
  return new Promise((resolve) => {
    rl.question(prompt, (answer) => {
      const n = parseInt(answer, 10);
      if (Number.isInteger(n) && n >= 1 && n <= max) resolve(n - 1);
      else {
        console.log(`  (inválido — digite 1..${max})`);
        resolve(askNumber(rl, prompt, max));
      }
    });
  });
}

/**
 * Deixa o usuário escolher o par.
 * @param {object} groups { video4k, audioPt, audioOther, unknowable }
 * @returns {Promise<{video, audio}|null>}
 */
export async function choosePair(groups) {
  const all = [];
  const sections = [
    ["◉ VÍDEO 4K", "video4k"],
    ["◎ ÁUDIO PT-BR (heurística)", "audioPt"],
    ["◎ Outros HD", "audioOther"],
    ["? Não classificado", "unknowable"],
  ];

  console.log("\n── Escolha o par manualmente ─────────────────────────");
  for (const [label, key] of sections) {
    const items = groups[key] ?? [];
    if (!items.length) continue;
    console.log(`\n${label} (${items.length})`);
    for (const it of items) {
      const n = all.length + 1;
      all.push(it);
      const kind = it.stream.url ? "url" : it.stream.infoHash ? "torrent" : "?";
      console.log(`  ${String(n).padStart(2)}. [${kind}] ${streamTitle(it.stream)}`);
    }
  }

  const rl = createInterface({ input: process.stdin, output: process.stdout });
  try {
    const vIdx = await askNumber(rl, `\nVÍDEO (1..${all.length}): `, all.length);
    const aIdx = await askNumber(rl, `ÁUDIO (1..${all.length}): `, all.length);
    if (vIdx === aIdx) {
      console.log("  ⚠ vídeo e áudio devem ser streams diferentes.");
      return null;
    }
    return { video: all[vIdx], audio: all[aIdx] };
  } finally {
    rl.close();
  }
}
