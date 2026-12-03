@file:SuppressLint("UnsafeOptInUsageError")
package me.teble.xposed.autodaily.task.model

import android.annotation.SuppressLint
import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Immutable
@Serializable
data class TroopInfo(
    val name: String,
    val uin: String,
)

@Immutable
@Serializable
data class GuildInfo(
    val uin: String,
    val name: String,
)

@Immutable
@Serializable
data class IntimateSpaceInfo(
    val spaceId: String,
    val name: String,
)

@Serializable
data class VoterInfo(
    // qq
    val uin: Long,
    // 最后点赞时间戳
    val lastTime: Int,
    // 被点赞数量
    val voteCnt: Short,
    // 今日点赞对方次数
    val todayFavorite: Short,
    // 还能点赞数量
    val availableCnt: Short,
)

@Immutable
@Serializable
data class Friend(
    val uin: String,
    val nike: String,
    val remark: String?,
)

@Immutable
@Serializable
data class MiniProfile(
    val avatar: String,
    val nick: String
)

@Immutable
@Serializable
data class AppMeta(
    val versionName: String,
    val versionCode: Int,
    val updateTime: String,
    val updateLog: String?,
)

@Immutable
@Serializable
data class ConfigMeta(
    val version: Int,
    val md5: String,
    val needAppVersion: Int,
    val updateLog: String,
    val updateTime: String,
)

@Immutable
@Serializable
data class MetaInfo(
    val app: AppMeta,
    val config: ConfigMeta,
    val notice: String?,
)
