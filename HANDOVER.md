# HANDOVER — Player Dual-Áudio para Android TV (Mi TV Stick 4K)

> **Documento de continuidade** — leia antes de continuar/abrir a sessão.
> Criado: 2026-12-12.
> Objetivo: permitir que QUALQUER sessão nova retome o projeto sem perder contexto,
> e que o usuário consiga instalar e testar na Mi Stick sozinho.

---

## 1. Objetivo do projeto

- **Assistir na TV (Mi TV Stick 4K):** vídeo **4K no idioma original** + **áudio em
  português (PT-BR)** de **duas fontes diferentes** (ex: release 4K legendado +
  release 1080p dublado).
- Deve funcionar com **todos os addons do Stremio** (Torrentio, MediaFusion, Comet, etc.).
- **Restrição física crítica:** a Mi Stick tem **~4,8 GB de disco interno total** e
  **2 GB RAM**. O streaming **não pode acumular o arquivo inteiro no disco** — precisa
  de **janela deslizante (~1 GB máximo)**, sem limite de tamanho do vídeo.

---

## 2. O que já foi feito

### 2.1 Chrome MCP (reconfigurado para OpenCode)
- Config global: `C:\Users\Hugo Noleto\.config\opencode\opencode.json`
  (MCP `chrome-devtools` conectado, 37 ferramentas).
