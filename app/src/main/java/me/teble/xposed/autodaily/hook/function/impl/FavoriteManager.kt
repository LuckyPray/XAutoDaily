package me.teble.xposed.autodaily.hook.function.impl

import cn.hutool.core.date.DateUtil
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.bridge.MobileQQServiceBridge
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.inject.servlets.FavoriteServlet
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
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
        return ToServiceMsg(
            "mobileqq.service", "$currentUin", "VisitorSvc.ReqFavorite"
        ).apply {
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
        LogUtil.i("favorite -> $targetUin count: $count")
        val service = MobileQQServiceBridge.resolve(QApplicationUtil.requireAccount())
        val response = service.awaitResponse(favoriteRequest(targetUin, count), FavoriteServlet::class.java, 10_000L, usePb = false)
            ?: throw TaskTimeoutException("执行点赞 $targetUin count: $count 超时")
        return response.isSuccess
    }

    open fun syncGetVoterList(page: Int, pageSize: Int): List<VoterInfo>? {
        LogUtil.i("正在获取点赞列表 page: $page, pageSize: $pageSize")
        val service = MobileQQServiceBridge.resolve(QApplicationUtil.requireAccount())
        val request = voterListRequest(page, pageSize)
        val response = service.awaitResponse(request, FavoriteServlet::class.java, 10_000L, usePb = false)
            ?: throw TaskTimeoutException("获取点赞列表超时")
        service.decodeResp(request, response)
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
        LogUtil.i("正在获取前${maxPage}页的点赞列表")
        val beginTime = DateUtil.beginOfDay(Date(TimeUtil.cnTimeMillis())).time / 1000 - 24 * 60 * 60 * maxDays
        val mutableList = mutableListOf<VoterInfo>()
        for (i in 1..maxPage) {
            val list = syncGetVoterList(i, 30)
            LogUtil.i("i: $i, list -> $list")
            list?.let {
                if (it.isEmpty()) {
                    return mutableList
                }
                it.forEach {
                    if (it.lastTime < beginTime) {
                        return mutableList
                    }
                    mutableList.add(it)
                }
            }
        }
        return mutableList
    }

    private fun voterListRequest(page: Int, pageSize: Int): ToServiceMsg {
        return ToServiceMsg(
            "mobileqq.service", "$currentUin", "VisitorSvc.ReqGetVoterList"
        ).apply {
            timeout = 10000L
            extraData.putLong("selfUin", currentUin)
            extraData.putLong("targetUin", currentUin)
            extraData.putLong("nextMid", (page - 1L) * pageSize)
            extraData.putInt("pageSize", pageSize)
        }
    }
}
