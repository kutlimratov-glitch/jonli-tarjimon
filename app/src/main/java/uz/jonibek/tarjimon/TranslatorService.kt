package uz.jonibek.tarjimon

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process

/** Ekran o'chiq yoki boshqa ilova ochiq bo'lsa ham tarjimani davom ettiradigan xizmat. */
class TranslatorService : Service() {

    companion object {
        const val ACTION_CONVERSATION = "uz.jonibek.tarjimon.CONVERSATION"
        const val ACTION_MEDIA = "uz.jonibek.tarjimon.MEDIA"
        const val ACTION_STOP = "uz.jonibek.tarjimon.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "tarjimon"
        private const val NOTIF_ID = 42
    }

    private var pipeline: Pipeline? = null
    private var projection: MediaProjection? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(startIntent: Intent?, flags: Int, startId: Int): Int {
        val intent = startIntent ?: return START_NOT_STICKY
        when (intent.action) {
            ACTION_STOP -> {
                stopAll()
                stopSelf()
            }
            ACTION_CONVERSATION -> {
                stopAll()
                startInForeground("Suhbat tarjimasi ishlayapti", ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                startPipeline(Mode.CONVERSATION, null)
            }
            ACTION_MEDIA -> {
                stopAll()
                startInForeground(
                    "Media tarjimasi ishlayapti",
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
                val code = intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
                }
                if (data == null) {
                    Bus.status("Ruxsat berilmadi")
                    stopAll(); stopSelf()
                } else {
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    val proj = mpm.getMediaProjection(code, data)
                    if (proj == null) {
                        Bus.status("Media ushlashga ruxsat olinmadi")
                        stopAll(); stopSelf()
                    } else {
                        proj.registerCallback(object : MediaProjection.Callback() {
                            override fun onStop() {
                                Handler(Looper.getMainLooper()).post { stopAll(); stopSelf() }
                            }
                        }, Handler(Looper.getMainLooper()))
                        projection = proj
                        startPipeline(Mode.MEDIA, proj)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startPipeline(mode: Mode, proj: MediaProjection?) {
        val record = try {
            buildRecord(proj)
        } catch (e: Exception) {
            Bus.status("Ovozni ochib bo'lmadi: ${e.message}")
            stopAll(); stopSelf()
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            Bus.status("Ovozni ochib bo'lmadi (mikrofon band bo'lishi mumkin)")
            stopAll(); stopSelf()
            return
        }
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tarjimon:ishlash").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
        pipeline = Pipeline(applicationContext, mode, record).also { it.start() }
        Bus.running(mode)
        if (mode == Mode.MEDIA) SubtitleOverlay.show(applicationContext)
    }

    @SuppressLint("MissingPermission")
    private fun buildRecord(proj: MediaProjection?): AudioRecord {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val builder = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf, 16000 * 2))
        if (proj != null) {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            builder.setAudioPlaybackCaptureConfig(cfg)
        } else {
            builder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }
        return builder.build()
    }

    private fun startInForeground(text: String, type: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Tarjimon", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TranslatorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Jonli Tarjimon")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), "To'xtatish", stop).build()
            )
            .build()
        startForeground(NOTIF_ID, notification, type)
    }

    private fun stopAll() {
        SubtitleOverlay.hide()
        pipeline?.stop()
        pipeline = null
        projection?.stop()
        projection = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (Bus.running != null) Bus.running(null)
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }
}
