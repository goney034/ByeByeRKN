package com.dostup.app.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class UpdateRejected : IOException("Invalid update")

internal data class DownloadProgress(val bytes: Long, val total: Long?, val verifying: Boolean = false)

/** GitHub release assets use the same names as the manual download. Never expose a .part file. */
internal class ApkDownloader(private val baseUrl: String) {
    private val lock = Mutex()
    private val client = OkHttpClient.Builder()
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .build()

    suspend fun fetch(
        dir: File, version: String, verify: (File) -> Boolean, progress: (DownloadProgress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!ReleaseVersions.valid(version)) throw UpdateRejected()
            val name = "ByeByeRKN-fa-v$version.apk" // fork: the asset name release.yml uploads
            val url = "$baseUrl/v$version/$name"
            val ready = File(dir, "verified").apply { mkdirs() }
            val apk = File(ready, name)
            val partial = File(dir, "$name.part")
            val checksum = File(dir, "$name.sha256")
            // Only this updater writes here. Drop leftovers from superseded releases.
            for (folder in listOf(dir, ready)) {
                folder.listFiles()?.filter { it.isFile && it.name.startsWith("ByeByeRKN-") &&
                    it != apk && it != partial && it != checksum }?.forEach { it.delete() }
            }
            if (apk.isFile && checksum.isFile) {
                progress(DownloadProgress(apk.length(), apk.length(), true))
                if (apk.length() in 1..MAX_SIZE && sha256(apk) == checksum.readText() && verify(apk)) {
                    return@withLock apk
                }
                apk.delete()
            }
            try {
                val expected = expectedDigest(url, name)
                if (!checksum.isFile || checksum.readText() != expected) {
                    partial.delete()
                    checksum.writeText(expected)
                }
                if (!partial.isFile || partial.length() !in 1..MAX_SIZE || sha256(partial) != expected) {
                    download(url, partial, progress)
                }
                currentCoroutineContext().ensureActive()
                progress(DownloadProgress(partial.length(), partial.length(), true))
                if (sha256(partial) != expected || !partial.renameTo(apk)) throw UpdateRejected()
                if (!verify(apk)) throw UpdateRejected()
                apk
            } catch (e: UpdateRejected) {
                partial.delete()
                apk.delete()
                checksum.delete()
                throw e
            }
        }
    }

    private fun expectedDigest(url: String, name: String): String {
        val request = Request.Builder().url("$url.sha256").build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Checksum HTTP ${response.code}")
            val fields = response.peekBody(1024).string().trim().split(Regex("\\s+"), limit = 2)
            if (!Regex("[a-fA-F0-9]{64}").matches(fields.first()) ||
                (fields.size > 1 && fields[1].removePrefix("*") != name)
            ) throw UpdateRejected()
            fields.first().lowercase()
        }
    }

    private suspend fun download(url: String, file: File, progress: (DownloadProgress) -> Unit) {
        val from = file.length().takeIf { it in 1 until MAX_SIZE } ?: 0L
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
            .apply { if (from > 0) header("Range", "bytes=$from-") }.build()
        client.newCall(request).execute().use { response ->
            val append = response.code == 206
            if (response.code == 416) file.delete()
            if (!append && response.code != 200) throw IOException("APK HTTP ${response.code}")
            val body = response.body ?: throw IOException("Missing APK")
            var written = if (append) from else 0L
            val total = if (append) {
                val range = Regex("""bytes (\d+)-(\d+)/(\d+)""")
                    .matchEntire(response.header("Content-Range").orEmpty()) ?: throw UpdateRejected()
                val length = range.groupValues[3].toLongOrNull() ?: throw UpdateRejected()
                if (range.groupValues[1].toLongOrNull() != from ||
                    range.groupValues[2].toLongOrNull() != length - 1 || length <= from
                ) throw UpdateRejected()
                length
            } else body.contentLength().takeIf { it >= 0 }
            if (total != null && total !in 1..MAX_SIZE) throw UpdateRejected()
            progress(DownloadProgress(written, total))
            val buffer = ByteArray(64 * 1024)
            val input = body.byteStream()
            var reported = written
            FileOutputStream(file, append).use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    written += count
                    if (written > (total ?: MAX_SIZE)) throw UpdateRejected()
                    output.write(buffer, 0, count)
                    if (written - reported >= 128 * 1024) {
                        progress(DownloadProgress(written, total))
                        reported = written
                    }
                }
            }
            if (total != null && written != total) throw IOException("Incomplete APK")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MAX_SIZE = 150L * 1024 * 1024
    }
}
