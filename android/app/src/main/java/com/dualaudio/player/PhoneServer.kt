package com.dualaudio.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Servidor HTTP local para enviar addons (fontes) DO CELULAR para a TV.
 *
 * Problema que resolve: instalar um addon na Mi Stick pelo controle remoto é
 * péssimo (teclado virtual na TV). Aqui o app sobe um servidor na rede local
 * e o usuário abre `http://<ip-da-tv>:8099` no navegador do celular, cola a URL
 * do manifest e o addon é instalado na hora — sem tocar no controle.
 *
 * Decisões:
 *  - Sem dependências (ServerSocket + HTML puro): o APK não cresce e não há
 *    biblioteca extra para baixar/compilar.
 *  - Só existe enquanto a tela "📱 Enviar do celular" está aberta (start no
 *    onCreate/onStart, stop no onStop) — nada fica exposto na rede à toa.
 *  - Aceita colagem de URL normal, com `/manifest.json` no fim ou link
 *    `stremio://` (o formato do botão "Install" do site do Stremio).
 */
object PhoneServer {

    private const val TAG = "PhoneServer"

    /** Porta fixa (fácil de digitar no celular). */
    const val PORT = 8099

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    /** Chamado (na main thread) quando a lista de addons muda pelo celular. */
    @Volatile
    var onAddonsChanged: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    val isRunning: Boolean get() = serverSocket?.isClosed == false

    /** URL para digitar no celular, ex: "http://192.168.15.12:8099". */
    fun pageUrl(): String {
        val ip = lanIp() ?: "IP-DA-TV"
        return "http://$ip:$PORT"
    }

