package uz.jonibek.tarjimon

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File

/**
 * Whisper orqali nutqni matnga o'girish (sherpa-onnx, oflayn).
 * language = "" bo'lsa til avtomatik aniqlanadi; "uz" bo'lsa majburan o'zbekcha.
 */
class SpeechEngine(dir: File, language: String, threads: Int) {
    private val recognizer: OfflineRecognizer

    init {
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = File(dir, "encoder.int8.onnx").absolutePath,
                    decoder = File(dir, "decoder.int8.onnx").absolutePath,
                    language = language,
                    task = "transcribe",
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = threads,
                debug = false,
                provider = "cpu",
                modelType = "whisper",
            ),
            decodingMethod = "greedy_search",
        )
        recognizer = OfflineRecognizer(assetManager = null, config = config)
    }

    /** Qaytaradi: (matn, til kodi). */
    @Synchronized
    fun recognize(samples: FloatArray): Pair<String, String> {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, 16000)
            recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            return r.text.trim() to Langs.normalizeWhisper(r.lang)
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()
}
