package uz.jonibek.tarjimon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Ilova ichidagi internet qo'ng'iroq (WebRTC) + tarjima.
 * Raqam: 6 xonali; ulanish xabarlari bepul PeerJS serveri orqali, ovoz to'g'ridan-to'g'ri.
 */
class CallService : Service(), Signaling.Listener {

    companion object {
        const val ACTION_ONLINE = "online"
        const val ACTION_OFFLINE = "offline"
        const val ACTION_CALL = "call"
        const val ACTION_ACCEPT = "accept"
        const val ACTION_DECLINE = "decline"
        const val ACTION_HANGUP = "hangup"
        const val ACTION_SETTINGS = "settings"
        const val EXTRA_NUMBER = "number"

        private const val NOTIF_ID = 7
        private const val CH_SERVICE = "qongiroq"
        private const val CH_RING = "qongiroq_kiruvchi"
        private const val RING_TIMEOUT_MS = 45_000L

        @Volatile private var factoryInitialized = false

        fun send(ctx: Context, action: String, number: String? = null) {
            val i = Intent(ctx, CallService::class.java).setAction(action)
            if (number != null) i.putExtra(EXTRA_NUMBER, number)
            ctx.startForegroundService(i)
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var h: Handler
    private var signaling: Signaling? = null
    private var ringtone: Ringtone? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // Joriy qo'ng'iroq
    private var peerId: String? = null
    private var pendingOffer: JSONObject? = null
    private val pendingCandidates = ArrayList<IceCandidate>()
    private var remoteSet = false
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var remoteTrack: AudioTrack? = null
    private var dc: DataChannel? = null
    private var translator: CallTranslator? = null
    private var micResampler = Resampler()
    private var savedAudioMode = AudioManager.MODE_NORMAL
    /** Server hali ulanmagan paytda terilgan raqam — ulangach avtomatik chaqiriladi. */
    private var pendingDial: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("qongiroq").apply { start() }
        h = Handler(thread.looper)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Qo'ng'iroq xizmati", NotificationManager.IMPORTANCE_LOW))
        val ring = NotificationChannel(CH_RING, "Kiruvchi qo'ng'iroq", NotificationManager.IMPORTANCE_HIGH)
        ring.setSound(null, null) // ovozni o'zimiz chalamiz
        nm.createNotificationChannel(ring)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_ONLINE
        val number = intent?.getStringExtra(EXTRA_NUMBER)
        // Mikrofon kerak bo'ladigan amallar faqat ilova ochiq paytida yuboriladi
        val needMic = action == ACTION_CALL || action == ACTION_ACCEPT || pc != null
        goForeground(needMic)
        h.post { handleAction(action, number) }
        return START_NOT_STICKY
    }

    private fun goForeground(mic: Boolean) {
        val base = if (android.os.Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        var type = base
        if (mic && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startForeground(NOTIF_ID, buildNotification(), type)
        } catch (e: Exception) {
            startForeground(NOTIF_ID, buildNotification(), base)
        }
    }

    private fun openCallScreen(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotification(): Notification {
        val p = CallBus.phase
        val peer = CallBus.peer?.let { CallBus.pretty(CallBus.numberFromId(it)) } ?: ""
        val text = when (p) {
            CallPhase.INCOMING -> "Kiruvchi qo'ng'iroq: $peer"
            CallPhase.OUTGOING -> "Chaqirilmoqda: $peer"
            CallPhase.CONNECTING -> "Ulanmoqda: $peer"
            CallPhase.ACTIVE -> "Suhbat: $peer"
            else -> "Qo'ng'iroqlarni kutmoqda · raqamingiz ${CallBus.pretty(CallBus.myNumber(this))}"
        }
        val b = Notification.Builder(this, if (p == CallPhase.INCOMING) CH_RING else CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Jonli Tarjimon — qo'ng'iroq")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openCallScreen())
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat),
                    "O'chirish",
                    PendingIntent.getService(
                        this, 3, Intent(this, CallService::class.java).setAction(ACTION_OFFLINE),
                        PendingIntent.FLAG_IMMUTABLE
                    )
                ).build()
            )
        if (p == CallPhase.INCOMING) {
            b.setCategory(Notification.CATEGORY_CALL)
            b.setFullScreenIntent(openCallScreen(), true)
        }
        return b.build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun setState(p: CallPhase, status: String) {
        CallBus.state(p, peerId, status)
        updateNotification()
    }

    // ---------- Amallar (hammasi "qongiroq" oqimida) ----------

    private fun handleAction(action: String, number: String?) {
        when (action) {
            ACTION_ONLINE -> ensureOnline()
            ACTION_OFFLINE -> {
                Models.prefs(this).edit().putBoolean("call_online", false).apply()
                endCall(null, "")
                signaling?.close(); signaling = null
                CallBus.state(CallPhase.OFFLINE, null, "Qo'ng'iroqlar o'chirilgan")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_CALL -> if (number != null) startCall(number)
            ACTION_ACCEPT -> accept()
            ACTION_DECLINE -> {
                peerId?.let { signaling?.send("LEAVE", it, JSONObject().put("reason", "declined")) }
                endCall(null, "Rad etildi")
            }
            ACTION_HANGUP -> {
                peerId?.let { signaling?.send("LEAVE", it, JSONObject().put("reason", "hangup")) }
                endCall(null, "Qo'ng'iroq tugadi")
            }
            ACTION_SETTINGS -> applySettings()
        }
    }

    private fun ensureOnline() {
        if (signaling == null) {
            CallBus.state(CallPhase.OFFLINE, null, "Serverga ulanmoqda…")
            signaling = Signaling(CallBus.peerId(CallBus.myNumber(this)), h, this).also { it.connect() }
        } else if (CallBus.phase == CallPhase.OFFLINE && signaling?.online == true) {
            setState(CallPhase.IDLE, "Qo'ng'iroqlarni kutmoqda")
        }
    }

    override fun onOnline(online: Boolean) {
        if (pc != null || CallBus.phase == CallPhase.INCOMING) return
        val dial = pendingDial
        if (online && dial != null) {
            pendingDial = null
            startCall(dial)
            return
        }
        if (online) setState(CallPhase.IDLE, "Tayyor. Qo'ng'iroqlarni qabul qiladi")
        else setState(CallPhase.OFFLINE, "Internet yo'q yoki server javob bermayapti — qayta ulanmoqda…")
    }

    override fun onMessage(type: String, src: String, payload: JSONObject) {
        when (type) {
            "OFFER" -> onOffer(src, payload)
            "ANSWER" -> if (src == peerId && pc != null) {
                h.removeCallbacks(ringTimeout)
                setState(CallPhase.CONNECTING, "Ulanmoqda…")
                setRemote(SessionDescription(SessionDescription.Type.ANSWER, payload.optString("sdp")))
            }
            "CANDIDATE" -> if (src == peerId) {
                val c = IceCandidate(payload.optString("mid"), payload.optInt("idx"), payload.optString("c"))
                if (remoteSet && pc != null) pc?.addIceCandidate(c) else pendingCandidates.add(c)
            }
            "LEAVE" -> if (src == peerId) {
                val msg = when (payload.optString("reason")) {
                    "busy" -> "Abonent band"
                    "declined" -> "Abonent rad etdi"
                    "noanswer" -> "Javob berilmadi"
                    else -> "Suhbatdosh qo'ng'iroqni tugatdi"
                }
                endCall(null, msg)
            }
            "EXPIRE" -> if (src == peerId || CallBus.phase == CallPhase.OUTGOING) {
                endCall(null, "Abonent hozir tarmoqda emas (ilovasi yopiq yoki qo'ng'iroqlar o'chirilgan)")
            }
        }
    }

    private fun onOffer(src: String, payload: JSONObject) {
        if (peerId != null && src != peerId) {
            signaling?.send("LEAVE", src, JSONObject().put("reason", "busy"))
            return
        }
        peerId = src
        pendingOffer = payload
        setState(CallPhase.INCOMING, "Kiruvchi qo'ng'iroq: ${CallBus.pretty(CallBus.numberFromId(src))}")
        startRinging()
        h.removeCallbacks(ringTimeout)
        h.postDelayed(ringTimeout, RING_TIMEOUT_MS)
        try {
            startActivity(Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) {
            // Fon rejimida Android ekranni ochishga ruxsat bermasa — bildirishnoma orqali
        }
    }

    private val ringTimeout = Runnable {
        when (CallBus.phase) {
            CallPhase.OUTGOING -> {
                peerId?.let { signaling?.send("LEAVE", it, JSONObject().put("reason", "noanswer")) }
                endCall(null, "Javob berilmadi")
            }
            CallPhase.INCOMING -> endCall(null, "Javobsiz qo'ng'iroq")
            else -> {}
        }
    }

    private fun startCall(number: String) {
        val sig = signaling
        if (sig == null || !sig.online) {
            pendingDial = number
            ensureOnline()
            CallBus.status("Serverga ulanmoqda… ulangach chaqiriladi")
            h.postDelayed({
                if (pendingDial == number) {
                    pendingDial = null
                    CallBus.status("Serverga ulanib bo'lmadi — internetni tekshiring")
                }
            }, 20_000)
            return
        }
        if (peerId != null) return
        val dst = CallBus.peerId(number)
        if (dst == CallBus.peerId(CallBus.myNumber(this))) {
            CallBus.status("O'z raqamingizga qo'ng'iroq qilib bo'lmaydi")
            return
        }
        peerId = dst
        CallBus.clearLines()
        setState(CallPhase.OUTGOING, "Chaqirilmoqda: ${CallBus.pretty(number)}…")
        goForeground(true)
        createPeer()
        pc?.createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                h.post {
                    pc?.setLocalDescription(SdpAdapter(), sdp)
                    signaling?.send("OFFER", dst, JSONObject().put("sdp", sdp.description)
                        .put("lang", CallBus.myLang(this@CallService)))
                }
            }
            override fun onCreateFailure(error: String?) {
                h.post { endCall(null, "Ulanish xatosi: $error") }
            }
        }, MediaConstraints())
        h.removeCallbacks(ringTimeout)
        h.postDelayed(ringTimeout, RING_TIMEOUT_MS)
    }

    private fun accept() {
        val offer = pendingOffer ?: return
        val dst = peerId ?: return
        stopRinging()
        h.removeCallbacks(ringTimeout)
        CallBus.clearLines()
        setState(CallPhase.CONNECTING, "Ulanmoqda…")
        goForeground(true)
        createPeer()
        setRemote(SessionDescription(SessionDescription.Type.OFFER, offer.optString("sdp")))
        pc?.createAnswer(object : SdpAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                h.post {
                    pc?.setLocalDescription(SdpAdapter(), sdp)
                    signaling?.send("ANSWER", dst, JSONObject().put("sdp", sdp.description)
                        .put("lang", CallBus.myLang(this@CallService)))
                }
            }
            override fun onCreateFailure(error: String?) {
                h.post { endCall(null, "Ulanish xatosi: $error") }
            }
        }, MediaConstraints())
        pendingOffer = null
    }

    private fun setRemote(sdp: SessionDescription) {
        pc?.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                h.post {
                    remoteSet = true
                    pendingCandidates.forEach { pc?.addIceCandidate(it) }
                    pendingCandidates.clear()
                }
            }
            override fun onSetFailure(error: String?) {
                h.post { endCall(null, "Ulanish xatosi: $error") }
            }
        }, sdp)
    }

    // ---------- WebRTC ----------

    private fun createPeer() {
        // Jonli suhbat/media tarjimasi ishlayotgan bo'lsa — to'xtatamiz (modellar bitta)
        if (Bus.running != null) {
            startService(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_STOP))
        }
        if (!factoryInitialized) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions()
            )
            factoryInitialized = true
        }
        micResampler = Resampler()
        val module = JavaAudioDeviceModule.builder(this)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setSamplesReadyCallback { s -> onMicSamples(s) }
            .createAudioDeviceModule()
        adm = module
        val f = PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory()
        factory = f

        val ice = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder(
                listOf(
                    "turn:openrelay.metered.ca:80",
                    "turn:openrelay.metered.ca:443",
                    "turn:openrelay.metered.ca:443?transport=tcp",
                )
            ).setUsername("openrelayproject").setPassword("openrelayproject").createIceServer(),
        )
        val cfg = PeerConnection.RTCConfiguration(ice).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val conn = f.createPeerConnection(cfg, observer) ?: throw IllegalStateException("WebRTC ochilmadi")
        pc = conn
        remoteSet = false

        val src = f.createAudioSource(MediaConstraints())
        audioSource = src
        val track = f.createAudioTrack("mic", src)
        track.setEnabled(!CallBus.muted)
        localTrack = track
        conn.addTrack(track, listOf("jt"))

        // Matn almashish kanali — ikki tomonda bir xil (id=0) yaratiladi
        val init = DataChannel.Init().apply { negotiated = true; id = 0; ordered = true }
        val channel = conn.createDataChannel("tarjima", init)
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {}
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val o = try { JSONObject(String(bytes, Charsets.UTF_8)) } catch (_: Exception) { return }
                if (o.optString("t") == "say") {
                    val g = when (o.optString("g")) { "f" -> true; "m" -> false; else -> null }
                    translator?.receive(o.optString("o"), o.optString("l"), g)
                }
            }
        })
        dc = channel

        val am = getSystemService(AudioManager::class.java)
        savedAudioMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = CallBus.speaker

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JonliTarjimon:call").apply { acquire(4 * 3600_000L) }

        val myLang = CallBus.myLang(this)
        translator = CallTranslator(this, myLang, { text, lang, female ->
            h.post {
                val d = dc ?: return@post
                if (d.state() != DataChannel.State.OPEN) return@post
                val o = JSONObject().put("t", "say").put("o", text).put("l", lang)
                if (female != null) o.put("g", if (female) "f" else "m")
                d.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray(Charsets.UTF_8)), false))
            }
        }, { speaking -> h.post { onTranslatorSpeaking(speaking) } }).also { it.start() }
    }

    private fun onMicSamples(s: JavaAudioDeviceModule.AudioSamples) {
        val t = translator ?: return
        val data = s.data
        val ch = s.channelCount.coerceAtLeast(1)
        val sb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = sb.remaining() / ch
        val mono = FloatArray(frames)
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until ch) sum += sb.get(i * ch + c)
            mono[i] = sum / (ch * 32768f)
        }
        t.feedMic(micResampler.process(mono, s.sampleRate))
    }

    /** Tarjima ovozda aytilayotganda: mikrofon o'chadi (suhbatdosh tarjimani eshitmasin), asl ovoz pasayadi. */
    private fun onTranslatorSpeaking(speaking: Boolean) {
        localTrack?.setEnabled(!speaking && !CallBus.muted)
        remoteTrack?.setVolume(if (speaking) 0.0 else if (CallBus.hearOriginal) 1.0 else 0.0)
    }

    private fun applySettings() {
        val speaking = translator?.speaking == true
        localTrack?.setEnabled(!speaking && !CallBus.muted)
        remoteTrack?.setVolume(if (speaking || !CallBus.hearOriginal) 0.0 else 1.0)
        if (pc != null) {
            @Suppress("DEPRECATION")
            getSystemService(AudioManager::class.java).isSpeakerphoneOn = CallBus.speaker
        }
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            h.post {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED ->
                        if (CallBus.phase != CallPhase.ACTIVE) {
                            setState(CallPhase.ACTIVE, if (CallBus.status.startsWith("Gaplashing")) CallBus.status
                            else "Ulandi. Tarjima modellari ochilmoqda…")
                        }
                    PeerConnection.IceConnectionState.FAILED ->
                        endCall(null, "Ulanib bo'lmadi (internet yoki tarmoq cheklovi)")
                    PeerConnection.IceConnectionState.DISCONNECTED ->
                        CallBus.status("Aloqa uzilib qoldi — tiklanmoqda…")
                    else -> {}
                }
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(c: IceCandidate) {
            h.post {
                val dst = peerId ?: return@post
                signaling?.send("CANDIDATE", dst, JSONObject().put("c", c.sdp).put("mid", c.sdpMid).put("idx", c.sdpMLineIndex))
            }
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            val t = receiver?.track() as? AudioTrack ?: return
            h.post {
                remoteTrack = t
                applySettings()
            }
        }
    }

    // ---------- Tugatish ----------

    private fun endCall(@Suppress("UNUSED_PARAMETER") unused: Any?, message: String) {
        h.removeCallbacks(ringTimeout)
        stopRinging()
        translator?.stop(); translator = null
        try { dc?.unregisterObserver(); dc?.close(); dc?.dispose() } catch (_: Exception) {}
        dc = null
        try { pc?.close(); pc?.dispose() } catch (_: Exception) {}
        pc = null
        remoteTrack = null
        try { localTrack?.dispose() } catch (_: Exception) {}
        localTrack = null
        try { audioSource?.dispose() } catch (_: Exception) {}
        audioSource = null
        try { factory?.dispose() } catch (_: Exception) {}
        factory = null
        try { adm?.release() } catch (_: Exception) {}
        adm = null
        val hadCall = peerId != null
        peerId = null
        pendingOffer = null
        pendingCandidates.clear()
        remoteSet = false
        if (hadCall) {
            val am = getSystemService(AudioManager::class.java)
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
            am.mode = savedAudioMode
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        val online = signaling?.online == true
        setState(if (online) CallPhase.IDLE else CallPhase.OFFLINE, message)
        if (signaling != null) goForeground(false)
    }

    private fun startRinging() {
        try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                isLooping = true
                play()
            }
        } catch (_: Exception) {
        }
    }

    private fun stopRinging() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
    }

    override fun onDestroy() {
        h.post {
            endCall(null, "")
            signaling?.close(); signaling = null
        }
        thread.quitSafely()
        CallBus.state(CallPhase.OFFLINE, null, "")
        super.onDestroy()
    }
}

/** SdpObserver'ning bo'sh varianti. */
open class SdpAdapter : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}
