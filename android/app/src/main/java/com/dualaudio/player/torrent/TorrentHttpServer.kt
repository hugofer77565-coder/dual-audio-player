package com.dualaudio.player.torrent

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream

/**
 * Servidor HTTP local que serve os torrents como URLs do mpv.
 *
 * Rotas:
 *   GET /video  → stream de vídeo (Range requests suportados — seek no mpv)
 *   GET /audio  → stream de áudio
 *
 * Igual ao stremio-server: o mpv toca http://127.0.0.1:<porta>/video
 */
class TorrentHttpServer(
    private val videoStreamer: TorrentStreamer?,
    private val audioStreamer: TorrentStreamer?,
    port: Int = 11470,
) : NanoHTTPD(port) {

    private val tag = "TorrentHttpServer"

    override fun serve(session: IHTTPSession): Response {
        return when (session.uri) {
            "/video" -> serveFile(session, "video", videoStreamer)
            "/audio" -> serveFile(session, "audio", audioStreamer)
            else -> newFixedLengthResponse(
                Response.Status.NOT_FOUND, MIME_PLAINTEXT, "use /video ou /audio"
            )
        }
    }

    private fun serveFile(session: IHTTPSession, name: String, streamer: TorrentStreamer?): Response {
        if (streamer == null) return newFixedLengthResponse(
            Response.Status.NOT_FOUND, MIME_PLAINTEXT, "stream indisponível"
        )
        val size = streamer.targetFileSize()
        if (size == null) {
            Log.i(tag, "$name: metadata ainda baixando")
            return newFixedLengthResponse(
                Response.Status.ACCEPTED, MIME_PLAINTEXT, "metadados ainda baixando"
            )
        }

        // Parse do Range header (essencial para seek)
        var start = 0L
        var end = size - 1
        val rangeHeader = session.headers.get("range") as? String
        if (rangeHeader != null) {
            val m = Regex("bytes=(\\d*)-(\\d*)").find(rangeHeader)
            if (m != null) {
                val startStr = m.groupValues[1]
                val endStr = m.groupValues[2]
                if (startStr.isNotEmpty()) start = startStr.toLong()
                if (endStr.isNotEmpty()) end = endStr.toLong()
                end = minOf(end, size - 1)
            }
        }
        val length = end - start + 1
        Log.i(tag, "$name: GET range=$start-$end/$size (size=$size)")

        val stream: InputStream = try {
            streamer.openStream().also { it.seek(start) }
        } catch (e: Exception) {
            Log.e(tag, "$name: erro ao abrir stream", e)
            return newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "erro ao abrir stream: ${e.message}"
            )
        }

        // newFixedLengthResponse: envia Content-Length correta (+ Range).
        // NÃO usar chunked aqui — ffmpeg/mpv rejeita chunked+Content-Length.
        val resp = newFixedLengthResponse(
            Response.Status.PARTIAL_CONTENT,
            "video/mp4",
            stream,
            length
        )
        resp.addHeader("Accept-Ranges", "bytes")
        resp.addHeader("Content-Range", "bytes $start-$end/$size")
        resp.addHeader("Connection", "keep-alive")
        return resp
    }
}