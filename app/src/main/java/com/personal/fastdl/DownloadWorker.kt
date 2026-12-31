package com.personal.fastdl

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val rawUrl = inputData.getString(KEY_URL)
        val validUrl = UrlValidator.extractValidUrl(rawUrl)
            ?: return@withContext Result.failure(
                workDataOf(KEY_ERROR to "Invalid HTTPS URL")
            )

        val tempDir = File(applicationContext.cacheDir, "fastdl_temp").apply {
            if (!exists()) mkdirs()
        }

        try {
            setProgress(workDataOf(KEY_PROGRESS to 2f, KEY_STATUS to "Connecting..."))

            // Initialize yt-dlp runtime safely once per process
            YoutubeDL.getInstance().init(applicationContext)

            val outputTemplate = File(tempDir, "%(title).60s_%(id)s.%(ext)s").absolutePath
            val request = YoutubeDLRequest(validUrl).apply {
                addOption("-o", outputTemplate)
                // Prefer universally playable H.264 (avc1) MP4; TikTok returns clean stream when available
                addOption("-f", "best[ext=mp4][vcodec^=avc1]/best[ext=mp4]/best")
                addOption("--no-playlist")
                addOption("--restrict-filenames")
                addOption("--socket-timeout", "20")
                addOption("--retries", "3")
            }

            val processId = "fastdl_${System.currentTimeMillis()}"
            YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
                val pct = progress.coerceIn(0f, 95f)
                val statusMsg = if (line.isNotBlank()) "Process..." else "Downloading..."
                setProgressAsync(
                    Data.Builder()
                        .putFloat(KEY_PROGRESS, pct)
                        .putString(KEY_STATUS, statusMsg)
                        .build()
                )
            }

            val downloadedFile = tempDir.listFiles()
                ?.filter { it.isFile && it.length() > 0L }
                ?.maxByOrNull { it.lastModified() }
                ?: return@withContext Result.failure(
                    workDataOf(KEY_ERROR to "Output file not found")
                )

            setProgress(workDataOf(KEY_PROGRESS to 97f, KEY_STATUS to "Saving to Gallery..."))

            val saved = saveToGallery(downloadedFile)
            downloadedFile.delete()

            if (saved) {
                Result.success(
                    workDataOf(
                        KEY_PROGRESS to 100f,
                        KEY_STATUS to "Saved to Movies/FastDL"
                    )
                )
            } else {
                Result.failure(workDataOf(KEY_ERROR to "Could not save to Gallery"))
            }
        } catch (e: Exception) {
            tempDir.listFiles()?.forEach { runCatching { it.delete() } }
            val msg = e.message?.lineSequence()?.firstOrNull()?.take(48) ?: "Download failed"
            Result.failure(workDataOf(KEY_ERROR to msg))
        }
    }

    private fun saveToGallery(sourceFile: File): Boolean {
        val resolver = applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/FastDL"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false

        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 8192)
                }
            } ?: return false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            }
            true
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }

    companion object {
        const val KEY_URL = "url"
        const val KEY_PROGRESS = "progress"
        const val KEY_STATUS = "status"
        const val KEY_ERROR = "error"
    }
}
