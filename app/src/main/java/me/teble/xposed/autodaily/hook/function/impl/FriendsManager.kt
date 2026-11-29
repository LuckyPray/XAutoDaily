package me.teble.xposed.autodaily.hook.function.impl

import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.function.base.FunctionInitException
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.task.model.Friend
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.field
import me.teble.xposed.autodaily.utils.fieldValue
import me.teble.xposed.autodaily.utils.getMethods
import mqq.manager.Manager
import java.lang.reflect.Modifier
import java.util.*
import java.util.concurrent.ConcurrentHashMap

open class FriendsManager : BaseFunction(
    TAG = "FriendsManager"
) {

    private lateinit var cFriends: Class<*>

    override fun init() {
        cFriends = load("Lcom/tencent/mobileqq/data/Friends;")
            ?: load("Lcom/tencent/qqnt/ntrelation/friendsinfo/bean/NTFriendSimpleInfo;")
            ?: throw RuntimeException("类加载失败 -> Friends")
    }

    private fun currentFriendsManager(): Manager {
        val runtime = QApplicationUtil.appRuntime
        load("Lcom/tencent/mobileqq/app/QQManagerFactory;")?.let {
            return runtime.getManager(it.fieldValue("FRIENDS_MANAGER") as Int)
        }
        for (id in 50..51) {
            val manager = runtime.getManager(id)
            if (checkFriendsObj(manager)) return manager
        }
        throw FunctionInitException("获取好友列表出错, 类型不符 -> Lcom/tencent/mobileqq/data/Friends;")
    }

    open fun getFriends(): List<Friend>? {
        val friendsManager = currentFriendsManager()
        val friends = getFriendsMap(friendsManager)?.flatMap { it.value as ArrayList<*> }
            ?: getFriendsList(friendsManager)
        val fNike = cFriends.field("name") ?: cFriends.field("nick")!!
        val fRemarke = cFriends.field("remark")!!
        val fUin = cFriends.field("uin")!!
        return friends.map {
            Friend(
                fUin.get(it) as String,
                fNike.get(it) as String,
                fRemarke.get(it) as String?
            )
        }
    }

    private fun checkFriendsObj(manager: Any?): Boolean {
        if (manager == null) return false
        try {
            val map = getFriendsMap(manager)!!
            map.entries.forEach {
                val arr = it.value as ArrayList<*>
                arr.forEach {
                    it?.let {
                        return it::class.java == cFriends
                    }
                }
            }
        } catch (e: Exception) {
            // 找不到好友map
        }
        return checkFriendsArray(manager)
    }

    // List<好友>
    private fun getFriendsList(manager: Any): ArrayList<*> {
        manager.getMethods().forEach {
            if (Modifier.isPublic(it.modifiers)
                && it.returnType == ArrayList::class.java
                && it.parameterTypes.isEmpty()
            ) {
                return it.invoke(manager) as ArrayList<*>
            }
        }
        LogUtil.d("getFriendsList failed")
        return arrayListOf<Any>()
    }

    // 高版本qq判断方式
    // Map<分组名, List<好友>>
    private fun getFriendsMap(manager: Any): ConcurrentHashMap<*, *>? {
        manager.getMethods().forEach {
            if (Modifier.isPrivate(it.modifiers)
                && it.returnType == ConcurrentHashMap::class.java
            ) {
                it.isAccessible = true
                LogUtil.d("好友分组管理: $it")
                return it.invoke(manager, true) as ConcurrentHashMap<*, *>
            }
        }
        LogUtil.d("try getFriendsMap failed")
        return null
    }

    // 低版本QQ判断方式
    // ArrayList<好友>
    private fun checkFriendsArray(manager: Any): Boolean {
        manager.getMethods().forEach {
            if (Modifier.isPublic(it.modifiers)
                && it.returnType == ArrayList::class.java
                && it.parameterTypes.isEmpty()
            ) {
                val arr = it.invoke(manager) as ArrayList<*>
                if (arr.isNotEmpty() && arr[0]::class.java == cFriends) {
                    return true
                }
            }
        }
        return false
    }

}
