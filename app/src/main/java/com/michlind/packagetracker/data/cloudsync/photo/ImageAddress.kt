package com.michlind.packagetracker.data.cloudsync.photo

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Which web addresses a picture may be fetched from.
 *
 * The address comes from the user's assistant, which read it in an email or
 * on a web page, so it is treated as hostile: it must not be usable to reach
 * the phone itself, the home network, or anything else that is not an
 * ordinary public web server.
 */
object ImageAddress {

    const val MAX_LENGTH = 1000

    // Names that never belong to a public web server.
    private val PRIVATE_ENDINGS = setOf(
        "localhost", "local", "internal", "lan", "home", "corp", "intranet", "private",
        "arpa", "test", "invalid", "example", "onion"
    )
    private val TOP_LEVEL = Regex("^([a-z]{2,63}|xn--[a-z0-9-]{1,59})$")

    /** [raw] as an address that may be fetched, or null. */
    fun parse(raw: String): HttpUrl? {
        if (raw.length > MAX_LENGTH || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        return raw.toHttpUrlOrNull()?.takeIf(::allowed)
    }

    /**
     * https on its standard port, no user name or password in the address,
     * and a host that is a public name (not a number, not a local name).
     */
    fun allowed(url: HttpUrl): Boolean =
        url.scheme == "https" && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty() &&
            isPublicName(url.host)

    fun isPublicName(host: String): Boolean {
        val name = host.lowercase().trimEnd('.')
        // An IPv6 literal. IPv4 literals in any spelling fail the last-label check.
        if (':' in name) return false
        val labels = name.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return false
        val last = labels.last()
        return TOP_LEVEL.matches(last) && last !in PRIVATE_ENDINGS
    }

    /** False for every address that is not an ordinary public internet address. */
    fun isPublic(address: InetAddress): Boolean {
        val b = address.address.map { it.toInt() and 0xff }
        return when (b.size) {
            4 -> isPublicV4(b)
            16 -> isPublicV6(b)
            else -> false
        }
    }

    private fun isPublicV4(b: List<Int>): Boolean {
        val (o0, o1, o2) = b
        return !(
            o0 == 0 ||                              // "this network"
                o0 == 10 ||                         // private
                o0 == 127 ||                        // the phone itself
                (o0 == 100 && o1 in 64..127) ||     // carrier-grade NAT
                (o0 == 169 && o1 == 254) ||         // link-local
                (o0 == 172 && o1 in 16..31) ||      // private
                (o0 == 192 && o1 == 0 && o2 == 0) ||    // protocol assignments
                (o0 == 192 && o1 == 0 && o2 == 2) ||    // documentation
                (o0 == 192 && o1 == 88 && o2 == 99) ||  // old 6to4 relays
                (o0 == 192 && o1 == 168) ||         // private
                (o0 == 198 && o1 in 18..19) ||      // benchmarking
                (o0 == 198 && o1 == 51 && o2 == 100) || // documentation
                (o0 == 203 && o1 == 0 && o2 == 113) ||  // documentation
                o0 >= 224                           // multicast, reserved, broadcast
            )
    }

    private fun isPublicV6(b: List<Int>): Boolean {
        fun zero(range: IntRange) = range.all { b[it] == 0 }
        val embeddedV4 = b.subList(12, 16)
        return when {
            // IPv4 written as IPv6 (::ffff:a.b.c.d): judged as that IPv4 address.
            zero(0..9) && b[10] == 0xff && b[11] == 0xff -> isPublicV4(embeddedV4)
            // Unspecified, loopback and the old "IPv4-compatible" form.
            zero(0..11) -> false
            // NAT64 (64:ff9b::/96), how IPv6-only mobile networks reach IPv4
            // servers: judged as the IPv4 address inside.
            b[0] == 0 && b[1] == 0x64 && b[2] == 0xff && b[3] == 0x9b && zero(4..11) -> isPublicV4(embeddedV4)
            // 6to4 (2002::/16) carries an IPv4 address too.
            b[0] == 0x20 && b[1] == 0x02 -> isPublicV4(b.subList(2, 6))
            // Teredo and documentation.
            b[0] == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0 -> false
            b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8 -> false
            // Only global unicast (2000::/3) is public. This leaves out unique
            // local (fc00::/7), link-local and site-local (fe80::/10,
            // fec0::/10), multicast (ff00::/8) and everything unassigned.
            else -> (b[0] and 0xe0) == 0x20
        }
    }
}

/** A name resolved to an address that is not public. */
class PrivateAddressException : UnknownHostException("address not allowed")

/**
 * Name lookup for the picture download that refuses a name as soon as one of
 * its addresses is not public. It is the lookup the connection itself uses,
 * so a name cannot pass a check with one address and then connect to another.
 */
class PublicOnlyDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty() || addresses.any { !ImageAddress.isPublic(it) }) throw PrivateAddressException()
        return addresses
    }
}
