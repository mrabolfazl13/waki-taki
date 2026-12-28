package com.securetalk.core.network.impl

import com.securetalk.core.common.domain.ChannelManager
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.InvitePayload
import com.securetalk.core.common.model.LocalHostInfo
import com.securetalk.core.common.model.Member
import com.securetalk.core.common.model.MemberRole
import com.securetalk.core.common.model.UserId
import com.securetalk.core.database.dao.ChannelDao
import com.securetalk.core.database.dao.MemberDao
import com.securetalk.core.database.entity.ChannelEntity
import com.securetalk.core.database.entity.MemberEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * [ChannelManager] for LOCAL (offline) mode: channels are coordinated by the
 * local host (which holds no keys, §2.2) and cached in Room on this device.
 * Invites are QR payloads + invite codes generated locally and validated by the
 * host's roster.
 */
class LocalChannelManager(
    private val channelDao: ChannelDao,
    private val memberDao: MemberDao,
    private val ownUserId: () -> String,
    private val ownDisplayName: () -> String,
    private val ownDeviceId: () -> String,
    /** Present only on the host device; makes the QR usable without NSD. */
    private val hostEndpoint: () -> LocalHostInfo? = { null },
) : ChannelManager {

    override val channels: Flow<List<ChannelInfo>> = channelDao.observeAll().map { list ->
        list.map { it.toInfo() }
    }

    override suspend fun refresh(): Result<Unit> = Result.success(Unit) // Room is the source of truth locally

    /** Identity presented to a local host operator when asking to join. */
    fun displayName(): String = ownDisplayName().ifBlank { "مهمان" }

    override suspend fun createChannel(name: String): Result<ChannelInfo> {
        val id = UUID.randomUUID().toString()
        val info = ChannelInfo(ChannelId(id), name, 1, isLocal = true, epoch = 0, isOwner = true)
        channelDao.upsert(
            ChannelEntity(id, name, 1, true, 0, true, System.currentTimeMillis()),
        )
        memberDao.upsertAll(
            listOf(
                MemberEntity(id, ownUserId(), ownDeviceId(), ownDisplayName(), MemberRole.OWNER.name),
            ),
        )
        return Result.success(info)
    }

    override suspend fun joinChannel(inviteCode: String): Result<ChannelInfo> {
        // Invite payload format: "securetalk://join?c=<code>&ch=<channelId>&n=<name>"
        val parsed = QrPayload.parse(inviteCode)
            ?: return Result.failure(IllegalArgumentException("Invalid local invite payload"))
        val channel = parsed.channelId ?: return Result.failure(IllegalArgumentException("Payload missing channel"))
        val existing = channelDao.get(channel)
        if (existing != null) {
            // Re-joining a channel we already know (e.g. after leaving once) must
            // restore our own member row: leaving deletes it, and without it the
            // sender-key directory and member list treated this device as absent.
            memberDao.upsertAll(
                listOf(
                    MemberEntity(channel, ownUserId(), ownDeviceId(), ownDisplayName(), MemberRole.MEMBER.name),
                ),
            )
            return Result.success(existing.toInfo())
        }
        val info = ChannelInfo(
            ChannelId(channel),
            parsed.channelName ?: "Local channel",
            1,
            isLocal = true,
        )
        channelDao.upsert(
            ChannelEntity(channel, info.name, 1, true, 0, false, System.currentTimeMillis()),
        )
        memberDao.upsertAll(
            listOf(
                MemberEntity(channel, ownUserId(), ownDeviceId(), ownDisplayName(), MemberRole.MEMBER.name),
            ),
        )
        return Result.success(info)
    }

    override suspend fun leaveChannel(id: ChannelId): Result<Unit> = try {
        // Leaving must NOT wipe the channel from Room: one tap on "ترک کانال"
        // used to delete the row permanently, with no warning and no way back.
        // Leaving only ends this device's membership; deletion stays in
        // [deleteChannel] behind its own explicit action.
        memberDao.delete(id.value, ownDeviceId())
        Result.success(Unit)
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun deleteChannel(id: ChannelId): Result<Unit> {
        channelDao.delete(id.value)
        memberDao.deleteAllForChannel(id.value)
        return Result.success(Unit)
    }

    override suspend fun createInvite(id: ChannelId): Result<InvitePayload> {
        val channel = channelDao.get(id.value)
            ?: return Result.failure(IllegalArgumentException("Channel not found"))
        val code = UUID.randomUUID().toString().substring(0, 8).uppercase()
        val endpoint = hostEndpoint()
        val payload = QrPayload.encode(
            code = code,
            channelId = id.value,
            channelName = channel.name,
            host = endpoint?.address,
            port = endpoint?.port,
            hostName = endpoint?.hostName,
        )
        return Result.success(InvitePayload(code, payload))
    }

    override suspend fun validateInvite(code: String): Result<Boolean> = Result.success(code.isNotBlank())

    override suspend fun setChannelEnabled(id: ChannelId, enabled: Boolean): Result<Unit> = try {
        channelDao.updateEnabled(id.value, enabled)
        Result.success(Unit)
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun members(id: ChannelId): Result<List<Member>> = try {
        Result.success(
            memberDao.getForChannel(id.value).map {
                Member(UserId(it.userId), DeviceId(it.deviceId), it.displayName, runCatching {
                    MemberRole.valueOf(it.role)
                }.getOrDefault(MemberRole.MEMBER))
            },
        )
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun removeMember(id: ChannelId, userId: DeviceId): Result<Unit> {
        memberDao.delete(id.value, userId.value)
        return Result.success(Unit)
    }

    /**
     * Offline the host owns the epoch and rotates it on membership changes;
     * clients follow through `joined` / `channel.event`, never by inventing an
     * epoch locally. Manual rotation is only meaningful against the online backend.
     */
    override suspend fun rotateEpoch(id: ChannelId): Result<Long> =
        Result.failure(IllegalStateException("offline_epoch_rotation_unsupported"))

    /**
     * Phase-2 sender-key distribution target list.
     *
     * Offline there is no prekey directory, so pairwise session establishment for
     * a member we have never talked to cannot work — and without keys a member
     * holds the floor but nobody can decrypt it. The host publishes the approved
     * device list per channel (`GET /channels/{id}/presence`); cache it here.
     */
    suspend fun cachePeers(channelId: String, peers: List<DeviceId>) {
        val others = peers.filter { it.value != ownDeviceId() && it.value.isNotBlank() }
        peersByChannel[channelId] = others
        // Persist what we learned so the next start has a usable target list even
        // before the host answers (and so "members" is not just one row forever).
        runCatching {
            memberDao.upsertAll(
                others.map {
                    MemberEntity(channelId, it.value, it.value, "عضو محلی", MemberRole.MEMBER.name)
                },
            )
        }
    }

    override suspend fun peerDevices(id: ChannelId): Result<List<DeviceId>> {
        peersByChannel[id.value]?.let { return Result.success(it) }
        val cached = memberDao.getForChannel(id.value)
            .filter { it.deviceId != ownDeviceId() }
            .map { DeviceId(it.deviceId) }
        return Result.success(cached)
    }

    private val peersByChannel = java.util.concurrent.ConcurrentHashMap<String, List<DeviceId>>()

    private fun ChannelEntity.toInfo() =
        ChannelInfo(ChannelId(id), name, memberCount, isLocal, epoch, isOwner, enabled)
}

/** QR payload encoding/parsing (ZXing renders it; format defined here). */
object QrPayload {
    private const val PREFIX = "securetalk://join"

    fun encode(
        code: String,
        channelId: String?,
        channelName: String?,
        host: String? = null,
        port: Int? = null,
        hostName: String? = null,
    ): String {
        val params = buildList {
            add("c=$code")
            channelId?.let { add("ch=$it") }
            channelName?.let { add("n=${java.net.URLEncoder.encode(it, "UTF-8")}") }
            host?.let { add("h=$it") }
            port?.let { add("p=$it") }
            hostName?.let { add("hn=${java.net.URLEncoder.encode(it, "UTF-8")}") }
        }
        return "$PREFIX?${params.joinToString("&")}"
    }

    fun parse(payload: String): ParsedInvite? {
        if (!payload.startsWith(PREFIX)) return null
        val query = payload.removePrefix(PREFIX).removePrefix("?")
        val params = query.split("&").mapNotNull {
            val idx = it.indexOf('=')
            if (idx <= 0) null else it.substring(0, idx) to java.net.URLDecoder.decode(it.substring(idx + 1), "UTF-8")
        }.toMap()
        val code = params["c"] ?: return null
        return ParsedInvite(
            code = code,
            channelId = params["ch"],
            channelName = params["n"],
            host = params["h"],
            port = params["p"]?.toIntOrNull(),
            hostName = params["hn"],
        )
    }

    data class ParsedInvite(
        val code: String,
        val channelId: String?,
        val channelName: String?,
        val host: String? = null,
        val port: Int? = null,
        val hostName: String? = null,
    )
}
