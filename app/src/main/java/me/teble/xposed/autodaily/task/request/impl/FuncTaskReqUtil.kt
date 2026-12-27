package me.teble.xposed.autodaily.task.request.impl

import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.favoriteManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.groupSignInManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.intimateSpaceManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.levelTaskManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.publicAccountManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.sendMessageManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.yunDongStepsManager
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.request.ITaskReqUtil
import me.teble.xposed.autodaily.task.request.model.TaskRequest
import me.teble.xposed.autodaily.task.request.model.TaskResponse
import me.teble.xposed.autodaily.task.util.EnvFormatUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.toJsonString
import java.lang.Integer.min

object FuncTaskReqUtil : ITaskReqUtil {

    override fun create(task: Task, env: MutableMap<String, Any>): List<TaskRequest> {
        val evalUrls = EnvFormatUtil.formatList(task.reqUrl, task.domain, env)
        return buildList {
            LogUtil.d("urls -> ${evalUrls.toJsonString()}")
            addAll(evalUrls.map { TaskRequest(it, null, null, null, null) })
        }
    }

    override fun executor(taskRequest: TaskRequest): TaskResponse {
        val url = taskRequest.url
        val paramMap = splitParam(url)
        LogUtil.d("paramMap -> $paramMap")
        LogUtil.d("--------$url-------")
        var message = ""
        var resultCode = 200
        when {
            url.startsWith("xa://FavoriteManager/favoriteAllVoter") -> {
                LogUtil.d("--------favoriteAllVoter-------")
                val maxPage = paramMap["maxPage"]!!.toInt()
                val maxDays = paramMap["maxDays"]!!.toInt()
                LogUtil.d("maxPage: $maxPage, maxDays: $maxDays")
                val res = favoriteManager.getAllVoter(maxPage, maxDays)
                LogUtil.d("满足要求点赞列表人数: ${res.size}")
                var favoriteCnt = 0
                res.forEach {
                    LogUtil.d(it.toString())
                    val cnt = it.availableCnt
                    val uin = it.uin
                    if (it.availableCnt > 0) {
                        Thread.sleep(1000)
                        if (favoriteManager.syncFavorite(uin, min(cnt.toInt(), 20))) {
                            favoriteCnt++
                        }
                    }
                }
                message = "点赞成功: ${favoriteCnt}个, 失败: ${res.size - favoriteCnt}个"
            }
            url.startsWith("xa://FavoriteManager/favorite") -> {
                val uin = paramMap["uin"]!!.toLong()
                if (!favoriteManager.syncFavorite(uin, 20)) {
                    message = "执行失败"
                    resultCode = -1
                }
            }
            url.startsWith("xa://SendMessageManager/sendMessage/friend") -> {
                val uin = paramMap["uin"]!!
                val data = paramMap["msg"]!!
                sendMessageManager.sendTextMessage(uin, data, false)
            }
            url.startsWith("xa://SendMessageManager/sendMessage/group") -> {
                val uin = paramMap["uin"]!!
                val data = paramMap["msg"]!!
                sendMessageManager.sendTextMessage(uin, data, true)
            }
            url.startsWith("xa://GroupSignInManager/signIn") -> {
                val groupUin = paramMap["uin"]!!
                if (!groupSignInManager.syncSignIn(groupUin)) {
                    message = "执行失败"
                    resultCode = -1
                }
            }
            url.startsWith("xa://PublicAccountManager/vipPublicAccountSignIn") -> {
                publicAccountManager.vipPublicAccountSignIn()
            }
            url.startsWith("xa://YunDongStepsManager/reportSteps") -> {
                val steps = paramMap["steps"]!!.toInt()
                yunDongStepsManager.reportSteps(steps)
            }
            url.startsWith("xa://IntimateSpaceManager/syncIntimateSignIn") -> {
                val spaceId = paramMap["spaceId"]!!
                intimateSpaceManager.syncIntimateSignIn(spaceId)
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteBlindBox1015") -> {
                levelTaskManager.syncCompleteBlindBox1015()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteFriendFeed1120") -> {
                levelTaskManager.syncCompleteFriendFeed1120()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteMiniGame0327") -> {
                levelTaskManager.syncCompleteMiniGame0327()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteFarm0327") -> {
                levelTaskManager.syncCompleteFarm0327()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteArena0720") -> {
                levelTaskManager.syncCompleteArena0720()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteVideo0720") -> {
                levelTaskManager.syncCompleteVideo0720()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteVideo0730") -> {
                levelTaskManager.syncCompleteVideo0730()
            }
            url.startsWith("xa://LevelTaskManager/syncCompleteRead0916") -> {
                levelTaskManager.syncCompleteRead0916()
            }
            url.startsWith("xa://LevelTaskManager/syncSignIn1117") -> {
                levelTaskManager.syncSignIn1117()
            }
            else -> return TaskResponse(null, "不支持的功能", 500)
        }
        return TaskResponse(null, if (message.isNotEmpty()) "执行成功" else message, resultCode)
    }

    private fun splitParam(url: String): Map<String, String> {
        return mutableMapOf<String, String>().apply {
            if (url.indexOf('?') == -1) {
                return@apply
            }
            val query = url.split("?").last()
            query.split("&").forEach {
                val arr = it.split("=")
                put(arr[0], arr[1])
            }
        }
    }
}
