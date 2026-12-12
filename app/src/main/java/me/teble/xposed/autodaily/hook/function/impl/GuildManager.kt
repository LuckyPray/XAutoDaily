package me.teble.xposed.autodaily.hook.function.impl

import com.github.kyuubiran.ezxhelper.utils.argTypes
import com.github.kyuubiran.ezxhelper.utils.method
import com.tencent.qqnt.kernelgpro.nativeinterface.GProGuild
import com.tencent.qqnt.kernelgpro.nativeinterface.IGProGetGuildsInContactCallback
import me.teble.xposed.autodaily.hook.base.hostClassLoader
import me.teble.xposed.autodaily.hook.base.loadAs
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.function.base.FunctionInitException
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.task.model.GuildInfo
import me.teble.xposed.autodaily.utils.TaskRunControl
import me.teble.xposed.autodaily.utils.invoke
import mqq.app.api.IRuntimeService
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

open class GuildManager : BaseFunction(
    TAG = "GuildsManager"
) {
    private lateinit var sessionClass: Class<IRuntimeService>

    override fun init() {
        sessionClass = loadAs("com.tencent.mobileqq.qqguildsdk.api.IGProSession")
    }

    @Suppress("UNCHECKED_CAST")
    open fun getGuildInfoList(): List<GuildInfo>? {
        val account = QApplicationUtil.requireAccount()
        val completion = CompletableFuture<List<GProGuild>>()
        val session = account.runtime.getRuntimeService(sessionClass, "")
        val service = session?.invoke("getGuildService") ?: throw FunctionInitException("当前账号的频道服务尚未就绪")
        val callbackClass = IGProGetGuildsInContactCallback::class.java
        val callback = Proxy.newProxyInstance(hostClassLoader, arrayOf(callbackClass)) { _, method, args ->
            if (method.name == "onGetGuildsInContact") {
                val guilds = args.flatMap { (it as? List<GProGuild>).orEmpty() }
                completion.complete(guilds)
            }
            null
        }
        val getGuildsMethod = service.method("getGuildsInContact", argTypes = argTypes(callbackClass))
        val listener = account.onInvalidated { completion.cancel(false) }
        val guilds = try {
            TaskRunControl.withCancelHandler({ completion.cancel(false) }) {
                account.checkCurrent()
                getGuildsMethod.invoke(service, callback)
                try {
                    completion.get(10, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                    throw TaskTimeoutException("读取频道列表超时")
                }
            }
        } finally {
            listener.dispose()
        }
        account.checkCurrent()
        return guilds.map {
            GuildInfo(
                (it.guildId).toString(),
                it.guildInfo.guildName
            )
        }
    }
}
