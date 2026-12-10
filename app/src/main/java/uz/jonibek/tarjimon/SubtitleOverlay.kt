package uz.jonibek.tarjimon

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Media tarjimasi paytida boshqa ilovalar (YouTube, Telegram, brauzer...) ustida
 * suzib turuvchi o'zbekcha subtitr. Barmoq bilan surib, istalgan balandlikka qo'yiladi.
 */
object SubtitleOverlay : BusListener {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var root: LinearLayout? = null
    private var txt: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    /** Ilova ichidagi YouTube oynasi ochiq bo'lsa, u o'z subtitrini ko'rsatadi — bu yashirinadi. */
    @Volatile var suppressed = false
        set(v) {
            field = v
            main.post { root?.visibility = if (v || txt?.text.isNullOrEmpty()) View.GONE else View.VISIBLE }
        }

    fun enabled(ctx: Context) = Models.prefs(ctx).getBoolean("overlay", true)

    fun canShow(ctx: Context) = Settings.canDrawOverlays(ctx)

    private val hideRunnable = Runnable {
        txt?.text = ""
        root?.visibility = View.GONE
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(ctx: Context) {
        main.post {
            if (root != null || !enabled(ctx) || !canShow(ctx)) return@post
            val app = ctx.applicationContext
            val w = app.getSystemService(WindowManager::class.java)
            val dp = app.resources.displayMetrics.density

            val tv = TextView(app).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setShadowLayer(4f, 0f, 0f, Color.BLACK)
                gravity = Gravity.CENTER
                maxLines = 4
            }
            val close = TextView(app).apply {
                text = "✕  to'xtatish"
                setTextColor(Color.argb(200, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.END
                setOnClickListener {
                    // Media tarjimasini butunlay to'xtatadi
                    try {
                        app.startService(
                            android.content.Intent(app, TranslatorService::class.java)
                                .setAction(TranslatorService.ACTION_STOP)
                        )
                    } catch (_: Exception) {
                    }
                    hide()
                }
            }
            val box = LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL
                addView(close)
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(190, 0, 0, 0))
                    cornerRadius = 10 * dp
                }
                addView(tv)
                visibility = View.GONE
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = Models.prefs(app).getInt("overlay_y", (90 * dp).toInt())
                horizontalMargin = 0.03f
            }
            // Surish: barmoq bilan yuqoriga/pastga
            var downY = 0f
            var startY = 0
            box.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downY = ev.rawY; startY = lp.y; true }
                    MotionEvent.ACTION_MOVE -> {
                        lp.y = (startY - (ev.rawY - downY)).toInt().coerceAtLeast(0)
                        try { w.updateViewLayout(box, lp) } catch (_: Exception) {}
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        Models.prefs(app).edit().putInt("overlay_y", lp.y).apply()
                        true
                    }
                    else -> false
                }
            }
            try {
                w.addView(box, lp)
            } catch (e: Exception) {
                return@post
            }
            wm = w; root = box; txt = tv; params = lp
            Bus.add(this)
        }
    }

    fun hide() {
        main.post {
            Bus.remove(this)
            main.removeCallbacks(hideRunnable)
            val r = root
            if (r != null) try { wm?.removeView(r) } catch (_: Exception) {}
            root = null; txt = null; wm = null; params = null
        }
    }

    override fun onEntry(entry: Entry) {
        val t = txt ?: return
        val text = entry.translated.ifBlank { entry.original }
        if (text.isBlank()) return
        t.text = text
        if (!suppressed) root?.visibility = View.VISIBLE
        main.removeCallbacks(hideRunnable)
        // Uzun gap — uzoqroq turadi
        main.postDelayed(hideRunnable, (4000L + text.length * 70L).coerceAtMost(12_000L))
    }
}
