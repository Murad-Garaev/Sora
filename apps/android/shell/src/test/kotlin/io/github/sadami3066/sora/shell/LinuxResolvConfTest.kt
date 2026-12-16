package io.github.sadami3066.sora.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxResolvConfTest {
    @Test
    fun stripsIpv6ZoneId() {
        val content = LinuxEnvironment.resolvConfContent(
            listOf("2400:3200::1%wlan0", "8.8.4.4"),
        )
        assertFalse(content.contains("%wlan0"))
        assertEquals(
            "nameserver 8.8.4.4\nnameserver 2400:3200::1\nnameserver 223.5.5.5\n",
            content,
        )
    }

    @Test
    fun dropsLoopbackAndFillsFallbacks() {
        val content = LinuxEnvironment.resolvConfContent(
            listOf("127.0.0.1", "127.0.0.53", "::1", "0:0:0:0:0:0:0:1", ""),
        )
        assertEquals(
            "nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 1.1.1.1\n",
            content,
        )
    }

    @Test
    fun ordersIpv4BeforeIpv6AndCapsAtMaxNs() {
        val content = LinuxEnvironment.resolvConfContent(
            listOf("2001:4860:4860::8888", "192.168.1.1", "10.0.0.1", "192.168.1.1", "9.9.9.9"),
        )
        val lines = content.trim().lines()
        assertEquals(3, lines.size)
        assertTrue(lines == listOf("nameserver 192.168.1.1", "nameserver 10.0.0.1", "nameserver 9.9.9.9"))
    }
}
