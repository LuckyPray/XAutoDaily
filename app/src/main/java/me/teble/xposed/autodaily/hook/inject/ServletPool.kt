package me.teble.xposed.autodaily.hook.inject

import me.teble.xposed.autodaily.hook.inject.servlets.FavoriteServlet
import me.teble.xposed.autodaily.hook.inject.servlets.IntimateSpaceServlet
import me.teble.xposed.autodaily.hook.inject.servlets.LevelTaskServlet
import me.teble.xposed.autodaily.hook.inject.servlets.TroopClockInServlet
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.fieldValueAs
import me.teble.xposed.autodaily.utils.invoke
import mqq.app.Servlet
import mqq.app.ServletContainer
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

object ServletPool {

    private val servletArray = arrayOf<Class<out BaseServlet>>(
        FavoriteServlet::class.java,
        TroopClockInServlet::class.java,
        LevelTaskServlet::class.java,
        IntimateSpaceServlet::class.java,
    )

    private class Registration(
        val account: HostAccountSession,
        val container: ServletContainer,
        val servlet: BaseServlet,
    )

    private val registrations = ConcurrentHashMap<Class<out BaseServlet>, Registration>()

    fun injectServlet() {
        val account = QApplicationUtil.currentAccount() ?: return
        for (servletClass in servletArray) {
            getServlet(account, servletClass)
        }
    }

    /** 同一会话沿用宿主容器中的接收器，防止重复初始化替换正在等待回包的实例。 */
    internal fun <T : BaseServlet> getServlet(account: HostAccountSession, servletClass: Class<T>): T {
        val container = account.runtime.invoke("getServletContainer") as? ServletContainer
            ?: throw CancellationException("账号尚未初始化完成，请稍后重试")
        val managed = container.fieldValueAs<ConcurrentHashMap<String, Servlet>>("managedServlet")!!
        // 等待宿主运行环境时不持有登记锁；若另一线程已替换接收器，则重新核对会话。
        while (true) {
            val existing = registrations[servletClass]
            account.checkCurrent()
            synchronized(registrations) {
                if (existing === registrations[servletClass]) {
                    if (existing != null && existing.account === account
                        && existing.container === container
                        && managed[servletClass.name] === existing.servlet
                    ) {
                        return servletClass.cast(existing.servlet)!!
                    }
                    val servlet = servletClass.getDeclaredConstructor().newInstance()
                    servlet.invoke("init", account.runtime, container)
                    servlet.invoke("onCreate")
                    managed[servletClass.name] = servlet
                    registrations[servletClass] = Registration(account, container, servlet)
                    LogUtil.i("已绑定任务回调：${servletClass.simpleName}，实例 ${System.identityHashCode(servlet)}")
                    return servlet
                }
            }
        }
    }

}
