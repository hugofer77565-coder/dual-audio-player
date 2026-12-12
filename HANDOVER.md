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