    /** Sobe o servidor. Retorna false se a porta já estiver em uso. */
    @Synchronized
    fun start(context: Context): Boolean {
        if (isRunning) return true
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(PORT))
            serverSocket = ss
            val app = context.applicationContext
            val t = Thread({ acceptLoop(app, ss) }, "phone-server").apply { isDaemon = true }
            acceptThread = t
            t.start()
            Log.i(TAG, "servidor no ar: ${pageUrl()}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "start falhou: ${e.javaClass.simpleName}: ${e.message}")
            serverSocket = null
            false
        }
    }

    /** Para o servidor (fecha o socket; o accept desbloqueia com exceção). */
    @Synchronized
    fun stop() {
        val ss = serverSocket ?: return
        serverSocket = null
        try {
            ss.close()
        } catch (e: Exception) {
            Log.w(TAG, "stop: ${e.message}")
        }
        acceptThread = null
        Log.i(TAG, "servidor parado")
    }

    /** IP IPv4 da rede local (prioriza Wi-Fi, depois Ethernet). */
    fun lanIp(): String? = try {
        val candidates = mutableListOf<Pair<Int, String>>()
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
        for (ni in ifaces) {
            if (!ni.isUp || ni.isLoopback) continue
            val name = ni.name.lowercase()
            val score = when {
                name.startsWith("wlan") -> 0
                name.startsWith("eth") -> 1
                name.startsWith("ap") -> 2
                else -> 3
            }
            for (addr in ni.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    addr.hostAddress?.let { candidates.add(score to it) }
                }
            }
        }
        candidates.minByOrNull { it.first }?.second
    } catch (e: Exception) {
        Log.w(TAG, "lanIp: ${e.message}")
        null
    }

    // ---- servidor ----------------------------------------------------------

    private fun acceptLoop(context: Context, ss: ServerSocket) {
        while (!ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (e: Exception) {
                break // socket fechado pelo stop()
            }
            // Uma thread por conexão: o navegador do celular abre várias
            // (HTML + favicon) e uma conexão lenta não pode travar a outra.
            Thread({ handle(context, client) }, "phone-http").apply { isDaemon = true }.start()
        }
    }

    private class HttpRequest(
        val method: String,
        val path: String,
        val params: Map<String, String>,
    )

    private fun handle(context: Context, client: java.net.Socket) {
        try {
            client.soTimeout = 10_000
            val input = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val out = client.getOutputStream()
            val req = readRequest(input) ?: run {
                respond(out, 400, "Bad Request", "text/plain; charset=utf-8")
                return
            }
            when {
                req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                    respond(out, 200, page(context, req.params["ok"], req.params["err"]), HTML)

                req.method == "GET" && req.path == "/api/addons" -> {
                    val arr = JSONArray(AddonManager.getInstalled(context))
                    respond(
                        out, 200,
                        """{"addons":$arr}""",
                        "application/json; charset=utf-8",
                    )
                }

                req.method == "POST" && (req.path == "/add" || req.path == "/api/addon") ->
                    handleAdd(context, req, out, json = req.path.startsWith("/api/"))

                req.method == "POST" && req.path == "/remove" ->
                    handleRemove(context, req, out)

                req.path == "/favicon.ico" -> respond(out, 204, "", "text/plain")

                else -> respond(out, 404, notFoundPage(), HTML)
            }
        } catch (e: Exception) {
            // Timeout é normal: navegador abre conexões de preconnect e não envia
            // nada; só logamos o que é problema de verdade.
            if (e !is java.net.SocketTimeoutException) {
                Log.w(TAG, "handle: ${e.javaClass.simpleName}: ${e.message}")
            }
        } finally {
            try {
                client.close()
            } catch (e: Exception) {
                // ignora
            }
        }
    }

    private fun handleAdd(context: Context, req: HttpRequest, out: OutputStream, json: Boolean) {
        val base = AddonManager.normalize(req.params["url"].orEmpty())
        if (base.isEmpty()) {
            if (json) respondJson(out, 400, false, "URL vazia")
            else redirect(out, "/?err=" + enc("Digite a URL do manifest do addon."))
            return
        }
        // Valida de verdade (baixa /manifest.json) antes de instalar — mesma
        // checagem da tela ⚙ Addons, para não instalar link quebrado.
        val manifest = AddonManager.fetchManifest(base)
        if (manifest == null) {
            if (json) respondJson(out, 400, false, "Sem /manifest.json em $base")
            else redirect(out, "/?err=" + enc("Não respondeu /manifest.json: $base"))
            return
        }
        AddonManager.add(context, base)
        notifyChanged()
        Log.i(TAG, "addon instalado pelo celular: ${manifest.name} ($base)")
        if (json) {
            respondJson(out, 200, true, "Addon ${manifest.name} instalado")
        } else {
            redirect(out, "/?ok=" + enc("${manifest.name} instalado na TV!"))
        }
    }

    private fun handleRemove(context: Context, req: HttpRequest, out: OutputStream) {
        val base = AddonManager.normalize(req.params["url"].orEmpty())
        if (base.isEmpty()) {
            redirect(out, "/?err=" + enc("URL vazia."))
            return
        }
        AddonManager.remove(context, base)
        notifyChanged()
        Log.i(TAG, "addon removido pelo celular: $base")
        redirect(out, "/?ok=" + enc("Addon removido."))
    }

    private fun notifyChanged() {
        main.post { onAddonsChanged?.invoke() }
    }

    // ---- HTTP básico -------------------------------------------------------

    private fun readRequest(input: BufferedReader): HttpRequest? {
        var line = input.readLine() ?: return null
        // Pula linhas em branco iniciais (alguns clientes mandam CRLF extra).
        while (line.isBlank()) line = input.readLine() ?: return null
        val parts = line.split(" ").filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val target = parts[1]

        val headers = mutableMapOf<String, String>()
        while (true) {
            val h = input.readLine() ?: break
            if (h.isBlank()) break
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }

        val params = LinkedHashMap<String, String>()
        fun parseForm(text: String) {
            for (kv in text.split("&")) {
                if (kv.isBlank()) continue
                val k = kv.substringBefore('=')
                val v = kv.substringAfter('=', "")
                params[dec(k)] = dec(v)
            }
        }
        target.substringAfter('?', "").let { if (it.isNotBlank()) parseForm(it) }

        if (method == "POST") {
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            if (len in 1..1_000_000) {
                val buf = CharArray(len)
                var off = 0
                while (off < len) {
                    val n = input.read(buf, off, len - off)
                    if (n <= 0) break
                    off += n
                }
                parseForm(String(buf, 0, off))
            }
        }

        val path = target.substringBefore('?').ifBlank { "/" }
        return HttpRequest(method, path, params)
    }

    private const val HTML = "text/html; charset=utf-8"

    private fun respond(
        out: OutputStream,
        code: Int,
        body: String,
        contentType: String,
        redirectTo: String? = null,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            204 -> "No Content"
            303 -> "See Other"
            400 -> "Bad Request"
            404 -> "Not Found"
            else -> "OK"
        }
        val head = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store, max-age=0\r\n")
            append("Connection: close\r\n")
            if (redirectTo != null) append("Location: $redirectTo\r\n")
            append("\r\n")
        }
        out.write(head.toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    private fun redirect(out: OutputStream, to: String) =
        respond(out, 303, "", "text/plain; charset=utf-8", redirectTo = to)

    private fun respondJson(out: OutputStream, code: Int, ok: Boolean, message: String) {
        val body = """{"ok":$ok,"message":"${escape(message)}"}"""
        respond(out, code, body, "application/json; charset=utf-8")
    }

    private fun dec(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (e: Exception) {
        s
    }

    private fun enc(s: String): String = try {
        URLEncoder.encode(s, "UTF-8")
    } catch (e: Exception) {
        s
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    // ---- páginas -----------------------------------------------------------

    private fun page(context: Context, okMsg: String?, errMsg: String?): String {
        val installed = AddonManager.getInstalled(context)
        val flash = when {
            !errMsg.isNullOrBlank() -> """<div class="flash err">${escape(errMsg)}</div>"""
            !okMsg.isNullOrBlank() -> """<div class="flash ok">${escape(okMsg)}</div>"""
            else -> ""
        }
        val installedHtml = if (installed.isEmpty()) {
            """<p class="hint">Nenhum addon instalado.</p>"""
        } else {
            installed.joinToString("") { url ->
                """
                <li>
                  <div class="item">
                    <strong>${escape(AddonManager.friendlyName(url))}</strong>
                    <small>${escape(url)}</small>
                  </div>
                  <form method="post" action="/remove">
                    <input type="hidden" name="url" value="${escape(url)}">
                    <button class="danger" type="submit">Remover</button>
                  </form>
                </li>
                """.trimIndent()
            }
        }
        val quick = AddonManager.KNOWN_ADDONS
            .filter { it.trimEnd('/') !in installed }
            .joinToString("") { url ->
                """
                <form method="post" action="/add">
                  <input type="hidden" name="url" value="${escape(url)}">
                  <button class="chip" type="submit">+ ${escape(AddonManager.friendlyName(url))}</button>
                </form>
                """.trimIndent()
            }

        return """
<!doctype html>
<html lang="pt-BR">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="theme-color" content="#0A0A14">
<title>Dual Audio · enviar para a TV</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body {
    margin: 0; padding: 0 16px 40px;
    background: #080A0F; color: #F2F5F9;
    font-family: -apple-system, "Segoe UI", Roboto, sans-serif;
    -webkit-text-size-adjust: 100%;
  }
  header { padding: 24px 0 8px; }
  header h1 { margin: 0; font-size: 20px; font-weight: 600; letter-spacing: -.01em; }
  header p { margin: 4px 0 0; color: #A2ACBD; font-size: 14px; }
  .card {
    background: #0E1218; border: 1px solid #232B38; border-radius: 14px;
    padding: 16px; margin-top: 14px;
  }
  .card h2 {
    margin: 0 0 12px; font-size: 11px; font-weight: 600;
    letter-spacing: .12em; text-transform: uppercase; color: #6F7A8C;
  }
  form { margin: 0; }
  input[type=text] {
    width: 100%; padding: 13px 12px; font-size: 16px;
    border-radius: 10px; border: 1px solid #232B38;
    background: #121722; color: #F2F5F9;
  }
  input[type=text]:focus { outline: 2px solid #5EEAD4; border-color: #5EEAD4; }
  button {
    width: 100%; margin-top: 10px; padding: 13px 12px;
    font-size: 15px; font-weight: 600; border: 0; border-radius: 10px;
    background: #5EEAD4; color: #04211E;
  }
  button:active { filter: brightness(.92); }
  .chips { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 4px; }
  .chip {
    width: auto; margin: 0; padding: 9px 12px; font-size: 13px;
    background: #1B212C; color: #F2F5F9; border: 1px solid #232B38;
  }
  .list { list-style: none; margin: 0; padding: 0; }
  .list li {
    display: flex; align-items: center; gap: 10px;
    padding: 10px 0; border-bottom: 1px solid #1A212C;
  }
  .list li:last-child { border-bottom: 0; }
  .item { flex: 1; min-width: 0; display: flex; flex-direction: column; }
  .item strong { font-size: 15px; font-weight: 500; }
  .item small {
    color: #6F7A8C; font-size: 11px;
    overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  }
  .danger {
    width: auto; margin: 0; padding: 8px 10px; font-size: 12px;
    background: transparent; color: #F87171; border: 1px solid #4A2530;
  }
  .flash { margin-top: 14px; padding: 12px 14px; border-radius: 10px; font-size: 14px; }
  .flash.ok { background: #0F2A22; border: 1px solid #1E5B4C; color: #99F6E4; }
  .flash.err { background: #2A1418; border: 1px solid #5E2A33; color: #FCA5A5; }
  .hint { color: #6F7A8C; font-size: 13px; line-height: 1.45; margin: 10px 0 0; }
  code { background: #121722; padding: 2px 5px; border-radius: 6px; font-size: 12px; }
  footer { color: #6F7A8C; font-size: 12px; text-align: center; margin-top: 22px; }
</style>
</head>
<body>
<header>
  <h1>Dual Audio</h1>
  <p>Instale fontes (addons) na TV pelo celular.</p>
</header>
<main>
  $flash
  <section class="card">
    <h2>Instalar addon</h2>
    <form method="post" action="/add">
      <input type="text" name="url" inputmode="url" autocomplete="off"
             autocapitalize="off" spellcheck="false" required
             placeholder="https://addon.exemplo.com">
      <button type="submit">Instalar na TV</button>
    </form>
    <p class="hint">Cole a URL do manifest ou o link <code>stremio://</code>.
      Ex: <code>https://torrentio.strem.fun</code> · <code>https://bestcine.dpdns.org/bc_...</code></p>
  </section>
  <section class="card">
    <h2>Instalação rápida</h2>
    <div class="chips">$quick</div>
    <p class="hint">Só aparecem os addons conhecidos que ainda não estão instalados.</p>
  </section>
  <section class="card">
    <h2>Instalados (${installed.size})</h2>
    <ul class="list">$installedHtml</ul>
  </section>
</main>
<footer>${escape(pageUrl())} · a TV precisa estar na mesma rede Wi-Fi<br>
mantenha a tela “Enviar do celular” aberta no app</footer>
</body>
</html>
        """.trimIndent()
    }

    private fun notFoundPage(): String = """
<!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Dual Audio</title></head>
<body style="background:#080A0F;color:#F2F5F9;font-family:sans-serif;padding:32px">
<h1>404</h1><p>Página não encontrada. Abra <a style="color:#5EEAD4" href="/">a página inicial</a>.</p>
</body></html>
    """.trimIndent()
}
