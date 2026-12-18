# HANDOVER — Player Dual-Áudio para Android TV (Mi TV Stick 4K)

> **Documento de continuidade (v2 — 2026-12-13).** Leia antes de continuar.
> Objetivo: permitir que QUALQUER sessão nova retome o projeto sem perder contexto,
> e que o usuário consiga instalar/testar na Mi Stick.
>
> **✔️ STATUS ATUAL: o objetivo central do projeto ESTÁ FUNCIONANDO e CONFIRMADO
> pelo usuário:** vídeo 4K de uma fonte + áudio PT-BR de outra fonte tocando na TV.

---

## 1. Objetivo do projeto

- **Assistir na TV (Mi TV Stick 4K):** vídeo **4K no idioma original** + **áudio em
  português (PT-BR)** de **duas fontes DIFERENTES** (ex: release 4K legendado +
  release 1080p dublado).
- Deve funcionar com **todos os addons do Stremio** (Torrentio, MediaFusion, Comet,
  BestCine, Jackettio, etc.).
- **Restrição física crítica:** a Mi Stick tem **~4,8 GB de disco interno total** e
  **2 GB RAM**. O streaming **não pode acumular o arquivo inteiro no disco** — precisa
  de **janela deslizante (~1 GB máximo em RAM)**, sem limite de tamanho do vídeo.
- **UI estilo Stremio** navegável com o controle da TV (busca, catálogo, escolha de
  streams manual).

---

## 2. ARQUITETURA DO APP (estado final)

### 2.1 Decisão de motor (a mais importante)

**Usamos o `rivulet-engine`** (hereditário de `M0Rf30/stremio-server-go`, agora
`rivulet-kodi/rivulet-engine`) embutido no APK como `librivulet-engine.so` — em vez de
nodejs-mobile/WebTorrent e em vez do libtorrent4j (que não resolve o disco). Razões:

- É **substituto drop-in do servidor de streaming fechado do Stremio** (`server.js`):
  implementa a API `enginefs` completa (`/create`, `/<ih>/<idx>` com Range, `stats.json`...).
- **Cache 100% em RAM** (`RIVULET_MEMORY_CACHE_SIZE=256MiB` — orçamento GLOBAL):
  nunca grava o vídeo no disco — resolve a restrição física da Mi Stick. Os tetos
  de download do engine são zerados no start (ver §8, "travando com fontes boas").
- **Modo biblioteca Android** (`librivulet-engine.so`, `dlopen`): Android 10+ bloqueia
  `exec()` de binários no data dir, mas permite `dlopen` — por isso o `.so`.
- Binários pré-compilados para `arm64-v8a`, `armeabi-v7a`, `x86_64`, `i386` (v0.34.0).
- Fala com peers BitTorrent (TCP/uTP/DHT/PEX) e serve HTTP com Range requests.

### 2.2 Componentes Kotlin (arquivos)

```
android/app/src/main/java/com/dualaudio/player/
├── MainActivity.kt        → HOME estilo Stremio: catálogo em rows (Cinemeta top
│                             filmes/séries), busca por título, botão ⚙ Addons.
│                             Tocar num filme → abre StreamsActivity.
├── StreamsActivity.kt     → ESCOLHA DE STREAMS guiada (vídeo → áudio → iniciar):
│   • Lista TODOS os streams de TODOS os addons, AGRUPADOS por addon com cabeçalho
│   • Ordem Stremio dentro de cada addon (4K>1080p>720p>resto, depois seeders, menor tamanho)
│   • Fluxo guiado: escolhe VÍDEO → passa a ÁUDIO → "▶ Iniciar"; "← Voltar" volta uma etapa
│   • 🩺 Testar: verifica a saúde de cada stream (torrent: prime+stats; url: Range+Content-Type)
├── DetailActivity.kt      → PLAYER: recebe imdbId/type via intent; aceita par
│   pré-escolhido (video_ih/audio_ih/url/fileidx) e toca direto; menu navegável
│   (↓ mostra menu, ←/→ seek 10s, ⏯ pausa, delay, faixas), fullscreen (⛶), delay A/V
├── AddonsActivity.kt      → Gerenciar addons: adicionar por URL de manifest, remover,
│                             botão "📱 Instalar pelo celular"
├── PhoneActivity.kt       → 📱 ENVIAR DO CELULAR: mostra o endereço do servidor,
│                             passo a passo e a lista de addons ao vivo (start no
│                             onStart / stop no onStop — nada exposto à toa)
├── PhoneServer.kt         → Servidor HTTP local (porta 8099, sem dependências):
│                             página p/ o navegador do celular instalar/remover
│                             addons + /api/addons p/ scripts. Valida o
│                             /manifest.json antes de instalar.
├── AddonManager.kt        → Persistência dos addons (SharedPreferences) + catálogos padrão
│                             + normalize() (aceita URL/stremio:///manifest.json)
│                             + fetchManifest() (validação compartilhada)
├── AddonClient.kt         → Busca streams por addon, classifica (PT-BR/4K), bestPairs
│                             (fallback), orderStremio, describe
├── HistoryManager.kt      → "Continuar assistindo": itens recentes + posição salva
│                             (SharedPreferences, até 12 itens)
├── CatalogClient.kt       → Catálogo/meta/busca via Cinemeta (protocolo Stremio)
├── CatalogAdapters.kt     → MovieAdapter + CatalogRowAdapter (rows de filmes)
├── MpvPlayerView.kt       → Wrapper libmpv: loadfile → FileLoaded → audio-add,
│                             seek, pause, faixas de áudio (track-list/aid), seekTo
│                             (absolute, retomar de onde parou)
└── rivulet/
    ├── RivuletNative.kt   → Ponte JNI (external fun) + System.loadLibrary
    ├── RivuletEngine.kt   → Sobe o servidor em thread daemon (env JSON config); stop()
    │                         aguarda a thread encerrar (fix "address already in use")
    └── RivuletClient.kt   → enginefs HTTP: streamUrl, prime (Range 0-0), waitReady,
                              warmUpUrl (garante bytes antes do mpv), trackers
                              públicos, stats, resolveVideoFileIdx, healthOfUrl/
                              healthOfTorrent (🩺 teste de saúde torrent OU url)
                              + AVALIAÇÃO: gradeOfUrl (latência) e gradeOfTorrent
                              (peers/swarm/velocidade/metadata) → EXCELENTE ★★★★★,
                              BOM ★★★★☆, REGULAR ★★★☆☆, RUIM ★★☆☆☆ (mesma escala
                              p/ link direto e P2P)
```

### 2.3 Nativos (NDK)

```
android/app/src/main/cpp/
├── rivulet_jni.c          → dlopen/dlsym de librivulet-engine.so; ServerStart/Stop/Version
└── CMakeLists.txt         → compila o glue JNI (externalNativeBuild)
android/app/src/main/jniLibs/
├── armeabi-v7a/librivulet-engine.so   ← A Mi TV Stick é armv7!
└── arm64-v8a/librivulet-engine.so
```

### 2.4 Recursos (res/) relevantes

- `layout/activity_home.xml` — Home (header + busca + RecyclerView de rows)
- `layout/item_movie.xml` — card de filme com pôster + destaque de foco (borda laranja + elevação)
- `layout/activity_streams.xml` — tela de escolha de streams (passos V→A→Iniciar + painel)
- `layout/item_stream.xml` — item de stream com botão 🩺 Testar; `item_addon_header.xml` — cabeçalho de addon
- `layout/activity_detail.xml` — player: surface + meta header + menu de controles
  (spinner de carregamento + timeline `player_progress`) + overlay de faixas
