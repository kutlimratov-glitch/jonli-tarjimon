package uz.jonibek.tarjimon

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

enum class CallPhase { OFFLINE, IDLE, OUTGOING, INCOMING, CONNECTING, ACTIVE }

/** Qo'ng'iroq yozuvi: kim gapirdi, asl matn va (bo'lsa) tarjima. */
data class CallLine(val mine: Boolean, val original: String, val lang: String, val translated: String)

interface CallListener {
    fun onCallState(phase: CallPhase, peer: String?, status: String) {}
    fun onCallLine(line: CallLine) {}
}

/** Qo'ng'iroq xizmati va ekran o'rtasidagi holat. */
object CallBus {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<CallListener>()

    @Volatile var phase = CallPhase.OFFLINE
        private set
    @Volatile var peer: String? = null
        private set
    @Volatile var status = ""
        private set
    @Volatile var muted = false
    @Volatile var speaker = true
    @Volatile var hearOriginal = true
    val lines = ArrayList<CallLine>()

    fun add(l: CallListener) { listeners.add(l) }
    fun remove(l: CallListener) { listeners.remove(l) }

    fun state(p: CallPhase, peer: String?, status: String) {
        phase = p; this.peer = peer; this.status = status
        main.post { listeners.forEach { it.onCallState(p, peer, status) } }
    }

    fun status(s: String) = state(phase, peer, s)

    fun line(l: CallLine) {
        synchronized(lines) {
            lines.add(l)
            while (lines.size > 100) lines.removeAt(0)
        }
        main.post { listeners.forEach { it.onCallLine(l) } }
    }

    fun clearLines() = synchronized(lines) { lines.clear() }

    // ---------- Raqam va til ----------

    /** Shu telefonning 6 xonali qo'ng'iroq raqami (bir marta yaratiladi). */
    fun myNumber(ctx: Context): String {
        val p = Models.prefs(ctx)
        p.getString("call_number", null)?.let { return it }
        val n = (100000 + Random.nextInt(900000)).toString()
        p.edit().putString("call_number", n).apply()
        return n
    }

    fun peerId(number: String) = "jonlitarjimon-" + number.filter { it.isDigit() }

    fun numberFromId(id: String) = id.removePrefix("jonlitarjimon-")

    fun myLang(ctx: Context): String = Models.prefs(ctx).getString("my_lang", "uz") ?: "uz"

    fun setMyLang(ctx: Context, code: String) = Models.prefs(ctx).edit().putString("my_lang", code).apply()

    fun pretty(number: String): String =
        if (number.length == 6) number.substring(0, 3) + " " + number.substring(3) else number
}
