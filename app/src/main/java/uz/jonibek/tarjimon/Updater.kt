package uz.jonibek.tarjimon

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * GitHub Releases orqali yangilanish: yangi "build-N" chiqqan bo'lsa taklif qiladi,
 * APK ni yuklab olib, Android o'rnatuvchisi orqali o'rnatadi.
 */
object Updater {
    private const val REPO = "kutlimratov-glitch/jonli-tarjimon"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(val number: Int, val apkUrl: String, val notes: String, val sizeMb: Long)

    @Suppress("DEPRECATION")
    fun currentVersion(ctx: Context): Int =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else it.versionCode
        }

    /** Fon oqimida tekshiradi. silent=true bo'lsa "yangilanish yo'q" haqida aytmaydi. */
    fun check(activity: Activity, silent: Boolean) {
        val cur = currentVersion(activity)
        thread(name = "yangilanish") {
            var err: String? = null
            val r = try { latest(cur) } catch (e: Exception) { err = e.message ?: e.javaClass.simpleName; null }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                when {
                    r == null -> if (!silent) toast(activity, "Yangilanishni tekshirib bo'lmadi: $err")
                    r.number <= cur -> if (!silent) toast(activity, "Sizda eng yangi versiya o'rnatilgan ($cur)")
                    else -> offer(activity, r)
                }
            }
        }
    }

    /** Uch usul: GitHub sahifasi yo'naltirishi, GitHub API, to'g'ridan-to'g'ri fayl manzillarini tekshirish. */
    private fun latest(cur: Int): Release {
        val errors = ArrayList<String>()
        try { viaRedirect()?.let { return it } } catch (e: Exception) { errors.add("1: ${e.message}") }
        try { viaApi()?.let { return it } } catch (e: Exception) { errors.add("2: ${e.message}") }
        try { return viaProbe(cur) } catch (e: Exception) { errors.add("3: ${e.message}") }
        throw java.io.IOException(errors.joinToString("; "))
    }

    private fun conn(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "JonliTarjimon-Android")
        return c
    }

    private fun apkUrl(n: Int) = "https://github.com/$REPO/releases/download/build-$n/JonliTarjimon-$n.apk"

    /** github.com/.../releases/latest -> .../releases/tag/build-N */
    private fun viaRedirect(): Release? {
        val c = conn("https://github.com/$REPO/releases/latest")
        try {
            val code = c.responseCode
            if (code !in 300..399) throw IllegalStateException("javob $code")
            val loc = c.getHeaderField("Location") ?: return null
            val n = Regex("build-(\\d+)").find(loc)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return Release(n, apkUrl(n), "", 0)
        } finally {
            c.disconnect()
        }
    }

    private fun viaApi(): Release? {
        val c = conn(API)
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = c.responseCode
            if (code != 200) throw IllegalStateException("javob $code")
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val num = o.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return null
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    return Release(num, a.getString("browser_download_url"), o.optString("body").trim(),
                        a.optLong("size") / (1024 * 1024))
                }
            }
            return null
        } finally {
            c.disconnect()
        }
    }

    /** Keyingi raqamli fayllar bormi — to'g'ridan-to'g'ri tekshiramiz. */
    private fun viaProbe(cur: Int): Release {
        var best = cur
        for (n in cur + 1..cur + 8) {
            val c = conn(apkUrl(n))
            c.requestMethod = "HEAD"
            try {
                val code = c.responseCode
                if (code in 200..399) best = n
            } finally {
                c.disconnect()
            }
        }
        return Release(best, apkUrl(best), "", 0)
    }

    private fun offer(a: Activity, r: Release) {
        val msg = buildString {
            append("Yangi versiya: ${r.number} (sizda: ${currentVersion(a)})")
            if (r.sizeMb > 0) append("\nHajmi: ~${r.sizeMb} MB") else append("\nHajmi: ~130 MB")
            if (r.notes.isNotEmpty()) append("\n\nNimalar o'zgardi:\n").append(r.notes)
            append("\n\nYuklangan modellar saqlanib qoladi.")
        }
        AlertDialog.Builder(a)
            .setTitle("Yangilanish bor")
            .setMessage(msg)
            .setPositiveButton("Yangilash") { _, _ -> start(a, r) }
            .setNegativeButton("Keyinroq", null)
            .show()
    }

    private fun start(a: Activity, r: Release) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(a)
                .setTitle("Bir martalik ruxsat")
                .setMessage("Ilova o'zini yangilay olishi uchun keyingi oynada \"Ushbu manbadan ruxsat berish\" ni yoqing, so'ng orqaga qaytib yana \"Yangilash\" ni bosing.")
                .setPositiveButton("Sozlamalarni ochish") { _, _ ->
                    a.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))
                    )
                }
                .setNegativeButton("Bekor", null)
                .show()
            return
        }
        val dlg = AlertDialog.Builder(a)
            .setTitle("Yangilanish yuklanmoqda")
            .setMessage("Boshlanmoqda…")
            .setCancelable(false)
            .create()
        dlg.show()
        thread(name = "yangilanish-yuklash") {
            try {
                val f = File(a.cacheDir, "update.apk")
                download(r.apkUrl, f) { done, total ->
                    a.runOnUiThread {
                        dlg.setMessage(
                            if (total > 0) "${done / (1024 * 1024)} / ${total / (1024 * 1024)} MB"
                            else "${done / (1024 * 1024)} MB"
                        )
                    }
                }
                a.runOnUiThread { dlg.setMessage("O'rnatishga tayyorlanmoqda…") }
                install(a, f)
                a.runOnUiThread { dlg.dismiss() }
            } catch (e: Exception) {
                a.runOnUiThread {
                    dlg.dismiss()
                    toast(a, "Yangilashda xato: ${e.message}")
                }
            }
        }
    }

    private fun download(url: String, dest: File, progress: (Long, Long) -> Unit) {
        var u = url
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "JonliTarjimon-Android")
            val code = c.responseCode
            if (code in 300..399) {
                u = c.getHeaderField("Location") ?: throw IllegalStateException("yo'naltirish xatosi")
                c.disconnect()
                if (++hops > 5) throw IllegalStateException("juda ko'p yo'naltirish")
                continue
            }
            if (code != 200) throw IllegalStateException("server javobi $code")
            break
        }
        val total = c.contentLengthLong
        var done = 0L
        var lastReport = 0L
        c.inputStream.use { inp ->
            dest.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (done - lastReport > 2 * 1024 * 1024) {
                        lastReport = done
                        progress(done, total)
                    }
                }
            }
        }
        c.disconnect()
        if (total > 0 && done != total) throw IllegalStateException("yuklash uzildi")
    }

    private fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("app.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val intent = Intent(ctx, UpdateReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(ctx, id, intent, flags)
            s.commit(pending.intentSender)
        }
    }

    private fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
}

/** O'rnatuvchidan javob: foydalanuvchi tasdig'i kerak bo'lsa — tasdiqlash oynasini ochadi. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "noma'lum xato"
                Toast.makeText(ctx, "O'rnatilmadi: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
