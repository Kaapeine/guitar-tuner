package com.vathsa.tuner.audio

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The stem separation model: too big to ship in the app, so it's downloaded from the project's
 * GitHub releases the first time it's needed. This is the app's only network use.
 */
class StemModel(context: Context) {
    // Not backed up: it can always be downloaded again.
    private val dir = File(context.noBackupFilesDir, "models")
    val file = File(dir, NAME)
    private val part = File(dir, "$NAME.part")

    val downloaded: Boolean get() = file.length() == SIZE

    /**
     * Downloads the model, carrying on from an interrupted download. Blocks. [onProgress] gets
     * 0..1 and may throw to stop. The file only appears under its name once its hash matches.
     */
    fun download(onProgress: (Float) -> Unit) {
        dir.mkdirs()
        if (part.length() > SIZE) part.delete()
        if (dir.usableSpace < SIZE - part.length() + SPARE_BYTES) throw IOException("Not enough storage for the download")
        if (part.length() < SIZE) fetch(onProgress)
        if (part.length() != SIZE || sha256(part) != SHA256) {
            part.delete()
            throw IOException("The download was damaged. Try again")
        }
        if (!part.renameTo(file)) throw IOException("Couldn't save the download")
    }

    private fun fetch(onProgress: (Float) -> Unit) {
        val have = part.length()
        val c = URL(URL_).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val code = try {
                c.responseCode
            } catch (e: IOException) {
                throw IOException("Couldn't download: check your internet connection", e)
            }
            val append = code == HttpURLConnection.HTTP_PARTIAL
            if (!append && code != HttpURLConnection.HTTP_OK) throw IOException("Couldn't download (error $code)")
            var total = if (append) have else 0L
            try {
                FileOutputStream(part, append).use { out ->
                    c.inputStream.use { input ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > SIZE) break
                            out.write(buf, 0, n)
                            onProgress(total.toFloat() / SIZE)
                        }
                    }
                }
            } catch (e: IOException) {
                throw IOException("The download was interrupted. Try again to carry on", e)
            }
            if (total < SIZE) throw IOException("The download was interrupted. Try again to carry on")
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val NAME = "htdemucs_6s_core_v1.onnx"
        private const val URL_ = "https://github.com/Kaapeine/guitar-tuner/releases/download/model-htdemucs6s-v1/$NAME"
        private const val SHA256 = "85b9d8024294fd5ba8e82b71e30c7a43a04514263d86cd30d8f05586b30d0656"
        private const val SIZE = 89_237_052L
        private const val SPARE_BYTES = 50_000_000L
        const val SIZE_MB = 89
    }
}