- Chrome em `C:\Program Files\Google\Chrome\Application\chrome.exe`.
- Pacote portátil original: `C:\Dev\projeto\chrome-mcp-portable\` (config era do Cline).

### 2.2 Passo 1 — Protótipo Node.js (concluído e VALIDADO no PC) ✅
- Pasta: `C:\Dev\projeto\dual-audio\` (repo git próprio).
- **Validou na prática:** vídeo de uma fonte + áudio de outra **tocando no PC**
  (mpv.net) — o dual-stream playback FUNCIONA.
- Módulos: `src/addons.js`, `src/classify.js` (heurística PT-BR vs 4K),
  `src/pair.js` (escolha do par), `src/mpv.js` (comando mpv),
  `src/serve.js` (torrent server — WebTorrent), `src/http.js`, `src/choose.js`.
- Testes: `node --test` (32+ passam).
- Comandos:
  - `node src/index.js movie tt1375666` — lista e sugere par
  - `node src/index.js movie tt1375666 --choose --serve --play` — escolhe e toca
  - `node src/index.js movie tt1375666 --json` — saída para scripts
- Descobertas (importantes):
  - Torrentio sem Debrid retorna **infoHash** (torrent), não url.
  - `behaviorHints.filename` carrega o nome real do release (o `name` é só "Torrentio\n4k HDR").
  - Falso 4K: "DS4K"/"4KLight"/"UHD BDRip 1080p" não são 4K real.
  - Heurística PT-BR: evitar falsos positivos (BRRip, "A Origem" sozinho, Dual Audio sem idioma).

### 2.3 Passo 2 — App Android (ESTRUTURA PRONTA e COMPILANDO)
- **Ambiente instalado no PC:**
  - JDK 17 Temurin → `C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot`
  - Android SDK → `C:\Users\Hugo Noleto\AppData\Local\Android\Sdk`
    (platform-tools, platforms;android-36, platforms;android-30, build-tools;36.0.0)
  - NDK r25c (`ndk;25.2.9519653`)
  - Gradle wrapper 8.10.2
- **AAR do libmpv** (pré-compilado, 54 MB): `android/libs/mpv-android.aar`
  (de `edde746/mpv-build` release `binaries-android`). Contém libmpv + FFmpeg + JNI
  para arm64-v8a/armeabi-v7a/x86/x86_64. Evita compilar FFmpeg no Windows.
- **App Kotlin** (compila → APK 67-93 MB): `android/app/src/main/java/com/dualaudio/player/`
  - `AddonClient.kt` — porta do protótipo Node (busca addons, classifica, escolhe par)
  - `MpvPlayerView.kt` — wrapper libmpv (HandlerThread, `loadfile` → `FileLoaded` → `audio-add`)
  - `MainActivity.kt` — UI TV + delay A/V (D-pad e botões)
  - `torrent/TorrentEngine.kt` + `TorrentStreamer.kt` + `TorrentHttpServer.kt`
    (libtorrent4j 2.1.0-39 + NanoHTTPD, servidor HTTP local com Range)
- Build: `cd android && .\gradlew.bat assembleDebug` (JAVA_HOME + ANDROID_HOME no env).

### 2.4 PROBLEMA CENTRAL ENCONTRADO (crítico para a próxima sessão)
- **libtorrent NÃO serve para streaming em dispositivo de disco pequeno.** Confirmações:
  - Stremio issue #755: o cache usa o tamanho do arquivo tocado (não é bug, é limitação).
  - NuvioTV issue #4222: *"libtorrent 2.0 has no API to drop already-downloaded
    pieces from a live torrent"*; no disco cheio o Android purgeia o cache e a
    reprodução PARA. Resposta dos devs: precisa de **modo RAM (janela deslizante em
    memória)** ou storage custom.
- **Consequência prática na TV:** o app Android escolheu o par, subiu o motor, mas
  o vídeo 4K (9,5 GB) não coube no disco (~1 GB livre) → nunca inicia.
- **Solução definitiva identificada:** usar **WebTorrent** (motor que JÁ roda no PC
  e funciona em RAM, descartando peças) embutido no app via **nodejs-mobile**
  (Node.js real dentro do APK) — é o que Stremio/Popcorn fazem.

---

## 3. CONECTAR NA MI STICK E TESTAR (passo a passo)

### 3.1 Pré-requisitos
- PC e Mi Stick na **mesma rede Wi-Fi** (rede do PC: `192.168.15.x`, gateway `192.168.15.1`).
- Mi Stick com **ADB ativado**: Configurações → Sobre → toque 7x em "Número da versão" →
  Opções do desenvolvedor → **Depuração USB** ON. (Em Android TV, isso também expõe a
  porta ADB pela rede.)

### 3.2 Descobrir o IP da Mi Stick
- Na TV: Configurações → Rede e Internet → Wi-Fi → nome da rede → mostra o IP.
- IP conhecido no momento: **`192.168.15.12`** (pode mudar a cada reinício se DHCP).

### 3.3 Conectar via ADB (prompt PowerShell)
```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb connect 192.168.15.12:5555
& $adb devices          # deve mostrar "device" (não "unauthorized")
```
- Na **primeira** conexão a TV pede "Allow USB debugging?" no controle remoto —
  marcar "Always allow". Se ficar `unauthorized`, desconectar e reconectar:
  `& $adb disconnect 192.168.15.12:5555` e `connect` de novo.

### 3.4 Compilar o APK
```powershell
cd C:\Dev\projeto\dual-audio\android
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
# APK → app\build\outputs\apk\debug\app-debug.apk
```

### 3.5 Instalar e abrir
```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -s 192.168.15.12:5555 install -r "C:\Dev\projeto\dual-audio\android\app\build\outputs\apk\debug\app-debug.apk"
& $adb -s 192.168.15.12:5555 logcat -c          # limpa log
& $adb -s 192.168.15.12:5555 shell am start -n com.dualaudio.player/.MainActivity
```

### 3.6 Espelhar a tela da TV no PC (scrcpy) — não precisa ficar trocando HDMI/DP
- `scrcpy` v5.1 em: `C:\Dev\projeto\tools\scrcpy\scrcpy-win64-v5.1\scrcpy.exe`
```powershell
C:\Dev\projeto\tools\scrcpy\scrcpy-win64-v5.1\scrcpy.exe -s 192.168.15.12:5555 --no-audio --max-size=1280
```
- Abre uma janela no monitor do PC com a tela da TV ao vivo; o mouse controla (clicar = OK).
- Se der "No space left on device" ao enviar o servidor → disco da TV cheio; liberar:
  `& $adb shell pm clear com.dualaudio.player`.

### 3.7 Ler o log do app (diagnóstico)
```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -s 192.168.15.12:5555 logcat -d 2>&1 | Select-String -Pattern "DualAudio|Torrent|MpvPlayer|FATAL|Exception" | Select-Object -Last 30
```
- "Ver" os textos da UI da TV (dump da tela):
```powershell
& $adb -s 192.168.15.12:5555 shell uiautomator dump /sdcard/ui.xml
& $adb -s 192.168.15.12:5555 shell cat /sdcard/ui.xml   # mostra os textos na tela
```

### 3.8 O que esperar ao rodar HOJE
- O app busca o Inception (tt1375666) automaticamente, mostra um par sugerido.
- **Limitação atual da TV:** streams do Torrentio são `infoHash` e o motor atual
  (libtorrent) acumula no disco → vídeos grandes **não tocam** na Mi Stick
  (ver seção 2.4). É o motivo de ainda não vermos vídeo rodando na TV.

---

## 4. ADDSONS VISTOS (estado real medido em 2026-12-12)

| Addon | Formato retornado | Observação |
|---|---|---|
| Torrentio | infoHash (torrent) | 500 streams; sem Debrid não devolve url |
| Torrentio/realdebrid | infoHash sem token | com token RD → url direta |
| MediaFusion | vazio sem config | precisa configurar/token |
| Comet | 403 | protegido |
| Jackettio | url placeholder | "Kindly configure..." (filtrado pelo app) |
| bestcine.dpdns.org | externalUrl + login Google | config obrigatória; não dá stream tocável |

(Addons com **Debrid** retornam `url` direta → fluxo `playDirect` já implementado e
validado no PC.)

---

## 5. SPEC DE STREAMS (o que um addon Stremio pode devolver)

Fonte: `Stremio/stremio-addon-sdk` → `docs/api/responses/stream.md`. Cada stream tem
**UM destes** campos apontando para a mídia:

| Campo | O que é | Relevância p/ dual-áudio |
|---|---|---|
| `url` | link HTTP(S) direto | ✅ tocável direto |
| `infoHash` + `fileIdx` | torrent (sem fileIdx → maior arquivo) | ⚠️ exige motor de torrent |
| `ytId` | vídeo do YouTube | player de YouTube (não se aplica) |
| `nzbUrl` + `servers` | Usenet (NNTP) | exige cliente NZB (fora de escopo) |
| `rarUrls`/`zipUrls`/`7zipUrls`/`tgzUrls`/`tarUrls` | arquivos compactados | exige descompactação |
| `externalUrl` | abre em navegador (ex: Netflix) | ❌ não é stream tocável |

Campos auxiliares importantes:
- `behaviorHints.proxyHeaders` (headers p/ a url — crítico em Debrid) e exige
  `notWebReady: true`; `videoSize`; `filename`; `subtitles[]`; `sources[]` (trackers p/ infoHash).
- `sources[]`: permite adicionar trackers/DHT explicitamente ao infoHash.

---

## 6. ANÁLISE DE REPOSITÓRIOS (para retomar a solução)

Já analisados nesta sessão:
- **`Stremio/stremio-addon-sdk`** — spec oficial (seção 5 acima) e como os addons
  respondem (`/manifest.json`, `/stream/{type}/{id}.json`).
- **`FortunasXP/cyfer-streaming-android`** (2026) — app Android que faz
  *torrent + Stremio addons + libmpv*: usa **libtorrent4j + NanoHTTPD** para o motor
  e um **`StremioClient.kt`** (21 KB) para o protocolo; tem `LocalTorrentResolver`,
  `TorrentStreamingServer`, `DebridDispatcher` (RealDebrid/TorBox). Vale consultar
  `data/stremio/StremioClient.kt` e `data/torrent/engine/*` para reutilizar padrões.
- **`edde746/mpv-build`** — fonte do AAR pré-compilado usado (`binaries-android`).
- **`nodejs-mobile`** (digidem/nodejs-mobile, Node 18/24) — runtime Node embutível em
  APK (libnode.so ~62MB); candidato para rodar o WebTorrent (seção 2.4).
- **`alenml/libtorrent4j`** 2.1.0-39 — API: `readPiece`, `setPieceDeadline`,
  `ReadPieceAlert` com `bufferPtr()` (ponteiro nativo — não tem helper para copiar
  bytes no Android → motivo de preferir WebTorrent/Node).

---

## 7. PRÓXIMOS PASSOS RECOMENDADOS (para a próxima sessão)

1. **Decidir o motor de streaming Android** (o item decisivo):
   - **Rota A — nodejs-mobile + WebTorrent** (recomendado): embutir Node no APK e
     reutilizar o `src/serve.js` do protótipo (já funciona em RAM, descartando peças,
     cobrindo vídeo de qualquer tamanho). Sem limite de disco.
   - Rota B — continuar libtorrent4j mas limitar/gerenciar o cache (não resolve o
     tamanho; manter como fallback).
2. **Cobrir todos os formatos da spec** (seção 5): `url` (ok), `infoHash` (ok via
   motor), e decidir o que mostrar para `ytId`/`nzbUrl`/arquivos compactados.
3. **Confirmar dual-áudio no app:** `MpvPlayerView` já faz `loadfile` → `FileLoaded` →
   `audio-add` (validado que o crash de thread/opção está resolvido; falta conseguir
   alimentar o mpv com um stream que toque na TV).
4. **Interface:** permitir escolher QUALQUER combinação vídeo/áudio da lista
   (como o `--choose` do protótipo).
5. **Teste final:** instalar na Mi Stick (seção 3) e validar 4K original + PT-BR.

---

## 7A. ✅ SESSÃO 2026-12-12 — MOTOR TROCADO E DUAL-ÁUDIO VALIDADO NA TV (feito)

> Esta sessão resolveu o problema central da seção 2.4 (disco cheio) e validou o
> dual-áudio de ponta a ponta na Mi TV Stick.

### Decisão do motor (substitui as Rotas A/B acima)

**Usamos o `rivulet-engine` (M0Rf30/stremio-server-go → rivulet-kodi/rivulet-engine)**
embutido no APK como `librivulet-engine.so` — em vez de nodejs-mobile/WebTorrent
e em vez do libtorrent4j (que não resolve o disco). Razões:

- É um **substituto drop-in do servidor de streaming fechado do Stremio** (`server.js`):
  implementa a API `enginefs` completa (`/create`, `/<ih>/<idx>` com Range, `stats.json`...).
- **Cache 100% em RAM** (`RIVULET_MEMORY_CACHE_SIZE`): nunca grava o vídeo no disco —
  resolve a restrição física da Mi Stick (4.8 GB total, ~1.5 GB livres).
- **Modo biblioteca Android** (`librivulet-engine.so`, `dlopen`): Android 10+ bloqueia
  `exec()` de binários no data dir do app, mas permite `dlopen` — por isso o `.so`.
- Binários pré-compilados para `arm64-v8a`, `armeabi-v7a`, `x86_64`, `i386` (v0.34.0).
- Não precisa de WebTorrent/Node: o próprio rivulet já fala com peers BitTorrent
  (TCP/uTP/DHT/PEX/WebTorrent) e serve HTTP com Range.

### O que foi implementado

| Arquivo | Papel |
|---|---|
| `android/app/src/main/cpp/rivulet_jni.c` | Ponte JNI `ServerStart/ServerStop/ServerVersion` via `dlopen/dlsym` (robusto a ordem de carga) |
| `.../cpp/CMakeLists.txt` | Compila o glue com o NDK (externalNativeBuild) |
| `.../jniLibs/{armeabi-v7a,arm64-v8a}/librivulet-engine.so` | Binário do rivulet por ABI (Mi Stick = armeabi-v7a) |
| `.../rivulet/RivuletNative.kt` | `external fun` JNI + `System.loadLibrary("rivulet-engine")` |
| `.../rivulet/RivuletEngine.kt` | Sobe o servidor em thread daemon com `RIVULET_MEMORY_CACHE_SIZE=384MiB`, espera heartbeat |
| `.../rivulet/RivuletClient.kt` | Cliente enginefs: monta URL `/ih/idx`, faz `prime` (Range 0-0) e `waitReady` (stats) |
| `MainActivity.kt` | Fluxo: url direto OU torrent→rivulet; `startPlaybackResolved` espera metadata e toca |
| `MpvPlayerView.kt` | `hwdec=mediacodec-copy` (evita erro de buffers Amlogic) |
| `AddonClient.kt` | Limita a 120 streams/addon + top-12/grupo (TV lenta) + penaliza AV1 (não decodifica na Mi Stick) |
| `build.gradle.kts` | NDK/CMake + jniLibs; REMOVIDO libtorrent4j e nanohttpd |
| `AndroidManifest.xml` | `usesCleartextTraffic=true` (senão HTTP 127.0.0.1 é bloqueado no targetSdk 28+) |

### O que foi VALIDADO na Mi TV Stick (real)

1. ✅ **App abre, consulta TODOS os addons e escolhe par** (Torrentio 500→120, etc.).
2. ✅ **rivulet-engine sobe embutido** (`heartbeat` 200, `settings` 200, porta 11470).
3. ✅ **Fluxo torrent→mpv funciona**: `GET /<ih>/<idx>` adiciona o torrent, espera
   metadata (via DHT), serve com Range. **Download em RAM a ~1.3 MB/s** (4K HEVC).
4. ✅ **Dual-áudio toca na TV**: `loadfile(vídeo 4K)` → `FileLoaded` → `audio-add(áudio
   YIFY)` → **áudio saindo pelo ALSA (hardware)** + vídeo 4K (3840×1598) decodificando
   via `OMX.amlogic.hevc.decoder` (hwdec mediacodec-copy).
5. ✅ **Par real validado**: vídeo `Inception.2010.2160p.4K.BluRay.x265.10bit` +
   áudio `Inception.2010.1080p.BrRip.x264.YIFY.mp4` (fontes diferentes).

### Problemas encontrados e soluções

| Problema | Solução |
|---|---|
| `Cleartext HTTP traffic to 127.0.0.1 not permitted` | `android:usesCleartextTraffic="true"` no manifest |
| `stats(): JSONException` crash | capturar `Exception` ampla (JSONException é RuntimeException) |
| 500 streams travavam a TV (GC, UI congelada) | limitar a 120/addon + top-12/grupo no bestPair |
| `ACodec: setting nBufferCountActual failed: -1010` (AV1 e HEVC em 4K) | `hwdec=mediacodec-copy` (decodifica no MediaCodec e copia p/ GPU) |
| AV1 4K falha de vez (Amlogic awesome2) | penalizar AV1 no score → escolhe HEVC/H.264 4K |
| `gpu-context=android` crashava o setOption | remover (o AAR edde746 não aceitou) — só `vo=gpu` + `hwdec=mediacodec-copy` |

### Decodificação na Mi Stick (medição real)

- **H.264 / HEVC (H.265) 8-bit**: decodifica por hardware (OMX.amlogic.*.decoder).
- **HEVC 10-bit / AV1 4K**: o decoder Amlogic falha em alocar buffers (`-1010`).
  Com `mediacodec-copy` o HEVC 4K funcionou; AV1 continua não suportado (penalizado).

### Status do objetivo do usuário

- ✅ Vídeo 4K de uma fonte + áudio PT-BR de OUTRA fonte **tocando na TV**.
- ✅ **CONFIRMADO PELO USUÁRIO (2026-12-12 ~22:30):** "deu certo o video está em 4k e o audio em portugues".
  Playback estável (200s+), vídeo 3840×1598 HEVC 4K (hwdec mediacodec) + áudio do release
  brasileiro "A Origem 210GJI" (dublado PT-BR), streaming 100% em RAM (disco intacto).
- ✅ **Seleção de faixa de áudio na TV** (botão "🎵 Faixas"): overlay com track-list do mpv,
  navegável por D-pad, seleciona `aid` do segundo vídeo (para releases dual audio).
- ✅ **Fallback automático de par**: se um par não conecta aos peers, tenta o próximo
  (resolveu torrents com seeders falsos).
- ⏳ Faltam melhorias: catálogo/busca por IMDb ID (hoje fixo tt1375666), escolha manual
  do par na lista (hoje automática com fallback), e refinamento da heurística PT-BR.

### Validação final (dados da TV)

```
PROG t=209,9s 3840x1598 hwdec=mediacodec pause=false   (avançando, estável)
Vídeo:  Inception (2010) [2160p] [4K] [BluRay] [5.1] — 359.8MB em RAM @ 1.2MB/s
Áudio:  A Origem 210GJI (BR) — 316.5MB em RAM @ 1.3MB/s
Disco:  /data 4.8G 3.1G 1.5G 67%  (intacto — cache 100% RAM)
```

---

## 8. COMANDOS ÚTEIS AVULSOS

```powershell
# status do git
cd C:\Dev\projeto\dual-audio; git log --oneline | Select-Object -First 10

# testes do protótipo Node
cd C:\Dev\projeto\dual-audio; node --test

# espaço no disco da TV
$adb -s 192.168.15.12:5555 shell "df -h /data | tail -1"

# parar app / limpar dados na TV
$adb -s 192.168.15.12:5555 shell am force-stop com.dualaudio.player
$adb -s 192.168.15.12:5555 shell pm clear com.dualaudio.player
```