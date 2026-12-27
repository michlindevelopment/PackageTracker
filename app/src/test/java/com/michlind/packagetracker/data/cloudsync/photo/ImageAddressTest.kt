package com.michlind.packagetracker.data.cloudsync.photo

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class ImageAddressTest {

    private fun address(text: String): InetAddress = InetAddress.getByName(text)

    // --- the address as written ----------------------------------------------

    @Test
    fun `an ordinary https picture address is accepted`() {
        assertNotNull(ImageAddress.parse("https://cdn.shop.example.com/img/p/12345.jpg"))
        assertNotNull(ImageAddress.parse("https://images.shop.co.il/a.webp?size=600"))
        assertNotNull(ImageAddress.parse("https://shop.com:443/a.png"))
    }

    @Test
    fun `only https is accepted`() {
        for (url in listOf("http://shop.com/a.jpg", "ftp://shop.com/a.jpg", "file:///sdcard/a.jpg", "data:image/png;base64,AAAA",
            "content://media/1", "javascript:alert(1)", "//shop.com/a.jpg", "shop.com/a.jpg", "")) {
            assertNull(url, ImageAddress.parse(url))
        }
    }

    @Test
    fun `only the standard port is accepted`() {
        assertNull(ImageAddress.parse("https://shop.com:8443/a.jpg"))
        assertNull(ImageAddress.parse("https://shop.com:80/a.jpg"))
        assertNull(ImageAddress.parse("https://shop.com:22/a.jpg"))
    }

    @Test
    fun `a user name or password in the address is refused`() {
        assertNull(ImageAddress.parse("https://user@shop.com/a.jpg"))
        assertNull(ImageAddress.parse("https://user:secret@shop.com/a.jpg"))
        // The classic trick: what looks like the host is the user name.
        assertNull(ImageAddress.parse("https://shop.com@10.0.0.1/a.jpg"))
    }

    @Test
    fun `a number instead of a name is refused in every spelling`() {
        for (host in listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "8.8.8.8", "2130706433", "0x7f000001", "0177.0.0.1",
            "127.1", "[::1]", "[fe80::1]", "[2001:4860:4860::8888]", "[::ffff:10.0.0.1]")) {
            assertNull(host, ImageAddress.parse("https://$host/a.jpg"))
        }
    }

    @Test
    fun `local names are refused`() {
        for (host in listOf("localhost", "localhost.", "router", "nas.local", "printer.lan", "db.internal",
            "service.corp", "a.localhost", "x.home", "1.0.0.127.in-addr.arpa", "abc.onion", "a.test")) {
            assertNull(host, ImageAddress.parse("https://$host/a.jpg"))
        }
    }

    @Test
    fun `an address with spaces, line breaks or too many characters is refused`() {
        assertNull(ImageAddress.parse("https://shop.com/a b.jpg"))
        assertNull(ImageAddress.parse("https://shop.com/a.jpg\n"))
        assertNull(ImageAddress.parse(" https://shop.com/a.jpg"))
        assertNull(ImageAddress.parse("https://shop.com/" + "a".repeat(1000)))
    }

    // --- the addresses a name resolves to -------------------------------------

    @Test
    fun `public addresses are public`() {
        for (text in listOf("8.8.8.8", "1.1.1.1", "151.101.1.69", "100.63.255.255", "100.128.0.0", "172.15.0.1",
            "172.32.0.1", "2001:4860:4860::8888", "2a00:1450:4001:81b::200e", "64:ff9b::808:808")) {
            assertTrue(text, ImageAddress.isPublic(address(text)))
        }
    }

    @Test
    fun `private, loopback, link-local, carrier NAT, multicast and reserved IPv4 addresses are not public`() {
        for (text in listOf("0.0.0.0", "0.1.2.3", "10.0.0.1", "10.255.255.255", "127.0.0.1", "127.9.9.9",
            "100.64.0.1", "100.127.255.255", "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.168.0.1",
            "192.0.0.1", "192.0.2.5", "198.18.0.1", "198.19.255.255", "198.51.100.7", "203.0.113.9",
            "224.0.0.1", "239.255.255.250", "240.0.0.1", "255.255.255.255")) {
            assertFalse(text, ImageAddress.isPublic(address(text)))
        }
    }

    @Test
    fun `local IPv6 addresses and IPv4 addresses hidden inside IPv6 are not public`() {
        for (text in listOf("::", "::1", "fc00::1", "fd12:3456:789a::1", "fe80::1", "fec0::1", "ff02::1",
            "2001:db8::1", "2001:0:4136:e378:8000:63bf:3fff:fdd2", "::10.0.0.1", "64:ff9b::a00:1",
            "64:ff9b::7f00:1", "2002:a00:1::1", "2002:c0a8:101::1", "64:ff9b:1::1", "4000::1", "100::1")) {
            assertFalse(text, ImageAddress.isPublic(address(text)))
        }
        // An IPv4 address written as IPv6 is judged as that IPv4 address.
        assertFalse(ImageAddress.isPublic(InetAddress.getByAddress(ByteArray(10) + byteArrayOf(-1, -1, 10, 0, 0, 1))))
        assertFalse(ImageAddress.isPublic(InetAddress.getByAddress(ByteArray(10) + byteArrayOf(-1, -1, 127, 0, 0, 1))))
        assertTrue(ImageAddress.isPublic(InetAddress.getByAddress(ByteArray(10) + byteArrayOf(-1, -1, 8, 8, 8, 8))))
    }

    // --- the name lookup the connection uses -----------------------------------

    private fun dns(vararg addresses: String) = PublicOnlyDns(Dns { addresses.map(::address) })

    @Test
    fun `a name with only public addresses resolves`() {
        assertEquals(listOf(address("8.8.8.8"), address("2001:4860:4860::8888")), dns("8.8.8.8", "2001:4860:4860::8888").lookup("shop.com"))
    }

    @Test
    fun `a name that resolves to a private address is refused`() {
        assertThrows(PrivateAddressException::class.java) { dns("192.168.1.10").lookup("evil.example.org") }
        assertThrows(PrivateAddressException::class.java) { dns("127.0.0.1").lookup("evil.example.org") }
        assertThrows(PrivateAddressException::class.java) { dns("169.254.169.254").lookup("evil.example.org") }
    }

    @Test
    fun `one private address among public ones is enough to refuse the name`() {
        assertThrows(PrivateAddressException::class.java) { dns("8.8.8.8", "10.0.0.1").lookup("evil.example.org") }
        assertThrows(PrivateAddressException::class.java) { dns("8.8.8.8", "fd00::1").lookup("evil.example.org") }
    }

    @Test
    fun `a name without any address is refused`() {
        assertThrows(PrivateAddressException::class.java) { dns().lookup("nothing.example.org") }
    }

    @Test
    fun `the refusal does not repeat the name or the address`() {
        val error = assertThrows(PrivateAddressException::class.java) { dns("10.0.0.1").lookup("evil.example.org") }
        assertEquals("address not allowed", error.message)
    }
}
