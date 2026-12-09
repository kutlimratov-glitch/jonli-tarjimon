package uz.jonibek.tarjimon

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ModelFile(val url: String, val file: File)

/**
 * Bepul modellarni yuklab olish va saqlash.
 *  - Whisper (nutqni aniqlash, til aniqlash) — sherpa-onnx int8 versiyasi
 *  - NLLB-200 600M (200 tilli tarjima) — int8 kvantlangan ONNX
 *  - Silero VAD va o'zbekcha MMS ovozi ilova ichida (assets) keladi
 */
object Models {
    val whisperSizes = listOf("tiny", "base", "small")
    private const val HF = "https://huggingface.co"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("tarjimon", Context.MODE_PRIVATE)

    fun root(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "models").apply { mkdirs() }

    fun whisperDir(ctx: Context, size: String) = File(root(ctx), "whisper-$size")
    fun nllbDir(ctx: Context) = File(root(ctx), "nllb-600m")
    fun ttsDir(ctx: Context) = File(ctx.filesDir, "tts_uz")
    fun vadFile(ctx: Context) = File(ctx.filesDir, "silero_vad.onnx")

    fun whisperSize(ctx: Context): String = prefs(ctx).getString("whisper", "small") ?: "small"
    fun setWhisperSize(ctx: Context, size: String) {
        prefs(ctx).edit().putString("whisper", size).apply()
    }

    fun files(ctx: Context, size: String): List<ModelFile> {
        val w = whisperDir(ctx, size)
        val n = nllbDir(ctx)
        val wb = "$HF/csukuangfj/sherpa-onnx-whisper-$size/resolve/main"
        val nb = "$HF/Xenova/nllb-200-distilled-600M/resolve/main"
        return listOf(
            ModelFile("$wb/$size-encoder.int8.onnx", File(w, "encoder.int8.onnx")),
            ModelFile("$wb/$size-decoder.int8.onnx", File(w, "decoder.int8.onnx")),
            ModelFile("$wb/$size-tokens.txt", File(w, "tokens.txt")),
            ModelFile("$nb/tokenizer.json", File(n, "tokenizer.json")),
            ModelFile("$nb/onnx/encoder_model_quantized.onnx", File(n, "encoder_model_quantized.onnx")),
            ModelFile("$nb/onnx/decoder_model_merged_quantized.onnx", File(n, "decoder_model_merged_quantized.onnx")),
        )
    }

    fun missing(ctx: Context, size: String): List<ModelFile> =
        files(ctx, size).filter { !it.file.exists() || it.file.length() == 0L }

    fun ready(ctx: Context, size: String): Boolean = missing(ctx, size).isEmpty()

    /** Yuklab olish; uzilib qolsa davom ettiriladi (.part fayldan). */
    fun download(
        ctx: Context,
        size: String,
        onProgress: (name: String, done: Long, total: Long, index: Int, count: Int) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val list = missing(ctx, size)
        list.forEachIndexed { i, mf ->
            if (cancelled()) return
            mf.file.parentFile?.mkdirs()
            val part = File(mf.file.path + ".part")
            var attempt = 0
            while (true) {
                try {
                    fetch(mf.url, part, mf.file.name, i, list.size, onProgress, cancelled)
                    break
                } catch (e: Exception) {
                    attempt++
                    if (attempt >= 6 || cancelled()) throw e
                    Thread.sleep(3000L * attempt)
                }
            }
            if (cancelled()) return
            if (!part.renameTo(mf.file)) throw IOException("Faylni saqlab bo'lmadi: ${mf.file.name}")
        }
    }

    private fun fetch(
        url: String,
        part: File,
        name: String,
        idx: Int,
        count: Int,
        onProgress: (String, Long, Long, Int, Int) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val existing = if (part.exists()) part.length() else 0L
        var u = URL(url)
        var redirects = 0
        var conn: HttpURLConnection
        while (true) {
            conn = u.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc == null || ++redirects > 10) throw IOException("Yo'naltirish xatosi: $url")
                u = URL(u, loc)
                continue
            }
            if (code == 416) { // fayl allaqachon to'liq
                conn.disconnect()
                return
            }
            if (code != 200 && code != 206) {
                conn.disconnect()
                throw IOException("HTTP $code: $name")
            }
            break
        }
        val append = conn.responseCode == 206
        val len = conn.contentLengthLong
        val total = if (len < 0) -1L else if (append) existing + len else len
        var done = if (append) existing else 0L
        try {
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        if (cancelled()) return
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - last > 300) {
                            last = now
                            onProgress(name, done, total, idx, count)
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (total > 0 && done < total) throw IOException("Yuklash to'liq emas: $name")
    }

    /** Ilova ichidagi VAD va o'zbekcha ovoz modelini fayllarga ko'chirish (ONNX fayl yo'li bilan ochiladi). */
    fun copyAssets(ctx: Context) {
        val stamp = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        } catch (e: Exception) { 0L }
        val force = prefs(ctx).getLong("assetsStamp", -1L) != stamp
        copyAsset(ctx, "silero_vad.onnx", vadFile(ctx), force)
        for (name in listOf("model.onnx", "vocab.json", "meta.json")) {
            copyAsset(ctx, "tts_uz/$name", File(ttsDir(ctx), name), force)
        }
        prefs(ctx).edit().putLong("assetsStamp", stamp).apply()
    }

    private fun copyAsset(ctx: Context, path: String, dest: File, force: Boolean) {
        if (!force && dest.exists() && dest.length() > 0) return
        try {
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".tmp")
            ctx.assets.open(path).use { input ->
                FileOutputStream(tmp).use { input.copyTo(it, 1 shl 16) }
            }
            dest.delete()
            tmp.renameTo(dest)
        } catch (e: IOException) {
            // Asset yo'q (masalan, o'zbekcha ovoz modeli yig'ishda tayyorlanmagan) — tizim ovoziga o'tiladi
        }
    }
}
