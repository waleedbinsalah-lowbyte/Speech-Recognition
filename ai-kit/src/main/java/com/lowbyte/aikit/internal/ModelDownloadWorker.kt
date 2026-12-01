package com.lowbyte.aikit.internal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lowbyte.aikit.AiKitConfig
import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.ModelDownloadState
import com.lowbyte.aikit.ModelManager
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.CancellationException

/**
 * Downloads one model in the background with WorkManager, as a foreground service with a
 * progress notification. Network errors end in [Result.retry]: WorkManager tries again later
 * and the download continues from the bytes already saved.
 */
internal class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val model = WhisperModel.valueOf(params.inputData.getString(KEY_MODEL)!!)
    private val notificationId = NOTIFICATION_BASE + model.ordinal

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL)!!
        val sha = inputData.getString(KEY_SHA256)
        val showNotification = inputData.getBoolean(KEY_NOTIFY, true)
        val models = ModelManager(applicationContext, AiKitConfig(model = model))
        if (showNotification) runCatching { setForeground(foregroundInfo(0, 0)) }

        var lastPercent = -1
        return try {
            models.download(model, url, sha).collect { state ->
                when (state) {
                    is ModelDownloadState.Downloading -> {
                        val percent = state.percent
                        if (percent != lastPercent) {
                            lastPercent = percent
                            setProgress(workDataOf(KEY_BYTES to state.bytesDownloaded, KEY_TOTAL to state.totalBytes))
                            if (showNotification) runCatching { setForeground(foregroundInfo(state.bytesDownloaded, state.totalBytes)) }
                        }
                    }
                    ModelDownloadState.Verifying -> setProgress(workDataOf(KEY_VERIFYING to true))
                    else -> Unit
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiKitException.DownloadFailed) {
            // HTTP 4xx will not get better by waiting; everything else is retried later.
            if (e.httpCode != null && e.httpCode in 400..499 && e.httpCode != 408 && e.httpCode != 429) failure(e)
            else if (runAttemptCount + 1 >= MAX_RUNS) failure(e)
            else Result.retry()
        } catch (e: Exception) {
            failure(e)
        }
    }

    private fun failure(e: Exception) = Result.failure(
        workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName), KEY_ERROR_TYPE to e.javaClass.simpleName),
    )

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(0, 0)

    private fun foregroundInfo(bytes: Long, total: Long): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Speech model download", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val percent = if (total > 0) (bytes * 100 / total).toInt() else 0
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading speech model")
            .setContentText(
                if (total > 0) "%.0f of %.0f MB".format(bytes / 1e6, total / 1e6) else model.fileName,
            )
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    companion object {
        const val KEY_MODEL = "model"
        const val KEY_URL = "url"
        const val KEY_SHA256 = "sha256"
        const val KEY_NOTIFY = "notify"
        const val KEY_BYTES = "bytes"
        const val KEY_TOTAL = "total"
        const val KEY_VERIFYING = "verifying"
        const val KEY_ERROR = "error"
        const val KEY_ERROR_TYPE = "errorType"
        const val CHANNEL_ID = "aikit_model_download"
        private const val NOTIFICATION_BASE = 0x41494B00
        /** After this many runs (each with its own HTTP retries) the download gives up. */
        const val MAX_RUNS = 8

        fun uniqueName(model: WhisperModel) = "aikit-model-download-${model.name.lowercase()}"

        fun input(model: WhisperModel, url: String, sha256: String?, notify: Boolean): Data =
            workDataOf(KEY_MODEL to model.name, KEY_URL to url, KEY_SHA256 to sha256, KEY_NOTIFY to notify)
    }
}