- `layout/activity_phone.xml` — 📱 Enviar do celular: status do servidor, endereço grande
  (http://IP:8099), passo a passo e lista de addons instalados
- `drawable/bg_movie_focus.xml`, `bg_search_focus.xml`, `bg_addon_item.xml` — destaques de foco TV
- `drawable/bg_button.xml` — estilo de botão padrão (cantos 14dp, foco laranja)
- `drawable/bg_progress_focus.xml` — contorno de foco da timeline do player
- `drawable/bg_logo.xml` — logo com gradiente (sidebar da Home)
- `drawable/bg_header.xml` — gradiente sutil do cabeçalho da Home
- `animator/movie_card_elevation.xml` — elevação do card ao focar

---

## 3. FLUXO DO USUÁRIO (confirmado funcionando na TV)

1. **Home**: carrega catálogo (Filmes Populares + Séries Populares com pôsteres)
   + row "⏮ Continuar assistindo" (itens tocados recentemente, com posição salva).
   Busca por título (Cinemeta). Botão ⚙ Addons.
2. **Tocar num filme** → **StreamsActivity** (escolha guiada):
   - Lista agrupada por addon (Torrentio, BestCine...), ordenada melhor-primeiro.
   - **1️⃣ Escolher o VÍDEO** → OK num stream → badge "🎬 VÍDEO" → vai para a etapa 2.
   - **2️⃣ Escolher o ÁUDIO** → OK num stream (diferente do vídeo) → badge "🎵 ÁUDIO" →
     aparece "▶ Iniciar".
   - **← Voltar**: na etapa de áudio → volta para escolher o VÍDEO; na etapa final →
     volta para escolher o ÁUDIO.
   - **🩺 Testar** em cada stream: verifica a saúde da fonte antes (torrent ou url).
   - ▶ Iniciar → DetailActivity com o par exato escolhido (retoma posição se veio do histórico).
3. **Player (DetailActivity)**:
   - Toca o par (rivulet em RAM + mpv com audio-add do segundo vídeo).
   - Verifica CADA lado do par (torrent: prime+stats; url: Range) antes de tocar;
     par reprovado → próximo (fallback automático).
   - **↓** mostra menu; **←/→** voltar/avançar 10s; **⏯** (ou espaço) pausa.
   - Menu de botões: ⏪10s / ⏸ / 10s⏩ / ⚠delay / 🎵Faixas / ⛶Tela cheia.
   - **🎵 Faixas**: escolhe a faixa de áudio do segundo vídeo (ex: PT-BR num dual audio).
   - **⚠ delay**: ajusta sincronia A/V de 0,5s em 0,5s.
   - **Continuar assistindo**: progresso salvo a cada ~10s; voltar depois retoma de onde parou.
4. **📱 Celular (instalar addons pelo celular)**:
   - Sidebar **Home → 📱 Celular** (ou botão "📱 Instalar pelo celular" em ⚙ Addons).
   - A tela mostra o endereço `http://<ip-da-tv>:8099`; o celular (mesmo Wi-Fi) abre
     no navegador, cola a URL do manifest (ou o link `stremio://`) e toca em
     "Instalar na TV". A lista aparece/atualiza na TV na hora.
   - Dá para **remover** addons e usar **instalação rápida** (Torrentio, BestCine,
     Cinemeta, MediaFusion, Comet, Jackettio, OpenSubtitles) com 1 toque.
   - **Ao sair da tela o servidor desliga** — a TV não fica com porta aberta na rede.

---

## 4. PROBLEMAS RESOLVIDOS NESTE PROJETO (não repetir!)

| Problema | Solução aplicada |
|---|---|
| Disco da TV (4,8GB) enche com libtorrent | rivulet-engine cache 100% RAM |
| `Cleartext HTTP to 127.0.0.1 not permitted` | `android:usesCleartextTraffic="true"` no manifest |
| Crash `stats(): JSONException` | capturar `Exception` ampla (JSONException é RuntimeException) |
| 500 streams travavam a TV | `MAX_STREAMS_PER_ADDON=260` + topN por grupo no bestPair |
| Decoder 4K falhava (`-1010`) | `vo=mediacodec_embed` + `hwdec=mediacodec` |
| **OpenGL estourava memória em 4K 10-bit** | parar de usar OpenGL (mediacodec_embed) |
| AV1 não decodifica na Mi Stick | penalizar AV1 na classificação → escolhe HEVC/H.264 |
| `gpu-context=android` crashava no setOption | remover; só `vo=gpu`+... na verdade ficou `vo=mediacodec_embed` |
| Torrent "sem seeds" (seeders falsos) | fallback automático de pares (tenta até 8 pares) |
| DHT da TV lento | trackers públicos anexados sempre à URL (`streamUrlWithTrackers`) |
| Heurística PT-BR marcava inglês | grupos BR (210GJI, BLUDV, Belex) = PT-BR; rifftrax NÃO |
| Crash do Detail (tema) | `DetailActivity` precisa `Theme.DualAudio` (AppCompat), não `@android:style/...` |
| Navegação TV sem destaque visual | drawables de foco (borda laranja) + stateListAnimator elevação |
| Foco não ia para "▶ Tocar" | `playBtn.requestFocus()` após carregar pares; pré-playback intercepta setas/OK |
| Capa do filme ficava por cima ao tocar | `metaHeader.visibility = View.GONE` no playDirect (capa some) |
| Par pré-escolhido da StreamsActivity | DetailActivity lê extras do intent e toca direto |
| **BestCine: sources no TOPO do stream** | `sources`/`_sizeBytes`/`_videoSize`/bandeira ficam no TOPO (não em behaviorHints); `AddonClient` agora lê topo + behaviorHints |
| **BestCine: servidores exigem proxyHeaders** | `behaviorHints.proxyHeaders.request` (ex: Maya/vimeos exige Referer/Origin) → aplicado como `http-header-fields` do mpv |
| **Título BestCine com emojis/multilinha** | `cleanTitle`/`shownTitle` mostram só a 1ª linha útil ("🎬 A Origem") na UI |
| **Tamanho do BestCine invisível** | `extractSize` lê `_sizeBytes`/`_videoSize`/`behaviorHints.videoSize` (antes só "💾 X GB" do Torrentio) |
| **Bandeira/servidor do BestCine não mostrado** | `extractFlag` (🇧🇷/🇺🇸/🇵🇹/🇪🇸) + `extractServer` ("Servidor Athena") → `describe()` mostra no item |
| **Resolução do BestCine invisível** | BestCine coloca a resolução no `name` ("BestCine\n4K HDR"/"1080p") — `extractRes` lê e mostra "BestCine · 4K HDR" no item + resolução na meta |
| **Bandeira/servidor sumiam nos streams com filename** | flag/servidor agora são extraídos do `title` cru do JSON (não do `behaviorHints.filename`, que é o release name internacional) |
| **Par misto torrent+url não funcionava** | URL direta agora é VERIFICADA (GET Range mínima + Content-Type) antes de tocar; par reprovado → fallback. Antes o lado url era aceito sem teste (tela preta em link morto do BestCine) |
| **RivuletEngine "address already in use" no restart** | `serverThread` agora é `@Volatile var` (antes `val = null`); `stop()` espera a thread encerrar (join) liberando a porta 11500 |
| **Todos os testes de saúde davam "sem peers"** | **O app oficial Stremio (com.stremio.one) roda na TV e segura a porta 11470** (rivulet é drop-in do servidor dele, mesma porta). Nosso engine morria com "bind: address already in use", mas o `/heartbeat` do Stremio respondia → `start()` achava que subiu → o `prime()` ia para o servidor do Stremio → timeout 12s → "sem peers". **Fix**: porta própria **11500** + `start()` valida `/settings` serverVersion (não confia em heartbeat de servidor alheio) |
| **Sem forma de saber se a mídia está viva** | `🩺 Testar` em cada stream (StreamsActivity) + `healthOfUrl`/`healthOfTorrent` no RivuletClient + `--health` no Node |
| **BestCine direto 403 (TODO link `/r/.../video.mp4`)** | **CAUSA RAIZ: Cloudflare exige o header `Accept`.** Sem `Accept: */*` o servidor devolve **403 text/html**, mesmo com UA/Range corretos. `HttpURLConnection` NÃO manda Accept por padrão e o ffmpeg/libmpv do mpv também não → teste dava "URL falhou" e o player abria tela preta. **Fix**: `Accept: */*` + `Accept-Language` em `healthOfUrl` e `http-header-fields` padrão do mpv; `Accept: application/json, */*` no `AddonClient` (fetch de streams) |
| **Redirects do BestCine (307 https→http)** | `healthOfUrl` agora segue redirects MANUALMENTE (301/302/303/307/308, até 6, resolve Location relativo) com `instanceFollowRedirects=false` — o follow automático do Android não é confiável nesses saltos; mensagens específicas (HTTP 206 OK / 403 / HTML / timeout / DNS) |
| **`fileIdx` do BestCine nem sempre é o vídeo** | `RivuletClient.resolveVideoFileIdx` lê `/stats.json` e escolhe o MAIOR arquivo com extensão de vídeo (fallback: maior arquivo) — BestCine manda `fileIdx:0` até quando o índice 0 é `.nfo`/amostra |
| **Par misto URL+torrent ficava SEM áudio** | O vídeo direto carrega em ~1s e o `audio-add` do torrent estourava o tempo (~10s) → mpv falhava (`error -12`); repetir o mesmo URL era recusado na hora. **Fix**: `RivuletClient.warmUpUrl` faz GET real (Range + leitura de bytes) até o engine servir 206 ANTES de tocar; `addExternalAudio` re-tenta 12× com 2s (e URL única `_audio_try=N` só p/ engine local), título "Áudio externo" no menu de faixas, `network-timeout=120` no mpv |
| **Avaliação só existia no link direto (P2P mostrava "🟡 Viva · peers")** | O teste de torrent julgava só `files > 0` e, sem metadata, mostrava "🟡 Viva · peers" sem nota. Agora `gradeOfTorrent` dá a MESMA nota do link direto (EXCELENTE/BOM/REGULAR/RUIM + estrelas) usando peers conectados, tamanho do swarm, velocidade medida e tempo da metadata (máximos vistos no poll, não o instante final). `HealthResult.stars`/`pending` centralizam a exibição; sem metadata → nota limitada a 3★ e prefixo 🟡 |
| **Instalar addon na Mi Stick era sofrível (teclado virtual na TV)** | Tela **📱 Celular**: `PhoneServer` (ServerSocket puro, porta **8099**, sem dependências) serve uma página HTML p/ o navegador do celular instalar/remover addons; valida o `/manifest.json` com `AddonManager.fetchManifest` (mesma checagem do ⚙ Addons) antes de instalar; `normalize()` aceita URL crua, `/manifest.json` e `stremio://`; servidor sobe no `onStart` e desce no `onStop`; callback atualiza a lista na TV em tempo real |

---

## 5. ADDONS ESTADO REAL (medido 2026-12-12/13)

| Addon | Base URL | Entrega real | Obs |
|---|---|---|---|
| Torrentio | `https://torrentio.strem.fun` | infoHash (torrent) | ~500→260 limitados; sem Debrid |
| Torrentio RD | `.../realdebrid` | infoHash sem token | com token → url direta |
| **BestCine** | `https://bestcine.dpdns.org/bc_d985bcfbb16569a02f79c876` | **infoHash + PT-BR embutido** | adicionado (54 streams, "🎬 A Origem") |
| MediaFusion | `https://mediafusion.elfhosted.com` | vazio sem config | precisa config/token |
| Comet | `https://comet.elfhosted.com` | 403 | protegido |
| Jackettio | `https://jackettio.elfhosted.com` | url placeholder | exige config |
| Cinemeta | `https://v3-cinemeta.strem.io` | catálogo/meta/busca | NÃO tem /stream (404 é normal) |

**Importante:** a Cinemeta NÃO é addon de stream — retorna 404 em `/stream/...json`. No
`AddonClient.fetchStreams` e na `StreamsActivity`, os addons sem stream são ignorados
(try/catch). Deixá-la instalada é ok (é o catálogo).

---

## 6. COMO COMPILAR E INSTALAR NA MI STICK

### 6.1 Descobrir IP e conectar ADB
```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb connect 192.168.15.12:5555
& $adb devices   # deve mostrar "device" (não "unauthorized")
```

### 6.2 Compilar
```powershell
cd C:\Dev\projeto\dual-audio\android
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
# APK → app\build\outputs\apk\debug\app-debug.apk (62 MB)
```

### 6.3 Instalar e abrir
```powershell
$adb -s 192.168.15.12:5555 install -r ...\app-debug.apk
$adb -s 192.168.15.12:5555 shell am force-stop com.dualaudio.player
$adb -s 192.168.15.12:5555 logcat -c
$adb -s 192.168.15.12:5555 shell am start -n com.dualaudio.player/.MainActivity
```

### 6.4 Diagnóstico
```powershell
# logs do app
$adb -s 192.168.15.12:5555 logcat -d 2>&1 | Select-String "DualAudio|Streams|Home|Rivulet|Mpv|FATAL"
# servidor rivulet local via forward (do PC) — porta 11500 do app (11470 é do Stremio oficial)
$adb -s 192.168.15.12:5555 forward tcp:21470 tcp:11500
Invoke-WebRequest http://127.0.0.1:21470/list   # torrents ativos
# dump da tela
$adb -s 192.168.15.12:5555 shell uiautomator dump /sdcard/ui.xml; adb shell cat /sdcard/ui.xml
# screenshot
$adb -s 192.168.15.12:5555 shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png
# servidor do "📱 Celular" (precisa da tela aberta no app)
Invoke-WebRequest http://192.168.15.12:8099/             # página do celular
Invoke-WebRequest http://192.168.15.12:8099/api/addons   # lista em JSON
# instalar/remover pela linha de comando (mesmo que o celular faz)
Invoke-WebRequest http://192.168.15.12:8099/add -Method Post -Body @{url="https://torrentio.strem.fun"} -MaximumRedirection 0 -SkipHttpErrorCheck
Invoke-WebRequest http://192.168.15.12:8099/remove -Method Post -Body @{url="https://torrentio.strem.fun"} -MaximumRedirection 0 -SkipHttpErrorCheck
```

**Nota importante para teste via ADB:** o `uiautomator` na Mi TV NÃO captura os itens
dentro de RecyclerView (mostra só cabeçalhos). Para ver a lista, use screenshot e análise
de pixels (~920KB com conteúdo). A navegação via keyevent: DPAD_DOWN=20, DPAD_RIGHT=22,
ENTER=66 (Enter), **OK do controle = DPAD_CENTER = 23**.

---

## 7. VALIDAÇÃO REAL NA TV (2026-12-12)

Usuário confirmou: **"deu certo o video está em 4k e o audio em portugues"**.

- Vídeo: `Inception 2160p 4K BluRay x265 10bit` — 3840×1598, hwdec=mediacodec, time-pos avançando.
- Áudio: `A Origem 210GJI` (release brasileiro dublado PT-BR) — de OUTRA fonte.
- Streaming 100% RAM — disco intacto (1.5GB livres).
- Estável (dezenas de segundos, sem crash), fallback automático de par.

---

## 8. PRÓXIMOS PASSOS RECOMENDADOS

### ✅ Validado (2026-12-13 — sessão "avaliação P2P + enviar addons do celular")
Tudo compilado (`assembleDebug`) e testado na Mi Stick (192.168.15.12):

1. **Avaliação de fonte P2P igual ao link direto** — o `🩺 Testar` em torrent agora
   mostra a MESMA nota (EXCELENTE ★★★★★ / BOM ★★★★☆ / REGULAR ★★★☆☆ / RUIM ★★☆☆☆)
   no lugar do botão, em vez de "🟡 Viva · peers". Validado na TV com
   "Inception - Directors Cut 2010 ... 1080p" (Torrentio): botão = `REGULAR ★★☆☆☆`,
   log = `✅ P2P OK — 2 peer(s), 0 KB/s — REGULAR · 20 arquivo(s), swarm=154,
   peers=2 (8043ms)`.
   - **Como a nota é calculada** (`RivuletClient.gradeOfTorrent`): base pelos
     peers CONECTADOS (≥8 → 5★, ≥4 → 4★, ≥2 → 3★, 1 → 2★, 0 → 1★); −1 se o
     swarm tem < 10 fontes; −1/−2/−3 se a velocidade medida é < 1MB/s / 512KB/s /
     128KB/s; −1 se a metadata demorou > 5s (−2 se > 12s). **Sem metadata** (fonte
     viva mas ainda conectando), a nota vem do swarm e é limitada a 3★ com prefixo
     🟡 no botão.
   - Usa os **máximos vistos no poll** (`maxPeers`/`maxSwarm`/`maxSpeed`), porque
     peers/velocidade oscilam e um poll isolado podia pegar 0.
   - Link direto mantém a escala por latência (`gradeOfUrl`: ≤1,5s = 5★ … > 10s = 1★).
   - Legenda fixa na tela de streams: "🩺 → testa a fonte e dá nota: EXCELENTE … RUIM".
2. **📱 Enviar addons do celular** — nova tela (sidebar Home → 📱 Celular e botão
   em ⚙ Addons) sobe um servidor HTTP local na **porta 8099**:
   - `GET /` → página HTML (mobile) com formulário de manifest, instalação rápida
     dos addons conhecidos e lista dos instalados (com Remover);
   - `POST /add` (form `url`) → `AddonManager.normalize` (aceita `stremio://`,
     `.../manifest.json` ou URL crua) + valida `/manifest.json` + instala +
     redireciona com mensagem;
   - `POST /remove` (form `url`), `GET /api/addons` (JSON) e `POST /api/addon`
     (JSON, para scripts/curl);
   - a lista na TV atualiza sozinha (callback `PhoneServer.onAddonsChanged`, main thread);
   - servidor **sobe no onStart e desce no onStop** (a TV não fica com porta aberta).
   - **Validado no device**: página HTTP 200; POST com `stremio://opensubtitles-v3.strem.io/manifest.json`
     → 303 + `OpenSubtitles v3 instalado na TV!` e `/api/addons` passou a listar
     `https://opensubtitles-v3.strem.io`; `/remove` devolveu a lista original;
     URL inexistente → `?err=✗ Não respondeu /manifest.json`; ao sair da tela, a
     porta 8099 fecha (o GET do PC passou a falhar). Reiniciar o servidor
     ("↻ Reiniciar servidor") reabre a porta sem "address already in use".
   - **Validado pelo próprio usuário**: durante a sessão ele instalou o **FenixFlix**
     pelo celular (log `PhoneServer: addon instalado pelo celular: FenixFlix`) —
     o manifest era um link com config longa (`.../qualities=4k,1080p...|fallback=1`),
     exatamente o caso em que digitar na TV seria inviável.
3. **Navegação dos chips de addon destravada** (bug antigo que atrapalhava o teste):
   o `dispatchKeyEvent` capturava TODO `→` quando havia uma linha "focada" registrada
   e mandava o foco para o botão 🩺 — então, com o foco nos chips ("🎬 Todos |
   Torrentio | ..."), o `→` não trocava de addon. **Fix**: o `when` agora só age
   quando o foco está no cartão (`focused === vh.root`) ou no próprio botão 🩺; em
   qualquer outro lugar cai no `super` (navegação normal). Detalhe: os `return true`
   são dentro dos ramos — antes o valor do `when` era descartado e o `super` também
   processava a tecla, desfazendo o `requestFocus`. Validado na TV: chips
   Todos → Torrentio → BestCine navegam com `→`, e no cartão `→` foca o 🩺 e `→`/OK
   dispara o teste.
4. **Notas de manutenção**:
   - `PhoneActivity` fica `android:exported="false"` (é interno). Para abrir via ADB
     em teste, exporte TEMPORARIAMENTE e reverta depois (mesmo procedimento do
     `DetailActivity`).
   - O servidor não tem autenticação — é LAN doméstica e só existe com a tela
     aberta. Se um dia for expor por mais tempo, adicionar PIN/token na página.

### ✅ Validado (2026-12-14 — sessão "BestCine: links diretos, P2P e par misto")
Tudo testado na Mi Stick (192.168.15.12) com o APK debug (manifest final,
`DetailActivity` voltou a `exported="false"`):

1. **Link direto do BestCine toca**: `https://bestcine.dpdns.org/r/<token>/video.mp4`
   com `video_url`+`audio_url` → vídeo 3840×2160 `hwdec=mediacodec`, `time-pos`
   avançando. (Esse token específico aponta p/ um clipe 4K de **8s** — não é o
   filme inteiro; conferir `duration` no log antes de concluir que "o filme não toca".)
2. **P2P (infoHash) toca**: par `c301b175…` (1080p) + `a7d717f9…` (áudio) →
   `FileLoaded`, `audio-add OK`, faixa externa selecionada.
3. **Par misto nos DOIS sentidos (validado)**:
   - **vídeo URL direto + áudio P2P** — o caso que falhava: `warmUp OK` em 1
     tentativa → `audio-add OK` ~3s depois → faixa PT-BR (`--alang=por`, aac 128k)
     selecionada, vídeo 4K seguindo.
   - **vídeo P2P + áudio URL direto** (BestCine Athena 720p dublado): `warmUp OK`
     → `audio-add OK` ~3s após o `FileLoaded` → faixa externa `aid=3 --alang=por
     aac 6ch 225kbps` selecionada. Ou seja: a mistura funciona nos dois sentidos;
     o que não pode é o arquivo do lado ÁUDIO não ter faixa de áudio (o link
     `/r/<token>/video.mp4` do usuário é um clipe 4K **mudo** de 8s — por isso
     falhava com "No audio streams in file"; um stream dublado normal funciona).
4. **🩺 Testar em URL direta**: resultado na linha = `EXCELENTE ★★★★★`,
   log `✅ URL OK (HTTP 206)` — antes dava 403 por falta de `Accept`.
5. **Observações de campo**:
   - Tokens `/r/<token>/video.mp4` do BestCine expiram/bloqueiam rápido
     (os 23 links baixados às 23:32 davam 403 no PC ~20 min depois, enquanto o
     link do usuário ainda tocava na TV) → o usuário deve escolher stream recém-listado.
   - É normal o `audio-add` levar ~3-10s (demuxer abrindo o torrent); a re-tentativa
     cobre. Se o arquivo do lado ÁUDIO não tiver faixa de áudio nenhuma, o mpv
     responde "No audio streams in file" e as 12 tentativas falham — é fonte inválida
     p/ áudio (trocar o stream de áudio).
   - Teste via ADB do player: é preciso exportar `DetailActivity` TEMPORARIAMENTE
     (`android:exported="true"`), instalar, `am start -n .../.DetailActivity --es
     video_url ... --es audio_ih ...`, e **reverter + rebuildar + reinstalar** depois.

### ✅ Otimização (2026-12-14 — "travando mesmo com fontes boas")
Causa raiz principal: o rivulet vem com **tetos de download baixos** por padrão —
`btDownloadSpeedHardLimit = 3.5 MiB/s` (teto GLOBAL) e `btDownloadSpeedSoftLimit
= 2.5 MiB/s` + `btMinPeersForStable = 5`, onde o soft **para de procurar peers**
quando o torrent já baixa a 2.5 MiB/s com 5 peers. Isso fica abaixo do bitrate de
muito 1080p/4K e, no dual-áudio, é pior: o player baixa **DOIS arquivos ao mesmo
tempo** (o vídeo + o vídeo dublado de onde sai o áudio), dividindo o mesmo teto.
Resultado: engasgo mesmo com fontes boas.

1. **`RivuletEngine.applyNetworkTuning()`** — depois de subir o servidor, faz
   `POST /settings` com `{"btDownloadSpeedHardLimit":0,"btDownloadSpeedSoftLimit":0}`
   (`0` = sem teto; a rede vira o único limite). Reaplicado a cada `start()` (são
   settings de `/settings`, não env vars). Verificação: `GET /settings` deve
   mostrar `btDownloadSpeedHardLimit=0`.
2. **Buffer do mpv** (`MpvPlayerView`): `cache=yes`, `cache-pause=yes`
   (pausa e enche em vez de picar o áudio/vídeo; sem `cache-pause-initial` para
   não atrasar o primeiro frame em fonte lenta), `cache-pause-wait=3`,
   `cache-secs=30`, `demuxer-readahead-secs=30`, `demuxer-max-bytes=64MiB`,
   `demuxer-max-back-bytes=16MiB`, `demuxer-seekable-cache=yes`, `audio-buffer=0.5`.
   O mpv 0.41 (AAR) usa **150 MiB/75 MiB por demuxer** por padrão → com vídeo +
   áudio externo (2 demuxers) passava de ~450 MiB. Limitar a 64/16 mantém ~13s à
   frente (o read-ahead grande fica no engine) e alivia a RAM da Mi Stick.
3. **RAM cache do engine**: 384 MiB → **256 MiB** (é orçamento GLOBAL, não por
   stream). O RSS chega a ~2x o orçamento; 384 podia passar de ~768 MiB de RSS e
   apertar a RAM de 2 GB (pressão/LMK). 256 ainda dá ~128 MiB de janela à frente
   por stream (~25s de 4K).
4. **Checagem dos dois lados do par em PARALELO** (`DetailActivity.tryNextPair`):
   antes era sequencial (vídeo e áudio, cada um até 35s); agora `async` nos dois +
   warm-up em paralelo → começa a tocar ~2x mais rápido.
5. **Log de diagnóstico**: `STREAM STATS — 🎬 X MB/s peers=… swarm=… | 🎵 …` a cada
   5s no logcat (confirma que o vídeo passou do antigo teto de 3.5 MiB/s).
6. **Falso negativo do `warmUp` em par P2P+P2P** (`DetailActivity.tryNextPair`):
   com fonte BOA o engine baixava só o header (4 MiB) + trailer (8 MiB) e a
   PRIMEIRA peça (>16 MiB) não completava em 25s → o par era reprovado mesmo
   tocando liso. Agora, em P2P+P2P, basta **um** dos lados entregar bytes (o
   `healthOfTorrent` já garantiu metadata+peers); o mpv segue e o outro lado
   termina de baixar tocando. Par MISTO (URL direta + torrent) continua exigindo
   os dois, senão o `audio-add` falha e a TV fica sem o áudio PT-BR.
7. **Aviso na hora de escolher o ÁUDIO** (`StreamsActivity`): a fonte de áudio é
   um vídeo dublado inteiro — o vídeo intercalado dela TAMBÉM é baixado. Usar 4K
   como áudio soma dois bitrates 4K e estoura a rede da Mi Stick (visto: vídeo
   travado em ~0.8 MB/s enquanto o "áudio" baixava ~3.5 MB/s). A tela agora
   recomenda 720p/1080p dublado e mostra ⚠️ se o áudio escolhido for 4K.

**Validado na Mi TV Stick (2026-12-14)**:
- `GET /settings` no engine do aparelho: `hard=0 soft=0 maxConn=55`.
- Log `tuning de rede aplicado (HTTP 200): sem teto de download` em todo start.
- Par 4K HDR (Dark Matter S01E01): `PROG t=… 3840x1920 hwdec=mediacodec
  pause=false` avançando 1s/s, `STREAM STATS` com vídeo a **3.7–6.3 MB/s**
  (acima do antigo teto de 3.5 MiB/s) e sem engasgo.

**Como validar**: instalar o APK, tocar um par e, no logcat, procurar
`tuning de rede aplicado (HTTP 200)` e `STREAM STATS` com o vídeo acima de
3.5 MB/s. Se ainda engasgar com o vídeo bem abaixo disso, o gargalo é o swarm
(poucos peers) ou a fonte — usar outro stream / `🩺 Testar`.

### ✅ Player: spinner de carregamento + timeline (2026-12-14)
O player não dava nenhum sinal visual entre "Iniciar" e o primeiro frame
(podiam ser 30–60s em 4K) e não tinha barra de progresso.

1. **Spinner** (`loading_overlay` em `activity_detail.xml`): `ProgressBar`
   indeterminado + texto. Mostrado em: carregar meta, buscar streams, subir o
   motor, checar par, abrir o vídeo no mpv e **buffering/travamento**. Escondido
   no primeiro frame, no fim, em erro ou ao voltar. Não é focável (teclas
   continuam na Activity).
2. **Detecção de buffering** (`MpvPlayerView`): novo `onBuffering` disparado
   quando `time-pos < 0` (primeiro frame), quando `paused-for-cache` está ativo
   OU quando a posição **para de avançar por 3s** sem o usuário pausar. O 3º
   caso é essencial: em seek para trecho ainda não baixado o mpv **não** liga
   `paused-for-cache` (visto na TV: t travado em 287,6s com `buf=true` só pela
   heurística). Transições são logadas em `PROG ... buf=true|false`.
3. **Timeline** (`pos_text` / `player_progress` / `dur_text`): `SeekBar` +
   tempos, atualizada 1x/s pelo `onProgress`. Fluxo no controle remoto:
   `↓` abre o menu e foca a timeline (antes focava ⏪); `←/→` **pré-visualizam**
   ±10s (a barra anda, o tempo muda, mas o vídeo NÃO busca ainda); `OK` confirma
   o seek; `↑` volta aos botões (outro `↑` sai do menu); `↓` vai para os
   botões. Toque/arrastar também funciona (`onStopTrackingTouch` = OK).
   `updateEta` é ignorado enquanto pré-visualiza, para não sobrescrever a
   mensagem da timeline.
4. **Par P2P+P2P não é mais reprovado pelo warm-up**: mesmo com 257 seeders o
   primeiro offset não completava em 12s e o app dizia "Nenhum par conectou".
   Como o `healthOfTorrent(requireMetadata=true)` já validou peers/metadata, o
   warm-up virou só pré-busca (20s) e o par sempre segue — o spinner cobre a
   espera. Par MISTO (URL + torrent) continua exigindo o lado torrent (35s),
   senão o `audio-add` falha e fica sem o áudio PT-BR.

**Validado na Mi TV Stick (2026-12-14)**: spinner visível em "Conectando às
fontes..." e em `Carregando...` durante seek travado (`buf=true`); timeline
mostrando `00:56 / 01:46:16`, pré-visualização 00:56→01:06 e seek confirmado
(`PROG` saltou de 110s para 287s). Obs.: com `vo=mediacodec_embed` o
`screencap` sai branco durante o vídeo — validei a UI por
`uiautomator dump /sdcard/ui.xml`.

### ✅ UI modernizada — design system sem emoji (2026-12-14)
Objetivo: tirar o visual "feito por IA" (emoji em tudo, 3 acentos coloridos,
painéis pretos pesados) sem mexer no fluxo de reprodução. Validado na Mi TV
Stick com dump + prints de Home, Streams, Addons, Celular e Explorar.

1. **Tokens** (`res/values/colors.xml`): base neutra fria (`bg #080A0F`,
   `bg_elevated`, `bg_card #141922`, `bg_card_alt`, `stroke #232B38`) e **um
   único acento** menta (`accent #5EEAD4`). Cores de papel só onde fazem
   sentido: `accent_video #7DD3FC` (azul) e `accent_audio #5EEAD4`, mais
   `success/warning/danger` semânticos. Nada de vermelho/teal/dourado juntos.
2. **Tipografia e formas** (`themes.xml`): `DualAudio.Title`,
   `.SectionTitle`, `.Overline` (10sp, CAPS, letterSpacing 0.1),
   `.Caption`, `.Body`; sans-serif-medium nos títulos. Um raio só (8–12dp);
   bordas de 1dp em vez de sombras.
3. **Sem emoji**: nenhuma string de UI usa emoji. Ícones passaram a ser
   vetores Material tintados por ColorStateList (`color/icon_tint.xml`), então
   acompanham foco/seleção. Rótulos externos de addons passam por
   `UiText.clean()` (`UiText.kt`) que remove emoji de nomes de catálogo.
4. **Navegação lateral**: itens viram ícone + label com `isSelected`
   (`color/nav_text.xml`); `MainActivity` não usa mais `setTextColor`.
   Grades de addon e temporadas usam `isSelected` em vez de sufixo " ●".
5. **Telas**: Home com sidebar escura, busca em pílula e cards 184×272 com
   foco menta; Streams com pôster do filme, etapa em frase ("Etapa 1 de 3"),
   chips de filtro e badges (VÍDEO/ÁUDIO) em pílula; player com scrim
   gradiente, timeline monoespaçada (`tnum`) e botões com ícone; Addons,
   Celular e Explorar na mesma linguagem. O HTML do `PhoneServer` foi
   reescrito no mesmo palette (menta, sem emoji).
6. **Histórico**: "Continuar assistindo" agora grava o pôster (`meta_poster`)
   ao tocar no item e ignora entradas antigas cujo nome era o id
   (`tt123...:1:1`), que apareciam como quadrados vazios. Itens sem pôster
   usam um tile neutro com ícone de filme (`bg_poster_fallback`), em vez do
   cinza chapado do placeholder antigo.

Arquivos-chave: `values/colors.xml`, `values/themes.xml`, `color/*.xml`,
`drawable/bg_*` + `drawable/ic_*`, `layout/*` (todas as telas), `UiText.kt`.

### ✅ Ícone e banner premium (2026-12-14)
Objetivo: launcher icon e banner da TV alinhados ao design system (antes eram
um "A" vermelho numa lua azul).

1. **Marca**: "DA" desenhado como traço único (5/108) com juntas arredondadas —
   o D é um semicírculo fechado e o A tem barra; gradiente menta → azul
   (`#B8FFF2` → `#5EEAD4` → `#7DD3FC`), mesma dupla de cores de papel do app.
2. **Fundo**: carvão frio em diagonal (`#141D2C` → `#06080D`) com dois brilhos
   radiais (menta 24% no topo-esquerda, azul 15% embaixo-direita) em
   `drawable/ic_launcher_background.xml`.
3. **Adaptive icon**: `mipmap-anydpi-v26/ic_launcher.xml` usa
   `foreground` + `background` + `monochrome` (temas do Android 13+). A marca
   fica dentro da zona segura de 66dp (1dp de folga no pé do "A") e da máscara
   circular de 96dp — não corta em squircle nem em círculo.
4. **Banner da TV**: `drawable-xhdpi/tv_banner.png` (640×360) com a marca,
   "Dual Audio" e o overline "PLAYER 4K · PT-BR" separados por hairline;
   substitui o antigo `tv_banner.xml` (triângulo vermelho). Sem emoji.

Arquivos: `mipmap-anydpi-v26/ic_launcher.xml`,
`drawable/ic_launcher_background.xml`, `drawable/ic_launcher_foreground.xml`,
`drawable/ic_launcher_monochrome.xml`, `drawable-xhdpi/tv_banner.png`.
Validado na Mi Stick (aba Apps do Google TV).

### ✅ Corrigido (2026-12-13 — sessão "loading por addon + mp4 do BestCine na lista")
1. **Loading real ao abrir a tela de streams**: antes ficava "Nenhum stream
   encontrado" enquanto os addons carregavam (parecia que não tinha nada).
   Agora há uma **barra de loading** (spinner + "⏳ Buscando fontes nos addons
   (N/4)...") e o título mostra "⏳ Carregando — X fontes encontradas, Y
   addon(s) restantes" durante a busca.
2. **Carregamento incremental por addon (igual Stremio)**: cada addon tem uma
   linha "⏳ <addon> — carregando fontes..." que é SUBSTITUÍDA pelos streams
   quando termina, ou SOME se não tiver nenhuma fonte. A busca é sequencial
   por addon (`fetchAllByAddonIncremental` + `publishAddonResult` na Main
   thread). A barra fecha no fim e o título volta a "🎬 Escolher o VÍDEO — N
   opções". Validado na TV (Torrentio aparece 1º com 57, BestCine depois;
   Cinemeta/MediaFusion somem).
3. **Streams de URL (mp4) do BestCine voltaram para a lista**: estavam
   "enterrados" no fim (todos 720p/1080p/480p atrás de dezenas de P2P 4K).
   `orderStremio` agora dá um **degrau acima para URL direta** (⚡) dentro da
   mesma resolução (URL 1080p antes de P2P 1080p; URL 4K antes de P2P 4K) —
   sem jogar um 720p/480p por cima de um 4K. Validado na TV (filtro BestCine).
4. **Fix crash `UninitializedPropertyAccessException: loadingBar`**: o
   `refreshTitle()` (chamado no onCreate antes) usava `loadingBar` ainda não
   inicializado — movida a inicialização para antes do primeiro refreshTitle.

### ✅ Corrigido (2026-12-13 — sessão "teste de saúde voltou a funcionar de verdade")
1. **TODO teste dava "sem peers" mesmo em fontes boas — CAUSA RAIZ ENCONTRADA**:
   - **Conflito de porta com o Stremio oficial**: o app `com.stremio.one` roda na
     TV e **segura a porta 11470** (rivulet é drop-in do servidor dele, mesma
     porta padrão). Nosso engine morria com `bind: address already in use`, mas o
     `/heartbeat` do **Stremio** respondia → `start()` achava que subiu → o
     `prime()` ia para o servidor do Stremio → timeout 12s → "sem peers".
   - **Fix**: porta própria **11500** (`RivuletEngine.PORT`) + `start()` agora
     valida que é o NOSSO servidor via `/settings` (`serverVersion`), não confia
     em heartbeat alheio.
2. **Prime exigia metadata completa**: o GET com Range só respondia quando a
   metadata do torrent baixava — em torrents grandes/poucos peers isso nunca
   vinha a tempo → timeout. **Fix**: `prime()` virou "disparo" curto (5s/8s), e o
   `healthOfTorrent` **julga por stats reais** (poll até 25s): `files > 0`
   (metadata OK → ✅), senão `swarmSize/peers > 0` (fonte viva, metadata baixando
   → 🟡), senão ❌.
3. **Resultado do teste NA PRÓPRIA LINHA (no lugar do botão)**: ao testar, o botão
   🩺 da linha mostra "⏳ Testando..." e depois o resultado ("REGULAR ★★☆☆☆",
   "✅ EXCELENTE ★★★★★", "🟡 Viva · peers", "❌ Sem peers"). Navegação TV: foco no
   cartão → **→** vai pro botão 🩺 → **OK** testa → **←** volta ao cartão → **OK**
   seleciona a fonte. Validado na TV (stream "You Can See Everything 2160p":
   "✅ Torrent OK — 1 peer, swarm=32, 1 arquivo — REGULAR").
4. **Diagnóstico útil**: `adb forward tcp:21470 tcp:11500` + ver `/stats.json` /
   `/heartbeat` direto do PC (o Stremio fica na 11470).

### ✅ Corrigido (2026-12-13 — sessão "texto das mídias invisível + teste da fonte")
1. **Texto das mídias não aparecia nos cartões — FIX**: o refactor do
   `bg_addon_item.xml` trocou os preenchimentos de **translúcidos** (`#221E1E2E`,
   `#33222222`) para **opacos** (`#1A1A2A`, `#2A2A40`). Os itens (`item_stream`,
   `item_episode`, `item_addon`, `item_addon_filter`) usam o drawable como
   `android:background` **E** `android:foreground` — e o foreground é desenhado
   POR CIMA dos filhos, cobrindo todo o texto e o botão 🩺 de cada cartão.
   **Fix**: removido o `android:foreground` dos 4 layouts (o foco continua no
   `background`, que já tem o estado `focused` com borda dourada).
2. **Não dava para testar a fonte (🩺 Testar) — FIX**: além de estar coberto,
   o botão inline é quase inalcançável com o D-pad da TV. Agora:
   - o resultado do teste sai do `step_text` (que era sobrescrito pelo fluxo
     guiado) e vai para um `health_text` próprio, persistente, logo abaixo;
   - com um stream FOCADO, **seta → (DIREITA) dispara o teste** (atalho TV) —
     o root do item ganhou `nextFocusRight`/tag `StreamEntry` e o
     `dispatchKeyEvent` procura a tag do foco;
   - o botão 🩺 continua lá e ganhou `nextFocusLeft/Up` para voltar ao cartão.
   Compilado e validado: `assembleDebug` OK.

### ✅ Corrigido (2026-12-13 — sessão "fix BestCine séries + URLs + avaliação de saúde")
1. **BestCine em SÉRIES dava 0 streams — FIX**: o `manifest.resources` do BestCine é um
   array de STRINGS (`["catalog","meta","stream"]`), não de objetos `[{name,types}]`. O
   `AddonClient.fetchStreams` só lia objetos → `types` vazio → o tipo caía sempre em
   "movie" → séries buscadas em `/stream/movie/ttXXXX:S:E.json` → **0 streams**.
   Agora `declaredStreamTypes()` aceita os DOIS formatos do protocolo (strings e
   objetos), e o fallback tenta `series`/`movie`. Validado na TV: episódio de série
   agora mostra BestCine → 36 streams + Torrentio → 82.
2. **Streams de URL do BestCine ("/r/.../video.mp4") enterrados no fim — FIX**: os 20+
   streams de URL direta do BestCine (Servidor Selene/Aurora/Helios..., os que tocam sem
   torrent) são todos 720p/1080p e ficavam na posição 65+ da lista ordenada — pareciam
   "não aparecer". O `orderStremio` agora dá bônus de tocabilidade **dentro da mesma
   resolução** (4K continua no topo; 1080p/720p de URL direta vêm antes dos torrents da
   mesma faixa) e o `describe()` marca "⚡ Direto" no item. Validado na TV.
3. **Teste de saúde virou AVALIAÇÃO**: o "🩺 Testar" agora retorna uma nota de qualidade
   (★★★★★ EXCELENTE / BOM / REGULAR / RUIM) com base em latência, peers e velocidade —
   para URL mostra HTTP + Content-Type + latência; para torrent mostra peers + velocidade
   + nº de arquivos. (`RivuletClient.HealthResult.grade/rating` + `StreamsActivity.testHealth`).
4. **Fix compilação DetailActivity**: conflito `metaYear` (TextView vs String) → renomeado
   `metaYearStr`; sintaxe quebrada no `tryNextPair` (return + val na mesma linha).
5. **Home: navegação para a row de séries cai no botão ⚙ ADDONS** (foco errado ao descer
   do card de filme) — BUG CONHECIDO, ainda pendente (ver "Curto prazo").

### Implementado (2026-12-13 — sessão de melhorias "fluxo guiado + saúde + UX")
1. **Fluxo guiado de seleção (vídeo → áudio → iniciar)**: na StreamsActivity o
   usuário ESCOLHE O VÍDEO primeiro; ao marcar um stream como VÍDEO (OK), a tela
   passa automaticamente para a etapa de escolha do ÁUDIO. "← Voltar" na etapa de
   áudio volta para a escolha de vídeo. Ao marcar o ÁUDIO, aparece o botão
   "▶ Iniciar"; "← Voltar" na etapa final volta para a escolha de áudio. A UI
   mostra o passo atual ("1️⃣ Escolha o VÍDEO" / "2️⃣ Escolha o ÁUDIO" / "Par
   completo").
2. **🩺 Testar (saúde da mídia)**: cada stream agora tem um botão "🩺 Testar"
   (torrent OU url). Para URL direta: GET com Range mínima (bytes=0-0) e valida
   status + Content-Type de mídia. Para torrent: sobe o rivulet-engine, faz prime
   (dispara metadata) e consulta stats (peers, velocidade, nº de arquivos).
   Resultado exibido na tela ("✅ URL acessível (HTTP 206)" / "❌ Torrent sem peers").
3. **Par MISTO (torrent + url) FIX**: antes, o lado `url` era considerado "pronto"
   apenas por ter URL — sem verificação real. Um link morto/expirado (comum nos
   servidores do BestCine) deixava a tela preta sem fallback. Agora `tryNextPair`
   verifica CADA lado de forma independente: URL → `healthOfUrl` (Range, timeout
   curto de 8s), torrent → `healthOfTorrent` (prime + stats). Par reprovado →
   próximo (fallback). Se NENHUM lado precisa de torrent, o motor nem sobe.
4. **RivuletEngine: fix "address already in use"**: `serverThread` era `val = null`
   (nunca atribuído); agora é `@Volatile var` e o `stop()` aguarda a thread
   encerrar (join) antes de liberar a porta 11470 — evita o erro em restarts.
5. **Continuar assistindo + retomada de posição**: novo `HistoryManager`
   (SharedPreferences, até 12 itens). Ao tocar, registra o item; o progresso é
   salvo a cada ~10s. A Home mostra a row "⏮ Continuar assistindo"; abrir um item
   do histórico retoma de onde parou (seekTo absolute no mpv).
6. **UX/visual**: tema com cores atualizadas (bg mais escuro, accent gold),
   estilo de botão padrão `DualAudio.Button` (cantos 14dp, foco laranja), logo
   com gradiente na sidebar, cards de pôster maiores (200×296, canto 14dp),
   header com gradiente sutil na Home, item de stream com botão 🩺 inline.
7. **Node prototype: `--health`** (`node src/index.js movie ttXXXX --health`):
   testa a saúde do par sugerido (torrent via WebTorrent local OU url direta) e
   sai com código 0 (saudável) / 2 (falhou). Novo módulo `src/health.js`
   (também CLI: `node src/health.js <infoHash> [fileIdx]` ou `--url <url>`).

### Curto prazo (teste do usuário)
1. **Validar a nova StreamsActivity na TV**: agrupamento por addon (Torrentio/BestCine),
   seleção VÍDEO/ÁUDIO, e que "▶ Tocar" inicia sem a capa por cima. ✅ Validado em 2026-12-13:
   nomes (BR), qualidade (4K/1080p), seeders e addons aparecem; URLs diretos com "⚡ Direto".
2. Confirmar que o BestCine traz o filme desejado com áudio PT-BR utilizável. ✅ Séries e
   filmes agora retornam streams do BestCine (resources-string fix).
3. **Bugs a verificar**: o BestCine pode retornar `_sizeBytes`/`_videoSize` em vez de
   `behaviorHints.videoSize` — conferir parsing de tamanho; o `title` do BestCine tem
   emojis (pode quebrar regex).
4. **BUG CONHECIDO (navegação Home)**: ao navegar para baixo do primeiro card de "Filmes
   Populares", o foco cai no botão ⚙ ADDONS (sidebar) em vez da próxima row (Séries).
   Afeta o controle da TV para chegar às séries na Home (usar Discover ou busca como
   workaround). Investigar o focus search do layout (`nextFocusDown`/`nextFocusUp`) entre
   o RecyclerView de rows e a sidebar.

### Implementado (2026-12-13 — sessão anterior)
1. **Seletor de addon na StreamsActivity**: barra de chips horizontais "🎬 Todos |
   Torrentio | BestCine | ..." no topo. Filtra a lista para um addon só (navegação
   ←/→ nos chips, ↓ para a lista, ↑ de volta aos chips).
2. **Correção BestCine (por que não tocava)**:
   - **sources no topo**: o BestCine entrega `sources: ["tracker:...","dht:..."]` no TOPO
     do stream (não em `behaviorHints.sources`, que fica `undefined`). Antes os torrents
     P2P (Luna/Flora/Kratos — os PT-BR) ficavam sem trackers e o DHT da TV não conectava.
     `AddonClient.extractSources` agora lê topo + behaviorHints; `Stream.sources` é
     propagado via intent → `sourcesOf()` no DetailActivity.
   - **proxyHeaders**: streams diretos que exigem Referer/Origin (ex: Servidor Maya/vimeos,
     `behaviorHints.proxyHeaders.request`) agora viram `http-header-fields` do mpv.
   - **tamanho**: `_sizeBytes`/`_videoSize` agora são lidos (antes só "💾 X GB").
3. **Bandeira + fonte no item de stream**: cada item mostra a bandeira (🇧🇷 PT-BR,
   🇺🇸 EN, 🇵🇹 PT, 🇪🇸 ES...) e o servidor/fonte ("⚡ Servidor Athena") no meta —
   igual ao Stremio. Título limpo (sem emojis/multilinha).
4. **Resolução do BestCine no item**: o BestCine anuncia a resolução no `name`
   ("BestCine\n4K HDR", "BestCine\n1080p"). O app agora extrai (campo `res`) e mostra
   "BestCine · 4K HDR" na linha do addon + "4K HDR" na meta, igual ao Stremio.
5. **Bandeira/servidor corretos mesmo com filename**: flag/servidor são lidos do
   `title` cru do BestCine (que tem "⚡ Servidor Kratos P2P | 🇺🇸 Legendado [L]"),
   não do `behaviorHints.filename` (release name internacional). Ex de item exibido:
   "BestCine · 4K HDR" / "🇺🇸 EN ⚡ Servidor Kratos P2P 4K HDR HEVC 20,5GB".
6. **Fix exibição BestCine ("mídias que não são do BestCine")**: o `displayTitle`
   agora usa o `title` cru do addon ("🎬 A Origem") em vez do `behaviorHints.filename`
   (release internacional "You.Can.See.Everything.2026...CHORTLE.mkv"). Cada item do
   BestCine mostra o título BR + "BestCine · 1080p/4K HDR" + bandeira/servidor — as
   mídias que o usuário reconhece no Stremio.
7. **Menu lateral estilo Stremio (Home/Discover)**: sidebar esquerda com 🏠 Home
   (catálogo Cinemeta + busca) e 🔍 Discover (catálogos de TODOS os addons instalados,
   BestCine primeiro: Filmes Populares, Séries em Destaque, Animes, Doramas, Obras-
   Primas... + Cinemeta). `DiscoverActivity` lê os manifests e monta rows por catálogo
   (trunca a 40 itens/row para a TV).
8. **Séries: temporada + episódio (estilo Stremio)**: `EpisodesActivity` recebe o id da
   série, busca a meta (videos/seasons) e mostra chips de temporada + lista de episódios
   (ex: Squid Game T1/T2/T3, E1 "Red Light, Green Light"...). Ao escolher um episódio,
   abre a `StreamsActivity` com id `ttXXXX:S:E` → streams do episódio exato.
9. **ETA no player**: mostra "⏱ 00:35:12 / 01:45:00 • termina às 03:14" (hora atual +
   duração - posição). Ex: 02:14 + filme 1h → 03:14. Via `onProgress` (time-pos/duration).

### Médio prazo (features)
1. ~~**Catálogo por addon**~~ ✅ **FEITO**: o Discover (sidebar) mostra rows de cada addon
   com catálogo (BestCine: Filmes, Séries, Animes, Doramas, Obras-Primas, Canais...;
   Cinemeta: Popular/New/Featured) — estilo Stremio de verdade.
2. ~~**Continuar de onde parou (temporada/episódio)**~~ ✅ **FEITO**: `EpisodesActivity`
   seleciona temporada → episódio → `StreamsActivity` com id `ttXXXX:S:E`.
3. ✅ **Escolher addon/filtrar** na StreamsActivity (barra de chips por addon).
4. **Legendas** (subtitles) do addon.
5. **Lembrar último escolhido** / persistir par preferido.
6. **BestCine display (backlog do usuário)**: o usuário reportou que ao clicar no BestCine
   só apareciam mídias que "não parecem ser dele" — as do Stremio não apareciam. Já
   parcialmente corrigido (título usa `title` do addon, não o filename; bandeira/servidor/
   resolução mostrados). **Pendente de validar na TV** se agora aparecem as mídias esperadas
   (ex: "A Origem 1080p dublado" com Servidor Luna/Flora). Se ainda não bater com o Stremio,
   investigar a ordenação/agrupamento do BestCine vs o que o Stremio mostra.

### Técnico
1. **Testes do protótipo Node**: `cd C:\Dev\projeto\dual-audio && node --test` (37 passam).
2. `orderStremio` no AddonClient ordena como o Stremio, agora com bônus de tocabilidade
   (URL direta) dentro da mesma resolução — reaproveitar em mais lugares.
3. O `behaviorHints.sources` do Torrentio é `undefined` — o rivulet depende de DHT+trackers
   que já anexamos; se um torrent não conectar, o fallback de pares resolve.
4. **Manifest do BestCine**: `resources` é array de strings (não objetos) — `fetchStreams`
   e `declaredStreamTypes` tratam os dois formatos do protocolo Stremio.
5. **Features do Stremio mapeadas** (relatório completo na seção 12): stream presets,
   binge watching (bingeGroup), subtitles via addons (videoHash/videoSize/filename),
   proxyHeaders/notWebReady, watchlist, catálogo com filtros/pagination (skip/genre),
   install addon por URL, player stats ao vivo, settings audio_language.

---

### ✅ Corrigido (2026-12-17 — sessão "links diretos do BestCine + HLS do vimeos na TV")

**Sintoma do usuário:** "4K HDR Direto em inglês do BestCine não aparece e o link
direto do BestCine só funciona basicamente P2P".

1. **4K HDR + inglês não existe em link direto no BestCine (limitação da fonte).**
   Medido no addon: os streams diretos `4K HDR` são **Dublado**; os diretos em inglês
   são 720p/1080p; `4K HDR` **Legendado/inglês** só existe como **P2P (Kratos/Luna)**.
   As linhas "4K HDR" e os diretos EN **renderizam na TV** (verificado com logcat) —
   não era bug de filtro/parse. `Legendado`/`[L]`/`LEG` no título = áudio original;
   `matchPt` nunca trata isso como PT-BR.

2. **HTTP 400 no player (só no player; teste de saúde passava).** O mpv monta
   `http-header-fields` separado por VÍRGULAS: valores com vírgula (ex.: o antigo
   `Accept-Language: pt-BR,pt;q=0.9,...`) geram linhas de header inválidas.
   **Fix:** headers com vírgula no valor são descartados com aviso; UA do addon vai
   pela opção dedicada `user-agent` (não dentro de `http-header-fields`, que duplicava
   a linha `User-Agent`). Player e teste de saúde usam o **mesmo** UA/headers.

3. **vimeos HLS: playlist sem tokens quando a requisição tem `Range`.**
   O `stream` HTTP do mpv/ffmpeg **sempre** manda `Range: bytes=0-`; nesse caso o
   servidor devolve o master **sem os query tokens** (1967 bytes) e variantes/segmentos
   respondem **403**. Sem `Range` (requisição do app) o master vem com tokens
   (5437 bytes). **Fix escolhido:**
   - `stream-lavf-o=seekable=0` **só em volta** do `loadfile` do master HLS, e
     restaurado (`seekable=1`) no evento `FileLoaded`, antes do áudio externo;
   - `demuxer-lavf-o=http_seekable=0` impede o `Range` nas requisições **internas**
     do demuxer HLS (variantes/segmentos). É lida só pelo demuxer HLS, então **não
     afeta o mp4** do par dual-áudio.
   - O áudio externo HLS usa o mesmo par de opções em volta do `audio-add`.

4. **O que NÃO funcionou (não repetir):**
   - **`stream-lavf-o=seekable=0` global** resolve o HLS mas quebra o mp4 do par:
     `Cannot seek backward in linear streams!` → `Can not open external file`.
   - **Opções por arquivo** (`loadfile` 4º argumento / `file-local-options`) **vazam**
     para o áudio externo (mesmo efeito acima). Não existe escopo por arquivo aqui.
   - **Mudar `stream-lavf-o` em runtime** (aplicar e limpar) **trava o core** do mpv:
     o `audio-add` nunca roda e a reprodução continua só do cache.
   - **Hook Lua via `setOption("script", ...)`**: este build do libmpv rejeita
     (`mpv_set_option(script) returned error -5`) mesmo com Lua compilado.
   - **Baixar o master no app e passar um `.m3u8` local** (URLs absolutizadas):
     o master abre, mas as variantes (`index-a1.m3u8`) falham com
     `hls: parse_playlist error Invalid argument` / `Empty segment` e o vídeo fica
     em `t=-1`. Descartado.

5. **Teste de saúde "soft" para links diretos.** O salto final do redirect do BestCine
   (`/r/...` → 307 `ultrap.top` → 302 `http://<IP>/vauth/...?token=`) pode levar
   **5–20 s** (e às vezes pendurar). Timeout agora é **inconclusivo** (`HealthResult.soft`,
   `soft=true`): o stream é aceito ("Lento" na lista) em vez de reprovado. HTTP 4xx/5xx
   definitivo, DNS e SSL continuam reprovando. Quando a saúde resolve, o player usa o
   **`finalUrl`** (URL final, já redirecionada); senão usa a URL crua.

6. **Limitação externa observada (não é bug do app):** o host final do mp4 do BestCine
   (`23.158.40.171`) responde em ~1 s em uma requisição e **pendura/timeout** nas
   seguintes (throttle por IP?). O mesmo URL que tocou em ~4 s como áudio externo
   falhou como vídeo minutos depois (404/timeout). Não há correção do lado do app além
   do `network-timeout=120` e do soft-health.

**Validado na TV (logcat):** vimeos HLS 1920x800 + áudio mp4 do BestCine (par misto)
toca com `audio-add OK` e seek funciona; HLS `/r/.../video.m3u8` do BestCine toca
1280x720 com áudio; mp4 direto tocou 1280x720 em teste anterior.

---

## 9. PROTÓTIPO NODE (PC) — referência rápida

```bash
cd C:\Dev\projeto\dual-audio
node src/index.js movie tt1375666            # lista + sugere par
node src/index.js movie tt1375666 --json    # saída JSON
node src/index.js movie tt1375666 --health  # testa saúde do par (torrent ou url)
node src/health.js --url <url>               # testa uma url direta
node src/health.js <infoHash> [fileIdx]     # testa um torrent
node scripts/smoke-torrent.mjs               # valida torrent streaming (Sintel)
node --test                                  # 37 testes
```

---

## 10. COMANDOS ÚTEIS AVULSOS

```powershell
cd C:\Dev\projeto\dual-audio; git log --oneline | Select-Object -First 10
node --test
# ADB
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" connect 192.168.15.12:5555
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s 192.168.15.12:5555 shell "df -h /data | tail -1"
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s 192.168.15.12:5555 shell am force-stop com.dualaudio.player
```

---

## 11. LINKS DE REFERÊNCIA

- `rivulet-engine` (motor): https://github.com/rivulet-kodi/rivulet-engine (docs/PLATFORMS.md, docs/CONTAINER.md p/ RAM cache)
- AAR libmpv pré-compilado: `android/libs/mpv-android.aar` (de `edde746/mpv-build` binaries-android)
- addon-sdk (spec Stremio): https://github.com/Stremio/stremio-addon-sdk

---

## 12. FEATURES DO STREMIO MAPEADAS (2026-12-13) — roadmap sugerido

Levantamento nos repos oficiais (stremio-web/core/addon-sdk/shell) e addons reais
(Torrentio, MediaFusion). Priorizado por custo-benefício para o dual-áudio:

### Tier 1 — fazer primeiro
1. **Stream presets** — memorizar o par vídeo+áudio escolhido por `(metaId, videoId)` e
   marcar "Reproduzido antes" na lista. O core tem `stream_presets`/`last_used_stream`.
2. **Binge watching / "Próximo episódio"** — usar `behaviorHints.bingeGroup` (o BestCine já
   manda) para manter o par/fontes ao trocar de episódio; botão "Próximo" no player.
3. **Stream state por vídeo** — persistir por stream: `audio_delay`, `audio_track`,
   `subtitle_track`, `playback_speed`, `video_scale` (o core guarda tudo no `StreamItemState`).
4. **`proxyHeaders` + `notWebReady`** — o app já usa proxyHeaders no mpv; falta tratar
   `notWebReady` (URL não direct-play) e aplicar headers também no rivulet.
5. **Legendas via addons (resource `subtitles`)** — consultar addons de legenda passando
   `videoHash`/`videoSize`/`filename` (do behaviorHints) e baixar `.srt`/`.vtt` para o mpv.
6. **Meta rico no player** — ratings (imdbRating), sinopse, gêneros, cast, trailers,
   background (Cinemeta já entrega por id).
7. **Watchlist / Library + "episódio novo"** — add/remove da biblioteca + badge de novo
   episódio nas séries (baseado em `video.released > último assistido`).

### Tier 2 — bom custo-benefício
8. **Catálogo com filtros e paginação** — `extra: search/genre/skip` nos catálogos;
   paginar com `skip` (100 em 100) e filtrar por gênero quando o addon expõe `options`.
9. **Instalar addon por URL dentro do app** — resource `addon_catalog` + repo comunitário
   (`api.strem.io/addonscollection.json`) para instalar com 1 clique. **Parcial**: já dá
   para instalar do jeito fácil — 📱 Celular (navegador do celular, porta 8099) com
   instalação rápida dos addons conhecidos; falta o catálogo comunitário dentro da TV.
10. **Stats ao vivo no player** — overlay de velocidade/peers/progresso do stream durante
    buffering (o rivulet stats.json já tem `downloadSpeed`/`peers`).
11. **Resource `player` e `library`** — notificar addons de playback/watchlist
    (`action=start|pause|stop`, `libraryAdd/Remove`) para sincronizar com Trakt/debrid.
12. **Notificações de séries** — badge "novo episódio" no Continue Watching.

### Tier 3 — diferencial/futuro
13. **Settings espelhando o core** — `audio_language` + `secondary_audio_language` (é
    literalmente o modelo dual-áudio: seleção automática vídeo + áudio secundário por idioma).
14. **Player avançado** — velocidade (0.5–2x), aspect ratio (contain/cover/fill), frame-rate
    matching (55/60Hz).
15. **Trailers/clips** — `meta.trailers` (YouTube IDs) com botão no detail.
16. **`video.streams` no meta + `defaultVideoId`** — streams inline no meta e pular a tela de
    episódio quando a série tem 1 vídeo.
17. **Deep links** — scheme `stremio://`/`dualaudio://` para abrir item/stream direto.
18. **`countryWhitelist`** — avisar quando o stream não é permitido no país.
19. **PiP / Cast / External player** — PiP (API 26+) e abrir em VLC/mpv externo.
20. **Multiple streams por linha** — agrupar por resolução dentro do addon (grid).