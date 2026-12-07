package me.teble.xposed.autodaily.hook.function.impl

import com.tencent.mobileqq.pb.MessageMicro
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.bridge.MobileQQServiceBridge
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.inject.servlets.LevelTaskServlet
import me.teble.xposed.autodaily.hook.oidb.cmd.oidb_0x9379
import me.teble.xposed.autodaily.hook.oidb.cmd.oidb_0x9de7
import me.teble.xposed.autodaily.hook.oidb.cmd.oidb_0x9e99
import me.teble.xposed.autodaily.hook.oidb.cmd.oidb_0x9e9a
import me.teble.xposed.autodaily.hook.oidb.protocol.FarmTaskProtocol.FastLoginReq
import me.teble.xposed.autodaily.hook.oidb.protocol.FarmTaskProtocol.FastLoginRsp
import me.teble.xposed.autodaily.hook.oidb.protocol.FriendFeedProtocol.CookieEntry
import me.teble.xposed.autodaily.hook.oidb.protocol.FriendFeedProtocol.FeedListRsp
import me.teble.xposed.autodaily.hook.oidb.protocol.FriendFeedProtocol.GetFriendFeedsReq
import me.teble.xposed.autodaily.hook.oidb.protocol.FriendFeedProtocol.UnionId
import me.teble.xposed.autodaily.hook.oidb.protocol.FriendFeedProtocol.VisitRecord
import me.teble.xposed.autodaily.hook.oidb.protocol.FriendFeedProtocol.VisitReq
import me.teble.xposed.autodaily.hook.oidb.protocol.MiniGameProtocol
import me.teble.xposed.autodaily.hook.oidb.protocol.QWebProtocol
import me.teble.xposed.autodaily.hook.oidb.protocol.QWebProtocol.QWebReq
import me.teble.xposed.autodaily.hook.oidb.protocol.QWebProtocol.QWebRsp
import me.teble.xposed.autodaily.hook.oidb.protocol.QZonePublishProtocol
import me.teble.xposed.autodaily.hook.oidb.protocol.QZonePublishProtocol.PublishFeedReq
import me.teble.xposed.autodaily.hook.oidb.protocol.QZonePublishProtocol.RichMsg
import me.teble.xposed.autodaily.hook.utils.FarmGateUtil
import me.teble.xposed.autodaily.hook.utils.OidbUtil
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.hook.utils.ServletUtil
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.LogUtil
import org.json.JSONArray
import org.json.JSONObject

