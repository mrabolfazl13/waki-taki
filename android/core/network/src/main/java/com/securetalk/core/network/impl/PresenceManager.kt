package com.securetalk.core.network.impl

import com.securetalk.core.common.domain.ParticipantPresence
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.Member
import com.securetalk.core.common.model.MemberRole
import com.securetalk.core.common.model.PresenceState
import com.securetalk.core.common.model.UserId
import com.securetalk.core.common.protocol.PresentDevice
import com.securetalk.core.common.protocol.WsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * [ParticipantPresence] fed by `presence.update`, `floor.event`, and the local
 * host's authoritative roster (`joined.present` / `presence.roster`).
 *
 * Offline guests have no REST directory and Room only knows themselves, so the
 * roster pushed by the host is the ONLY way peers become visible. Without it the
 * channel looks empty and multi-user PTT degrades silently.
 */
class PresenceManager(
    private val memberSource: suspend (ChannelId) -> List<Member>,
    private val transport: com.securetalk.core.common.domain.CommunicationTransport,
    scope: CoroutineScope,
) : ParticipantPresence {

    private val scope = scope

    private val membersByChannel = MutableStateFlow<Map<String, List<Member>>>(emptyMap())
    private val activeChannelId = MutableStateFlow<ChannelId?>(null)
    private val _activeChannelMembers = MutableStateFlow<List<Member>>(emptyList())
    override val activeChannelMembers: StateFlow<List<Member>> = _activeChannelMembers.asStateFlow()

    init {
        scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is WsEvent.Joined ->
                        applyRoster(event.channelId, event.present, hostDeviceId = null)
                    is WsEvent.RosterUpdated ->
                        applyRoster(event.channelId, event.present, hostDeviceId = null)
                    is WsEvent.PresenceUpdate -> updatePresence(event.channelId.value, event.deviceId, event.state)
                    is WsEvent.MemberRevoked -> clearRoster(event.channelId)
                    is WsEvent.FloorEvent -> {
                        val holder = event.holder
                        if (event.state == "speaking" && holder != null) {
                            updateSpeaking(event.channelId.value, holder, true)
                        } else {
                            holder?.let { updateSpeaking(event.channelId.value, it, false) }
                        }
                    }
                    is WsEvent.ChannelEvent -> scope.launch { refreshMembers(event.channelId) }
                    else -> Unit
                }
            }
        }
        scope.launch {
            activeChannelId.collect { channelId ->
                _activeChannelMembers.value = channelId?.let {
                    membersByChannel.value[it.value] ?: memberSource(it)
                } ?: emptyList()
            }
        }
    }

    override fun observe(channelId: ChannelId): Flow<List<Member>> =
        membersByChannel.map { it[channelId.value] ?: emptyList() }

    override suspend fun setActiveChannel(channelId: ChannelId?) {
        activeChannelId.value = channelId
        if (channelId != null) {
            transport.setActiveChannel(channelId)
            refreshMembers(channelId)
        }
    }

    /**
     * Replace the local roster for [channelId] with what the host reports, keeping
     * live presence states we already know (SPEAKING etc.) for devices still present.
     */
    private fun applyRoster(channelId: ChannelId, present: List<PresentDevice>, hostDeviceId: String?) {
        if (present.isEmpty()) return // online backend sends none: keep REST/Room roster
        val existing = membersByChannel.value[channelId.value].orEmpty()
        val merged = present.map { device ->
            val live = existing.firstOrNull { it.deviceId == device.deviceId }
            Member(
                userId = live?.userId ?: UserId(device.deviceId.value),
                deviceId = device.deviceId,
                displayName = device.displayName.ifBlank { live?.displayName ?: "مهمان" },
                role = when {
                    device.host -> MemberRole.OWNER
                    live != null -> live.role
                    else -> MemberRole.MEMBER
                },
                state = live?.state?.takeIf { it != PresenceState.OFFLINE } ?: PresenceState.ONLINE,
            )
        }
        membersByChannel.value = membersByChannel.value + (channelId.value to merged)
        if (activeChannelId.value == channelId) {
            _activeChannelMembers.value = merged
        }
    }

    private fun removeMember(channelId: ChannelId, deviceId: DeviceId) {
        val current = membersByChannel.value[channelId.value] ?: return
        val next = current.filterNot { it.deviceId == deviceId }
        membersByChannel.value = membersByChannel.value + (channelId.value to next)
        if (activeChannelId.value == channelId) {
            _activeChannelMembers.value = next
        }
    }

    /**
     * This device was cut off by the host: it is no longer part of the channel, so
     * clear the roster instead of leaving stale peers on screen.
     */
    private fun clearRoster(channelId: ChannelId) {
        membersByChannel.value = membersByChannel.value + (channelId.value to emptyList())
        if (activeChannelId.value == channelId) {
            _activeChannelMembers.value = emptyList()
        }
    }

    private suspend fun refreshMembers(channelId: ChannelId) {
        val roster = memberSource(channelId)
        val existing = membersByChannel.value[channelId.value].orEmpty()
        // The host roster is authoritative in offline mode; only fall back to Room
        // when the host has reported nothing yet.
        if (existing.isNotEmpty()) {
            val merged = existing.map { member ->
                val live = roster.firstOrNull { it.deviceId == member.deviceId }
                if (live != null) member.copy(userId = live.userId, role = live.role) else member
            }
            membersByChannel.value = membersByChannel.value + (channelId.value to merged)
            return
        }
        membersByChannel.value = membersByChannel.value + (channelId.value to roster)
    }

    private fun updatePresence(channelKey: String, deviceId: DeviceId, state: String) {
        val current = membersByChannel.value[channelKey] ?: return
        val newState = when (state) {
            "speaking" -> PresenceState.SPEAKING
            "online" -> PresenceState.ONLINE
            "idle" -> PresenceState.IDLE
            else -> PresenceState.OFFLINE
        }
        membersByChannel.value = membersByChannel.value + (
            channelKey to current.map {
                if (it.deviceId == deviceId) it.copy(state = newState) else it
            }
            )
    }

    private fun updateSpeaking(channelKey: String, holder: DeviceId, speaking: Boolean) {
        val current = membersByChannel.value[channelKey] ?: return
        membersByChannel.value = membersByChannel.value + (
            channelKey to current.map {
                when (it.deviceId) {
                    holder -> if (speaking) it.copy(state = PresenceState.SPEAKING) else it.copy(state = PresenceState.ONLINE)
                    else -> if (speaking && it.state == PresenceState.SPEAKING) it.copy(state = PresenceState.ONLINE) else it
                }
            }
            )
    }
}
