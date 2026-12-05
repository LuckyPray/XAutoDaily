package me.teble.xposed.autodaily.hook.utils

import android.os.Build
import com.tencent.mobileqq.pb.ByteStringMicro
import me.teble.xposed.autodaily.hook.oidb.protocol.FarmTaskProtocol.GateMessage
import me.teble.xposed.autodaily.hook.oidb.protocol.FarmTaskProtocol.PlayerLoginReq
import me.teble.xposed.autodaily.hook.oidb.protocol.FarmTaskProtocol.PlayerLoginRsp
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.TaskRunControl
import me.teble.xposed.autodaily.utils.client
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal object FarmGateUtil {

    private const val CLIENT_VERSION = "1.17.1.14_20261117"
    private const val USER_SERVICE = "gamepb.userpb.UserService"
    private const val LOGIN_METHOD = "PlayerLogin"

    private data class Event(
        val opened: Boolean = false,
        val reply: GateMessage? = null,
        val failure: Exception? = null
    )

    private object FarmGateCipher {
        private val sbox = ("" +
                "637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0" +
                "b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b275" +
                "09832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cf" +
                "d0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2" +
                "cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdb" +
                "e0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08" +
                "ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9e" +
                "e1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16"
                ).chunked(2).map { it.toInt(16) }

        fun encrypt(plain: ByteArray): ByteArray {
            var state = 1871261153
            return ByteArray(plain.size) { index ->
                state = state * 1103515245 + 12345
                val value = sbox[plain[index].toInt() and 255]
                val rotated = (value shl 3) or (value ushr 5)
                (((rotated + 7) xor (index and 15) xor (state ushr 16)) * 9).toByte()
            }
        }
    }

    private fun gatewayToken(): String {
        val random = SecureRandom()
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return buildString {
            repeat(64 + random.nextInt(64)) {
                append(alphabet[random.nextInt(alphabet.length)])
            }
            append('=')
        }
    }

    private fun loginRequest() = PlayerLoginReq().apply {
        sharerId.set(0L)
        sharerOpenId.set("")
        deviceInfo.apply {
            setHasFlag(true)
            clientVersion.set(CLIENT_VERSION)
            sysSoftware.set("Android ${Build.VERSION.RELEASE}")
            network.set("unknown")
            cpu.set(Build.HARDWARE)
            memory.set(12_288L)
            deviceId.set("")
        }
        shareCfgId.set(0L)
        sceneId.set("2016")
        reportData.apply {
            setHasFlag(true)
            callback.set("")
            cdExtendInfo.set("")
            clickId.set("")
            clueToken.set("")
            minigameChannel.set("other-qq")
            minigamePlatid.set(1)
            reqId.set("")
            trackid.set("")
        }
        shareKey.set("")
        gameSceneId.set(1)
    }

    fun syncLogin(code: String): Boolean {
        if (code.isBlank()) throw RuntimeException("农场登录码为空")
        TaskRunControl.ensureActive()
        val events = LinkedBlockingQueue<Event>(32)
        val url = "https://gate-obt.nqf.qq.com/prod/ws".toHttpUrl().newBuilder()
            .addQueryParameter("os", "Android")
            .addQueryParameter("ver", CLIENT_VERSION)
            .addQueryParameter("code", code)
            .addQueryParameter("platform", "qq")
            .build()
        val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                events.offer(Event(opened = true))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    if (bytes.size > 1_048_576) throw RuntimeException("WSS响应超过大小限制")
                    val message = GateMessage().apply { mergeFrom(bytes.toByteArray()) }
                    val meta = message.meta
                    if (meta.serviceName.get() == USER_SERVICE && meta.methodName.get() == LOGIN_METHOD &&
                        meta.messageType.get() == 2 && meta.clientSeq.get() == 1L
                    ) events.offer(Event(reply = message))
                } catch (_: Exception) {
                    events.offer(Event(failure = RuntimeException("WSS收到无法解析的PB消息")))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val failure = if (response != null) {
                    RuntimeException("WSS握手失败：HTTP=${response.code}")
                } else {
                    SocketException("WSS连接失败：${t.javaClass.simpleName}")
                }
                events.offer(Event(failure = failure))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
                events.offer(Event(failure = SocketException("WSS连接关闭：code=$code")))
            }
        })
        try {
            TaskRunControl.withCancelHandler(socket::cancel) {
                fun awaitEvent(stage: String): Event {
                    TaskRunControl.ensureActive()
                    val event = events.poll(10, TimeUnit.SECONDS)
                        ?: throw TaskTimeoutException("WSS${stage}超时")
                    TaskRunControl.ensureActive()
                    event.failure?.let { throw it }
                    return event
                }
                if (!awaitEvent("等待握手").opened) throw RuntimeException("WSS未完成握手")
                TaskRunControl.ensureActive()
                val plain = loginRequest().toByteArray()
                val request = GateMessage().apply {
                    meta.apply {
                        setHasFlag(true)
                        serviceName.set(USER_SERVICE)
                        methodName.set(LOGIN_METHOD)
                        messageType.set(1)
                        clientSeq.set(1L)
                        serverSeq.set(0L)
                    }
                    body.set(ByteStringMicro.copyFrom(FarmGateCipher.encrypt(plain)))
                    token.set(gatewayToken())
                }
                if (!socket.send(request.toByteArray().toByteString())) {
                    throw SocketException("WSS登录消息未能发送")
                }
                val reply = awaitEvent("等待登录响应").reply
                    ?: throw RuntimeException("WSS未收到匹配的登录响应")
                if (reply.meta.errorCode.get() != 0L) {
                    throw RuntimeException("登录失败：${reply.meta.errorCode.get()}")
                }
                val result = try {
                    PlayerLoginRsp().apply { mergeFrom(reply.body.get().toByteArray()) }
                } catch (_: Exception) {
                    throw RuntimeException("登录响应解析失败")
                }
                if (!result.basic.gid.has() || result.basic.gid.get() == 0L || result.serverTime.get() <= 0L) {
                    throw RuntimeException("登录响应缺少玩家信息或服务器时间")
                }
            }
        } finally {
            socket.cancel()
        }
        return true
    }
}
