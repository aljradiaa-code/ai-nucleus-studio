package com.ainucleus.studio.data.download

import android.app.*
import android.content.*
import android.os.*
import androidx.core.app.NotificationCompat
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.MainActivity
import kotlinx.coroutines.*

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<Long, Job>()
    private lateinit var downloader: ResumableDownloader
    override fun onCreate() { super.onCreate(); downloader = ResumableDownloader(this, (application as AIApplication).database.modelDao()) }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val modelId = intent?.getLongExtra(EXTRA_MODEL_ID, -1L) ?: -1L
        when (intent?.action ?: ACTION_START) {
            ACTION_START, ACTION_RESUME -> { startForeground(NOTIF_ID, buildNotification(0)); if (jobs[modelId]?.isActive != true) { jobs[modelId] = scope.launch { downloader.resume(modelId); downloader.startDownload(modelId, scope); stopForegroundIfDone() } } }
            ACTION_PAUSE -> downloader.pause(modelId)
            ACTION_CANCEL -> { downloader.cancel(modelId); jobs[modelId]?.cancel() }
        }
        return START_STICKY
    }
    private fun stopForegroundIfDone() { if (jobs.values.none { it.isActive }) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } }
    private fun buildNotification(percent: Int): Notification { val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT); return NotificationCompat.Builder(this, AIApplication.CHANNEL_DOWNLOAD).setContentTitle("تنزيل النموذج").setContentText("جارٍ التنزيل… $percent%").setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setProgress(100, percent, false).setContentIntent(pi).build() }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        const val EXTRA_MODEL_ID = "model_id"; const val ACTION_START = "start"; const val ACTION_PAUSE = "pause"; const val ACTION_RESUME = "resume"; const val ACTION_CANCEL = "cancel"; const val NOTIF_ID = 1001
        fun start(ctx: Context, modelId: Long) { val i = Intent(ctx, DownloadService::class.java).apply { action = ACTION_START; putExtra(EXTRA_MODEL_ID, modelId) }; if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i) }
        fun pause(ctx: Context, modelId: Long) { ctx.startService(Intent(ctx, DownloadService::class.java).apply { action = ACTION_PAUSE; putExtra(EXTRA_MODEL_ID, modelId) }) }
        fun resume(ctx: Context, modelId: Long) { val i = Intent(ctx, DownloadService::class.java).apply { action = ACTION_RESUME; putExtra(EXTRA_MODEL_ID, modelId) }; if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i) }
        fun cancel(ctx: Context, modelId: Long) { ctx.startService(Intent(ctx, DownloadService::class.java).apply { action = ACTION_CANCEL; putExtra(EXTRA_MODEL_ID, modelId) }) }
    }
}
