package com.personal.fastdl

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class DownloadWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    companion object {
        const val KEY_URL = "url"
        const val KEY_PROGRESS = "progress"
        const val KEY_STATUS = "status"
        const val KEY_ERROR = "error"
        private val engineLock = Mutex()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = UrlValidator.extractValidUrl(inputData.getString(KEY_URL))
            ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "Invalid HTTPS URL"))
        val dir = File(applicationContext.cacheDir, "fastdl_$id")
        var stage = "Setup"
        var updateFailed = false
        try {
            check(dir.mkdirs() || dir.isDirectory) { "Cannot open cache" }
            engineLock.withLock {
                val engine = YoutubeDL.getInstance()
                engine.init(applicationContext)
                val prefs = applicationContext.getSharedPreferences("fastdl_updates", Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                if (now - prefs.getLong("checked", 0L) !in 0L..86399999L) {
                    setProgress(workDataOf(KEY_PROGRESS to 2f, KEY_STATUS to "Checking yt-dlp..."))
                    try {
                        engine.updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                        prefs.edit().putLong("checked", now).apply()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        updateFailed = true
                    }
                }
                ensureActive()
                stage = "Download"
                val request = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--restrict-filenames")
                    addOption("--socket-timeout", "20")
                    addOption("--retries", "3")
                    // Use a single file with both video and audio. No FFmpeg required.
                    addOption("-f", "best[ext=mp4][vcodec^=avc1]/best[ext=mp4]/best[ext=webm]/best[ext=3gp]")
                    addOption("-o", File(dir, "%(title).60s_%(id)s.%(ext)s").absolutePath)
                }
                setProgress(workDataOf(KEY_PROGRESS to 3f, KEY_STATUS to "Connecting..."))
                engine.execute(request, "fastdl_$id") { percent, _, _ ->
                    if (percent.isFinite()) {
                        setProgressAsync(workDataOf(KEY_PROGRESS to percent.coerceIn(3f, 95f),
                            KEY_STATUS to "Downloading..."))
                    }
                }
            }
            ensureActive()
            val file = dir.listFiles()?.singleOrNull {
                it.isFile && it.length() > 0 && it.extension.lowercase() in setOf("mp4", "webm", "3gp")
            } ?: error("No complete video file found")
            stage = "Gallery"
            setProgress(workDataOf(KEY_PROGRESS to 97f, KEY_STATUS to "Saving..."))
            saveVideo(file)
            val status = if (Build.VERSION.SDK_INT >= 29) "Saved to Movies/FastDL" else "Saved to Gallery"
            Result.success(workDataOf(KEY_PROGRESS to 100f, KEY_STATUS to status))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val lines = e.message.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
            val reason = lines.lastOrNull { it.contains("ERROR:", true) }
                ?: lines.lastOrNull() ?: e.javaClass.simpleName
            val note = if (updateFailed) " (yt-dlp update also failed)" else ""
            Result.failure(workDataOf(KEY_ERROR to "$stage: ${reason.take(400)}$note"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun saveVideo(file: File) {
        val resolver = applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, when (file.extension.lowercase()) {
                "webm" -> "video/webm"
                "3gp" -> "video/3gpp"
                else -> "video/mp4"
            })
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/FastDL")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Cannot create video")
        try {
            val output = resolver.openOutputStream(uri) ?: error("Cannot write video")
            output.use { out -> file.inputStream().use { input -> check(input.copyTo(out) == file.length()) } }
            if (Build.VERSION.SDK_INT >= 29) {
                val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                check(resolver.update(uri, ready, null, null) > 0) { "Cannot publish video" }
            }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}