open class LevelTaskManager : BaseFunction(
    TAG = "LevelTaskManager"
) {
    override fun init() = Unit

    private fun syncRequest(request: ToServiceMsg, taskName: String, timeoutMs: Long = 10_000L): FromServiceMsg {
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, LevelTaskServlet::class.java, timeoutMs)
            ?: throw TaskTimeoutException("$taskName: 超时")
        return response
    }

    private fun syncPkgReq(cmdString: String, reqBody: ByteArray, respBody: MessageMicro<*>?, taskName: String): Boolean {
        val request = OidbUtil.makePkg(cmdString, reqBody)
        val response = syncRequest(request, taskName)
        return OidbUtil.parsePkg(response, respBody) == 1000
    }

    private fun syncOidbPkgReq(cmdString: String, cmdFlag: Int, serviceType: Int, reqBody: ByteArray, respBody: MessageMicro<*>?, taskName: String): Boolean {
        val request = OidbUtil.makeOIDBPkg(cmdString, cmdFlag, serviceType, reqBody)
        val response = syncRequest(request, taskName)
        return OidbUtil.parseOIDBPkg(response, response.wupBuffer, respBody) == 0
    }

    private fun syncJsapiReq(cmdString: String, reqJson: JSONObject, taskName: String): JSONObject {
        val respBody = oidb_0x9de7.RspBody()
        val success = syncPkgReq(
            cmdString,
            oidb_0x9de7.ReqBody().apply { json.set(reqJson.toString()) }.toByteArray(),
            respBody,
            taskName
        )
        if (!success || !respBody.ret.has() || respBody.ret.get() != 0) {
            throw RuntimeException("$taskName: 异常 ret=${respBody.ret.get()}")
        }
        return JSONObject(respBody.json.get())
    }

    // 2024年10月15日0点起 参与盲盒签并成功发布至空间
    open fun syncCompleteBlindBox1015(
        text: String = "盲盒签到"
    ): Boolean {
        val currentUin = QApplicationUtil.currentUin.toString()
        val now = System.currentTimeMillis()
        val clientKey = "${currentUin}_${now * 1000}"
        val respBody = QWebRsp()
        return syncPkgReq(
            "QzoneV4Service.trpc.qzone.feeds_writer.FeedsWriter.PublishFeed",
            QWebReq().apply {
                mergeFrom(ServletUtil.encodeReq(-1, PublishFeedReq().apply {
                    feed.apply {
                        setHasFlag(true)
                        cell_common.apply {
                            setHasFlag(true)
                            app_id.set(0)
                            sub_id.set(0)
                            time.set(now / 1000)
                            client_key.set(clientKey)
                            feed_type.set(1)
                            feed_sub_type.set(1)
                            union_id.apply {
                                setHasFlag(true)
                                uf_key.set(clientKey)
                                ugc_id.set(clientKey)
                                feed_id.set(clientKey)
                            }
                            feed_biz_type.set(0)
                            feature_flag.set(0)
                            operate_mask.set(0)
                            update_time.set(0L)
                            disappear_time.set(0L)
                        }
                        cell_user_info.apply {
                            setHasFlag(true)
                            user.apply {
                                setHasFlag(true)
                                uin.set(currentUin)
                            }
                        }
                        cell_summary.apply {
                            setHasFlag(true)
                            summary.add(RichMsg().apply {
                                type.set(0)
                                content.set(text)
                            })
                            has_more.set(false)
                        }
                        cell_right.apply {
                            setHasFlag(true)
                            desc.set("仅自己可见")
                            icon.set("lock")
                            right.apply {
                                setHasFlag(true)
                                type.add(5)
                            }
                        }
                    }
                    ext_info.apply {
                        setHasFlag(true)
                        map_info.add(QZonePublishProtocol.Entry().apply {
                            key.set("third_party_appid")
                            value.set("qzevent_36")
                        })
                    }
                }.toByteArray()))
                Extinfo.add(QWebProtocol.Entry().apply {
                    key.set("fc-appid")
                    value.set("101")
                })
            }.toByteArray(),
            respBody,
            "参与盲盒签并成功发布至空间"
        ) && respBody.retCode.get() == 0L
    }

    private fun syncFriendFeedReq(cmdString: String, reqBody: MessageMicro<*>, respBody: MessageMicro<*>? = null) {
        val request = OidbUtil.makePkg(
            cmdString,
            QWebReq().apply {
                mergeFrom(ServletUtil.encodeReq(-1L, reqBody.toByteArray()))
                Extinfo.add(QWebProtocol.Entry().apply {
                    key.set("fc-appid")
                    value.set("101")
                })
            }.toByteArray()
        ).apply {
            attributes["attr_key_nt_kernel_flag"] = 32
        }
        val response = syncRequest(request, "浏览好友动态")
        if (response.resultCode != 1000) throw RuntimeException("浏览好友动态: $cmdString, resultCode=${response.resultCode}")
        val result = QWebRsp().apply { mergeFrom(response.wupBuffer) }
        if (result.retCode.get() != 0L) throw RuntimeException("浏览好友动态: $cmdString, retCode=${result.retCode.get()}")
        respBody?.mergeFrom(result.busiBuff.get().toByteArray())
    }

    // 2024年11月20日0点起 浏览十条空间好友动态
    open fun syncCompleteFriendFeed1120(): Boolean {
        val account = QApplicationUtil.requireAccount()
        return QApplicationUtil.withAccount(account) {
            val result = FeedListRsp()
            syncFriendFeedReq(
                "QzoneV4Service.trpc.qzone.feeds_reader.FeedsReader.GetFriendFeeds",
                GetFriendFeedsReq().apply {
                    haveRecommendFeed.set(true)
                    feedsMod.set(2)
                    splitMod.set(0)
                    directType.set(1)
                }, result
            )
            val seen = HashSet<String>()
            val selected = result.feeds.get().mapIndexedNotNull { position, envelope ->
                val feed = envelope.feed
                val id = feed.common.unionId.get()
                val key = UnionId().apply { mergeFrom(id.toByteArray()) }.key.get()
                val feedCookies = feed.report.cookies.get().associate { it.key.get() to it.value.get() }
                if (key.isBlank() || feedCookies.isEmpty() || feedCookies.containsKey(49) || !seen.add(key)) null
                else VisitRecord().apply {
                    unionId.set(id)
                    transfer.set(feed.transfer.get())
                    eventType.set(3)
                    pageType.set(3)
                    this.position.set(position)
                    feedCookies.forEach { (key, value) ->
                        this.cookies.add(CookieEntry().apply {
                            this.key.set(key)
                            this.value.set(value)
                        })
                    }
                }
            }.take(10)
            if (selected.isEmpty()) throw RuntimeException("浏览好友动态: 列表没有可用于上报的数据")
            val now = System.currentTimeMillis() / 1000
            syncFriendFeedReq(
                "QzoneV4Service.trpc.qzone.client_report.VisitReporter.ReportVisit",
                VisitReq().apply {
                    selected.forEach { item ->
                        item.time.set(now)
                        records.add(item)
                    }
                }
            )
            true
        }
    }

    private fun syncMiniGameTiming(appId: String, hostScene: String): Boolean {
        val respBody = QWebRsp()
        return syncPkgReq(
            "miniapp.trpc.wxgame.user_grow_guard.UserGrowGuard.JudgeTiming",
            ServletUtil.encodeReq(-1L, MiniGameProtocol.JudgeTimingReq().apply {
                appid.set(appId)
                host_scene.set(hostScene)
                fact_type.set(13)
                duration.set(16)
                total_time.set(16)
                ext_info.setHasFlag(true)
            }.toByteArray()),
            respBody,
            "体验任一款小游戏15s 上报计时"
        ) && respBody.retCode.get() == 0L
    }

    // 2026年03月27日0点起 体验任一款小游戏15s
    open fun syncCompleteMiniGame0327(): Boolean {
        val respJson = syncJsapiReq(
            "MQUpdateSvc_com_qq_gamecenter.web.OidbSvcTrpcJsapiTcp.0x94b9_3",
            JSONObject().apply {
                put("source_info", JSONObject().apply {
                    put("source_name", "qqlevel_task")
                    put("source_ext", "")
                })
                put("jump_from", "qqlevel_task")
            },
            "获取小游戏列表"
        )
        val modules = respJson.getJSONArray("modules")
        LogUtil.d("modules: ${modules.length()}")
        for (moduleIndex in 0 until modules.length()) {
            val module = modules.getJSONObject(moduleIndex)
            if (module.optInt("module_type") != 12) continue // 今日精选
            val infos = module.getJSONObject("app_list").getJSONArray("app_infos")
            LogUtil.d("infos: ${infos.length()}")
            for (position in 0 until infos.length()) {
                val info = infos.getJSONObject(position)
                LogUtil.d("info: $info")
                val appId = info.getJSONObject("app_info").getJSONObject("app_info").getString("id")
                val hostScene = info.getString("host_scene")
                LogUtil.i("appId: $appId, hostScene: $hostScene")
                return syncMiniGameTiming(appId, hostScene)
            }
        }
        return false
    }

    // 2026年03月27日0点起 登录QQ经典农场
    open fun syncCompleteFarm0327(): Boolean {
        val respBody = FastLoginRsp()
        return syncOidbPkgReq(
            "OidbSvcTrpcTcp.0x94b9_33", 0x94b9, 33,
            FastLoginReq().apply {
                appid.set("1112386029")
            }.toByteArray(),
            respBody,
            "获取农场登录码"
        ) && FarmGateUtil.syncLogin(respBody.js_code.get())
    }

    // 2026年07月20日0点起 创建小游戏擂台并取得成绩
    open fun syncCompleteArena0720(): Boolean {
        val appId = "wx3986ff94accd31a9" // 一找一个准
        syncJsapiReq(
            "MQUpdateSvc_com_qq_gamecenter.web.OidbSvcTrpcJsapiTcp.0x94b9_104",
            JSONObject().apply {
                put("appids", JSONArray().apply {
                    put(appId)
                })
            },
            "发起小游戏授权"
        )
        syncJsapiReq(
            "MQUpdateSvc_com_qq_gamecenter.web.OidbSvcTrpcJsapiTcp.0x94b9_96",
            JSONObject().apply {
                put("appid", appId)
                put("source", 1)
                put("from", "qqlevel_task")
            },
            "创建小游戏擂台"
        )
        return true
    }

    // 2026年07月20日0点起 完成视频任务获得加速时长
    open fun syncCompleteVideo0720(): Boolean {
        return syncOidbPkgReq(
            "OidbSvcTrpcTcp.0x9379_0", 0x9379, 0,
            oidb_0x9379.ReqBody().apply {
                taskType.set(1)
            }.toByteArray(),
            oidb_0x9379.RspBody(),
            "完成视频任务获得加速时长"
        )
    }

    // 2026年07月30日0点起 看10秒漫剧
    open fun syncCompleteVideo0730(): Boolean {
        return syncOidbPkgReq(
            "OidbSvcTrpcTcp.0x9d3c_0", 0x9d3c, 0,
            byteArrayOf(),
            null,
            "看10秒漫剧"
        )
    }

    // 2026年09月16日0点起 去看免费小说
    open fun syncCompleteRead0916(): Boolean {
        syncJsapiReq(
            "MQUpdateSvc_com_qq_vip.web.OidbSvcTrpcJsapiTcp.0x9de7_0",
            JSONObject(),
            "去看免费小说"
        )
        return true
    }

    // 2026年11月17日12点起 QQ会员连续签到奖励
    open fun syncSignIn1117() {
        val respBody1 = oidb_0x9e99.RspBody()
        syncOidbPkgReq(
            "OidbSvcTrpcTcp.0x9e99_0", 0x9e99, 0,
            oidb_0x9e99.ReqBody().apply {
                scene.set(1)
            }.toByteArray(),
            respBody1,
            "QQ会员连续签到奖励"
        )
        when (val status = respBody1.status.get()) {
            0 -> Unit
            1 -> {
                LogUtil.i("QQ会员连续签到奖励: 已签到")
                return
            }

            2 -> throw RuntimeException("QQ会员连续签到奖励: 已断签, 请手动处理")
            else -> throw RuntimeException("QQ会员连续签到奖励: 未知状态-$status")
        }

        val respBody2 = oidb_0x9e9a.RspBody()
        syncOidbPkgReq(
            "OidbSvcTrpcTcp.0x9e9a_0", 0x9e9a, 0,
            oidb_0x9e9a.ReqBody().apply {
                scene.set(1)
                action.set(0)
            }.toByteArray(),
            respBody2,
            "QQ会员连续签到奖励"
        )
        when (val result = respBody2.result.get()) {
            0 -> LogUtil.i("QQ会员连续签到奖励: 签到成功")
            1 -> LogUtil.i("QQ会员连续签到奖励: 已签到")
            2 -> throw RuntimeException("QQ会员连续签到奖励: 已断签, 请手动处理")
            else -> throw RuntimeException("QQ会员连续签到奖励: 未知结果-$result")
        }
    }
}
