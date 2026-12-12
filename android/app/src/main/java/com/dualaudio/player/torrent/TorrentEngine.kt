package com.dualaudio.player.torrent

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Motor de torrent embutido (mesmo do Stremio: libtorrent).
 *
 * Adiciona torrents por infoHash, espera a metadata, e entrega um
 * [TorrentStreamer] por torrent. O mpv consome via HTTP local
 * (servidor com Range requests), igual ao stremio-server do PC.
 */
object TorrentEngine {

    private const val TAG = "TorrentEngine"

    @Volatile private var session: SessionManager? = null
    private val streams = ConcurrentHashMap<String, TorrentStreamer>()
    private var cacheRoot: File? = null

    @Synchronized
    fun start(context: Context) {
        if (session != null) return
        Log.i(TAG, "Iniciando sessão libtorrent...")
        val sm = SessionManager()
        sm.start(SessionParams())
        sm.addListener(object : AlertListener {
            override fun types(): IntArray? = null
            override fun alert(alert: Alert<*>) {
                when (alert.type()) {
                    AlertType.TORRENT_ERROR -> Log.w(TAG, "torrent error: ${alert.message()}")
                    AlertType.METADATA_RECEIVED -> Log.i(TAG, "metadata: ${alert.message()}")
                    else -> Unit
                }
            }
        })
        session = sm
        // IMPORTANTE: usar filesDir (e não cacheDir) — o Android purgeia cacheDir
        // quando o app excede ~64MB, e torrents chegam a GBs. filesDir é estável.
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        cacheRoot = File(base, "torrents").apply { mkdirs() }
        Log.i(TAG, "sessão pronta, cache=${cacheRoot?.absolutePath}")
    }

    /** Decide se precisa de serviço foreground (baixar em background). */
    fun needsForeground(): Boolean = false

    /**
     * Adiciona um torrent por infoHash e devolve um streamer que expõe
     * o arquivo escolhido (fileIdx) para leitura via HTTP.
     */
    suspend fun streamTorrent(
        infoHash: String,
        fileIdx: Int,
        trackers: List<String> = DEFAULT_TRACKERS,
    ): TorrentStreamer = withContext(Dispatchers.IO) {
        streams[infoHash]?.let { return@withContext it }

        val sm = session ?: throw IllegalStateException("TorrentEngine.start() primeiro")
        val saveDir = File(cacheRoot, infoHash).apply { mkdirs() }

        val magnet = buildMagnet(infoHash, trackers)
        sm.download(magnet, saveDir, TorrentFlags.AUTO_MANAGED)

        val hash = Sha1Hash.parseHex(infoHash)
        val handle = withTimeoutOrNull(15_000L) {
            var h: TorrentHandle? = null
            while (h == null || !h.isValid) {
                h = sm.find(hash)
                if (h == null || !h.isValid) Thread.sleep(100)
            }
            h
        } ?: throw IllegalStateException("handle inválido para $infoHash")

        val s = TorrentStreamer(handle, saveDir, fileIdx)
        streams[infoHash] = s
        s
    }

    /** Monta um magnet a partir do infoHash hex (40 chars). */
    fun buildMagnet(infoHash: String, trackers: List<String> = DEFAULT_TRACKERS): String {
        val sb = StringBuilder("magnet:?xt=urn:btih:$infoHash")
        trackers.forEach { sb.append("&tr=").append(it) }
        return sb.toString()
    }

    @Synchronized
    fun stopAll() {
        streams.values.forEach { runCatching { it.dispose() } }
        streams.clear()
        session?.let { runCatching { it.stop() } }
        session = null
    }

    /** Trackers públicos comuns (para encontrar peers). */
    val DEFAULT_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://exodus.desync.com:6969/announce",
    )
}