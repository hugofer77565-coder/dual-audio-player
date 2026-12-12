# Protótipo Node.js — Player Dual-Áudio Multi-Addon (Passo 1)

Valida o fluxo central do projeto **antes** de qualquer build Android (decisão 7 do plano):

1. Consulta **todos os addons do Stremio** configurados (protocolo HTTP/JSON público)
2. Busca `stream/<type>/<imdbId>.json` em cada um
3. Classifica os resultados em: **VÍDEO 4K** / **ÁUDIO PT-BR** / outros / não classificado
4. Sugere o melhor par vídeo+áudio (podendo vir de **addons diferentes**)
5. Gera comando `mpv --audio-file=... --audio-delay=...`
6. Com `--serve`, faz **torrent streaming local** (como o stremio-server) para streams `infoHash`

**Não é APK.** Responde a pergunta "minha ideia é sólida?" com dados reais.

## Requisitos

- Node.js 22+ (nativo `fetch`/`node:test`)
- Para tocar de verdade: `mpv` (ou `mpv.net` — `winget install mpv.net`)

## Como rodar

```bash
# filme com addons padrão (Torrentio, MediaFusion, Comet, Jackettio)
node src/index.js movie tt1375666

# série
node src/index.js series tt0944947

# addons específicos
node src/index.js movie tt1375666 "https://torrentio.strem.fun" "https://mediafusion.elfhosted.com"

# saída JSON (para scripts / UI)
node src/index.js movie tt1375666 --json

# torrent streaming local (para infoHash — igual ao stremio-server)
node src/index.js movie tt1375666 --serve
```

## Como funciona a entrega

| Entrega | O que é | mpv toca? | Fluxo |
|---|---|---|---|
| `url` | link HTTP direto | ✅ | comando direto `mpv URL` |
| `infoHash` | torrent | ❌ direto | `--serve` (WebTorrent → HTTP local → mpv) |
| `url` com Debrid | Real-Debrid/TorBox | ✅ | `mpv URL` (+ proxyHeaders) |

## Estado real dos addons (medido 2026-12-12, Inception tt1375666)

| Addon | Base URL | Entrega real | Observação |
|---|---|---|---|
| Torrentio | `torrentio.strem.fun` | `infoHash` (500 streams) | sem Debrid |
| Torrentio RD | `.../realdebrid` | `infoHash` sem token | com token → `url` |
| MediaFusion | `mediafusion.elfhosted.com` | `vazio` | precisa configurar/token |
| Comet | `comet.elfhosted.com` | `erro 403` | protegido |
| Jackettio | `jackettio.elfhosted.com` | `url` (placeholder) | exige config; placeholder filtrado |

**Conclusão**: o caminho prático para o mpv tocar é **addon com Debrid autenticado**
(`url`) ou **`--serve`** para torrent. Ambas implementadas neste protótipo.

## Descobertas reais (para o app final)

- `behaviorHints.filename` carrega o nome real do release (o `name` do Torrentio é só `"Torrentio\n4k HDR"`).
- Falsos positivos: `BRRip` não é PT-BR; `DS4K`/`4KLight` não são 4K; "Dual Audio" sozinho não identifica idioma.
- "A Origem" (nome BR) é bom marcador de release nacional.
- Addons podem retornar **placeholder de configuração** ("Kindly configure this addon...") — filtrados.

## Estrutura

| Arquivo | Papel |
|---|---|
| `src/index.js` | CLI: consulta, agrupa, sugere par, imprime comando |
| `src/addons.js` | Catálogo + manifest + descoberta de tipos |
| `src/classify.js` | Classificação heurística (PT-BR vs 4K) + dedup |
| `src/pair.js` | Escolha do par (prioridade: ambos-url > misto > torrent) |
| `src/mpv.js` | Monta comando mpv + detecta binário |
| `src/serve.js` | Torrent streaming local (WebTorrent → HTTP) |
| `src/http.js` | fetch com timeout |
| `test/*.test.js` | 24 testes |

## Testes

```bash
node --test
```

## ✅ Validação REAL no PC (2026-12-12)

