package com.michlind.packagetracker.data.cloudsync.photo

import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** The picture formats that are accepted, told apart by their first bytes. */
enum class ImageKind {
    JPEG, PNG, WEBP;

    companion object {
        /** The format [bytes] really are, whatever the address or the server claims. */
        fun of(bytes: ByteArray): ImageKind? {
            fun at(index: Int) = bytes[index].toInt() and 0xff
            fun text(from: Int, value: String) =
                bytes.size >= from + value.length && value.indices.all { at(from + it) == value[it].code }
            return when {
                bytes.size >= 3 && at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff -> JPEG
                bytes.size >= 8 && at(0) == 0x89 && text(1, "PNG") &&
                    at(4) == 0x0d && at(5) == 0x0a && at(6) == 0x1a && at(7) == 0x0a -> PNG
                text(0, "RIFF") && text(8, "WEBP") -> WEBP
                else -> null
            }
        }
    }
}

/** One answer of a server. [body] is read by the caller and closed with the reply. */
class ImageReply(
    val code: Int,
    val location: String?,
    val contentLength: Long,
    val body: InputStream,
    private val onClose: Closeable? = null
) : Closeable {
    override fun close() {
        runCatching { body.close() }
        runCatching { onClose?.close() }
    }
}

/** Fetches exactly one address, without following anything. */
fun interface ImageTransport {
    @Throws(IOException::class)
    fun get(url: HttpUrl): ImageReply
}

sealed interface ImageDownload {
    class Ok(val bytes: ByteArray, val kind: ImageKind) : ImageDownload
    data class Failed(val reason: String) : ImageDownload
}

/**
 * Downloads a picture from an address that is not trusted. Every address on
 * the way, the first one and each redirect, has to pass [ImageAddress]; at
 * most [MAX_REDIRECTS] redirects are followed, by hand; at most [MAX_BYTES]
 * are read; and what arrives has to be a JPEG, PNG or WebP by its content.
 */
class SafeImageDownloader(private val transport: ImageTransport) {

    fun download(rawUrl: String): ImageDownload {
        var url = ImageAddress.parse(rawUrl) ?: return ImageDownload.Failed(REASON_ADDRESS)
        for (hop in 0..MAX_REDIRECTS) {
            val reply = try {
                transport.get(url)
            } catch (_: PrivateAddressException) {
                return ImageDownload.Failed(REASON_ADDRESS)
            } catch (_: InterruptedIOException) {
                return ImageDownload.Failed(REASON_TIMEOUT)
            } catch (_: IOException) {
                return ImageDownload.Failed(REASON_CONNECT)
            }
            reply.use {
                if (reply.code in REDIRECT_CODES) {
                    val next = reply.location?.let(url::resolve)?.takeIf(ImageAddress::allowed)
                        ?: return ImageDownload.Failed(REASON_REDIRECT)
                    url = next
                } else if (reply.code != 200) {
                    return ImageDownload.Failed("the server answered ${reply.code}")
                } else {
                    return read(reply)
                }
            }
        }
        return ImageDownload.Failed(REASON_TOO_MANY_REDIRECTS)
    }

    private fun read(reply: ImageReply): ImageDownload {
        if (reply.contentLength > MAX_BYTES) return ImageDownload.Failed(REASON_TOO_BIG)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        try {
            while (true) {
                val count = reply.body.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
                // Counted while reading: the announced length may be missing or untrue.
                if (out.size() > MAX_BYTES) return ImageDownload.Failed(REASON_TOO_BIG)
            }
        } catch (_: InterruptedIOException) {
            return ImageDownload.Failed(REASON_TIMEOUT)
        } catch (_: IOException) {
            return ImageDownload.Failed(REASON_CONNECT)
        }
        val bytes = out.toByteArray()
        val kind = ImageKind.of(bytes) ?: return ImageDownload.Failed(REASON_NOT_AN_IMAGE)
        return ImageDownload.Ok(bytes, kind)
    }

    companion object {
        const val MAX_BYTES = 5 * 1024 * 1024
        const val MAX_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        const val REASON_ADDRESS = "the address is not allowed"
        const val REASON_REDIRECT = "it redirects to an address that is not allowed"
        const val REASON_TOO_MANY_REDIRECTS = "too many redirects"
        const val REASON_CONNECT = "could not download it"
        const val REASON_TIMEOUT = "the download took too long"
        const val REASON_TOO_BIG = "larger than 5 MB"
        const val REASON_NOT_AN_IMAGE = "not a JPEG, PNG or WebP picture"
    }
}

/**
 * The real transport: a client of its own, used for nothing else. It has no
 * cookies, no sign-in and sends no referrer, never follows a redirect
 * itself, ignores any proxy (so the name lookup below is the one that
 * counts), and resolves names through [PublicOnlyDns].
 */
class OkHttpImageTransport(dns: Dns = PublicOnlyDns()) : ImageTransport {

    private val client = OkHttpClient.Builder()
        .dns(dns)
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override fun get(url: HttpUrl): ImageReply {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "image/jpeg, image/png, image/webp")
            .header("User-Agent", "PackageTracker")
            .build()
        val response = client.newCall(request).execute()
        val body = response.body
        return ImageReply(response.code, response.header("Location"), body.contentLength(), body.byteStream(), response)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
        const val CALL_TIMEOUT_SECONDS = 30L
    }
}
