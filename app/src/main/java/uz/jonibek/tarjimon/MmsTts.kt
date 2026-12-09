package uz.jonibek.tarjimon

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.LongBuffer

/** Meta MMS o'zbekcha ovoz modeli (kirill yozuvi) — ONNX, oflayn, bepul. */
class MmsTts(dir: File) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val vocab: Map<String, Int>
    val sampleRate: Int
    private val addBlank: Boolean
    private val lowerCase: Boolean

    init {
        session = env.createSession(
            File(dir, "model.onnx").absolutePath,
            OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        )
        val v = JSONObject(File(dir, "vocab.json").readText())
        val map = HashMap<String, Int>()
        for (k in v.keys()) map[k] = v.getInt(k)
        vocab = map
        val metaFile = File(dir, "meta.json")
        val meta = if (metaFile.exists()) JSONObject(metaFile.readText()) else JSONObject()
        sampleRate = meta.optInt("sampling_rate", 16000)
        addBlank = meta.optBoolean("add_blank", true)
        lowerCase = meta.optBoolean("do_lower_case", true)
    }

    @Synchronized
    fun synth(latinText: String): FloatArray {
        var cyr = Translit.latinToCyrillic(latinText)
        if (lowerCase) cyr = cyr.lowercase()
        val ids = ArrayList<Long>()
        var lastSpace = true
        for (ch in cyr) {
            val isSpace = ch.isWhitespace()
            val id = (if (isSpace) vocab[" "] else vocab[ch.toString()]) ?: continue
            if (isSpace) {
                if (lastSpace) continue
                lastSpace = true
            } else {
                lastSpace = false
            }
            ids.add(id.toLong())
        }
        if (ids.isEmpty()) return FloatArray(0)
        val seq: LongArray = if (addBlank) {
            val r = LongArray(ids.size * 2 + 1)
            for (i in ids.indices) r[2 * i + 1] = ids[i]
            r
        } else ids.toLongArray()

        val shape = longArrayOf(1, seq.size.toLong())
        val names = session.inputNames
        val idName = if ("input_ids" in names) "input_ids" else names.first()
        val idT = OnnxTensor.createTensor(env, LongBuffer.wrap(seq), shape)
        val maskT = if ("attention_mask" in names)
            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(seq.size) { 1L }), shape) else null
        try {
            val inputs = HashMap<String, OnnxTensor>()
            inputs[idName] = idT
            if (maskT != null) inputs["attention_mask"] = maskT
            val arr = session.run(inputs).use { res ->
                val out = res.get(0) as OnnxTensor
                val fb = out.floatBuffer
                val a = FloatArray(fb.remaining())
                fb.get(a)
                a
            }
            return arr
        } finally {
            idT.close()
            maskT?.close()
        }
    }

    override fun close() = session.close()
}
