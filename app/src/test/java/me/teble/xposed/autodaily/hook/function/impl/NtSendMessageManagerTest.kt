package me.teble.xposed.autodaily.hook.function.impl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

class NtSendMessageManagerTest {

    class FakeContact
    interface FakeCallback {
        fun onResult(code: Int, msg: String)
    }

    interface FakeMsgService {
        fun getUnreadCount(chatType: Int): Long
        fun generateMsgUniqueId(chatType: Int): Long
        fun sendMsg(
            msgId: Long,
            peer: FakeContact,
            msgElements: ArrayList<Any>,
            msgAttrs: HashMap<Int, Any>,
            cb: FakeCallback?,
        )
    }

    interface BoxedLegacyMsgService {
        fun getMsgUniqueId(): Long?
    }

    interface ObfuscatedMsgService {
        fun a(chatType: Int): Long?
    }

    interface EmptyService {
        fun ping(): String
    }

    @Test
    fun `finds generateMsgUniqueId and sendMsg declared on interface proxy`() {
        var sentArgs: Array<out Any?>? = null
        val proxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeMsgService::class.java),
        ) { _, method, args ->
            when (method.name) {
                "generateMsgUniqueId" -> 42L + (args?.get(0) as Int)
                "getUnreadCount" -> 999L
                "sendMsg" -> {
                    sentArgs = args
                    (args?.get(4) as? FakeCallback)?.onResult(0, "ok")
                    null
                }
                else -> null
            }
        }

        val idMethod = findMsgUniqueIdMethod(proxy.javaClass)
        assertNotNull(idMethod)
        assertEquals("generateMsgUniqueId", idMethod!!.name)
        assertEquals(43L, (idMethod.invoke(proxy, 1) as Number).toLong())

        val sendMethod = findSendMsgMethod(
            proxy.javaClass,
            FakeContact::class.java,
            FakeCallback::class.java,
        )
        assertNotNull(sendMethod)
        assertEquals("sendMsg", sendMethod!!.name)

        var cbCode = -1
        val contact = FakeContact()
        val elements = arrayListOf<Any>("hello")
        val attrs = hashMapOf<Int, Any>()
        sendMethod.invoke(
            proxy,
            43L,
            contact,
            elements,
            attrs,
            object : FakeCallback {
                override fun onResult(code: Int, msg: String) {
                    cbCode = code
                }
            },
        )
        assertEquals(0, cbCode)
        assertEquals(43L, sentArgs!![0])
        assertEquals(contact, sentArgs!![1])
    }

    @Test
    fun `falls back to zero-arg boxed getMsgUniqueId and obfuscated single-arg methods`() {
        val legacyProxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(BoxedLegacyMsgService::class.java),
        ) { _, method, _ ->
            if (method.name == "getMsgUniqueId") 1234L else null
        }
        val legacyMethod = findMsgUniqueIdMethod(legacyProxy.javaClass)
        assertNotNull(legacyMethod)
        assertEquals("getMsgUniqueId", legacyMethod!!.name)
        assertEquals(1234L, (legacyMethod.invoke(legacyProxy) as Number).toLong())

        val obfProxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(ObfuscatedMsgService::class.java),
        ) { _, method, args ->
            if (method.name == "a") 77L + (args?.get(0) as Int) else null
        }
        val obfMethod = findMsgUniqueIdMethod(obfProxy.javaClass)
        assertNotNull(obfMethod)
        assertEquals("a", obfMethod!!.name)
        assertEquals(79L, (obfMethod.invoke(obfProxy, 2) as Number).toLong())
    }

    @Test
    fun `returns null when service has no matching methods`() {
        val emptyProxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(EmptyService::class.java),
        ) { _, _, _ -> "pong" }
        assertNull(findMsgUniqueIdMethod(emptyProxy.javaClass))
        assertNull(
            findSendMsgMethod(
                emptyProxy.javaClass,
                FakeContact::class.java,
                FakeCallback::class.java,
            )
        )
    }
}
