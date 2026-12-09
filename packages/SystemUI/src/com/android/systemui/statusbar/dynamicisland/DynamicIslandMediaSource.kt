/*
 * SPDX-FileCopyrightText: 2026 The Paranoid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.dynamicisland

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class IslandMedia(
    val token: MediaSession.Token,
    val packageName: String,
    val controller: MediaController,
    val title: String,
    val artist: String?,
    val artwork: Bitmap?,
    val trackId: String?,
    val duration: Long,
    val playback: PlaybackState,
    val sessionActivity: PendingIntent?,
) {
    val playing: Boolean
        get() = playback.isIslandPlaying

    fun supports(action: Long): Boolean = playback.actions and action != 0L

    fun positionAt(now: Long): Long {
        val lastUpdate = playback.lastPositionUpdateTime
        val delta =
            if (
                playback.state == PlaybackState.STATE_PLAYING &&
                    lastUpdate in 1..now &&
                    playback.playbackSpeed.isFinite()
            ) {
                (now - lastUpdate) * playback.playbackSpeed.toDouble()
            } else 0.0
        return (playback.position.toDouble() + delta).coerceIn(0.0, duration.toDouble()).toLong()
    }
}

private val PlaybackState?.isIslandPlaying: Boolean
    get() =
        when (this?.state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING -> true
            else -> false
        }

@SysUISingleton
class DynamicIslandMediaSource
@Inject
constructor(@Application private val context: Context, @Background private val handler: Handler) {
    internal fun observe(userId: Int) =
        callbackFlow<IslandMedia?> {
                val manager = context.getSystemService(MediaSessionManager::class.java)
                if (manager == null) {
                    trySend(null)
                    close()
                    return@callbackFlow
                }

                // Session and controller callbacks share a handler, including teardown. Session
                // order is
                // Android's priority order and callbacks are retained only for the lifetime of the
                // island.
                val callbacks = mutableMapOf<MediaSession.Token, SessionCallback>()
                val fallbackTitle = context.getString(R.string.dynamic_island_media_playback)
                var order = emptyList<MediaSession.Token>()
                var closed = false
                var lastPlaying: MediaSession.Token? = null
                var pausedUntil = 0L
                lateinit var refresh: Runnable
                refresh = Runnable {
                    handler.removeCallbacks(refresh)
                    val active =
                        order
                            .firstNotNullOfOrNull { token ->
                                callbacks[token]?.takeIf { it.isPlaying }
                            }
                            ?.snapshot()
                    val now = SystemClock.elapsedRealtime()
                    if (active != null) {
                        lastPlaying = active.token
                        pausedUntil = 0L
                        trySend(active)
                    } else {
                        val paused =
                            lastPlaying?.let(callbacks::get)?.takeIf { it.isPaused }?.snapshot()
                        if (paused != null && pausedUntil == 0L)
                            pausedUntil = now + PAUSE_TIMEOUT_MS
                        if (paused != null && now < pausedUntil) {
                            trySend(paused)
                            handler.postDelayed(refresh, pausedUntil - now)
                        } else {
                            lastPlaying = null
                            trySend(null)
                        }
                    }
                }
                fun scheduleRefresh() {
                    if (closed) return
                    handler.removeCallbacks(refresh)
                    handler.post(refresh)
                }
                fun update(controllers: List<MediaController>) {
                    if (closed) return
                    order = controllers.map { it.sessionToken }.distinct()
                    (callbacks.keys - order.toSet()).forEach { token ->
                        callbacks.remove(token)?.let { it.controller.unregisterCallback(it) }
                    }
                    controllers.forEach { controller ->
                        if (controller.sessionToken !in callbacks) {
                            val callback =
                                SessionCallback(controller, fallbackTitle, ::scheduleRefresh) {
                                    destroyed ->
                                    if (callbacks.remove(controller.sessionToken, destroyed)) {
                                        controller.unregisterCallback(destroyed)
                                        scheduleRefresh()
                                    }
                                }
                            callbacks[controller.sessionToken] = callback
                            controller.registerCallback(callback, handler)
                        }
                    }
                    scheduleRefresh()
                }

                val listener =
                    MediaSessionManager.OnActiveSessionsChangedListener { update(it.orEmpty()) }
                val user = UserHandle.of(userId)
                handler.post {
                    try {
                        manager.addOnActiveSessionsChangedListener(
                            null,
                            user,
                            { handler.post(it) },
                            listener,
                        )
                        update(manager.getActiveSessionsForUser(null, user))
                    } catch (e: SecurityException) {
                        Log.w(TAG, "Unable to observe active media sessions", e)
                        trySend(null)
                    }
                }

                awaitClose {
                    handler.post {
                        closed = true
                        manager.removeOnActiveSessionsChangedListener(listener)
                        handler.removeCallbacks(refresh)
                        callbacks.values.forEach { it.controller.unregisterCallback(it) }
                        callbacks.clear()
                        order = emptyList()
                    }
                }
            }
            .conflate()
            .distinctUntilChanged()

    private inner class SessionCallback(
        val controller: MediaController,
        private val fallbackTitle: String,
        private val onChange: () -> Unit,
        private val onDestroyed: (SessionCallback) -> Unit,
    ) : MediaController.Callback() {
        private var metadata = controller.metadata
        private var playback = controller.playbackState
        private var artwork = lazyArtwork(metadata)
        private val packageName = controller.packageName

        val isPlaying: Boolean
            get() = playback.isIslandPlaying

        val isPaused: Boolean
            get() = playback?.state == PlaybackState.STATE_PAUSED

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            playback = state
            onChange()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            this.metadata = metadata
            artwork = lazyArtwork(metadata)
            onChange()
        }

        override fun onSessionDestroyed() = onDestroyed(this)

        fun snapshot(): IslandMedia? {
            val state = playback ?: return null
            val info = metadata
            val description = info?.description
            val title = description?.title?.toString()?.takeIf { it.isNotBlank() } ?: fallbackTitle
            return IslandMedia(
                token = controller.sessionToken,
                packageName = packageName,
                controller = controller,
                title = title.take(200),
                artist = description?.subtitle?.toString()?.take(200),
                artwork = artwork.value,
                trackId = info?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
                duration =
                    info?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0) ?: 0L,
                playback = state,
                sessionActivity = controller.sessionActivity,
            )
        }
    }

    private fun lazyArtwork(metadata: MediaMetadata?) =
        lazy(LazyThreadSafetyMode.NONE) { metadata.islandArtwork() }

    private fun MediaMetadata?.islandArtwork(): Bitmap? {
        val image =
            this?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                ?: this?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: this?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: return null
        if (image.isRecycled) return null
        val longest = maxOf(image.width, image.height)
        if (longest <= ARTWORK_SIZE) return image
        val scale = ARTWORK_SIZE.toFloat() / longest
        return Bitmap.createScaledBitmap(
            image,
            (image.width * scale).toInt().coerceAtLeast(1),
            (image.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    private companion object {
        const val ARTWORK_SIZE = 256
        const val TAG = "DynamicIslandMedia"
        const val PAUSE_TIMEOUT_MS = 30_000L
    }
}
