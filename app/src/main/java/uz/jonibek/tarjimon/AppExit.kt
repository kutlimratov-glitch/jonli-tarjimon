package uz.jonibek.tarjimon

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper

/** "Chiqish": barcha tarjima, qo'ng'iroq, subtitr va ovozni to'xtatib, ilovani to'liq yopadi. */
object AppExit {
    fun exitAll(a: Activity) {
        val app = a.applicationContext
        SubtitleOverlay.hide()
        try {
            app.startService(Intent(app, TranslatorService::class.java).setAction(TranslatorService.ACTION_STOP))
        } catch (_: Exception) {
        }
        // Qo'ng'iroqlarni kutish ham o'chadi (keyin qo'ng'iroq ekranida qayta yoqish mumkin)
        Models.prefs(app).edit().putBoolean("call_online", false).commit()
        if (CallBus.phase != CallPhase.OFFLINE) {
            try { CallService.send(app, CallService.ACTION_OFFLINE) } catch (_: Exception) {}
        }
        a.finishAffinity()
        a.finishAndRemoveTask()
        // Xizmatlar to'xtab ulgurgach jarayonni butunlay yopamiz — ovoz ham, hammasi ham to'xtaydi
        Handler(Looper.getMainLooper()).postDelayed({
            try { Engines.releaseAll() } catch (_: Throwable) {}
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 1200)
    }
}
