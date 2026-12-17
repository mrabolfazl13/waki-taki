package com.securetalk.core.common.protocol

import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The host roster is the only source of peers in offline mode, so decoding it
 * correctly is what makes multi-user PTT visible at all.
 */
class RosterProtocolTest {

    @Test
    fun `joined decodes the present roster`() {
        val event = WsProtocol.decode(
            """{"type":"joined","data":{"channel_id":"chan-1","device_id":"dev-2","epoch":1,""" +
                """"present":[{"device_id":"host-1","display_name":"میزبان","host":true},""" +
                """{"device_id":"dev-2","display_name":"آلیس","host":false}]}}""",
        ) as WsEvent.Joined

        assertEquals(ChannelId("chan-1"), event.channelId)
        assertEquals(2, event.present.size)
        assertEquals(DeviceId("host-1"), event.present[0].deviceId)
        assertEquals("میزبان", event.present[0].displayName)
        assertTrue(event.present[0].host)
        assertEquals("آلیس", event.present[1].displayName)
    }

    @Test
    fun `empty present list keeps online mode backwards compatible`() {
        val event = WsProtocol.decode(
            """{"type":"joined","data":{"channel_id":"chan-1","device_id":"dev-2","epoch":1,"present":[]}}""",
        ) as WsEvent.Joined
        assertTrue(event.present.isEmpty())
        assertTrue(event.enabled)
    }

    @Test
    fun `missing present field decodes to empty roster`() {
        val event = WsProtocol.decode(
            """{"type":"joined","data":{"channel_id":"chan-1","device_id":"dev-2","epoch":1}}""",
        ) as WsEvent.Joined
        assertTrue(event.present.isEmpty())
    }

    @Test
    fun `roster entries without a device id are skipped`() {
        val event = WsProtocol.decode(
            """{"type":"joined","data":{"channel_id":"chan-1","device_id":"dev-2","epoch":1,""" +
                """"present":[{"display_name":"بی‌نام"},{"device_id":"dev-3","display_name":"باب"}]}}""",
        ) as WsEvent.Joined
        assertEquals(1, event.present.size)
        assertEquals(DeviceId("dev-3"), event.present[0].deviceId)
    }

    @Test
    fun `roster push decodes as an update event`() {
        val event = WsProtocol.decode(
            """{"type":"presence.roster","data":{"channel_id":"chan-1",""" +
                """"present":[{"device_id":"dev-3","display_name":"باب"}]}}""",
        ) as WsEvent.RosterUpdated
        assertEquals(ChannelId("chan-1"), event.channelId)
        assertEquals("باب", event.present.single().displayName)
    }

    @Test
    fun `host revocation and restoration decode`() {
        val revoked = WsProtocol.decode(
            """{"type":"member.revoked","data":{"channel_id":"chan-1","reason":"قطع شد"}}""",
        ) as WsEvent.MemberRevoked
        assertEquals("قطع شد", revoked.reason)

        val restored = WsProtocol.decode(
            """{"type":"member.restored","data":{"channel_id":"chan-1"}}""",
        ) as WsEvent.MemberRestored
        assertEquals(ChannelId("chan-1"), restored.channelId)
    }

    @Test
    fun `unknown frame types still decode to null instead of throwing`() {
        assertNull(WsProtocol.decode("""{"type":"something.new","data":{}}"""))
    }
}
