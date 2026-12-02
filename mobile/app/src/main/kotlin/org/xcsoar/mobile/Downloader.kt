// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import org.xcsoar.mobile.ui.MessageException
import org.xcsoar.mobile.ui.text

/**
 * Downloads files from XCSoar's repository and the vector map's
 * server.  The platform does the I/O; the core parses XCSoar's index
 * (D1).
 */
class Downloader(private val cacheDir: File) {
    /**
     * An index of files, downloaded again when older than a day, or
     * when [fresh].
     *
     * @param name the local copy's, one for each index
     * @return the local copy
     */
    suspend fun index(uri: String, name: String = "repository",
                      fresh: Boolean = false): File = withContext(Dispatchers.IO) {
        val file = File(cacheDir, name)
        if (fresh || !file.exists() || System.currentTimeMillis() - file.lastModified() > DAY_MS)
            fetch(uri, file, null) {}
        file
    }

    /**
     * Download [uri] to [target] (replacing it only when complete and,
     * with [sha256], intact).
     *
     * @param progress 0..1, or -1 when the size is unknown
     * @return when the server says it was modified (ms since the epoch), or 0
     */
    suspend fun download(uri: String, target: File, sha256: String?,
                         progress: (Float) -> Unit): Long = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        fetch(uri, target, sha256, progress)
    }

    /**
     * Exactly [length] bytes of [uri] from [offset], of a file of
     * [total] bytes (where known): never more, whatever the server does.
     */
    suspend fun range(uri: String, offset: Long, length: Int,
                      total: Long?): ByteArray = withContext(Dispatchers.IO) {
        val range = "bytes=$offset-${offset + length - 1}"
        val known = resolved[uri]?.takeIf { System.currentTimeMillis() - it.second < RESOLVED_MS }
        val connection = try {
            known?.let { open(it.first, range) }
        } catch (e: IOException) {
            null  // the signed address ran out
        } catch (e: MessageException) {
            null
        } ?: open(uri, range).also {
            resolved[uri] = it.url.toString() to System.currentTimeMillis()
        }
        var complete = false
        try {
            val answer = connection.getHeaderField("Content-Range").orEmpty()
            if (!answer.startsWith("bytes $offset-${offset + length - 1}/") ||
                (total != null && !answer.endsWith("/$total"))) {
                // the file is newer than its index: both are read again
                for (name in TILE_INDEXES) File(cacheDir, name).setLastModified(0)
                throw IOException("$uri: asked $range of $total, got $answer")
            }
            val bytes = ByteArray(length)
            connection.inputStream.use { input ->
                var done = 0
                while (done < length) {
                    coroutineContext.ensureActive()
                    val n = input.read(bytes, done, length - done)
                    if (n < 0) throw IOException("$uri: ends early")
                    done += n
                }
            }
            complete = true
            bytes
        } finally {
            // else kept for the next range
            if (!complete) connection.disconnect()
        }
    }

    /** Where files' redirects (signed, a few minutes) led, and when. */
    private val resolved = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    private suspend fun fetch(uri: String, target: File, sha256: String?,
                              progress: (Float) -> Unit): Long {
        val connection = open(uri)
        val partial = File(target.path + ".part")
        try {
            val total = connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        progress(if (total > 0) done.toFloat() / total else -1f)
                    }
                }
            }
            if (sha256 != null && !digest.digest().toHex().equals(sha256, ignoreCase = true))
                throw MessageException(text(R.string.download_damaged, target.name),
                    "Download of ${target.name} is damaged (checksum)")
            if (!partial.renameTo(target))
                throw MessageException(text(R.string.download_cannot_write, target.path),
                    "Cannot write ${target.path}")
            return connection.lastModified
        } finally {
            connection.disconnect()
            partial.delete()
        }
    }

    /**
     * Opens [uri], following redirects (also from http to https, which
     * [HttpURLConnection] does not).  Plain http is upgraded to https:
     * Android blocks clear-text traffic.  Not to the phone itself: a
     * test server through `adb reverse`, which only the test app (l5)
     * may reach in clear text.
     *
     * @param range asked of every address, and the only answer taken
     */
    private fun open(uri: String, range: String? = null): HttpURLConnection {
        var url = URL(if (uri.startsWith("http://127.0.0.1:")) uri
                      else uri.replaceFirst(Regex("^http://"), "https://"))
        repeat(MAX_REDIRECTS) {
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            if (range != null) {
                connection.setRequestProperty("Range", range)
                connection.setRequestProperty("Accept-Encoding", "identity")
            }
            when (val code = connection.responseCode) {
                if (range != null) HttpURLConnection.HTTP_PARTIAL
                else HttpURLConnection.HTTP_OK -> return connection
                in 300..399 -> {
                    val location = connection.getHeaderField("Location")
                        ?: throw MessageException(text(R.string.download_no_location, url.toString()),
                            "Redirect without location from $url")
                    connection.disconnect()
                    url = URL(URL(url, location).toString().replaceFirst(Regex("^http://"), "https://"))
                }
                else -> {
                    connection.disconnect()
                    throw MessageException(text(R.string.download_http, code, url.toString()),
                        "HTTP $code for $url")
                }
            }
        }
        throw MessageException(text(R.string.download_redirects, uri),
            "Too many redirects for $uri")
    }

    private companion object {
        const val DAY_MS = 24 * 3600 * 1000L
        const val MAX_REDIRECTS = 5
        const val RESOLVED_MS = 4 * 60_000L
        /** The local copies of the indexes whose files [range] reads. */
        val TILE_INDEXES = listOf("map-regions.json", "terrain-tiles.json")

        fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    }
}
