package com.yuwen.app.music

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow

data class MediaSnapshot(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val positionMs: Long,
    val isPlaying: Boolean,
    val updatedAt: Long = System.currentTimeMillis()
)

class MediaSyncService : NotificationListenerService() {
    private var sessionManager: MediaSessionManager? = null
    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        updateSnapshot(controllers.orEmpty())
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        try {
            sessionManager = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            sessionManager?.addOnActiveSessionsChangedListener(sessionListener, ComponentName(this, MediaSyncService::class.java))
        } catch (_: Exception) {}
        refreshNow()
    }

    override fun onDestroy() {
        try { sessionManager?.removeOnActiveSessionsChangedListener(sessionListener) } catch (_: Exception) {}
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        refreshNow()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) { refreshNow() }
    override fun onNotificationRemoved(sbn: StatusBarNotification?) { refreshNow() }

    private fun controllers(): List<MediaController> {
        return try {
            sessionManager?.getActiveSessions(ComponentName(this, MediaSyncService::class.java)).orEmpty()
        } catch (_: Exception) { emptyList() }
    }

    private fun updateSnapshot(controllers: List<MediaController>) {
        val chosen = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: controllers.firstOrNull()
        if (chosen == null) { current.value = null; return }
        current.value = buildSnapshot(chosen)
    }

    fun refreshNow() { updateSnapshot(controllers()) }

    private fun buildSnapshot(c: MediaController): MediaSnapshot {
        val meta = c.metadata
        val st = c.playbackState
        val dur = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        var pos = st?.position ?: 0L
        if (st?.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
            pos += ((System.currentTimeMillis() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        if (dur > 0) pos = pos.coerceIn(0L, dur)
        val pm = packageManager
        val label = try { pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() } catch (_: Exception) { c.packageName }
        return MediaSnapshot(
            packageName = c.packageName, appLabel = label,
            title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "未知名称",
            artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
            album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "",
            durationMs = dur, positionMs = pos, isPlaying = st?.state == PlaybackState.STATE_PLAYING
        )
    }

    fun control(action: String, query: String = "", positionMs: Long = 0L): Boolean {
        val cs = controllers()
        val c = cs.firstOrNull { it.packageName == current.value?.packageName } ?: cs.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: cs.firstOrNull()
        val tc = c?.transportControls ?: return false
        try {
            when (action) {
                "play" -> tc.play()
                "pause" -> tc.pause()
                "next" -> tc.skipToNext()
                "prev" -> tc.skipToPrevious()
                "seek" -> tc.seekTo(positionMs)
                "search" -> tc.playFromSearch(query, null)
            }
            refreshNow()
            return true
        } catch (_: Exception) { return false }
    }

    companion object {
        var instance: MediaSyncService? = null
        val current = MutableStateFlow<MediaSnapshot?>(null)

        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(context.packageName + "/")
        }

        fun openSettings(context: Context) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
