package com.yuwen.app.music

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class LocalTrack(val uri: String, val title: String, val artist: String, val durationMs: Long = 0L)
data class LocalPlayerState(
    val tracks: List<LocalTrack> = emptyList(),
    val index: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

object LocalMusicPlayer {
    private const val PREF = "yuwen_local_music"
    private var player: MediaPlayer? = null
    val state = MutableStateFlow(LocalPlayerState())
    private var contextRef: Context? = null

    fun init(context: Context) {
        contextRef = context.applicationContext
        val json = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("tracks", "[]") ?: "[]"
        val arr = try { JSONArray(json) } catch (_: Exception) { JSONArray() }
        val tracks = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            LocalTrack(o.optString("uri"), o.optString("title"), o.optString("artist"), o.optLong("durationMs", 0L))
        }
        state.value = state.value.copy(tracks = tracks)
    }

    private fun persist(tracks: List<LocalTrack>) {
        val arr = JSONArray()
        tracks.forEach { arr.put(JSONObject().put("uri", it.uri).put("title", it.title).put("artist", it.artist).put("durationMs", it.durationMs)) }
        contextRef?.getSharedPreferences(PREF, Context.MODE_PRIVATE)?.edit()?.putString("tracks", arr.toString())?.apply()
    }

    fun addUris(context: Context, uris: List<Uri>): Int {
        init(context)
        val list = state.value.tracks.toMutableList()
        var added = 0
        for (u in uris) {
            val s = u.toString()
            if (list.any { it.uri == s }) continue
            try { context.contentResolver.takePersistableUriPermission(u, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            var title = ""; var artist = ""; var dur = 0L
            try {
                context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) title = c.getString(0) ?: ""
                }
            } catch (_: Exception) {}
            try {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(context, u)
                title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: title
                artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
                dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                mmr.release()
            } catch (_: Exception) {}
            if (title.isBlank()) title = s.substringAfterLast('/').substringBefore('?')
            list.add(LocalTrack(s, title, artist, dur))
            added++
        }
        persist(list)
        state.value = state.value.copy(tracks = list)
        return added
    }

    fun removeAt(index: Int) {
        val list = state.value.tracks.toMutableList()
        if (index !in list.indices) return
        val removingCurrent = index == state.value.index
        list.removeAt(index)
        persist(list)
        if (removingCurrent) {
            stopInternal()
            state.value = state.value.copy(tracks = list, index = -1, isPlaying = false, positionMs = 0, durationMs = 0)
        } else {
            val newIdx = if (index < state.value.index) state.value.index - 1 else state.value.index
            state.value = state.value.copy(tracks = list, index = newIdx)
        }
    }

    private fun playInternal(index: Int) {
        val ctx = contextRef ?: return
        val track = state.value.tracks.getOrNull(index) ?: return
        try { player?.reset(); player?.release() } catch (_: Exception) {}
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(ctx, Uri.parse(track.uri))
            mp.setOnPreparedListener { m ->
                m.start()
                state.value = state.value.copy(index = index, isPlaying = true, positionMs = 0, durationMs = m.duration.toLong())
            }
            mp.setOnCompletionListener { playInternal((index + 1) % state.value.tracks.size.coerceAtLeast(1)) }
            mp.setOnErrorListener { _, _, _ ->
                state.value = state.value.copy(isPlaying = false); true
            }
            mp.prepareAsync()
            state.value = state.value.copy(index = index)
        } catch (e: Exception) {
            state.value = state.value.copy(isPlaying = false)
        }
    }

    fun playAt(index: Int) { playInternal(index) }

    fun toggle() {
        val mp = player
        if (mp != null && state.value.index >= 0) {
            try {
                if (mp.isPlaying) { mp.pause(); state.value = state.value.copy(isPlaying = false) }
                else { mp.start(); state.value = state.value.copy(isPlaying = true) }
                return
            } catch (_: Exception) {}
        }
        if (state.value.tracks.isNotEmpty()) playInternal(state.value.index.coerceAtLeast(0))
    }

    fun pause() {
        try { if (player?.isPlaying == true) player?.pause() } catch (_: Exception) {}
        state.value = state.value.copy(isPlaying = false)
    }

    fun playPause(): Boolean { toggle(); return state.value.isPlaying }

    fun next() { if (state.value.tracks.isNotEmpty()) playInternal((state.value.index + 1) % state.value.tracks.size) }
    fun prev() { if (state.value.tracks.isNotEmpty()) playInternal((state.value.index - 1).mod(state.value.tracks.size)) }

    fun seekTo(ms: Long) {
        try { player?.seekTo(ms.toInt()); state.value = state.value.copy(positionMs = ms) } catch (_: Exception) {}
    }

    fun tick(): LocalPlayerState {
        try {
            val mp = player
            if (mp != null && state.value.isPlaying) {
                val pos = mp.currentPosition.toLong()
                state.value = state.value.copy(positionMs = pos, durationMs = mp.duration.toLong().coerceAtLeast(0))
            }
        } catch (_: Exception) {}
        return state.value
    }

    fun setDucking(duck: Boolean) {
        try { player?.setVolume(if (duck) 0.22f else 1f, if (duck) 0.22f else 1f) } catch (_: Exception) {}
    }

    fun findTrack(query: String): Int {
        val q = query.lowercase().replace(" ", "")
        val list = state.value.tracks
        val exact = list.indexOfFirst { it.title.lowercase().replace(" ", "").contains(q) }
        if (exact >= 0) return exact
        return list.indexOfFirst { q.contains(it.title.lowercase().replace(" ", "").take(2)) && it.title.length >= 2 }
    }

    private fun stopInternal() { try { player?.stop(); player?.release() } catch (_: Exception) {}; player = null }
}
