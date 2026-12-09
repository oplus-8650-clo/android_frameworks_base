/*
 * SPDX-FileCopyrightText: 2026 The Paranoid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.dynamicisland

import android.graphics.Rect
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The current media destination, published by the attached phone status bar. */
object DynamicIslandHomeTarget {
    internal data class MediaOwner(val packageName: String, val userId: Int, val rotation: Int)

    internal data class Arrival(val owner: MediaOwner, val uptime: Long)

    private data class Target(val publisher: Any, val owner: MediaOwner, val bounds: Rect)

    private var target: Target? = null
    private val _arrival = MutableStateFlow<Arrival?>(null)
    internal val arrival = _arrival.asStateFlow()
    internal const val ARRIVAL_MS = 900L

    @Synchronized
    internal fun publish(publisher: Any, owner: MediaOwner, bounds: Rect) {
        target = Target(publisher, owner, Rect(bounds))
    }

    @Synchronized
    internal fun clear(publisher: Any) {
        if (target?.publisher === publisher) target = null
    }

    @JvmStatic
    @Synchronized
    fun request(packageName: String, userId: Int, rotation: Int): Rect? {
        val current = target ?: return null
        if (current.owner != MediaOwner(packageName, userId, rotation)) return null
        _arrival.value = Arrival(current.owner, SystemClock.uptimeMillis())
        return Rect(current.bounds)
    }
}
