package uz.jonibek.tarjimon

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * YouTube ni ilova ichida ochadi (m.youtube.com) va ustida o'zbekcha subtitr ko'rsatadi.
 * Ovoz media tarjimasi orqali ushlanadi (birinchi ochilishda Android ruxsat so'raydi).
 */
class YouTubeActivity : Activity(), BusListener {

    companion object {
        const val EXTRA_URL = "url"
        private const val REQ_MEDIA = 21
    }

    private lateinit var web: WebView
    private lateinit var fullBox: FrameLayout
    private lateinit var sub: TextView
    private lateinit var status: TextView
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private val main = Handler(Looper.getMainLooper())
    private val hideSub = Runnable { sub.visibility = View.GONE }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return false
                // YouTube ichida qolamiz; boshqa saytlar tashqi brauzerda
                if (host.contains("youtube.com") || host.contains("youtu.be") || host.contains("google.com")) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: Exception) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                customView = view
                customCallback = callback
                fullBox.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullBox.visibility = View.VISIBLE
                web.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }

            override fun onHideCustomView() = exitFullscreen()
        }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fullBox = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK) }
        root.addView(fullBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        sub = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply { setColor(Color.argb(190, 0, 0, 0)); cornerRadius = 10 * dp }
            visibility = View.GONE
        }
        root.addView(sub, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply { setMargins((10 * dp).toInt(), 0, (10 * dp).toInt(), (70 * dp).toInt()) })

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
            background = GradientDrawable().apply { setColor(Color.argb(160, 14, 124, 102)); cornerRadius = 8 * dp }
        }
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { setMargins(0, (6 * dp).toInt(), (6 * dp).toInt(), 0) })
        status.setOnClickListener { if (Bus.running != Mode.MEDIA) askCapture() }

        setContentView(root)

        val url = intent.getStringExtra(EXTRA_URL)?.takeIf { it.startsWith("http") } ?: "https://m.youtube.com/"
        web.loadUrl(url.replace("://www.youtube.com", "://m.youtube.com"))

        if (Bus.running != Mode.MEDIA) askCapture() else status.text = "Tarjima yoqilgan"
    }

    private fun exitFullscreen() {
        val v = customView ?: return
        fullBox.removeView(v)
        fullBox.visibility = View.GONE
        web.visibility = View.VISIBLE
        customCallback?.onCustomViewHidden()
        customView = null
        customCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    @Suppress("DEPRECATION")
    private fun askCapture() {
        if (!Models.ready(this, Models.whisperSize(this))) {
            Toast.makeText(this, "Avval bosh sahifada modellarni yuklab oling", Toast.LENGTH_LONG).show()
            status.text = "Tarjima o'chiq (modellar yo'q)"
            return
        }
        status.text = "Tarjima o'chiq — yoqish uchun bosing"
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_MEDIA) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Ruxsat berilmadi — video tarjimasiz o'ynaydi", Toast.LENGTH_SHORT).show()
            return
        }
        startForegroundService(
            Intent(this, TranslatorService::class.java)
                .setAction(TranslatorService.ACTION_MEDIA)
                .putExtra(TranslatorService.EXTRA_CODE, resultCode)
                .putExtra(TranslatorService.EXTRA_DATA, data)
        )
        status.text = "Tarjima yoqilmoqda…"
    }

    override fun onResume() {
        super.onResume()
        SubtitleOverlay.suppressed = true
        Bus.add(this)
        web.onResume()
    }

    override fun onPause() {
        // Ilovadan chiqilganda video ovozi to'xtasin (aks holda orqada gapirib turadi)
        web.onPause()
        Bus.remove(this)
        SubtitleOverlay.suppressed = false
        super.onPause()
    }

    override fun onStatus(text: String) {
        status.text = text
    }

    override fun onRunning(mode: Mode?) {
        if (mode == null) status.text = "Tarjima o'chiq — yoqish uchun bosing"
    }

    override fun onEntry(entry: Entry) {
        val text = entry.translated.ifBlank { entry.original }
        if (text.isBlank()) return
        sub.text = text
        sub.visibility = View.VISIBLE
        main.removeCallbacks(hideSub)
        main.postDelayed(hideSub, (4000L + text.length * 70L).coerceAtMost(12_000L))
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            customView != null -> exitFullscreen()
            web.canGoBack() -> web.goBack()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(hideSub)
        web.destroy()
        super.onDestroy()
    }

    @Suppress("unused")
    private fun open(u: Uri) = web.loadUrl(u.toString())
}
