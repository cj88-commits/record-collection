package com.recordcollection.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.recordcollection.app.RecordCollectionApp
import com.recordcollection.app.data.api.SubsonicApiClient
import com.recordcollection.app.data.api.auth.TrustAllCerts
import com.recordcollection.app.data.datastore.DownloadConfigStore
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.data.db.entity.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val albumId = inputData.getString(KEY_ALBUM_ID) ?: return Result.failure()
        val app = applicationContext as RecordCollectionApp
        val db = app.database

        val config = withContext(Dispatchers.IO) {
            ServerConfigStore(app).serverConfig.first()
        }
        if (!config.isConfigured) {
            Timber.tag("[Download]").w("Server not configured — aborting download for album %s", albumId)
            return Result.failure()
        }

        val downloadConfigStore = DownloadConfigStore(app)
        val downloadFormat = withContext(Dispatchers.IO) { downloadConfigStore.downloadFormat.first() }
        val downloadMaxBitRate = withContext(Dispatchers.IO) { downloadConfigStore.downloadMaxBitRate.first() }

        val album = withContext(Dispatchers.IO) { db.albumDao().getById(albumId) }
        if (album == null) {
            Timber.tag("[Download]").w("Album %s not found — aborting", albumId)
            return Result.failure()
        }

        val songs = withContext(Dispatchers.IO) { db.songDao().getByAlbum(albumId) }
        if (songs.isEmpty()) {
            Timber.tag("[Download]").w("No songs found for album %s — aborting", albumId)
            return Result.failure()
        }

        // Check available storage before starting
        val estimated = StorageUtils.estimatedAlbumBytes(songs)
        if (!StorageUtils.hasEnoughStorage(applicationContext, estimated)) {
            Timber.tag("[Download]").w("Insufficient storage for album %s (~%d bytes needed)", albumId, estimated)
            withContext(Dispatchers.IO) {
                db.albumDao().updateDownloadState(albumId, DownloadState.FAILED, 0)
            }
            return Result.failure(workDataOf(KEY_ERROR to ERROR_STORAGE))
        }

        // Run as a foreground service with a progress notification, so Android doesn't stop a long
        // album after ten minutes. If Android refuses (app in the background), carry on without.
        publishProgress(album.title, 0)

        val okHttpClient = buildDownloadClient(config.serverUrl)
        val apiClient = SubsonicApiClient(config)
        val downloadDir = File(applicationContext.filesDir, "downloads/$albumId").also { it.mkdirs() }

        // Split into already-done and still-needed tracks
        val (alreadyDone, toDownload) = withContext(Dispatchers.IO) {
            songs.partition { song ->
                !song.localFilePath.isNullOrEmpty() && File(song.localFilePath).exists()
            }
        }
        val alreadyCount = alreadyDone.size

        // Start progress from wherever we left off, not from 0
        val initialProgress = if (songs.isNotEmpty()) alreadyCount * 100 / songs.size else 0
        withContext(Dispatchers.IO) {
            db.albumDao().updateDownloadState(albumId, DownloadState.DOWNLOADING, initialProgress)
        }

        if (toDownload.isEmpty()) {
            Timber.tag("[Download]").d("All tracks already present for album %s", albumId)
            withContext(Dispatchers.IO) {
                db.albumDao().updateDownloadComplete(albumId, DownloadState.COMPLETE, 100, System.currentTimeMillis())
            }
            return Result.success()
        }

        var successCount = 0
        var failCount = 0

        for ((index, song) in toDownload.withIndex()) {
            if (isStopped) {
                Timber.tag("[Download]").d("Worker stopped at track %d/%d for album %s", index, toDownload.size, albumId)
                break
            }

            try {
                val streamUrl = apiClient.streamUrl(song.id, format = downloadFormat, maxBitRate = downloadMaxBitRate)
                val ext = song.suffix?.takeIf { it.isNotEmpty() } ?: "mp3"
                val destFile = File(downloadDir, "${song.id}.$ext")
                val tempFile = File(downloadDir, "${song.id}.tmp")

                // A dropped connection or a server hiccup retries the track a couple of times.
                val ok = withRetries(MAX_RETRIES) {
                    val request = Request.Builder().url(streamUrl).build()
                    val response = withContext(Dispatchers.IO) { okHttpClient.newCall(request).execute() }
                    if (!response.isSuccessful) {
                        val code = response.code
                        response.close()
                        if (code >= 500) throw IOException("HTTP $code")   // worth retrying
                        Timber.tag("[Download]").e("HTTP %d downloading song %s", code, song.id)
                        return@withRetries false                          // e.g. 404: retrying won't help
                    }
                    withContext(Dispatchers.IO) {
                        response.body!!.use { body ->
                            tempFile.outputStream().use { out ->
                                body.byteStream().copyTo(out)
                            }
                        }
                        if (!tempFile.renameTo(destFile)) throw IOException("could not move ${tempFile.name} into place")
                        db.songDao().updateLocalFilePath(song.id, destFile.absolutePath)
                    }
                    true
                }
                if (!ok) {
                    failCount++
                    continue
                }

                successCount++
                Timber.tag("[Download]").d("Track %d/%d done: %s", index + 1, toDownload.size, song.title)

                // Progress is fraction of ALL songs, not just the remaining batch
                val progress = (alreadyCount + successCount) * 100 / songs.size
                withContext(Dispatchers.IO) {
                    db.albumDao().updateDownloadState(albumId, DownloadState.DOWNLOADING, progress)
                }
                publishProgress(album.title, progress)

            } catch (e: Exception) {
                Timber.tag("[Download]").e(e, "Failed to download song %s", song.id)
                failCount++
            }
        }

        val finalState = when {
            isStopped -> if (successCount > 0) DownloadState.PARTIAL else DownloadState.NONE
            failCount == 0 -> DownloadState.COMPLETE
            successCount == 0 -> DownloadState.FAILED
            else -> DownloadState.PARTIAL
        }

        // NonCancellable: when Android stops the job this coroutine is already cancelled, and without
        // it the final state was never saved, leaving the record stuck on "downloading".
        withContext(NonCancellable + Dispatchers.IO) {
            if (finalState == DownloadState.COMPLETE) {
                db.albumDao().updateDownloadComplete(albumId, finalState, 100, System.currentTimeMillis())
            } else {
                val progress = (alreadyCount + successCount) * 100 / songs.size
                db.albumDao().updateDownloadState(albumId, finalState, progress)
            }
        }

        Timber.tag("[Download]").d(
            "Album %s finished: state=%s success=%d fail=%d",
            albumId, finalState, successCount, failCount,
        )

        return if (failCount == 0 && !isStopped) Result.success() else Result.failure()
    }

    /** Runs [block], retrying [times] more times with a short pause when it throws an IOException. */
    private suspend fun <T> withRetries(times: Int, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: IOException) {
                if (isStopped || attempt >= times) throw e
                attempt++
                Timber.tag("[Download]").w(e, "Retrying (%d/%d)", attempt, times)
                delay(1500L * attempt)
            }
        }
    }

    // ─── Foreground notification ─────────────────────────────────────────────

    private suspend fun publishProgress(title: String, percent: Int) {
        try {
            setForeground(foregroundInfo(title, percent))
        } catch (e: Exception) {
            // Not allowed to start a foreground service right now; the download still runs.
            Timber.tag("[Download]").d("No foreground notification: %s", e.javaClass.simpleName)
        }
    }

    private fun foregroundInfo(title: String, percent: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $title")
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
        val id = NOTIFICATION_ID
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    private fun buildDownloadClient(serverUrl: String): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
        val host = runCatching { URL(serverUrl).host }.getOrNull()
        if (host != null && TrustAllCerts.isPrivateHost(host)) {
            TrustAllCerts.applyTrustAll(builder)
        }
        return builder.build()
    }

    companion object {
        const val KEY_ALBUM_ID = "albumId"
        const val KEY_ERROR = "error"
        const val ERROR_STORAGE = "insufficient_storage"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 7201
        private const val MAX_RETRIES = 2
    }
}
