package me.teble.xposed.autodaily.hook.function.impl

import cn.hutool.core.date.DateUtil
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.bridge.MobileQQServiceBridge
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.inject.servlets.FavoriteServlet
import me.teble.xposed.autodaily.hook.utils.OidbUtil
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil.currentUin
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.task.model.VoterInfo
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TimeUtil
import me.teble.xposed.autodaily.utils.fieldValue
import java.util.Date

open class FavoriteManager : BaseFunction(
    TAG = "FavoriteManager"
) {

    override fun init() = Unit

    private fun favoriteRequest(targetUin: Long, count: Int): ToServiceMsg {
        return OidbUtil.createToServiceMsg("VisitorSvc.ReqFavorite").apply {
            timeout = 1000L
            extraData.putLong("selfUin", currentUin)
            extraData.putLong("targetUin", targetUin)
            extraData.putByteArray("vCookies", null)
            extraData.putInt("favoriteSource", 66) // 好友1 陌生人66
            extraData.putInt("iCount", count)
            extraData.putInt("from", 0)
        }
    }

    open fun syncFavorite(targetUin: Long, count: Int = 20): Boolean {
        LogUtil.i("favorite -> $targetUin, count: $count")
        val request = favoriteRequest(targetUin, count)
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, FavoriteServlet::class.java, 10_000L, usePb = false)
            ?: throw TaskTimeoutException("点赞 $targetUin $count 次 超时")
        return response.isSuccess
    }

    private fun voterListRequest(page: Int, pageSize: Int): ToServiceMsg {
        return OidbUtil.createToServiceMsg("VisitorSvc.ReqGetVoterList").apply {
            timeout = 10000L
            extraData.putLong("selfUin", currentUin)
            extraData.putLong("targetUin", currentUin)
            extraData.putLong("nextMid", (page - 1L) * pageSize)
            extraData.putInt("pageSize", pageSize)
        }
    }

    open fun syncGetVoterList(page: Int, pageSize: Int): List<VoterInfo>? {
        LogUtil.i("获取点赞列表 page: $page, pageSize: $pageSize")
        val request = voterListRequest(page, pageSize)
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, FavoriteServlet::class.java, 10_000L, usePb = false)
            ?: throw TaskTimeoutException("获取点赞列表 超时")
        val result = response.getAttribute("result")
        val list = result?.fieldValue("vVoterInfos") as List<*>?
        return list.orEmpty().map {
            VoterInfo(
                it!!.fieldValue("lEctID") as Long,
                it.fieldValue("lTime") as Int,
                it.fieldValue("bVoteCnt") as Short,
                it.fieldValue("bTodayVotedCnt") as Short,
                it.fieldValue("bAvailableCnt") as Short,
            )
        }
    }

    open fun getAllVoter(maxPage: Int, maxDays: Int = 2): List<VoterInfo> {
        LogUtil.i("获取前${maxPage}页的点赞列表")
        val beginTime = DateUtil.beginOfDay(Date(TimeUtil.cnTimeMillis())).time / 1000 - 24 * 60 * 60 * maxDays
        val mutableList = mutableListOf<VoterInfo>()
        for (page in 1..maxPage) {
            val voterList = syncGetVoterList(page, 30)
            LogUtil.i("page: $page, voterList -> $voterList")
            voterList?.let { list ->
                if (list.isEmpty()) {
                    return mutableList
                }
                list.forEach { info ->
                    if (info.lastTime < beginTime) {
                        return mutableList
                    }
                    mutableList.add(info)
                }
            }
        }
        return mutableList
    }
}
