package com.muteads.space

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class AdMonitorService : Service() {

    companion object {
        private const val CHANNEL_ID = "muteads_space_channel"
        private const val NOTIFICATION_ID = 101
        private const val SPOTIFY_PACKAGE = "com.spotify.music"
        private const val RESTART_COOLDOWN_MS = 15_000L

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var lastRestartTime = 0L
    private var receiverRegistered = false

    private val spotifyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            if (intent.action != "com.spotify.music.metadatachanged") return

            val trackId = intent.getStringExtra("id") ?: ""
            val artist = intent.getStringExtra("artist") ?: ""
            val album = intent.getStringExtra("album") ?: ""
            val track = intent.getStringExtra("track") ?: ""
            val lengthMs = intent.getIntExtra("length", 0)

            val isAd = trackId.contains(":ad:", ignoreCase = true) ||
                track.equals("Advertisement", ignoreCase = true) ||
                (track.equals("Spotify", ignoreCase = true) && artist.isBlank()) ||
                (artist.equals("Spotify", ignoreCase = true) && album.isBlank()) ||
                (artist.isBlank() && album.isBlank() && (track.isNotBlank() || lengthMs in 1..120_000))

            val status = if (isAd) {
                "Ad detected: '$track' (id=$trackId)"
            } else {
                "Playing: '$track' by '$artist' (len=${lengthMs / 1000}s)"
            }
            updateNotification(status)

            if (isAd) {
                triggerSpotifyRestart()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        val filter = IntentFilter("com.spotify.music.metadatachanged")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(spotifyReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(spotifyReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        if (receiverRegistered) {
            runCatching { unregisterReceiver(spotifyReceiver) }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun triggerSpotifyRestart() {
        val now = System.currentTimeMillis()
        if (now - lastRestartTime < RESTART_COOLDOWN_MS) return
        lastRestartTime = now

        AppRestartAccessibilityService.requestForceStopAndRelaunch(SPOTIFY_PACKAGE, this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Media Space Ad Monitor",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(
        text: String = "Monitoring Spotify for ads (auto close & reopen)"
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MuteAds Space Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .build()
    }
}
