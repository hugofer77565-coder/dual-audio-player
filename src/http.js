// http.js — helpers de rede com timeout e tratamento de erro consistentes.
// Node 22+ já tem fetch global; sem dependência externa.

const DEFAULT_TIMEOUT_MS = 15_000;

/**
 * Busca um JSON com timeout e transforma falhas em mensagens claras.
 * @param {string} url
 * @param {number} [timeoutMs]
 * @returns {Promise<unknown>} o JSON parseado
 */
export async function fetchJson(url, timeoutMs = DEFAULT_TIMEOUT_MS) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);

  try {
    const res = await fetch(url, { signal: controller.signal, redirect: "follow" });
    if (!res.ok) {
      throw new Error(`HTTP ${res.status} ${res.statusText} — ${url}`);
    }
    const text = await res.text();
    if (!text) {
      throw new Error(`resposta vazia — ${url}`);
    }
    return JSON.parse(text);
  } catch (err) {
    if (err.name === "AbortError") {
      throw new Error(`timeout de ${timeoutMs}ms — ${url}`);
    }
    throw err;
  } finally {
    clearTimeout(timer);
  }
}
