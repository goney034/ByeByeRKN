package com.dostup.app.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.MessageDigest

class ApkUpdateTest {
    @get:Rule val folder = TemporaryFolder()
    private val name = "ByeByeRKN-fa-v0.2.5.apk"
    private val body = "sample apk"
    private val hash = MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun requiresMatchingAppVersionAndCertificate() {
        val mine = ApkIdentity("com.dostup.app", "0.2.4", 9, setOf("cert"))
        val next = mine.copy(version = "0.2.5", code = 10)
        assertTrue(mine.accepts(next, "0.2.5"))
        assertFalse(mine.accepts(next.copy(code = 9), "0.2.5"))
        assertFalse(mine.accepts(next.copy(code = 8), "0.2.5"))
        assertFalse(mine.accepts(next.copy(packageName = "another.app"), "0.2.5"))
        assertFalse(mine.accepts(next.copy(signers = setOf("other")), "0.2.5"))
        assertFalse(mine.accepts(next.copy(signers = emptySet()), "0.2.5"))
        assertFalse(mine.accepts(next, "0.2.6"))
    }

    @Test
    fun rejectsUnexpectedTagPaths() {
        for (tag in listOf("v0.2.5/foo", "v0.2.5?x=y", "../v0.2.5", "v0.2.5%2F")) {
            assertEquals(null, ReleaseVersions.fromRedirect("https://github.com/x/y/releases/tag/$tag"))
        }
    }

    @Test
    fun downloadsAndReusesVerifiedPrivateFile() = runBlocking {
        serve { downloader ->
            val progress = mutableListOf<DownloadProgress>()
            val apk = downloader.fetch(folder.root, "0.2.5", { it.readText() == body }) { progress.add(it) }
            assertEquals(File(folder.root, "verified/$name"), apk)
            assertTrue(progress.last().verifying)
            assertEquals(apk, downloader.fetch(folder.root, "0.2.5", { true }) {})
        }
    }

    @Test
    fun resumesWithMatchingRangeOrRestartsForFullResponse() = runBlocking {
        for (partial in listOf(true, false)) {
            val dir = folder.newFolder()
            File(dir, "$name.part").writeText(body.take(3))
            File(dir, "$name.sha256").writeText(hash)
            serve(offset = 3, partial = partial) { downloader ->
                val file = downloader.fetch(dir, "0.2.5", { true }) {}
                assertEquals(body, file.readText())
                assertFalse(File(dir, "$name.part").exists())
            }
        }
    }

    @Test
    fun rejectsDamagedDataAndWrongSigners() = runBlocking {
        for (damaged in listOf(true, false)) {
            val dir = folder.newFolder()
            serve(content = if (damaged) "wrong" else body) { downloader ->
                val result = runCatching { downloader.fetch(dir, "0.2.5", { damaged }) {} }
                assertTrue(result.exceptionOrNull() is UpdateRejected)
                assertFalse(File(dir, "verified/$name").exists())
                assertFalse(File(dir, "$name.part").exists())
            }
        }
    }

    private suspend fun serve(
        offset: Int = 0, partial: Boolean = false, content: String = body, test: suspend (ApkDownloader) -> Unit,
    ) = kotlinx.coroutines.coroutineScope {
        ServerSocket().use { server ->
            server.bind(InetSocketAddress("127.0.0.1", 0))
            server.soTimeout = 5_000
            val replies = async(Dispatchers.IO) {
                repeat(2) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 3_000
                        val reader = socket.getInputStream().bufferedReader()
                        val suffix = if (index == 0) ".sha256" else ""
                        assertEquals("GET /v0.2.5/$name$suffix HTTP/1.1", reader.readLine())
                        val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        if (offset > 0 && index == 1) assertTrue("Range: bytes=$offset-" in headers)
                        val range = partial && index == 1
                        val data = if (index == 0) "$hash  $name\n" else if (range) content.drop(offset) else content
                        val status = if (range) "206 Partial Content\r\nContent-Range: bytes $offset-${content.lastIndex}/${content.length}" else "200 OK"
                        val response = "HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: ${data.length}\r\n\r\n$data"
                        socket.getOutputStream().write(response.toByteArray())
                    }
                }
            }
            test(ApkDownloader("http://127.0.0.1:${server.localPort}"))
            replies.await()
        }
    }
}
