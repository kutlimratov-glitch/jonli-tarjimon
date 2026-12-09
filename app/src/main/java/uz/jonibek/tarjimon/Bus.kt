package uz.jonibek.tarjimon

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

enum class Mode { CONVERSATION, MEDIA }

data class Entry(val original: String, val srcLang: String, val translated: String, val tgtLang: String)

interface BusListener {
    fun onStatus(text: String) {}
    fun onEntry(entry: Entry) {}
    fun onRunning(mode: Mode?) {}
    fun onPartnerLang(code: String?) {}
}

/** Xizmat (service) va ekran o'rtasidagi oddiy xabar almashinuvi hamda suhbat holati. */
object Bus {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<BusListener>()

    @Volatile var lastStatus: String = ""
        private set
    @Volatile var running: Mode? = null
        private set
    val history = ArrayList<Entry>()

    /** Suhbatdosh tili (Whisper kodi). */
    @Volatile var partnerLang: String? = null
    /** true bo'lsa suhbatdosh tili avtomatik aniqlanadi. */
    @Volatile var partnerAuto: Boolean = true
    /** "Bosib turib gapiring" tugmasi bosilganmi. */
    @Volatile var selfHeld: Boolean = false
    @Volatile var selfReleasedAt: Long = 0L

    fun add(l: BusListener) { listeners.add(l) }
    fun remove(l: BusListener) { listeners.remove(l) }

    fun status(text: String) {
        lastStatus = text
        main.post { listeners.forEach { it.onStatus(text) } }
    }

    fun entry(e: Entry) {
        synchronized(history) {
            history.add(e)
            while (history.size > 50) history.removeAt(0)
        }
        main.post { listeners.forEach { it.onEntry(e) } }
    }

    fun running(m: Mode?) {
        running = m
        main.post { listeners.forEach { it.onRunning(m) } }
    }

    fun partner(code: String?) {
        partnerLang = code
        main.post { listeners.forEach { it.onPartnerLang(code) } }
    }

    /** Gap tugagan paytda tugma bosilgan yoki yaqinda qo'yib yuborilgan bo'lsa — bu mening gapim. */
    fun isSelfNow(): Boolean = selfHeld || System.currentTimeMillis() - selfReleasedAt < 1500
}
