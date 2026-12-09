package uz.jonibek.tarjimon

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * NLLB-200 (600M, int8) tarjimoni — telefonning o'zida, oflayn, bepul.
 * Encoder + "merged" decoder (KV-kesh bilan) va ochko'z (greedy) dekodlash.
 */
class NllbTranslator(dir: File, threads: Int) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val tok = SpTokenizer(File(dir, "tokenizer.json"))
    private val encoder: OrtSession
    private val decoder: OrtSession
    private val eos: Int = tok.special["</s>"] ?: 2
    private val pad: Int = tok.special["<pad>"] ?: 1
    private val unk: Int = tok.special["<unk>"] ?: 3

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        encoder = env.createSession(File(dir, "encoder_model_quantized.onnx").absolutePath, opts)
        decoder = env.createSession(File(dir, "decoder_model_merged_quantized.onnx").absolutePath, opts)
    }

    /** Matnni gaplarga bo'lib tarjima qiladi. srcNllb/tgtNllb: masalan "rus_Cyrl", "uzn_Latn". */
    @Synchronized
    fun translate(text: String, srcNllb: String, tgtNllb: String): String {
        if (srcNllb == tgtNllb) return text
        val srcId = tok.special[srcNllb] ?: error("Til topilmadi: $srcNllb")
        val tgtId = tok.special[tgtNllb] ?: error("Til topilmadi: $tgtNllb")
        return splitSentences(text).joinToString(" ") { translateOne(it, srcId, tgtId) }.trim()
    }

    private fun splitSentences(text: String): List<String> {
        val parts = text.split(Regex("(?<=[.!?。！？])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (p in parts) {
            if (cur.isNotEmpty() && cur.length + p.length > 300) {
                out.add(cur.toString()); cur.setLength(0)
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(p)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun translateOne(text: String, srcId: Int, tgtId: Int): String {
        var pieces = tok.encode(text)
        if (pieces.isEmpty()) return ""
        if (pieces.size > 400) pieces = pieces.copyOf(400)
        val ids = LongArray(pieces.size + 2)
        ids[0] = srcId.toLong()
        for (i in pieces.indices) ids[i + 1] = pieces[i].toLong()
        ids[ids.size - 1] = eos.toLong()
        val shape = longArrayOf(1, ids.size.toLong())

        return OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { idT ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1L }), shape).use { maskT ->
                val encIn = HashMap<String, OnnxTensor>()
                encIn["input_ids"] = idT
                if ("attention_mask" in encoder.inputNames) encIn["attention_mask"] = maskT
                encoder.run(encIn).use { encRes ->
                    val hidden = encRes.get(0) as OnnxTensor
                    greedy(hidden, maskT, tgtId, ids.size)
                }
            }
        }
    }

    private fun greedy(hidden: OnnxTensor, maskT: OnnxTensor, tgtId: Int, srcLen: Int): String {
        val names = decoder.inputNames
        val pastNames = names.filter { it.startsWith("past_key_values") }
        val shapes = pastNames.associateWith { (decoder.inputInfo[it]!!.info as TensorInfo).shape }
        val hasFlag = "use_cache_branch" in names
        val maxLen = minOf(256, srcLen * 2 + 16)

        val out = ArrayList<Int>()
        val empties = ArrayList<OnnxTensor>()
        var firstRes: OrtSession.Result? = null
        var prevRes: OrtSession.Result? = null
        try {
            var cur = longArrayOf(eos.toLong(), tgtId.toLong()) // decoder_start = </s>, keyin majburiy til tokeni
            var step = 0
            while (step < maxLen) {
                val inputs = HashMap<String, OnnxTensor>()
                val idT = OnnxTensor.createTensor(env, LongBuffer.wrap(cur), longArrayOf(1, cur.size.toLong()))
                inputs["input_ids"] = idT
                if ("encoder_attention_mask" in names) inputs["encoder_attention_mask"] = maskT
                if ("encoder_hidden_states" in names) inputs["encoder_hidden_states"] = hidden
                val flagT = if (hasFlag) OnnxTensor.createTensor(env, booleanArrayOf(step > 0)) else null
                if (flagT != null) inputs["use_cache_branch"] = flagT
                for (name in pastNames) {
                    if (step == 0) {
                        val shp = shapes.getValue(name).copyOf()
                        for (k in shp.indices) if (shp[k] < 0) shp[k] = if (k == 0) 1L else 0L
                        val t = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shp)
                        empties.add(t)
                        inputs[name] = t
                    } else {
                        val present = name.replace("past_key_values", "present")
                        val src = if (name.contains(".encoder.")) firstRes!! else prevRes!!
                        inputs[name] = src.get(present).get() as OnnxTensor
                    }
                }
                val res = decoder.run(inputs)
                idT.close()
                flagT?.close()

                val logits = res.get("logits").get() as OnnxTensor
                val ls = logits.info.shape
                val vocab = ls[2].toInt()
                val base = (ls[1].toInt() - 1) * vocab
                val fb = logits.floatBuffer
                var best = eos
                var bestV = Float.NEGATIVE_INFINITY
                for (v in 0 until vocab) {
                    if (v == pad || v == unk) continue
                    val x = fb.get(base + v)
                    if (x > bestV) { bestV = x; best = v }
                }

                if (step == 0) {
                    firstRes = res
                } else if (prevRes !== firstRes) {
                    prevRes?.close()
                }
                prevRes = res

                if (best == eos) break
                out.add(best)
                if (isLooping(out)) break
                cur = longArrayOf(best.toLong())
                step++
            }
        } finally {
            if (prevRes !== firstRes) prevRes?.close()
            firstRes?.close()
            empties.forEach { it.close() }
        }
        return tok.decode(out)
    }

    /** Bir xil bo'lak takrorlanib qolsa to'xtatish. */
    private fun isLooping(seq: List<Int>): Boolean {
        for (w in 1..6) {
            if (seq.size < w * 4) continue
            var same = true
            val n = seq.size
            for (r in 1..3) {
                for (k in 0 until w) {
                    if (seq[n - 1 - k] != seq[n - 1 - k - r * w]) { same = false; break }
                }
                if (!same) break
            }
            if (same) return true
        }
        return false
    }

    override fun close() {
        encoder.close()
        decoder.close()
    }
}
