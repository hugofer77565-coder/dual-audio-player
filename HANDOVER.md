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
- **Cache 100% em RAM** (`RIVULET_MEMORY_CACHE_SIZE=384MiB`): nunca grava o vídeo no
  disco — resolve a restrição física da Mi Stick.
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
├── StreamsActivity.kt     → ESCOLHA DE STREAMS (novo, principal atual):
│   • Lista TODOS os streams de TODOS os addons, AGRUPADOS por addon com cabeçalho
│   • Ordem Stremio dentro de cada addon (4K>1080p>720p>resto, depois seeders, menor tamanho)
│   • Modos 🎬 VÍDEO e 🎵 ÁUDIO (botões no topo): OK marca o item no modo atual
│   • Painel inferior mostra par escolhido + "▶ Tocar" → DetailActivity com par
├── DetailActivity.kt      → PLAYER: recebe imdbId/type via intent; aceita par
│   pré-escolhido (video_ih/audio_ih/url/fileidx) e toca direto; menu navegável
│   (↓ mostra menu, ←/→ seek 10s, ⏯ pausa, delay, faixas), fullscreen (⛶), delay A/V
├── AddonsActivity.kt      → Gerenciar addons: adicionar por URL de manifest, remover
├── AddonManager.kt        → Persistência dos addons (SharedPreferences) + catalogos padrão
├── AddonClient.kt         → Busca streams por addon, classifica (PT-BR/4K), bestPairs
│                             (fallback), orderStremio, describe
├── CatalogClient.kt       → Catálogo/meta/busca via Cinemeta (protocolo Stremio)
├── CatalogAdapters.kt     → MovieAdapter + CatalogRowAdapter (rows de filmes)
├── MpvPlayerView.kt       → Wrapper libmpv: loadfile → FileLoaded → audio-add,
│                             seek, pause, faixas de áudio (track-list/aid)
└── rivulet/
    ├── RivuletNative.kt   → Ponte JNI (external fun) + System.loadLibrary
    ├── RivuletEngine.kt   → Sobe o servidor em thread daemon (env JSON config)
    └── RivuletClient.kt   → enginefs HTTP: streamUrl, prime (Range 0-0), waitReady,
                              trackers públicos, stats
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
- `layout/activity_streams.xml` — tela de escolha de streams (modos V/A + lista + painel)
- `layout/item_stream.xml` — item de stream; `item_addon_header.xml` — cabeçalho de addon
- `layout/activity_detail.xml` — player: surface + meta header + menu de controles + overlay de faixas
- `drawable/bg_movie_focus.xml`, `bg_search_focus.xml`, `bg_addon_item.xml` — destaques de foco TV
- `animator/movie_card_elevation.xml` — elevação do card ao focar

---

## 3. FLUXO DO USUÁRIO (confirmado funcionando na TV)

1. **Home**: carrega catálogo (Filmes Populares + Séries Populares com pôsteres).
   Busca por título (Cinemeta). Botão ⚙ Addons.
2. **Tocar num filme** → **StreamsActivity** (escolha manual):
   - Lista agrupada por addon (Torrentio, BestCine...), ordenada melhor-primeiro.
   - 🎬 Escolher VÍDEO → OK num stream → badge "🎬 VÍDEO".
   - 🎵 Escolher ÁUDIO → OK num stream → badge "🎵 ÁUDIO".
   - ▶ Tocar → DetailActivity com o par exato escolhido.
3. **Player (DetailActivity)**:
   - Toca o par (rivulet em RAM + mpv com audio-add do segundo vídeo).
   - **↓** mostra menu; **←/→** voltar/avançar 10s; **⏯** (ou espaço) pausa.
   - Menu de botões: ⏪10s / ⏸ / 10s⏩ / ⚠delay / 🎵Faixas / ⛶Tela cheia.
   - **🎵 Faixas**: escolhe a faixa de áudio do segundo vídeo (ex: PT-BR num dual audio).
   - **⚠ delay**: ajusta sincronia A/V de 0,5s em 0,5s.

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
# servidor rivulet local via forward (do PC)
$adb -s 192.168.15.12:5555 forward tcp:21470 tcp:11470
Invoke-WebRequest http://127.0.0.1:21470/list   # torrents ativos
# dump da tela
$adb -s 192.168.15.12:5555 shell uiautomator dump /sdcard/ui.xml; adb shell cat /sdcard/ui.xml
# screenshot
$adb -s 192.168.15.12:5555 shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png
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

### Curto prazo (teste do usuário)
1. **Validar a nova StreamsActivity na TV**: agrupamento por addon (Torrentio/BestCine),
   seleção VÍDEO/ÁUDIO, e que "▶ Tocar" inicia sem a capa por cima.
2. Confirmar que o BestCine traz o filme desejado com áudio PT-BR utilizável.
3. **Bugs a verificar**: o BestCine pode retornar `_sizeBytes`/`_videoSize` em vez de
   `behaviorHints.videoSize` — conferir parsing de tamanho; o `title` do BestCine tem
   emojis (pode quebrar regex).

### Médio prazo (features)
1. **Catálogo por addon**: hoje a Home só usa Cinemeta (top). Addons como BestCine têm
   `/catalog`; seria bom mostrar rows de cada addon com catálogo (estilo Stremio de verdade).
2. **Continuar de onde parou**: temporada/episódio (type=series: `tt1375666:1:2` — hoje o
   `StreamsActivity`/`DetailActivity` buscam `stream/movie/tt...json`, mas para série o id
   precisa de `:season:episode`; a entrada "episode" não está na UI).
3. **Escolher addon/filtrar** na StreamsActivity (hoje mostra todos misturados por cabeçalho;
   poder filtrar por addon seria um plus).
4. **Legendas** (subtitles) do addon.
5. **Lembrar último escolhido** / persistir par preferido.

### Técnico
1. **Testes do protótipo Node**: `cd C:\Dev\projeto\dual-audio && node --test` (37 passam).
2. `orderStremio` no AddonClient já ordena como o Stremio — reaproveitar em mais lugares.
3. O `behaviorHints.sources` do Torrentio é `undefined` — o rivulet depende de DHT+trackers
   que já anexamos; se um torrent não conectar, o fallback de pares resolve.

---

## 9. PROTÓTIPO NODE (PC) — referência rápida

```bash
cd C:\Dev\projeto\dual-audio
node src/index.js movie tt1375666            # lista + sugere par
node src/index.js movie tt1375666 --json    # saída JSON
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