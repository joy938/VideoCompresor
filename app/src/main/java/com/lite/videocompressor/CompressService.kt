package com.lite.videocompressor

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder

class CompressService : Service() {

    companion object {
        const val CHANNEL_ID = "compress_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_CANCEL = "ACTION_CANCEL"
        const val ACTION_UPDATE = "com.lite.videocompressor.UPDATE"

        @Volatile var isRunning = false
        @Volatile var cancelRequested = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Video Compression", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelRequested = true
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (isRunning) return START_NOT_STICKY
                val uriStrings = intent.getStringArrayListExtra("uris") ?: return START_NOT_STICKY
                val useHevc = intent.getBooleanExtra("hevc", true)
                val maxHeight = intent.getIntExtra("maxHeight", 1080)
                val bitrate = intent.getIntExtra("bitrate", 2_500_000)
                val audioMode = AudioMode.values()[intent.getIntExtra("audioMode", 0)]

                val config = CompressConfig(useHevc, maxHeight, bitrate, audioMode)
                val uris = uriStrings.map { Uri.parse(it) }

                isRunning = true
                cancelRequested = false
                startForeground(NOTIF_ID, buildNotification("Preparing...", 0))

                Thread {
                    var totalOrig = 0L
                    var totalOut = 0L
                    var lastOutUri: Uri? = null
                    var lastCodec = ""
                    var completed = 0

                    for ((index, uri) in uris.withIndex()) {
                        if (cancelRequested) break
                        val res = VideoCompressorEngine.compress(
                            this,
                            uri,
                            config,
                            { cancelRequested }
                        ) { pct ->
                            val msg = "Compressing ${index + 1}/${uris.size} ($pct%)"
                            updateNotification(msg, pct)
                            sendUpdate("PROGRESS", pct, msg, null, 0, 0, "")
                        }

                        if (res.success) {
                            completed++
                            totalOrig += res.originalBytes
                            totalOut += res.outputBytes
                            lastOutUri = res.outputUri
                            lastCodec = res.usedCodec
                        }
                    }

                    isRunning = false
                    if (cancelRequested) {
                        sendUpdate("CANCELLED", 0, "Compression cancelled", null, 0, 0, "")
                    } else {
                        sendUpdate("DONE", 100, "Done $completed/${uris.size}", lastOutUri?.toString(), totalOrig, totalOut, lastCodec)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }.start()
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(text: String, progress: Int): Notification {
        val cancelIntent = Intent(this, CompressService::class.java).apply { action = ACTION_CANCEL }
        val cancelPending = PendingIntent.getService(this, 0, cancelIntent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Video Compressor")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setProgress(100, progress, false)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPending)
            .build()
    }

    private fun updateNotification(text: String, progress: Int) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text, progress))
    }

    private fun sendUpdate(
        status: String,
        progress: Int,
        message: String,
        outUri: String?,
        origBytes: Long,
        outBytes: Long,
        codec: String
    ) {
        sendBroadcast(Intent(ACTION_UPDATE).apply {
            setPackage(packageName)
            putExtra("status", status)
            putExtra("progress", progress)
            putExtra("message", message)
            putExtra("outUri", outUri)
            putExtra("origBytes", origBytes)
            putExtra("outBytes", outBytes)
            putExtra("codec", codec)
        })
    }
}
