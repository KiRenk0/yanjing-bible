package org.yanjing.app.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.yanjing.app.R
import org.yanjing.app.core.semantic.SemanticIndex
import org.yanjing.app.update.DownloadRoute
import org.yanjing.app.update.UpdatePolicy
import org.yanjing.app.update.UpdateTransport
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

data class EnglishPackState(val installed: Boolean = false, val progress: Int? = null, val message: Int? = null)

/**
 * The optional English search pack: one file whose size and SHA-256 are fixed in the app. It is fetched only
 * when the reader asks for it, and searching with it afterwards is offline like everything else.
 */
class EnglishPack(context: Context, private val transport: UpdateTransport = UpdateTransport(),
                  manifest: String? = null) {
    private class Part(val name: String, val offset: Long, val bytes: Long, val sha256: String)
    private val app = context.applicationContext
    private val root = JSONObject(manifest ?: app.assets.open("semantic/english-pack.json").bufferedReader().use { it.readText() })
    val bytes = root.getLong("bytes")
    val dimensions = root.getInt("dimensions")
    val queryPrefix: String = root.getString("queryPrefix")
    private val sha256 = root.getString("sha256")
    private val url = root.getString("url")
    private val parts = root.getJSONArray("files").let { list ->
        List(list.length()) { list.getJSONObject(it) }.map { Part(it.getString("name"), it.getLong("offset"), it.getLong("bytes"), it.getString("sha256")) }
    }
    private val base get() = File(app.noBackupFilesDir, "english")
    private val directory get() = File(base, sha256.take(16))
    private val mutable = MutableStateFlow(EnglishPackState(installed()))
    val state = mutable.asStateFlow()

    /** Every part was verified before the directory was put in place, so sizes are enough here. */
    fun installed() = parts.all { File(directory, it.name).length() == it.bytes }
    fun file(name: String): File = File(directory, parts.first { it.name == name }.name)

    suspend fun install(route: DownloadRoute) = withContext(Dispatchers.IO) {
        if (mutable.value.progress != null || installed()) return@withContext
        mutable.value = EnglishPackState(progress = 0)
        val download = File(base, "download-${sha256.take(16)}.part")
        try {
            base.mkdirs()
            if (base.usableSpace < 2 * bytes) { fail(R.string.english_no_space); return@withContext }
            var failure: Exception? = null
            for (source in UpdatePolicy.packUrls(url, route)) {
                try {
                    transport.download(source, bytes, download) { mutable.value = EnglishPackState(progress = it) }
                    // A mirror can return a complete but altered file; discard it and try the next source.
                    if (UpdatePolicy.sha256(download) == sha256) { failure = null; break }
                    download.delete()
                    failure = IOException("checksum")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { failure = error }
            }
            if (failure != null) { fail(R.string.english_download_failed); return@withContext }
            unpack(download)
            mutable.value = EnglishPackState(installed = true)
        } catch (cancelled: CancellationException) {
            // The partial file stays, so the next attempt resumes.
            mutable.value = EnglishPackState(installed = installed())
            throw cancelled
        } catch (_: Exception) { fail(R.string.english_download_failed) }
    }

    private fun fail(message: Int) { mutable.value = EnglishPackState(installed = installed(), message = message) }

    private suspend fun unpack(download: File) {
        val temporary = File(base, "unpacking").apply { deleteRecursively(); check(mkdirs()) }
        try {
            RandomAccessFile(download, "r").use { input ->
                for (part in parts) {
                    val target = File(temporary, part.name)
                    input.seek(part.offset)
                    target.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        var left = part.bytes
                        while (left > 0) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                            check(count > 0)
                            output.write(buffer, 0, count)
                            left -= count
                        }
                    }
                    check(UpdatePolicy.sha256(target) == part.sha256)
                }
            }
            directory.deleteRecursively()
            check(temporary.renameTo(directory))
            download.delete()
            base.listFiles()?.filter { it != directory }?.forEach { it.deleteRecursively() }
        } finally { temporary.deleteRecursively() }
    }

    suspend fun remove() = withContext(Dispatchers.IO) {
        base.deleteRecursively()
        mutable.value = EnglishPackState(installed())
    }

    fun openIndex() = file("kjv.i8").inputStream()

    companion object {
        /** Lowest similarity worth showing. Chosen before the evaluation was run and not adjusted afterwards. */
        const val MIN_COSINE = 0.62f
        const val MAX_GAP = 0.10f

        /** English letters without Chinese, Arabic or other scripts. */
        fun accepts(query: String): Boolean = query.count { it in 'a'..'z' || it in 'A'..'Z' } >= 3 &&
            query.all { !it.isLetter() || Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
    }
}
