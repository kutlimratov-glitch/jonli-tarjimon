package uz.jonibek.tarjimon

import android.os.Handler
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Bepul PeerJS bulut serveri (0.peerjs.com) orqali ulanish xabarlarini almashish.
 * Server faqat "kim kimga qo'ng'iroq qilyapti" xabarlarini uzatadi; ovoz to'g'ridan-to'g'ri telefonlar o'rtasida.
 * Barcha chaqiruvlar berilgan handler oqimida bajariladi.
 */
class Signaling(
    private val myId: String,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onOnline(online: Boolean)
        fun onMessage(type: String, src: String, payload: JSONObject)
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()
    private var ws: WebSocket? = null
    private var stopped = true
    var online = false
        private set
    private var generation = 0
    private var reconnectPending = false

    private val heartbeat = object : Runnable {
        override fun run() {
            if (stopped) return
            ws?.send("{\"type\":\"HEARTBEAT\"}")
            handler.postDelayed(this, 5000)
        }
    }

    fun connect() {
        stopped = false
        open()
    }

    private fun open() {
        if (stopped) return
        val gen = ++generation
        ws?.cancel() // eski ulanish (bo'lsa) yopiladi; uning xabarlari endi hisobga olinmaydi
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        val url = "wss://0.peerjs.com/peerjs?key=peerjs&id=$myId&token=$token&version=1.5.4"
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                handler.post { if (gen == generation) handle(text) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                handler.post { if (gen == generation) lost() }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handler.post { if (gen == generation) lost() }
            }
        })
    }

    private fun handle(text: String) {
        val o = try { JSONObject(text) } catch (_: Exception) { return }
        when (val type = o.optString("type")) {
            "OPEN" -> {
                online = true
                listener.onOnline(true)
                handler.removeCallbacks(heartbeat)
                handler.postDelayed(heartbeat, 5000)
            }
            "ID-TAKEN" -> {
                // Eski ulanish hali server yopmagan bo'lishi mumkin — biroz kutib qayta urinamiz
                ws?.cancel()
                lost()
            }
            "HEARTBEAT", "ERROR" -> {}
            else -> listener.onMessage(type, o.optString("src"), o.optJSONObject("payload") ?: JSONObject())
        }
    }

    private fun lost() {
        val was = online
        online = false
        handler.removeCallbacks(heartbeat)
        if (was) listener.onOnline(false)
        if (!stopped && !reconnectPending) {
            reconnectPending = true
            handler.postDelayed({
                reconnectPending = false
                if (!stopped && !online) open()
            }, 4000)
        }
    }

    fun send(type: String, dst: String, payload: JSONObject): Boolean {
        val o = JSONObject().put("type", type).put("dst", dst).put("payload", payload)
        return ws?.send(o.toString()) ?: false
    }

    fun close() {
        stopped = true
        generation++
        handler.removeCallbacks(heartbeat)
        ws?.close(1000, null)
        ws = null
        online = false
    }
}
