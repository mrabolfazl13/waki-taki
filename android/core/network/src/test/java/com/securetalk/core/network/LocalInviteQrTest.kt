package com.securetalk.core.network

import com.securetalk.core.network.impl.QrPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Offline invites must carry the host endpoint, otherwise scanning cannot connect. */
class LocalInviteQrTest {

    @Test
    fun `host address and port survive QR encode decode`() {
        val payload = QrPayload.encode(
            code = "A1B2C3D4",
            channelId = "channel-123",
            channelName = "کانال آفلاین",
            host = "192.168.43.1",
            port = 53317,
            hostName = "WakiTaki Host",
        )

        val parsed = QrPayload.parse(payload)

        assertEquals("A1B2C3D4", parsed?.code)
        assertEquals("channel-123", parsed?.channelId)
        assertEquals("کانال آفلاین", parsed?.channelName)
        assertEquals("192.168.43.1", parsed?.host)
        assertEquals(53317, parsed?.port)
        assertEquals("WakiTaki Host", parsed?.hostName)
    }

    @Test
    fun `legacy payload without endpoint still parses`() {
        val parsed = QrPayload.parse("securetalk://join?c=ABCD&ch=chan&n=test")

        assertEquals("ABCD", parsed?.code)
        assertNull(parsed?.host)
        assertNull(parsed?.port)
    }

    @Test
    fun `unrelated payload is rejected`() {
        assertNull(QrPayload.parse("https://example.com/join?c=ABCD"))
    }
}
