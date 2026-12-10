package uz.jonibek.tarjimon

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity(), BusListener {

    private lateinit var spinnerWhisper: Spinner
    private lateinit var spinnerPartner: Spinner
    private lateinit var txtModels: TextView
    private lateinit var txtPartner: TextView
    private lateinit var txtStatus: TextView
    private lateinit var txtLog: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnDownload: Button
    private lateinit var btnConversation: Button
    private lateinit var btnSelf: Button
    private lateinit var btnMedia: Button

    @Volatile private var downloading = false
    @Volatile private var cancelDownload = false

    private val partnerLangs = Langs.all.filter { it.code != "uz" }

    /** YouTube va boshqa ilovalardan ulashilgan havola: media tarjimasi yoqilgach shu ochiladi. */
    private var pendingUrl: String? = null

    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_MEDIA = 2
        const val EXTRA_MEDIA_URL = "media_url"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        spinnerWhisper = findViewById(R.id.spinnerWhisper)
        spinnerPartner = findViewById(R.id.spinnerPartner)
        txtModels = findViewById(R.id.txtModels)
        txtPartner = findViewById(R.id.txtPartner)
        txtStatus = findViewById(R.id.txtStatus)
        txtLog = findViewById(R.id.txtLog)
        progress = findViewById(R.id.progress)
        btnDownload = findViewById(R.id.btnDownload)
        btnConversation = findViewById(R.id.btnConversation)
        btnSelf = findViewById(R.id.btnSelf)
        btnMedia = findViewById(R.id.btnMedia)

        setupWhisperSpinner()
        setupPartnerSpinner()

        btnDownload.setOnClickListener { onDownloadClick() }
        btnConversation.setOnClickListener { onConversationClick() }
        btnMedia.setOnClickListener { onMediaClick() }
        val chkOverlay = findViewById<android.widget.CheckBox>(R.id.chkOverlay)
        chkOverlay.isChecked = SubtitleOverlay.enabled(this)
        chkOverlay.setOnCheckedChangeListener { _, on ->
            Models.prefs(this).edit().putBoolean("overlay", on).apply()
            if (on) ensureOverlayPermission()
            else SubtitleOverlay.hide()
        }
        findViewById<Button>(R.id.btnYoutube).setOnClickListener {
            if (modelsReadyOrWarn()) startActivity(Intent(this, YouTubeActivity::class.java))
        }
        findViewById<Button>(R.id.btnCallScreen).setOnClickListener {
            startActivity(Intent(this, CallActivity::class.java))
        }
        // Qo'ng'iroqlarni qabul qilish yoqilgan bo'lsa — ilova ochilganda xizmatni tiklaymiz
        if (Models.prefs(this).getBoolean("call_online", false) && hasMic()) {
            CallService.send(this, CallService.ACTION_ONLINE)
        }
        findViewById<Button>(R.id.btnExit).setOnClickListener { AppExit.exitAll(this) }
        findViewById<Button>(R.id.btnUpdate).setOnClickListener { Updater.check(this, silent = false) }
        findViewById<TextView>(R.id.txtVersion).text = "Versiya: ${Updater.currentVersion(this)}"
        if (savedInstanceState == null) Updater.check(this, silent = true)
        findViewById<Button>(R.id.btnFile).setOnClickListener {
            if (modelsReadyOrWarn()) startActivity(Intent(this, FilePlayerActivity::class.java))
        }
        setupSelfButton()

        requestPermissionsIfNeeded()
        refreshModels()
        restoreLog()
        txtStatus.text = Bus.lastStatus
        onRunning(Bus.running)
        onPartnerLang(Bus.partnerLang)
        handleMediaUrl(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleMediaUrl(intent)
    }

    /** Ulashilgan YouTube havolasi: media tarjimasini yoqamiz, keyin videoni ochamiz. */
    private fun handleMediaUrl(i: Intent?) {
        if (i == null) return
        val url = i.getStringExtra(EXTRA_MEDIA_URL) ?: return
        i.removeExtra(EXTRA_MEDIA_URL)
        if (Bus.running == Mode.MEDIA) {
            openUrl(url)
            return
        }
        pendingUrl = url
        Toast.makeText(this, "Ovozni tarjima qilish uchun ruxsat bering — keyin video ochiladi", Toast.LENGTH_LONG).show()
        onMediaClick()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, "Havolani ochib bo'lmadi", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStart() {
        super.onStart()
        Bus.add(this)
    }

    override fun onStop() {
        Bus.remove(this)
        super.onStop()
    }

    // ---------- Sozlamalar ----------

    private fun setupWhisperSpinner() {
        val labels = listOf(
            "Tez (tiny) — sifat past",
            "O'rtacha (base)",
            "Aniq (small) — tavsiya, ~1.3 GB jami"
        )
        spinnerWhisper.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spinnerWhisper.setSelection(Models.whisperSizes.indexOf(Models.whisperSize(this)).coerceAtLeast(0))
        spinnerWhisper.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val size = Models.whisperSizes[pos]
                if (size != Models.whisperSize(this@MainActivity)) {
                    Models.setWhisperSize(this@MainActivity, size)
                    refreshModels()
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun setupPartnerSpinner() {
        val labels = listOf("Avtomatik aniqlansin") + partnerLangs.map { it.name }
        spinnerPartner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val prefs = Models.prefs(this)
        val saved = prefs.getString("partner", null)
        val idx = partnerLangs.indexOfFirst { it.code == saved }
        if (idx >= 0) {
            spinnerPartner.setSelection(idx + 1)
            Bus.partnerAuto = false
            Bus.partnerLang = saved
        }
        spinnerPartner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos == 0) {
                    Bus.partnerAuto = true
                    prefs.edit().remove("partner").apply()
                } else {
                    val code = partnerLangs[pos - 1].code
                    Bus.partnerAuto = false
                    Bus.partner(code)
                    prefs.edit().putString("partner", code).apply()
                }
                onPartnerLang(Bus.partnerLang)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSelfButton() {
        btnSelf.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    Bus.selfHeld = true
                    v.isPressed = true
                    btnSelf.text = "Gapiring… (qo'yib yuborsangiz tarjima qilinadi)"
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    Bus.selfHeld = false
                    Bus.selfReleasedAt = System.currentTimeMillis()
                    v.isPressed = false
                    btnSelf.text = "Bosib turib gapiring (men, o'zbekcha)"
                }
            }
            true
        }
    }

    // ---------- Modellar ----------

    private fun refreshModels() {
        val size = Models.whisperSize(this)
        val missing = Models.missing(this, size)
        if (missing.isEmpty()) {
            txtModels.text = "Modellar tayyor. Internetsiz ishlaydi."
            btnDownload.text = "Modellar yuklangan"
            btnDownload.isEnabled = false
        } else {
            val free = StatFs(Models.root(this).path).availableBytes / (1024 * 1024)
            txtModels.text = "Yuklanishi kerak: ${missing.size} ta fayl. Wi-Fi tavsiya etiladi. Bo'sh joy: $free MB"
            btnDownload.text = if (downloading) "To'xtatish" else "Modellarni yuklab olish"
            btnDownload.isEnabled = true
        }
    }

    private fun onDownloadClick() {
        if (downloading) {
            cancelDownload = true
            return
        }
        val size = Models.whisperSize(this)
        downloading = true
        cancelDownload = false
        progress.visibility = View.VISIBLE
        btnDownload.text = "To'xtatish"
        thread(name = "yuklash") {
            try {
                Models.download(this, size, { name, done, total, i, n ->
                    runOnUiThread {
                        val mb = done / (1024 * 1024)
                        val totalMb = if (total > 0) total / (1024 * 1024) else -1
                        txtModels.text = "Yuklanmoqda (${i + 1}/$n): $name — $mb" +
                            (if (totalMb > 0) " / $totalMb MB" else " MB")
                        progress.progress = if (total > 0) (done * 1000 / total).toInt() else 0
                    }
                }, { cancelDownload })
                runOnUiThread {
                    if (!cancelDownload) Toast.makeText(this, "Modellar yuklandi", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Yuklashda xato: ${e.message}. Qayta bosing — davom ettiriladi.", Toast.LENGTH_LONG).show()
                }
            } finally {
                downloading = false
                runOnUiThread {
                    progress.visibility = View.GONE
                    refreshModels()
                }
            }
        }
    }

    private fun modelsReadyOrWarn(): Boolean {
        if (Models.ready(this, Models.whisperSize(this))) return true
        Toast.makeText(this, "Avval modellarni yuklab oling", Toast.LENGTH_SHORT).show()
        return false
    }

    // ---------- Rejimlar ----------

    private fun onConversationClick() {
        if (Bus.running == Mode.CONVERSATION) {
            stopService()
            return
        }
        if (!hasMic()) { requestPermissionsIfNeeded(); return }
        if (!modelsReadyOrWarn()) return
        startForegroundService(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_CONVERSATION))
    }

    @Suppress("DEPRECATION")
    private fun onMediaClick() {
        if (Bus.running == Mode.MEDIA) {
            stopService()
            return
        }
        if (!hasMic()) { requestPermissionsIfNeeded(); return }
        if (!modelsReadyOrWarn()) return
        if (SubtitleOverlay.enabled(this) && !SubtitleOverlay.canShow(this)) {
            ensureOverlayPermission()
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_MEDIA) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Ruxsat berilmadi", Toast.LENGTH_SHORT).show()
            pendingUrl = null
            return
        }
        val i = Intent(this, TranslatorService::class.java)
            .setAction(TranslatorService.ACTION_MEDIA)
            .putExtra(TranslatorService.EXTRA_CODE, resultCode)
            .putExtra(TranslatorService.EXTRA_DATA, data)
        startForegroundService(i)
        pendingUrl?.let { url ->
            pendingUrl = null
            // Xizmat ishga tushib olishi uchun biroz kutamiz
            txtStatus.postDelayed({ openUrl(url) }, 1500)
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menu.add(0, 1, 0, "Chiqish").setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == 1) {
            AppExit.exitAll(this)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    /** "Boshqa ilovalar ustida ko'rsatish" ruxsati (suzuvchi subtitr uchun). */
    private fun ensureOverlayPermission(): Boolean {
        if (SubtitleOverlay.canShow(this)) return true
        Toast.makeText(
            this,
            "Subtitr boshqa ilovalar ustida chiqishi uchun keyingi oynada Jonli Tarjimon'ga ruxsat bering, so'ng orqaga qayting",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
        } catch (_: Exception) {
        }
        return false
    }

    private fun stopService() {
        startService(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_STOP))
    }

    // ---------- Ruxsatlar ----------

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val need = ArrayList<String>()
        if (!hasMic()) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_PERMS)
    }

    // ---------- Bus xabarlari ----------

    override fun onStatus(text: String) {
        txtStatus.text = text
    }

    override fun onEntry(entry: Entry) {
        appendEntry(entry)
    }

    override fun onRunning(mode: Mode?) {
        btnConversation.text = if (mode == Mode.CONVERSATION) "Suhbatni to'xtatish" else "Suhbat tarjimasini boshlash"
        btnMedia.text = if (mode == Mode.MEDIA) "Media tarjimasini to'xtatish" else "Media tarjimasini boshlash"
        btnSelf.visibility = if (mode == Mode.CONVERSATION) View.VISIBLE else View.GONE
        val wasListening = Bus.lastStatus.startsWith("Tinglanmoqda") || Bus.lastStatus.startsWith("Media")
        if (mode == null && wasListening) txtStatus.text = "To'xtatildi"
    }

    override fun onPartnerLang(code: String?) {
        txtPartner.text = when {
            code == null -> "Suhbatdosh hali gapirmadi"
            Bus.partnerAuto -> "Aniqlangan til: ${Langs.name(code)}"
            else -> "Tanlangan til: ${Langs.name(code)}"
        }
    }

    private fun restoreLog() {
        txtLog.text = ""
        val copy = synchronized(Bus.history) { ArrayList(Bus.history) }
        copy.forEach { appendEntry(it) }
    }

    private fun appendEntry(e: Entry) {
        val line = buildString {
            append("[").append(Langs.name(e.srcLang)).append("] ").append(e.original)
            if (e.translated.isNotBlank()) {
                append("\n→ [").append(Langs.name(e.tgtLang)).append("] ").append(e.translated)
            }
            append("\n\n")
        }
        txtLog.text = line + txtLog.text
        if (txtLog.text.length > 20000) txtLog.text = txtLog.text.subSequence(0, 20000)
    }
}
