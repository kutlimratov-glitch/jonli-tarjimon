package uz.jonibek.tarjimon

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Tarjimani ovozga aylantirish.
 * O'zbekcha — ilova ichidagi MMS modeli; boshqa tillar — telefonning tizim ovozi (Google TTS va h.k.).
 * Ovoz USAGE_ASSISTANT bilan chiqadi, shuning uchun media ushlash uni qayta eshitmaydi.
 */
class Speaker(ctx: Context) {
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val audioManager = ctx.getSystemService(AudioManager::class.java)
    private val mms: MmsTts? = try {
        val d = Models.ttsDir(ctx)
        if (File(d, "model.onnx").exists() && File(d, "vocab.json").exists()) MmsTts(d) else null
    } catch (e: Throwable) {
        null
    }
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    init {
        val latch = CountDownLatch(1)
        tts = TextToSpeech(ctx.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            latch.countDown()
        }
        latch.await(10, TimeUnit.SECONDS)
        tts?.setAudioAttributes(attrs)
    }

    val hasOfflineUzbek: Boolean get() = mms != null

    /**
     * Ovoz chiqqan bo'lsa true; bu til uchun ovoz yo'q bo'lsa false.
     * female: true — ayol ovozi, false/null — erkak ovozi (o'zbekcha model asli erkak ovozi).
     */
    fun speak(text: String, lang: String, female: Boolean? = null): Boolean {
        if (text.isBlank()) return true
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .build()
        audioManager.requestAudioFocus(focus)
        try {
            val m = mms
            if (lang == "uz" && m != null) {
                val pitch = if (female == true) FEMALE_PITCH else 1.0f
                for (part in chunks(text)) play(m.synth(part), m.sampleRate, pitch)
                return true
            }
            return systemSpeak(text, lang, female)
        } finally {
            audioManager.abandonAudioFocusRequest(focus)
        }
    }

    private fun chunks(text: String): List<String> {
        val parts = text.split(Regex("(?<=[.!?,;:])\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (p in parts) {
            if (cur.isNotEmpty() && cur.length + p.length > 180) {
                out.add(cur.toString()); cur.setLength(0)
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(p)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun systemSpeak(text: String, lang: String, female: Boolean?): Boolean {
        val t = tts ?: return false
        if (!ttsReady) return false
        // Tizim ovozining jinsi noma'lum — tonni ko'tarib/pasaytirib farqlaymiz
        t.setPitch(
            when (female) {
                true -> 1.25f
                false -> 0.8f
                null -> 1.0f
            }
        )
        val r = t.setLanguage(Langs.locale(lang))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) return false
        val latch = CountDownLatch(1)
        val id = UUID.randomUUID().toString()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) latch.countDown()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                latch.countDown()
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                latch.countDown()
            }
        })
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        latch.await(90, TimeUnit.SECONDS)
        return true
    }

    private fun play(samples: FloatArray, sampleRate: Int, pitch: Float = 1.0f) {
        if (samples.isEmpty()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 4)
            .build()
        try {
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            if (pitch != 1.0f) {
                // Tezlik o'zgarmaydi, faqat ovoz toni ko'tariladi (ayol ovozi)
                try {
                    track.playbackParams = android.media.PlaybackParams().setPitch(pitch).setSpeed(1.0f)
                } catch (_: Exception) {
                }
            }
            track.play()
            val endAt = System.currentTimeMillis() + samples.size * 1000L / sampleRate + 1500
            while (track.playbackHeadPosition < samples.size && System.currentTimeMillis() < endAt) {
                Thread.sleep(20)
            }
            track.stop()
        } finally {
            track.release()
        }
    }

    companion object {
        /** Erkak ovozidan ayol ovoziga: ton ~1.45 marta yuqori. */
        const val FEMALE_PITCH = 1.45f
    }

    fun release() {
        tts?.shutdown()
        mms?.close()
    }
}
