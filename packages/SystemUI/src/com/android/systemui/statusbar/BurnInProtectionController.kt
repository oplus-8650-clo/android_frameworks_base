/*
 * Copyright (C) 2017-2018 Paranoid Android
 * Copyright (C) 2022 FlamingoOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.statusbar.policy

import android.content.Context
import android.util.Log
import com.android.internal.policy.SystemBarUtils
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.doze.util.zigzag
import com.android.systemui.navigationbar.NavigationBarController
import com.android.systemui.navigationbar.NavigationModeController
import com.android.systemui.navigationbar.views.NavigationBarView
import com.android.systemui.res.R
import com.android.systemui.shared.system.QuickStepContract.isGesturalMode
import com.android.systemui.statusbar.phone.PhoneStatusBarViewController.PhoneStatusBarBurnInProtectionHandler
import com.android.systemui.statusbar.systemstatusicons.SystemStatusIconsInCompose
import java.lang.ref.WeakReference
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val TAG = BurnInProtectionController::class.simpleName

@SysUISingleton
class BurnInProtectionController @Inject constructor(
    private val context: Context,
    configurationController: ConfigurationController,
    navigationModeController: NavigationModeController,
    private val navigationBarController: NavigationBarController,
) : ConfigurationController.ConfigurationListener,
    NavigationModeController.ModeChangedListener {

    private val coroutineScope = CoroutineScope(Dispatchers.Main)

    private val shiftEnabled = context.resources.getBoolean(
        R.bool.config_systemBarBurnInProtection)

    private val shiftInterval = context.resources.getInteger(
        R.integer.config_systemBarBurnInProtectionShiftInterval) * 1000L

    private var navigationMode: Int = navigationModeController.addListener(this)

    private var lastNavBarView: WeakReference<NavigationBarView>? = null
    private var statusBarBurnInProtectionHandler: PhoneStatusBarBurnInProtectionHandler? = null

    private var shiftJob: Job? = null
    private var shiftCounter = 0

    private var statusBarStartOffsetsX = Pair(0, 0)
    private var statusBarEndOffsetsX = Pair(0, 0)
    private var maxStatusBarOffsetY = 0
    private var maxNavBarOffsetX = 0
    private var maxNavBarOffsetY = 0

    private var statusBarOffsets = Pair(Offset.Zero, Offset.Zero)
    private var navBarOffset = Offset.Zero

    init {
        logD {
            "shiftEnabled = $shiftEnabled, isGesturalMode = ${isGesturalMode()}"
        }
        configurationController.addCallback(this)
        loadResources()
    }

    private fun loadResources()  {
        with(context.resources) {
            statusBarStartOffsetsX = Pair(
                -minOf(
                    getDimensionPixelSize(R.dimen.status_bar_padding_start),
                    getDimensionPixelSize(R.dimen.horizontal_max_shift)
                ), getDimensionPixelSize(R.dimen.horizontal_max_shift)
            )

            val endPadding = getDimensionPixelSize(R.dimen.status_bar_padding_end)
            // The View-based icon row has its own end padding. Use half as travel when there
            // is no outer padding so the icons still fit when the island scales the row down.
            val endTravel = if (endPadding == 0 && !SystemStatusIconsInCompose.isEnabled) {
                getDimensionPixelSize(R.dimen.status_bar_icons_padding_end) / 2
            } else {
                endPadding
            }
            val endShift = minOf(
                endTravel,
                getDimensionPixelSize(R.dimen.horizontal_max_shift),
            ).coerceAtLeast(0)
            statusBarEndOffsetsX = -endShift to endShift

            maxStatusBarOffsetY = maxOf(
                0,
                minOf(
                    SystemBarUtils.getStatusBarHeight(context) -
                    getDimensionPixelSize(com.android.internal.R.dimen.status_bar_height_default),
                    getDimensionPixelSize(R.dimen.vertical_max_shift)
                ) / 2
            )
        }
        calculateNavBarMaxOffset()
        logD {
            "statusBarStartOffsetsX = $statusBarStartOffsetsX, " +
            "statusBarEndOffsetsX = $statusBarEndOffsetsX, " +
            "maxStatusBarOffsetY = $maxStatusBarOffsetY"
        }
    }

    private fun calculateNavBarMaxOffset() {
        with(context.resources) {
            maxNavBarOffsetX = if (isGesturalMode()) {
                0
            } else {
                getDimensionPixelSize(R.dimen.floating_rotation_button_min_margin) / 4
            }
            maxNavBarOffsetY = if (isGesturalMode()) {
                getDimensionPixelSize(R.dimen.navigation_handle_bottom) / 3
            } else {
                val frameHeight = getDimensionPixelSize(R.dimen.navigation_bar_height)
                val buttonHeight = getDimensionPixelSize(R.dimen.navigation_icon_size)
                (frameHeight - buttonHeight) / 3
            }
        }
        logD {
            "maxNavBarOffsetX = $maxNavBarOffsetX, maxNavBarOffsetY = $maxNavBarOffsetY"
        }
    }

    fun setPhoneStatusBarBurnInProtectionHandler(
        handler: PhoneStatusBarBurnInProtectionHandler?
    ) {
        this.statusBarBurnInProtectionHandler = handler
        if (handler != null && statusBarOffsets != Pair(Offset.Zero, Offset.Zero)) {
            handler.offsetStatusBar(statusBarOffsets.first, statusBarOffsets.second)
        }
    }

    fun startShiftTimer() {
        if (!shiftEnabled || (shiftJob?.isActive == true)) return
        shiftJob = coroutineScope.launch {
            while (isActive) {
                val sbOffset = Pair(
                    Offset(
                        getBurnInOffset(statusBarStartOffsetsX),
                        getBurnInOffset(maxStatusBarOffsetY)
                    ), Offset(
                        getBurnInOffset(statusBarEndOffsetsX), getBurnInOffset(maxStatusBarOffsetY)
                    )
                )
                val nbOffset = Offset(
                    getBurnInOffset(maxNavBarOffsetX),
                    getBurnInOffset(maxNavBarOffsetY)
                )
                logD {
                    "new offsets: sbOffset = $sbOffset, nbOffset = $nbOffset"
                }
                updateViews(sbOffset, nbOffset)
                delay(shiftInterval)
                shiftCounter++
            }
        }
        logD {
            "Started shift job"
        }
    }

    private fun getBurnInOffset(maxOffset: Int): Int {
        if (maxOffset <= 0) return 0
        val amplitude = maxOffset.toFloat()
        val period = amplitude * 2
        val mult = if ((shiftCounter / period).toInt() % 2 == 0) 1 else -1
        return mult * Math.round(zigzag(shiftCounter.toFloat(), amplitude, period))
    }

    private fun getBurnInOffset(offsetLimits: Pair<Int, Int>): Int {
        val amplitude = (offsetLimits.second - offsetLimits.first).toFloat()
        if (amplitude <= 0f) return offsetLimits.first
        val period = amplitude * 2
        return Math.round(
            zigzag(shiftCounter.toFloat(), amplitude, period) + offsetLimits.first
        )
    }

    private fun updateViews(sbOffset: Pair<Offset, Offset>, nbOffset: Offset) {
        if (sbOffset != statusBarOffsets) {
            logD {
                "Translating statusbar"
            }
            statusBarBurnInProtectionHandler?.offsetStatusBar(sbOffset.first, sbOffset.second)
            statusBarOffsets = sbOffset
        }
        val currentNavBarView = navigationBarController.defaultNavigationBarView
        if (nbOffset != navBarOffset || currentNavBarView !== lastNavBarView?.get()) {
            logD {
                "Translating navbar"
            }
            currentNavBarView?.offsetNavBar(nbOffset)
            navBarOffset = nbOffset
            lastNavBarView = currentNavBarView?.let(::WeakReference)
        }
    }

    fun stopShiftTimer() {
        if (!shiftEnabled || (shiftJob?.isActive != true)) return
        logD {
            "Cancelling shift job"
        }
        shiftJob?.cancel()
        shiftJob = null
        updateViews(Pair(Offset.Zero, Offset.Zero), Offset.Zero)
        logD {
            "Cancelled shift job"
        }
    }

    override fun onNavigationModeChanged(mode: Int) {
        if (navigationMode == mode) return
        navigationMode = mode
        logD {
            "onNavigationModeChanged: isGesturalMode = ${isGesturalMode()}"
        }
        calculateNavBarMaxOffset()
    }

    override fun onDensityOrFontScaleChanged() {
        logD {
            "onDensityOrFontScaleChanged"
        }
        loadResources()
    }

    private fun isGesturalMode() = isGesturalMode(navigationMode)
}

private inline fun logD(crossinline msg: () -> String) {
    if (Log.isLoggable(TAG, Log.DEBUG)) {
        Log.d(TAG, msg())
    }
}

data class Offset(
    val x: Int,
    val y: Int
) {
    companion object {
        val Zero = Offset(0, 0)
    }
}
