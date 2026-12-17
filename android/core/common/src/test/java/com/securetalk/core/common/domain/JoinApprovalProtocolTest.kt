package com.securetalk.core.common.domain

import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.common.protocol.WsProtocol
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offline host gate relies on these frames; the online backend ignores them. */
class JoinApprovalProtocolTest {

    @Test
    fun `join carries guest identity and request id`() {
        val text = WsProtocol.encode(
            WsCommand.Join(
                channelId = ChannelId("chan-1"),
                deviceId = DeviceId("dev-2"),
                displayName = "آلیس",
                requestId = "req-9",
                channelName = "کانال آفلاین",
            ),
        )

        val data = WsProtocol.json.parseToJsonElement(text).jsonObject
            .getValue("data").jsonObject
        assertEquals("آلیس", data.getValue("display_name").jsonPrimitive.content)
        assertEquals("req-9", data.getValue("request_id").jsonPrimitive.content)
        assertEquals("کانال آفلاین", data.getValue("channel_name").jsonPrimitive.content)
    }

    @Test
    fun `approval pending and denial frames decode`() {
        assertTrue(
            WsProtocol.decode("""{"type":"join.pending","data":{"request_id":"req-9"}}""")
                is WsEvent.JoinPending,
        )
        val approved = WsProtocol.decode(
            """{"type":"join.approved","data":{"channel_id":"chan-1","request_id":"req-9"}}""",
        )
        assertEquals("req-9", (approved as WsEvent.JoinApproved).requestId)

        val denied = WsProtocol.decode(
            """{"type":"join.denied","data":{"channel_id":"chan-1","reason":"rejected"}}""",
        )
        assertEquals("rejected", (denied as WsEvent.JoinDenied).reason)
    }

    @Test
    fun `plain join stays compatible with online backend`() {
        val text = WsProtocol.encode(WsCommand.Join(ChannelId("chan-1"), DeviceId("dev-2")))
        val data = WsProtocol.json.parseToJsonElement(text).jsonObject
            .getValue("data").jsonObject
        assertTrue(data.keys.none { it == "request_id" || it == "display_name" })
    }
}
