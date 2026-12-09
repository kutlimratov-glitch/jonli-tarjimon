package uz.jonibek.tarjimon

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.text.Normalizer

/**
 * HuggingFace tokenizer.json (SentencePiece, Unigram yoki BPE) ni o'qiydigan oddiy tokenizer.
 * NLLB uchun yetarli: Metaspace ("▁") + Unigram/BPE.
 */
class SpTokenizer(file: File) {
    private val pieceToId = HashMap<String, Int>(300_000)
    private var idToPiece: Array<String> = emptyArray()
    private var scores: FloatArray = FloatArray(0)
    private val mergeRanks = HashMap<String, Int>()
    private var isBpe = false
    private var unkId = 3
    private var maxPieceLen = 1
    private var unkPenalty = -100f
    private val bpeCache = HashMap<String, IntArray>()

    /** Maxsus tokenlar: <s>, </s>, <pad>, <unk>, til kodlari (eng_Latn ...). */
    val special = HashMap<String, Int>()
    val specialIds = HashSet<Int>()

    init {
        JsonReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8).buffered(1 shl 16)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "added_tokens" -> readAdded(r)
                    "model" -> readModel(r)
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
        specialIds.addAll(special.values)
        for (p in listOf("<s>", "</s>", "<pad>", "<unk>")) pieceToId[p]?.let { special.putIfAbsent(p, it); specialIds.add(it) }
    }

    private fun readAdded(r: JsonReader) {
        r.beginArray()
        while (r.hasNext()) {
            var id = -1
            var content = ""
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "id" -> { id = r.nextInt() }
                    "content" -> { content = r.nextString() }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (id >= 0) special[content] = id
        }
        r.endArray()
    }

    private fun readModel(r: JsonReader) {
        val pieces = ArrayList<String>(260_000)
        val sc = ArrayList<Float>(260_000)
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "type" -> {
                    isBpe = r.nextString().equals("BPE", ignoreCase = true)
                }
                "unk_id" -> {
                    if (r.peek() == JsonToken.NULL) {
                        r.nextNull()
                    } else {
                        unkId = r.nextInt()
                    }
                }
                "vocab" -> {
                    if (r.peek() == JsonToken.BEGIN_ARRAY) {
                        // Unigram: [[piece, score], ...]
                        r.beginArray()
                        while (r.hasNext()) {
                            r.beginArray()
                            val p = r.nextString()
                            val s = r.nextDouble().toFloat()
                            while (r.hasNext()) r.skipValue()
                            r.endArray()
                            pieceToId[p] = pieces.size
                            pieces.add(p)
                            sc.add(s)
                        }
                        r.endArray()
                    } else {
                        // BPE: {piece: id}
                        isBpe = true
                        val tmp = HashMap<Int, String>(260_000)
                        r.beginObject()
                        while (r.hasNext()) {
                            val p = r.nextName()
                            val id = r.nextInt()
                            pieceToId[p] = id
                            tmp[id] = p
                        }
                        r.endObject()
                        val max = tmp.keys.maxOrNull() ?: -1
                        for (i in 0..max) {
                            pieces.add(tmp[i] ?: "")
                            sc.add(0f)
                        }
                    }
                }
                "merges" -> {
                    r.beginArray()
                    var rank = 0
                    while (r.hasNext()) {
                        val key = if (r.peek() == JsonToken.STRING) {
                            r.nextString()
                        } else {
                            r.beginArray()
                            val a = r.nextString()
                            val b = r.nextString()
                            while (r.hasNext()) r.skipValue()
                            r.endArray()
                            "$a $b"
                        }
                        mergeRanks[key] = rank++
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        idToPiece = pieces.toTypedArray()
        scores = sc.toFloatArray()
        var minScore = 0f
        for (s in scores) if (s < minScore) minScore = s
        unkPenalty = minScore - 10f
        var m = 1
        for (p in idToPiece) if (p.length > m) m = p.length
        maxPieceLen = m.coerceAtMost(64)
    }

    fun encode(text: String): IntArray {
        val norm = Normalizer.normalize(text, Normalizer.Form.NFKC)
            .trim().replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return IntArray(0)
        val s = "▁" + norm.replace(" ", "▁")
        return if (isBpe) encodeBpe(s) else encodeUnigram(s)
    }

    private fun encodeUnigram(s: String): IntArray {
        val n = s.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val back = IntArray(n + 1)
        val backId = IntArray(n + 1)
        best[0] = 0f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var single = false
            val maxLen = minOf(maxPieceLen, n - i)
            for (len in 1..maxLen) {
                val id = pieceToId[s.substring(i, i + len)] ?: continue
                if (id in specialIds) continue
                val score = best[i] + scores[id]
                if (score > best[i + len]) {
                    best[i + len] = score
                    back[i + len] = i
                    backId[i + len] = id
                }
                if (len == 1) single = true
            }
            if (!single) {
                val score = best[i] + unkPenalty
                if (score > best[i + 1]) {
                    best[i + 1] = score
                    back[i + 1] = i
                    backId[i + 1] = unkId
                }
            }
        }
        val out = ArrayList<Int>()
        var pos = n
        while (pos > 0) {
            out.add(backId[pos])
            pos = back[pos]
        }
        out.reverse()
        // ketma-ket noma'lum belgilarni bittaga qisqartirish
        val res = ArrayList<Int>(out.size)
        for (id in out) if (!(id == unkId && res.isNotEmpty() && res.last() == unkId)) res.add(id)
        return res.toIntArray()
    }

    private fun encodeBpe(s: String): IntArray {
        val out = ArrayList<Int>()
        var start = 0
        for (i in 1..s.length) {
            if (i == s.length || s[i] == '▁') {
                val word = s.substring(start, i)
                for (id in bpeWord(word)) out.add(id)
                start = i
            }
        }
        return out.toIntArray()
    }

    private fun bpeWord(word: String): IntArray {
        bpeCache[word]?.let { return it }
        val symbols = ArrayList<String>()
        var k = 0
        while (k < word.length) {
            val cp = word.codePointAt(k)
            val len = Character.charCount(cp)
            symbols.add(word.substring(k, k + len))
            k += len
        }
        while (symbols.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (j in 0 until symbols.size - 1) {
                val rank = mergeRanks[symbols[j] + " " + symbols[j + 1]] ?: continue
                if (rank < bestRank) {
                    bestRank = rank
                    bestIdx = j
                }
            }
            if (bestIdx < 0) break
            symbols[bestIdx] = symbols[bestIdx] + symbols[bestIdx + 1]
            symbols.removeAt(bestIdx + 1)
        }
        val ids = symbols.map { pieceToId[it] ?: unkId }.toIntArray()
        if (bpeCache.size > 20_000) bpeCache.clear()
        bpeCache[word] = ids
        return ids
    }

    fun decode(ids: List<Int>): String {
        val sb = StringBuilder()
        for (id in ids) {
            if (id in specialIds || id < 0 || id >= idToPiece.size) continue
            sb.append(idToPiece[id])
        }
        return sb.toString().replace('▁', ' ').trim()
    }
}
