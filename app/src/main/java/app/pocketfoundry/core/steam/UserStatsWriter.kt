package app.pocketfoundry.core.steam

import `in`.dragonbra.javasteam.base.ClientMsgProtobuf
import `in`.dragonbra.javasteam.base.IPacketMsg
import `in`.dragonbra.javasteam.enums.EMsg
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientStoreUserStats2
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientStoreUserStatsResponse
import `in`.dragonbra.javasteam.steam.handlers.ClientMsgHandler
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackMsg
import `in`.dragonbra.javasteam.types.AsyncJobSingle
import `in`.dragonbra.javasteam.types.SteamID

/** Response to [UserStatsWriter.storeUserStats]. */
class StoreUserStatsCallback(packetMsg: IPacketMsg) : CallbackMsg() {
    val result: EResult
    val statsOutOfDate: Boolean
    val failedValidation: List<Int>

    init {
        val msg = ClientMsgProtobuf<CMsgClientStoreUserStatsResponse.Builder>(
            CMsgClientStoreUserStatsResponse::class.java,
            packetMsg
        )
        val body = msg.body
        jobID = msg.targetJobID
        result = EResult.from(body.eresult) ?: EResult.Fail
        statsOutOfDate = body.statsOutOfDate
        failedValidation = body.statsFailedValidationList.map { it.statId }
    }
}

/** JavaSteam's SteamUserStats reads stats/achievements; this adds the store call without patching the submodule. */
class UserStatsWriter : ClientMsgHandler() {
    fun storeUserStats(
        appId: Int,
        steamId: SteamID,
        crcStats: Int,
        stats: List<Pair<Int, Int>>,
    ): AsyncJobSingle<StoreUserStatsCallback> {
        val msg = ClientMsgProtobuf<CMsgClientStoreUserStats2.Builder>(
            CMsgClientStoreUserStats2::class.java,
            EMsg.ClientStoreUserStats2
        ).apply {
            sourceJobID = client.getNextJobID()
            val id = steamId.convertToUInt64()
            body.gameId = appId.toLong()
            body.settorSteamId = id
            body.setteeSteamId = id
            body.crcStats = crcStats
            body.explicitReset = false
            for ((statId, statValue) in stats) {
                body.addStats(
                    CMsgClientStoreUserStats2.Stats.newBuilder()
                        .setStatId(statId)
                        .setStatValue(statValue)
                )
            }
        }
        val job = AsyncJobSingle<StoreUserStatsCallback>(client, msg.sourceJobID)
        client.send(msg)
        return job
    }

    override fun handleMsg(packetMsg: IPacketMsg) {
        if (packetMsg.msgType == EMsg.ClientStoreUserStatsResponse) {
            client.postCallback(StoreUserStatsCallback(packetMsg))
        }
    }
}
