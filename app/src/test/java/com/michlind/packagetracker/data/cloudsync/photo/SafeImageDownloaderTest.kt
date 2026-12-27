package com.michlind.packagetracker.data.cloudsync.photo

import okhttp3.Dns
import okhttp3.HttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.SocketTimeoutException

class SafeImageDownloaderTest {

    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()) + ByteArray(200) { 7 }
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(50)
    private val webp = "RIFF".toByteArray() + byteArrayOf(1, 2, 3, 4) + "WEBPVP8 ".toByteArray() + ByteArray(50)

    /** Answers from a script and remembers every address that was asked for. */
    private class Script(private val answers: Map<String, () -> ImageReply>) : ImageTransport {
        val asked = mutableListOf<String>()
        override fun get(url: HttpUrl): ImageReply {
            asked += url.toString()
            return answers[url.toString()]?.invoke() ?: throw IOException("no such server")
        }
    }

    private fun ok(bytes: ByteArray, announced: Long = bytes.size.toLong()) =
        ImageReply(200, null, announced, ByteArrayInputStream(bytes))

    private fun redirect(to: String?, code: Int = 302) = ImageReply(code, to, 0, ByteArrayInputStream(ByteArray(0)))

    private fun download(url: String, vararg answers: Pair<String, () -> ImageReply>): Pair<ImageDownload, Script> {
        val script = Script(answers.toMap())
        return SafeImageDownloader(script).download(url) to script
    }

    private fun reason(result: ImageDownload) = (result as ImageDownload.Failed).reason

    // --- what is accepted -------------------------------------------------------

    @Test
    fun `a jpeg, a png and a webp are downloaded`() {
        for ((bytes, kind) in listOf(jpeg to ImageKind.JPEG, png to ImageKind.PNG, webp to ImageKind.WEBP)) {
            val (result, _) = download("https://shop.com/a", "https://shop.com/a" to { ok(bytes) })
            result as ImageDownload.Ok
            assertEquals(kind, result.kind)
            assertArrayEquals(bytes, result.bytes)
        }
    }

    @Test
    fun `the format is read from the content, not from the address`() {
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".toByteArray()
        val html = "<!DOCTYPE html><html><body>Sign in</body></html>".toByteArray()
        val gif = "GIF89a".toByteArray() + ByteArray(40)
        for (bytes in listOf(svg, html, gif, ByteArray(0), byteArrayOf(0xff.toByte(), 0xd8.toByte()))) {
            val (result, _) = download("https://shop.com/photo.jpg", "https://shop.com/photo.jpg" to { ok(bytes) })
            assertEquals(SafeImageDownloader.REASON_NOT_AN_IMAGE, reason(result))
        }
        assertNull(ImageKind.of("RIFF....WAVE".toByteArray()))
    }

    // --- the address --------------------------------------------------------------

    @Test
    fun `an address that is not allowed is never asked for`() {
        for (url in listOf("http://shop.com/a.jpg", "https://10.0.0.1/a.jpg", "https://localhost/a.jpg",
            "https://user:pw@shop.com/a.jpg", "https://shop.com:8443/a.jpg")) {
            val (result, script) = download(url)
            assertEquals(url, SafeImageDownloader.REASON_ADDRESS, reason(result))
            assertTrue(script.asked.isEmpty())
        }
    }

    @Test
    fun `a name that resolves to a private address is refused by the lookup of the connection`() {
        // The real transport would call this lookup when it connects.
        val lookup = PublicOnlyDns(Dns { listOf(InetAddress.getByName("192.168.1.20")) })
        val transport = ImageTransport { url ->
            lookup.lookup(url.host)
            throw AssertionError("connected to a private address")
        }
        assertEquals(
            SafeImageDownloader.REASON_ADDRESS,
            reason(SafeImageDownloader(transport).download("https://looks-public.example.org/a.jpg"))
        )
    }

    // --- redirects ------------------------------------------------------------------

    @Test
    fun `redirects are followed up to three times`() {
        val (result, script) = download(
            "https://shop.com/a",
            "https://shop.com/a" to { redirect("https://cdn.shop.com/b", 301) },
            "https://cdn.shop.com/b" to { redirect("/c", 307) },
            "https://cdn.shop.com/c" to { redirect("https://img.shop.com/d", 308) },
            "https://img.shop.com/d" to { ok(jpeg) }
        )
        assertTrue(result is ImageDownload.Ok)
        assertEquals(4, script.asked.size)
    }

    @Test
    fun `a fourth redirect is one too many`() {
        val (result, script) = download(
            "https://shop.com/1",
            "https://shop.com/1" to { redirect("/2") },
            "https://shop.com/2" to { redirect("/3") },
            "https://shop.com/3" to { redirect("/4") },
            "https://shop.com/4" to { redirect("/5") },
            "https://shop.com/5" to { ok(jpeg) }
        )
        assertEquals(SafeImageDownloader.REASON_TOO_MANY_REDIRECTS, reason(result))
        assertEquals(4, script.asked.size)
    }

    @Test
    fun `a redirect to a private address, a local name, plain http or another port is not followed`() {
        for (target in listOf("https://192.168.1.1/admin", "https://169.254.169.254/latest/meta-data", "https://[::1]/x",
            "https://router.local/x", "https://localhost/x", "http://shop.com/a.jpg", "https://shop.com:8443/a.jpg",
            "https://user:pw@shop.com/a.jpg", "file:///data/data/x", "ftp://shop.com/a")) {
            val (result, script) = download("https://shop.com/a", "https://shop.com/a" to { redirect(target) })
            assertEquals(target, SafeImageDownloader.REASON_REDIRECT, reason(result))
            assertEquals(target, listOf("https://shop.com/a"), script.asked)
        }
    }

    @Test
    fun `a redirect to a name that resolves privately is refused when connecting`() {
        val lookup = PublicOnlyDns(Dns { host ->
            listOf(InetAddress.getByName(if (host == "shop.com") "93.184.216.34" else "10.0.0.5"))
        })
        val transport = ImageTransport { url ->
            lookup.lookup(url.host)
            if (url.host == "shop.com") redirect("https://rebind.example.org/a.jpg") else throw AssertionError("connected")
        }
        assertEquals(SafeImageDownloader.REASON_ADDRESS, reason(SafeImageDownloader(transport).download("https://shop.com/a")))
    }

    @Test
    fun `a redirect without a target is refused`() {
        val (result, _) = download("https://shop.com/a", "https://shop.com/a" to { redirect(null) })
        assertEquals(SafeImageDownloader.REASON_REDIRECT, reason(result))
    }

    // --- size -----------------------------------------------------------------------

    @Test
    fun `a picture that announces more than 5 MB is not read`() {
        var read = false
        val body = object : InputStream() {
            override fun read(): Int { read = true; return -1 }
        }
        val (result, _) = download(
            "https://shop.com/a",
            "https://shop.com/a" to { ImageReply(200, null, SafeImageDownloader.MAX_BYTES + 1L, body) }
        )
        assertEquals(SafeImageDownloader.REASON_TOO_BIG, reason(result))
        assertTrue(!read)
    }

    @Test
    fun `a picture that is larger than announced is stopped while reading`() {
        // Endless content with no length, or a false one.
        var served = 0L
        val endless = object : InputStream() {
            override fun read(): Int = 7
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(7, off, off + len); served += len; return len
            }
        }
        for (announced in listOf(-1L, 100L)) {
            served = 0
            val (result, _) = download("https://shop.com/a", "https://shop.com/a" to { ImageReply(200, null, announced, endless) })
            assertEquals(SafeImageDownloader.REASON_TOO_BIG, reason(result))
            assertTrue("read $served bytes", served <= SafeImageDownloader.MAX_BYTES + 64 * 1024)
        }
    }

    @Test
    fun `exactly 5 MB is still accepted`() {
        val bytes = jpeg + ByteArray(SafeImageDownloader.MAX_BYTES - jpeg.size)
        val (result, _) = download("https://shop.com/a", "https://shop.com/a" to { ok(bytes, announced = -1) })
        assertTrue(result is ImageDownload.Ok)
    }

    // --- failures ---------------------------------------------------------------------

    @Test
    fun `an error answer, a failed connection and a timeout each give their reason`() {
        val (notFound, _) = download("https://shop.com/a", "https://shop.com/a" to { ImageReply(404, null, 0, ByteArrayInputStream(ByteArray(0))) })
        assertEquals("the server answered 404", reason(notFound))

        val (noServer, _) = download("https://shop.com/a")
        assertEquals(SafeImageDownloader.REASON_CONNECT, reason(noServer))

        val (slow, _) = download("https://shop.com/a", "https://shop.com/a" to { throw SocketTimeoutException("timeout") })
        assertEquals(SafeImageDownloader.REASON_TIMEOUT, reason(slow))
    }

    @Test
    fun `no reason ever repeats the address`() {
        val url = "https://shop.com/secret-token-123/a.jpg"
        val results = listOf(
            download(url).first,
            download(url, url to { redirect("https://10.0.0.1/secret-token-123") }).first,
            download(url, url to { ok("nope".toByteArray()) }).first
        )
        results.forEach { assertTrue(!reason(it).contains("secret") && !reason(it).contains("shop.com")) }
    }

    // --- size limits of the picture itself ----------------------------------------------

    @Test
    fun `a picture of more than 40 megapixels is refused before it is decoded`() {
        assertTrue(ImageLimits.withinLimits(8000, 5000))
        assertTrue(!ImageLimits.withinLimits(8001, 5000))
        assertTrue(!ImageLimits.withinLimits(100_000, 100_000))
        assertTrue(!ImageLimits.withinLimits(0, 100))
        assertTrue(!ImageLimits.withinLimits(-1, 100))
    }

    @Test
    fun `the stored picture is at most 1280 pixels on its longer side and never enlarged`() {
        assertEquals(1280 to 960, ImageLimits.storedSize(4000, 3000))
        assertEquals(853 to 1280, ImageLimits.storedSize(2000, 3000))
        assertEquals(600 to 400, ImageLimits.storedSize(600, 400))
        assertEquals(1280 to 1, ImageLimits.storedSize(20000, 10))
        assertEquals(1, ImageLimits.sampleSize(2000, 1000))
        assertEquals(2, ImageLimits.sampleSize(2560, 1000))
        assertEquals(4, ImageLimits.sampleSize(8000, 5000))
        assertEquals(1, ImageLimits.sampleSize(100, 100))
    }
}
