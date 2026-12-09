package uz.jonibek.tarjimon

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Telefondagi video/audio faylni o'ynatadi va ustida o'zbekcha subtitr ko'rsatadi
 * (xohlasa o'zbekcha ovoz bilan ham aytadi). Tarjima orqa fonda, o'ynash bilan parallel tayyorlanadi.
 */
class FilePlayerActivity : Activity() {

    companion object {
        private const val REQ_PICK = 11
        private const val REQ_SRT = 12
        private val YT = Regex("https?://(www\\.|m\\.)?(youtube\\.com|youtu\\.be)/\\S+")
    }

    private lateinit var video: VideoView
    private lateinit var txtSub: TextView
    private lateinit var txtOrig: TextView
    private lateinit var txtWait: TextView
    private lateinit var txtFile: TextView
    private lateinit var txtProgress: TextView
    private lateinit var bar: ProgressBar
    private lateinit var spinnerLang: Spinner
    private lateinit var chkVoice: CheckBox
    private lateinit var chkOrig: CheckBox
    private lateinit var panel: View

    private val main = Handler(Looper.getMainLooper())
    private val speakExec = Executors.newSingleThreadExecutor()
    @Volatile private var speakingBusy = false

    private var uri: Uri? = null
    private var store: SubStore? = null
    @Volatile private var transcriber: FileTranscriber? = null
    private var lastThread: FileTranscriber? = null
    @Volatile private var switching = false
    private var player: MediaPlayer? = null
    private var autoPaused = false
    private var lastSpokenStart = -1L
    @Volatile private var statusText = ""
    private var prepared = false
    private var resumePos = 0

    private val langChoices = listOf<Lang?>(null) + Langs.all

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // YouTube havolasi ulashilgan bo'lsa — jonli media tarjimasiga yo'naltiramiz
        if (handleYoutube(intent)) return

        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        video = findViewById(R.id.video)
        txtSub = findViewById(R.id.txtSub)
        txtOrig = findViewById(R.id.txtOrig)
        txtWait = findViewById(R.id.txtWait)
        txtFile = findViewById(R.id.txtFile)
        txtProgress = findViewById(R.id.txtProgress)
        bar = findViewById(R.id.bar)
        spinnerLang = findViewById(R.id.spinnerLang)
        chkVoice = findViewById(R.id.chkVoice)
        chkOrig = findViewById(R.id.chkOrig)
        panel = findViewById(R.id.panel)

        val prefs = Models.prefs(this)
        chkVoice.isChecked = prefs.getBoolean("file_voice", false)
        chkOrig.isChecked = prefs.getBoolean("file_orig", false)
        chkVoice.setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("file_voice", b).apply() }
        chkOrig.setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("file_orig", b).apply() }
        findViewById<Button>(R.id.btnPick).setOnClickListener { pick() }
        findViewById<Button>(R.id.btnSrt).setOnClickListener { exportSrt() }

        video.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
        val mc = MediaController(this)
        mc.setAnchorView(video)
        video.setMediaController(mc)
        video.setOnPreparedListener { mp ->
            player = mp
            prepared = true
            if (resumePos > 0) video.seekTo(resumePos)
            video.start()
            mc.show(3000)
        }
        video.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, "Bu faylni telefon o'ynata olmadi", Toast.LENGTH_LONG).show()
            true
        }
        findViewById<View>(R.id.videoBox).setOnClickListener { mc.show(3000) }

        setupLangSpinner()
        applyOrientation(resources.configuration)

        // Jonli tarjima ishlayotgan bo'lsa to'xtatamiz — modellar bir vaqtda ikki joyda ishlamasin
        if (Bus.running != null) {
            startService(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_STOP))
        }

        val u = uriFromIntent(intent)
        if (u != null) open(u) else pick()
        main.post(ticker)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (handleYoutube(intent)) return
        uriFromIntent(intent)?.let { open(it) }
    }

    private fun handleYoutube(i: Intent?): Boolean {
        if (i == null || i.action != Intent.ACTION_SEND || i.type != "text/plain") return false
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return false
        val url = YT.find(text)?.value
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_MEDIA_URL, url ?: text.trim())
        )
        finish()
        return true
    }

    @Suppress("DEPRECATION")
    private fun uriFromIntent(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW -> i.data
        Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> i?.data
    }

    private fun setupLangSpinner() {
        val labels = langChoices.map { it?.name ?: "Avtomatik aniqlansin" }
        spinnerLang.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val saved = Models.prefs(this).getString("file_lang", "") ?: ""
        val idx = langChoices.indexOfFirst { (it?.code ?: "") == saved }.coerceAtLeast(0)
        spinnerLang.setSelection(idx, false)
        spinnerLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val code = langChoices[pos]?.code ?: ""
                val prefs = Models.prefs(this@FilePlayerActivity)
                if (code == (prefs.getString("file_lang", "") ?: "")) return
                prefs.edit().putString("file_lang", code).apply()
                // Til o'zgardi — tarjimani qaytadan, hozirgi joydan boshlaymiz
                val s = store ?: return
                switching = true
                stopTranscriber {
                    s.clear()
                    main.post {
                        switching = false
                        restartAt(video.currentPosition.toLong())
                    }
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun forcedLang(): String = Models.prefs(this).getString("file_lang", "") ?: ""

    // ---------- Fayl ----------

    @Suppress("DEPRECATION")
    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
        startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val u = data?.data
        if (requestCode == REQ_PICK) {
            if (resultCode != RESULT_OK || u == null) {
                if (uri == null) finish()
                return
            }
            try {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            open(u)
        } else if (requestCode == REQ_SRT && resultCode == RESULT_OK && u != null) {
            val s = store ?: return
            try {
                contentResolver.openOutputStream(u)?.use { it.write(s.toSrt(chkOrig.isChecked).toByteArray()) }
                Toast.makeText(this, "Subtitr saqlandi", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Saqlab bo'lmadi: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun displayName(u: Uri): Pair<String, Long> {
        var name = u.lastPathSegment ?: "fayl"
        var size = -1L
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        if (!c.isNull(0)) name = c.getString(0)
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
        } catch (_: Exception) {
        }
        return name to size
    }

    private fun open(u: Uri) {
        if (!Models.ready(this, Models.whisperSize(this))) {
            Toast.makeText(this, "Avval bosh sahifada modellarni yuklab oling", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        stopTranscriber(null)
        uri = u
        prepared = false
        autoPaused = false
        lastSpokenStart = -1
        resumePos = 0
        val (name, size) = displayName(u)
        txtFile.text = name
        val s = SubStore(this, "$name|$size", 0)
        store = s
        statusText = if (s.count() > 0) "Oldingi tarjima topildi (${s.count()} ta gap)" else "Tayyorlanmoqda…"
        thread {
            val d = AudioDecode.durationMs(this, u)
            if (d > 0) s.durationMs = d
            main.post {
                if (store === s) {
                    video.setVideoURI(u)
                    if (!s.complete()) restartAt(0)
                }
            }
        }
    }

    private fun exportSrt() {
        val s = store
        if (s == null || s.count() == 0) {
            Toast.makeText(this, "Hali subtitr yo'q", Toast.LENGTH_SHORT).show()
            return
        }
        val base = txtFile.text.toString().substringBeforeLast('.')
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/x-subrip")
                .putExtra(Intent.EXTRA_TITLE, "$base.uz.srt"),
            REQ_SRT
        )
    }

    // ---------- Tarjima oqimi ----------

    private fun restartAt(posMs: Long) {
        val s = store ?: return
        val u = uri ?: return
        val from = (posMs - 1000).coerceAtLeast(0)
        val prev = lastThread
        val t = FileTranscriber(this, u, s, from, forcedLang()) { msg -> statusText = msg }
        transcriber = t
        lastThread = t
        prev?.cancel()
        // Oldingi oqim to'liq to'xtamaguncha yangisi boshlanmaydi (modellar bitta)
        thread {
            try { prev?.join() } catch (_: InterruptedException) {}
            if (transcriber === t) t.start()
        }
    }

    private fun stopTranscriber(after: (() -> Unit)?) {
        val prev = lastThread
        transcriber = null
        prev?.cancel()
        thread {
            try { prev?.join() } catch (_: InterruptedException) {}
            after?.invoke()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, 200)
        }
    }

    private fun tick() {
        val s = store ?: return
        val pos = if (prepared) video.currentPosition.toLong() else 0L

        // Subtitr
        val c = s.at(pos)
        if (c == null) {
            txtSub.visibility = View.GONE
            txtOrig.visibility = View.GONE
        } else {
            txtSub.text = c.uz
            txtSub.visibility = View.VISIBLE
            if (chkOrig.isChecked && c.original != c.uz) {
                txtOrig.text = c.original
                txtOrig.visibility = View.VISIBLE
            } else txtOrig.visibility = View.GONE
            if (chkVoice.isChecked && video.isPlaying && c.startMs != lastSpokenStart && pos - c.startMs < 1500) {
                lastSpokenStart = c.startMs
                speak(c.uz, c.female)
            }
        }

        // Tarjima ulgurmagan joyga yetsak — kutamiz
        val t = transcriber
        if (prepared && !switching && !s.complete() && !s.covered(pos + 1000)) {
            if (t == null || t.finished || pos < t.startMs || pos > t.frontierMs + 60_000) {
                restartAt(pos)
            }
            if (video.isPlaying) {
                video.pause()
                autoPaused = true
            }
        } else if (autoPaused && (s.complete() || s.covered(pos + 15_000) || transcriber?.finished == true)) {
            autoPaused = false
            video.start()
        }
        if (autoPaused) {
            txtWait.text = "Tarjima tayyorlanmoqda…\n${FileTranscriber.fmt(t?.frontierMs ?: pos)} gacha tayyor"
            txtWait.visibility = View.VISIBLE
        } else txtWait.visibility = View.GONE

        val p = s.progress()
        bar.progress = (p * 1000).toInt()
        val langInfo = if (s.lang.isNotEmpty()) " · til: ${Langs.name(s.lang)}" else ""
        txtProgress.text = "${statusText}\nTayyor: ${(p * 100).toInt()}%$langInfo"
    }

    private fun speak(text: String, female: Boolean?) {
        if (speakingBusy) return // oldingisi hali aytilyapti — orqada qolmaslik uchun o'tkazib yuboramiz
        val sp = Engines.speaker ?: return
        speakingBusy = true
        val mp = player
        speakExec.execute {
            try {
                try { mp?.setVolume(0.25f, 0.25f) } catch (_: Exception) {}
                sp.speak(text, "uz", female)
            } catch (_: Throwable) {
            } finally {
                try { mp?.setVolume(1f, 1f) } catch (_: Exception) {}
                speakingBusy = false
            }
        }
    }

    // ---------- Ekran ----------

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig)
    }

    @Suppress("DEPRECATION")
    private fun applyOrientation(cfg: Configuration) {
        val land = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
        panel.visibility = if (land) View.GONE else View.VISIBLE
        if (land) {
            actionBar?.hide()
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else {
            actionBar?.show()
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    override fun onPause() {
        super.onPause()
        if (prepared) resumePos = video.currentPosition
        store?.save()
    }

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        stopTranscriber(null)
        speakExec.shutdownNow()
        store?.save()
        super.onDestroy()
    }
}
