package com.dualaudio.player.torrent

import android.util.Log
import org.libtorrent4j.Priority
import org.libtorrent4j.TorrentHandle
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Um torrent pronto para streaming: metadata carregada, arquivo alvo
 * (fileIdx) selecionado com prioridade de peças sequencial.
 *
 * O [openRandomAccess] devolve um InputStream que bloqueia até os bytes
 * pedidos estarem disponíveis — é o que o servidor HTTP usa para servir
 * o mpv (que faz Range requests ao buscar).
 */
class TorrentStreamer(
    val handle: TorrentHandle,
    val saveDir: File,
    val targetFileIdx: Int,
) {
    private val tag = "TorrentStreamer"

    /** Aguarda a metadata do torrent chegar (tempo máximo [timeoutMs]). */
    suspend fun awaitMetadata(timeoutMs: Long = 120_000L): Boolean {
        val start = System.currentTimeMillis()
        while (handle.torrentFile() == null) {
            if (System.currentTimeMillis() - start > timeoutMs) return false
            Thread.sleep(200)
        }
        Log.i(tag, "metadata ok: ${handle.torrentFile()?.name()}")
        return true
    }

    /** Nome do arquivo alvo (após metadata). */
    fun targetFileName(): String? =
        handle.torrentFile()?.files()?.takeIf { targetFileIdx < it.numFiles() }
            ?.let { it.filePath(targetFileIdx) }

    fun targetFileSize(): Long? =
        handle.torrentFile()?.files()?.takeIf { targetFileIdx < it.numFiles() }
            ?.let { it.fileSize(targetFileIdx) }

    /**
     * Prioriza as peças do arquivo alvo para streaming sequencial:
     * baixa do começo (primeiras ~32 peças com prioridade alta + prazo
     * curto) para o mpv começar a tocar rápido.
     */
    fun prioritizeForStreaming() {
        val ti = handle.torrentFile() ?: return
        val files = ti.files()
        if (targetFileIdx >= files.numFiles()) return

        val pieceLength = ti.pieceLength()
        val fileOffset = files.fileOffset(targetFileIdx)
        val fileSize = files.fileSize(targetFileIdx)
        if (pieceLength <= 0 || fileSize <= 0) return

        // Reduz prioridade de todos os outros arquivos
        for (i in 0 until files.numFiles()) {
            if (i != targetFileIdx) handle.filePriority(i, Priority.IGNORE)
        }

        val firstPiece = (fileOffset / pieceLength).toInt()
        val lastPiece = ((fileOffset + fileSize - 1) / pieceLength).toInt()
        val totalPieces = ti.numPieces()

        // Front-load das primeiras peças (pra começar rápido)
        val frontEnd = minOf(firstPiece + 32, lastPiece)
        for (p in firstPiece..frontEnd) {
            if (p in 0 until totalPieces) {
                runCatching {
                    handle.piecePriority(p, Priority.TOP_PRIORITY)
                    handle.setPieceDeadline(p, 300)
                }
            }
        }
        // Última peça: MKV/MP4 têm o índice no fim — o mpv busca isso cedo
        if (lastPiece in 0 until totalPieces && lastPiece > frontEnd) {
            runCatching {
                handle.piecePriority(lastPiece, Priority.TOP_PRIORITY)
                handle.setPieceDeadline(lastPiece, 1000)
            }
        }
        Log.i(tag, "peças priorizadas $firstPiece..$frontEnd + $lastPiece (total $totalPieces)")
    }

    /**
     * InputStream que lê do arquivo [targetFileIdx], bloqueando até as
     * peças serem baixadas. suporta seek (para Range requests).
     */
    fun openStream(): TorrentPieceInputStream {
        val ti = handle.torrentFile() ?: error("metadata ainda não chegou")
        val files = ti.files()
        if (targetFileIdx >= files.numFiles()) error("fileIdx $targetFileIdx inválido")
        val diskFile = File(saveDir, files.filePath(targetFileIdx))
        return TorrentPieceInputStream(
            handle = handle,
            diskFile = diskFile,
            pieceLength = ti.pieceLength(),
            fileOffsetInTorrent = files.fileOffset(targetFileIdx),
            fileSize = files.fileSize(targetFileIdx),
        )
    }

    fun dispose() {
        runCatching { handle.pause() }
    }
}

/**
 * InputStream projetado para streaming: só devolve bytes das peças que já
 * estão no disco (espera até) e prioriza as próximas peças sob demanda —
 * exatamente o que o mpv precisa quando faz Range requests.
 */
class TorrentPieceInputStream(
    private val handle: TorrentHandle,
    private val diskFile: File,
    private val pieceLength: Int,
    private val fileOffsetInTorrent: Long,
    private val fileSize: Long,
) : InputStream() {

    @Volatile private var position = 0L
    @Volatile private var closed = false

    private val totalLength: Long get() = fileSize

    /** Suporta seek (Range requests ao buscar no vídeo). */
    fun seek(offset: Long) {
        require(offset in 0..totalLength) { "seek out of bounds" }
        position = offset
    }

    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) return -1
        if (position >= totalLength) return -1
        val toRead = minOf(len.toLong(), totalLength - position).toInt()
        if (toRead <= 0) return -1

        val absolute = fileOffsetInTorrent + position
        val firstPiece = (absolute / pieceLength).toInt()
        val lastPiece = ((absolute + toRead - 1) / pieceLength).toInt()
        waitForPieces(firstPiece, lastPiece)

        // Pre-fetch das próximas peças pra não travar a cada read
        val prefetchEnd = minOf(lastPiece + 8, ((fileOffsetInTorrent + totalLength - 1) / pieceLength).toInt())
        for (p in (lastPiece + 1)..prefetchEnd) {
            handle.piecePriority(p, Priority.SIX)
            runCatching { handle.setPieceDeadline(p, 3000) }
        }

        // Espera o arquivo existir no disco (libtorrent pode criar depois)
        val deadline = System.currentTimeMillis() + 5_000L
        while (!diskFile.exists() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        if (!diskFile.exists()) return 0

        val raf = RandomAccessFile(diskFile, "r")
        try {
            raf.seek(position)
            val read = raf.read(b, off, toRead)
            if (read > 0) position += read
            return read
        } finally {
            raf.close()
        }
    }

    override fun close() {
        closed = true
        super.close()
    }

    private fun waitForPieces(firstPiece: Int, lastPiece: Int) {
        for (p in firstPiece..lastPiece) {
            if (handle.havePiece(p)) continue
            handle.piecePriority(p, Priority.TOP_PRIORITY)
            runCatching { handle.setPieceDeadline(p, 500) }
            val deadline = System.currentTimeMillis() + 120_000L
            while (!handle.havePiece(p)) {
                if (System.currentTimeMillis() > deadline)
                    throw java.io.IOException("timeout esperando peça $p")
                if (closed) throw java.io.IOException("stream fechado")
                Thread.sleep(50)
            }
        }
    }
}