Teste executado com sucesso: **um vídeo de uma fonte tocou com o áudio de outra** —
o dual-stream playback funcionou de ponta a ponta (addons → torrent streaming → mpv).

Como reproduzir:

```bash
node src/index.js movie tt1375666 --choose --serve --play
```

- `--choose` lista os streams numerados (você escolhe vídeo e áudio)
- `--serve` sobe o torrent streaming local (porta 11470)
- `--play` abre o mpv com o par escolhido

Dicas:
- Prefira vídeo `2160p/4K` e áudio `A Origem ... Dual Audio` (PT-BR) com mais 👤 seeders
- Ajuste sincronia no mpv com `[` e `]`
- Primeiro playback demora 30s-2min conectando peers (é normal; não baixa o filme inteiro)

## Validação real do torrent streaming (smoke test)

```bash
node scripts/smoke-torrent.mjs
```

Baixa a metadata de um torrent pequeno (Sintel) e serve os primeiros bytes via
HTTP local com Range requests. Saída esperada:

```
→ metadata: Sintel (129302391 bytes)
→ GET status: 206 | content-range: bytes 0-1023/1652
→ VALIDAÇÃO OK: torrent streaming funcionando!
```

Isso comprova o fluxo `infoHash → HTTP local → mpv` (igual ao stremio-server),
**sem precisar de Debrid**. Combinado com `--serve`, qualquer addon Stremio que
retorne `infoHash` vira tocável.

## Próximos passos (plano)

- Config de addons com token (MediaFusion/Torrentio-RD) via `config.json`
- UI de escolha manual do par (a heurística não é 100%)
- Delay A/V no D-Pad do controle remoto (app Android)

---

# App Android (Passo 2 — em andamento)

Estrutura criada em `android/`:

| Item | Estado |
|---|---|
| SDK (android-36, android-30) + NDK r25c + build-tools | ✅ instalados |
| JDK 17 (Temurin) | ✅ instalado |
| `libs/mpv-android.aar` (libmpv + FFmpeg + JNI, 4 ABIs) | ✅ baixado (54MB) de `edde746/mpv-build` binaries-android |
| Projeto Gradle (`settings`, `app/build.gradle.kts`) | ✅ |
| Kotlin: `AddonClient` (porta do protótipo), `MpvPlayerView`, `MainActivity` (TV) | ✅ |
| Primeiro build (`assembleDebug`) | ✅ **APK gerado (67 MB, 4 ABIs)** |

**Decisão importante**: em vez de compilar FFmpeg/libmpv do zero (que o mpv-android
só suporta em Linux/macOS — Windows **não** funciona), usamos o **AAR pré-compilado**
de `edde746/mpv-build` (release `binaries-android`). Isso elimina o obstáculo que o
plano estimava em 3-5h de setup + build. O AAR contém libmpv + FFmpeg completo +
`libplayer.so` (JNI) para arm64-v8a (Mi Stick 4K), armeabi-v7a, x86, x86_64.

**Fluxo atual do app**: busca nos addons padrão → escolhe o melhor par (vídeo 4K +
áudio PT-BR) → toca no libmpv com `audio-file` + `audio-delay` ajustável no D-pad.

**Motor de streaming (substituiu o libtorrent4j)**: o app embute o **rivulet-engine**
(`librivulet-engine.so`, o servidor de streaming aberto do Stremio) com **cache 100%
em RAM** — resolve o problema da Mi Stick (4.8 GB de disco). Fluxo validado na TV:
vídeo 4K de uma fonte + áudio PT-BR de OUTRA fonte tocando juntos.

**Pendências do app**:
- [ ] Escolha manual do par na UI (hoje é automática; heurística não é 100%)
- [ ] Catálogo/busca por IMDb ID (hoje é fixo: tt1375666)
- [ ] Legendas e ajuste fino de delay A/V por stream

**Como compilar** (em `android/`):
```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
# APK: app\build\outputs\apk\debug\app-debug.apk
```

**Como instalar na TV Box**:
```powershell
adb connect <ip-da-mi-stick>:5555
adb install android\app\build\outputs\apk\debug\app-debug.apk
```

---
