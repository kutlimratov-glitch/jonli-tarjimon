package uz.jonibek.tarjimon

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Tarjimali internet qo'ng'iroq ekrani. */
class CallActivity : Activity(), CallListener {

    private lateinit var txtMyNumber: TextView
    private lateinit var spinnerMyLang: Spinner
    private lateinit var swOnline: Switch
    private lateinit var panelDial: View
    private lateinit var panelIncoming: View
    private lateinit var panelActive: View
    private lateinit var edtNumber: EditText
    private lateinit var txtStatus: TextView
    private lateinit var txtLog: TextView
    private lateinit var chkMute: CheckBox
    private lateinit var chkSpeaker: CheckBox
    private lateinit var chkOriginal: CheckBox
    private var ignoreSwitch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_call)
        title = "Tarjimali qo'ng'iroq"
        // Kiruvchi qo'ng'iroqda ekran qulfda bo'lsa ham ko'rinsin
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        txtMyNumber = findViewById(R.id.txtMyNumber)
        spinnerMyLang = findViewById(R.id.spinnerMyLang)
        swOnline = findViewById(R.id.swOnline)
        panelDial = findViewById(R.id.panelDial)
        panelIncoming = findViewById(R.id.panelIncoming)
        panelActive = findViewById(R.id.panelActive)
        edtNumber = findViewById(R.id.edtNumber)
        txtStatus = findViewById(R.id.txtCallStatus)
        txtLog = findViewById(R.id.txtCallLog)
        chkMute = findViewById(R.id.chkMute)
        chkSpeaker = findViewById(R.id.chkSpeaker)
        chkOriginal = findViewById(R.id.chkOriginal)

        val my = CallBus.myNumber(this)
        txtMyNumber.text = CallBus.pretty(my)
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareNumber(my) }

        val langs = Langs.all
        spinnerMyLang.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, langs.map { it.name })
        spinnerMyLang.setSelection(langs.indexOfFirst { it.code == CallBus.myLang(this) }.coerceAtLeast(0), false)
        spinnerMyLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                CallBus.setMyLang(this@CallActivity, langs[pos].code)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val prefs = Models.prefs(this)
        swOnline.isChecked = prefs.getBoolean("call_online", false) || CallBus.phase != CallPhase.OFFLINE
        swOnline.setOnCheckedChangeListener { _, on ->
            if (ignoreSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("call_online", on).apply()
            CallService.send(this, if (on) CallService.ACTION_ONLINE else CallService.ACTION_OFFLINE)
        }

        findViewById<Button>(R.id.btnCall).setOnClickListener { onCallClick() }
        findViewById<Button>(R.id.btnAccept).setOnClickListener {
            if (!hasMic()) { askMic(); return@setOnClickListener }
            if (!modelsReady()) return@setOnClickListener
            CallService.send(this, CallService.ACTION_ACCEPT)
        }
        findViewById<Button>(R.id.btnDecline).setOnClickListener { CallService.send(this, CallService.ACTION_DECLINE) }
        findViewById<Button>(R.id.btnHangup).setOnClickListener { CallService.send(this, CallService.ACTION_HANGUP) }

        chkMute.isChecked = CallBus.muted
        chkSpeaker.isChecked = CallBus.speaker
        chkOriginal.isChecked = CallBus.hearOriginal
        chkMute.setOnCheckedChangeListener { _, b -> CallBus.muted = b; settingsChanged() }
        chkSpeaker.setOnCheckedChangeListener { _, b -> CallBus.speaker = b; settingsChanged() }
        chkOriginal.setOnCheckedChangeListener { _, b -> CallBus.hearOriginal = b; settingsChanged() }

        askPermissions()
        if (swOnline.isChecked) CallService.send(this, CallService.ACTION_ONLINE)
        restoreLog()
    }

    override fun onStart() {
        super.onStart()
        CallBus.add(this)
        onCallState(CallBus.phase, CallBus.peer, CallBus.status)
    }

    override fun onStop() {
        CallBus.remove(this)
        super.onStop()
    }

    private fun settingsChanged() {
        if (CallBus.phase != CallPhase.OFFLINE) CallService.send(this, CallService.ACTION_SETTINGS)
    }

    private fun onCallClick() {
        val num = edtNumber.text.toString().filter { it.isDigit() }
        if (num.length < 6) {
            Toast.makeText(this, "6 xonali raqamni kiriting", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasMic()) { askMic(); return }
        if (!modelsReady()) return
        if (!swOnline.isChecked) swOnline.isChecked = true
        Models.prefs(this).edit().putString("last_dialed", num).apply()
        CallService.send(this, CallService.ACTION_CALL, num)
    }

    private fun modelsReady(): Boolean {
        if (Models.ready(this, Models.whisperSize(this))) return true
        Toast.makeText(this, "Avval bosh sahifada modellarni yuklab oling", Toast.LENGTH_LONG).show()
        return false
    }

    private fun shareNumber(my: String) {
        val text = "Menga Jonli Tarjimon orqali tarjimali qo'ng'iroq qiling. Mening raqamim: ${CallBus.pretty(my)}\n" +
            "Ilova: https://github.com/kutlimratov-glitch/jonli-tarjimon/releases/latest"
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Raqamni ulashish"))
    }

    // ---------- Holat ----------

    override fun onCallState(phase: CallPhase, peer: String?, status: String) {
        txtStatus.text = status
        val inCall = phase == CallPhase.OUTGOING || phase == CallPhase.CONNECTING || phase == CallPhase.ACTIVE
        panelIncoming.visibility = if (phase == CallPhase.INCOMING) View.VISIBLE else View.GONE
        panelActive.visibility = if (inCall) View.VISIBLE else View.GONE
        panelDial.visibility = if (inCall || phase == CallPhase.INCOMING) View.GONE else View.VISIBLE
        if (edtNumber.text.isEmpty()) {
            Models.prefs(this).getString("last_dialed", null)?.let { edtNumber.setText(it) }
        }
        val shouldBeOn = phase != CallPhase.OFFLINE || Models.prefs(this).getBoolean("call_online", false)
        if (swOnline.isChecked != shouldBeOn) {
            ignoreSwitch = true
            swOnline.isChecked = shouldBeOn
            ignoreSwitch = false
        }
    }

    override fun onCallLine(line: CallLine) = appendLine(line)

    private fun restoreLog() {
        txtLog.text = ""
        val copy = synchronized(CallBus.lines) { ArrayList(CallBus.lines) }
        copy.forEach { appendLine(it) }
    }

    private fun appendLine(l: CallLine) {
        val s = buildString {
            if (l.mine) {
                append("Siz: ").append(l.original)
            } else {
                append("Suhbatdosh [").append(Langs.name(l.lang)).append("]: ").append(l.original)
                if (l.translated.isNotBlank()) append("\n→ ").append(l.translated)
            }
            append("\n\n")
        }
        txtLog.text = s + txtLog.text
        if (txtLog.text.length > 20000) txtLog.text = txtLog.text.subSequence(0, 20000)
    }

    // ---------- Ruxsatlar ----------

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askMic() = requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)

    private fun askPermissions() {
        val need = ArrayList<String>()
        if (!hasMic()) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 2)
    }
}
