/*
 * SPDX-FileCopyrightText: 2026 The Paranoid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.dynamicisland

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path as AndroidPath
import android.graphics.Rect
import android.graphics.RectF
import android.media.session.PlaybackState
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.DisplayCutout
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.media.remedia.ui.compose.SeekBarTrack
import com.android.systemui.res.R
import com.android.systemui.statusbar.phone.PhoneStatusBarView
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive

/** The home status bar owns this composition and removes it on other displays and on keyguard. */
@Composable
internal fun DynamicIsland(
    interactor: DynamicIslandInteractor,
    statusBar: PhoneStatusBarView,
    allowChips: Boolean,
    appHandles: List<Rect>,
) {
    val settings by interactor.configuration.collectAsState(initial = null)
    val config = settings ?: return
    val canShow by interactor.canShow.collectAsState(initial = false)
    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation
    if (
        !allowChips ||
            !canShow ||
            (!config.landscape && orientation == Configuration.ORIENTATION_LANDSCAPE)
    )
        return

    key(config.userId, orientation, configuration.locales) {
        IslandContent(interactor, config, statusBar, appHandles)
    }
}

@Composable
private fun IslandContent(
    interactor: DynamicIslandInteractor,
    config: IslandSettings,
    statusBar: PhoneStatusBarView,
    appHandles: List<Rect>,
) {
    val context = LocalContext.current
    val foregroundFlow = remember(config.userId) { interactor.foregroundPackage(config.userId) }
    val foregroundPackage by foregroundFlow.collectAsState(initial = null)
    val mediaState =
        if (config.media) {
            val flow = remember(config.userId) { interactor.mediaSource.observe(config.userId) }
            flow.collectAsState(initial = null)
        } else null
    // Position and transport updates only need to redraw the expanded player.
    val selectedMediaState =
        remember(mediaState) {
            derivedStateOf(structuralEqualityPolicy()) {
                mediaState?.value?.let {
                    IslandMediaPreview(it.packageName, it.title, it.artwork, it.playing)
                }
            }
        }
    val selectedMedia = selectedMediaState.value
    val displayRotation = statusBar.display?.rotation
    val mediaOwner =
        if (selectedMedia?.playing == true && displayRotation != null) {
            DynamicIslandHomeTarget.MediaOwner(
                selectedMedia.packageName,
                config.userId,
                displayRotation,
            )
        } else null
    val arrival by DynamicIslandHomeTarget.arrival.collectAsState()
    var arrivingMedia by remember { mutableStateOf(false) }
    LaunchedEffect(arrival, mediaOwner) {
        val elapsed = arrival?.let { SystemClock.uptimeMillis() - it.uptime }
        arrivingMedia =
            mediaOwner != null &&
                arrival?.owner == mediaOwner &&
                elapsed != null &&
                elapsed in 0 until DynamicIslandHomeTarget.ARRIVAL_MS
        if (arrivingMedia && elapsed != null) {
            delay(DynamicIslandHomeTarget.ARRIVAL_MS - elapsed)
            arrivingMedia = false
        }
    }
    val media = selectedMedia?.takeUnless { it.packageName == foregroundPackage && !arrivingMedia }
    val torch =
        if (config.flashlight) {
            val flow = remember(context, config.userId) { interactor.torch(context, config.userId) }
            flow.collectAsState(initial = null).value
        } else null
    val notifications =
        if (config.notifications) {
            val flow =
                remember(context, config) { interactor.notificationActivities(context, config) }
            flow.collectAsState(initial = emptyList()).value.filter {
                it.packageName == null || it.packageName != foregroundPackage
            }
        } else emptyList()
    val liveActivities = notifications + listOfNotNull(torch)
    val mediaArtwork = media?.artwork
    val mediaPlaying = media?.playing == true
    val pages = buildList {
        notifications.forEach { add(IslandPage.Activity(it.key)) }
        if (media != null) add(IslandPage.Media)
        torch?.let { add(IslandPage.Activity(it.key)) }
    }
    val canSwipe = pages.size > 1
    var selectedPage by remember { mutableStateOf<IslandPage?>(null) }
    val preferredPage =
        if (
            arrivingMedia &&
                media != null &&
                notifications.firstOrNull()?.icon != R.drawable.ic_call
        )
            IslandPage.Media
        else pages.firstOrNull()
    val displayedPage = selectedPage?.takeIf { it in pages } ?: preferredPage
    val callKey = notifications.firstOrNull { it.icon == R.drawable.ic_call }?.key
    LaunchedEffect(callKey) { if (callKey != null) selectedPage = null }
    LaunchedEffect(pages) { if (selectedPage !in pages) selectedPage = null }

    val lead =
        when (displayedPage) {
            IslandPage.Media ->
                media?.let { IslandLead(R.drawable.ic_music_note, it.title, key = "media") }
            is IslandPage.Activity ->
                liveActivities
                    .firstOrNull { it.key == displayedPage.key }
                    ?.let {
                        IslandLead(
                            it.icon,
                            if (it.timer == null) it.subtitle ?: it.title else it.title,
                            detail = it.subtitle?.takeIf { text -> text.length <= 5 },
                            timer = it.timer,
                            key = it.key,
                        )
                    }
            null -> null
        }

    var lastLead by remember { mutableStateOf<IslandLead?>(null) }
    val chipVisibility = remember { MutableTransitionState(false) }
    chipVisibility.targetState = lead != null
    SideEffect { lastLead = lead ?: lastLead.takeIf { chipVisibility.currentState } }
    val displayLead = lead ?: lastLead.takeIf { chipVisibility.currentState }
    if (displayLead == null && selectedMedia == null) return

    val slot = rememberIslandSlot(statusBar, appHandles)
    DisposableEffect(statusBar) { onDispose { statusBar.setDynamicIslandReservation(null) } }
    val reservation =
        slot
            ?.takeIf { displayLead != null }
            ?.let {
                Rect(
                    it.left - it.iconClearance,
                    it.top,
                    it.left + it.width + it.iconClearance,
                    it.top + it.height,
                )
            }
    SideEffect { statusBar.setDynamicIslandReservation(reservation) }
    if (slot == null) return
    PublishMediaHomeTarget(statusBar, slot, mediaOwner)
    if (displayLead == null) return
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    var expanded by remember { mutableStateOf(false) }
    var lastOutsideDismiss by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(foregroundPackage, lead == null) { expanded = false }
    val popupVisibility = remember { MutableTransitionState(false) }
    popupVisibility.targetState = expanded && lead != null
    val popupTransition = rememberTransition(popupVisibility, label = "Island expansion")
    val expansion by
        popupTransition.animateFloat(
            transitionSpec = { spring(dampingRatio = 0.92f, stiffness = 460f) },
            label = "Expansion from camera",
        ) { open ->
            if (open) 1f else 0f
        }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var swipeDirection by remember { mutableIntStateOf(0) }
    val nextLabel = stringResource(R.string.dynamic_island_next_activity)
    val previousLabel = stringResource(R.string.dynamic_island_previous_activity)
    val activityPosition =
        if (canSwipe) {
            stringResource(
                R.string.dynamic_island_activity_position,
                pages.indexOf(displayedPage) + 1,
                pages.size,
            )
        } else null
    fun switchPage(step: Int): Boolean {
        if (!canSwipe || !interactor.canInteract(config.userId)) return false
        val index = pages.indexOf(displayedPage).coerceAtLeast(0)
        swipeDirection = if (isRtl) -step else step
        selectedPage = pages[(index + step + pages.size) % pages.size]
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        return true
    }
    val onHorizontalSwipe by
        rememberUpdatedState<(Float) -> Unit> { distance ->
            switchPage(if ((distance < 0f) != isRtl) 1 else -1)
        }
    val swipe =
        Modifier.pointerInput(interactor, config.userId) {
            val threshold = 24.dp.toPx()
            var drag = Offset.Zero
            var horizontal: Boolean? = null
            detectDragGestures(
                onDragStart = {
                    drag = Offset.Zero
                    horizontal = null
                },
                onDragEnd = {
                    // As soon as the shade starts expanding it hides the island. Open QS only
                    // after release so the chip cannot lose a forwarded gesture mid-drag.
                    when {
                        horizontal == true && abs(drag.x) >= threshold -> onHorizontalSwipe(drag.x)
                        horizontal == false && drag.y >= threshold ->
                            interactor.openQuickSettings(config.userId)
                    }
                },
            ) { _, delta ->
                if (horizontal == null && delta != Offset.Zero) {
                    horizontal = abs(delta.x) > abs(delta.y)
                }
                drag += delta
            }
        }

    Box(
        Modifier.absoluteOffset { IntOffset(slot.left, slot.top) }
            .width(with(density) { slot.width.toDp() })
            .height(with(density) { slot.height.toDp() }),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visibleState = chipVisibility,
            enter = EnterTransition.None,
            exit = ExitTransition.None,
        ) {
            val visibilityAlpha by
                transition.animateFloat(
                    transitionSpec = {
                        tween(if (targetState == EnterExitState.Visible) 140 else 120)
                    },
                    label = "Island visibility",
                ) { state ->
                    if (state == EnterExitState.Visible) 1f else 0f
                }
            fun chipAlpha(): Float = visibilityAlpha * (1f - expansion.coerceIn(0f, 1f))
            val clickLabel =
                stringResource(
                    if (expanded) R.string.dynamic_island_collapse
                    else R.string.dynamic_island_expand
                )
            val toggle = {
                val sinceDismiss = lastOutsideDismiss?.let { SystemClock.uptimeMillis() - it }
                if (
                    interactor.canInteract(config.userId) &&
                        (sinceDismiss == null ||
                            sinceDismiss > ViewConfiguration.getLongPressTimeout())
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    expanded = !expanded
                }
            }
            val contentColor = Color(0xFFFAFAFC)
            val swipeCueAlpha by
                animateFloatAsState(
                    targetValue = if (canSwipe) 0.8f else 0f,
                    animationSpec = tween(140),
                    label = "Island swipe cue",
                )
            Surface(
                modifier =
                    Modifier.fillMaxWidth()
                        .height(with(density) { slot.height.toDp() })
                        .graphicsLayer { alpha = chipAlpha() }
                        .clip(CircleShape)
                        .drawWithContent {
                            drawContent()
                            val opacity = swipeCueAlpha
                            if (opacity > 0f) {
                                val inset = 3.dp.toPx()
                                val diameter = size.height - 2 * inset
                                if (diameter > 0f && size.width >= size.height) {
                                    val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
                                    val color = contentColor.copy(alpha = opacity)
                                    val arcSize = Size(diameter, diameter)
                                    drawArc(
                                        color,
                                        145f,
                                        70f,
                                        useCenter = false,
                                        topLeft = Offset(inset, inset),
                                        size = arcSize,
                                        style = stroke,
                                    )
                                    drawArc(
                                        color,
                                        -35f,
                                        70f,
                                        useCenter = false,
                                        topLeft = Offset(size.width - inset - diameter, inset),
                                        size = arcSize,
                                        style = stroke,
                                    )
                                }
                            }
                        }
                        .semantics {
                            contentDescription = displayLead.title
                            if (activityPosition != null) {
                                stateDescription = activityPosition
                                customActions =
                                    listOf(
                                        CustomAccessibilityAction(nextLabel) { switchPage(1) },
                                        CustomAccessibilityAction(previousLabel) { switchPage(-1) },
                                    )
                            }
                        }
                        .then(swipe)
                        .clickable(
                            enabled = lead != null,
                            role = Role.Button,
                            onClickLabel = clickLabel,
                            onClick = toggle,
                        ),
                shape = CircleShape,
                color = Color(0xFF121316),
                contentColor = contentColor,
                border = BorderStroke(1.dp, contentColor.copy(alpha = 0.20f)),
            ) {
                AnimatedContent(
                    targetState = displayLead,
                    transitionSpec = {
                        val travel = with(density) { 5.dp.roundToPx() } * swipeDirection
                        (fadeIn(tween(150)) +
                            slideInHorizontally(tween(180)) { travel }) togetherWith
                            (fadeOut(tween(100)) + slideOutHorizontally(tween(130)) { -travel })
                    },
                    contentKey = { it.key },
                    label = "Dynamic Island activity",
                ) { item ->
                    val playingMedia = item.icon == R.drawable.ic_music_note
                    val animatePlayback = mediaPlaying && !expanded && lead?.key == item.key
                    val cameraGap = with(density) { slot.cameraGap.toDp() }
                    val artwork = mediaArtwork.takeIf { playingMedia }
                    if (slot.cameraGap > 0) {
                        CompositionLocalProvider(
                            LocalLayoutDirection provides LayoutDirection.Ltr
                        ) {
                            Row(
                                Modifier.fillMaxSize()
                                    .padding(horizontal = if (canSwipe) 7.dp else 0.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    IslandArtwork(artwork, item.icon, Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(cameraGap))
                                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    if (playingMedia)
                                        PlaybackBars(
                                            mediaPlaying,
                                            animatePlayback,
                                            Modifier.size(20.dp, 16.dp),
                                        )
                                    else if (item.timer != null) {
                                        IslandTimerLabel(item.timer, compact = true)
                                    } else
                                        Text(
                                            item.detail ?: "•",
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Clip,
                                        )
                                }
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IslandArtwork(artwork, item.icon, Modifier.size(20.dp))
                            Text(
                                item.title,
                                Modifier.weight(1f),
                                maxLines = 1,
                                style = MaterialTheme.typography.labelSmall,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (playingMedia)
                                PlaybackBars(
                                    mediaPlaying,
                                    animatePlayback,
                                    Modifier.size(15.dp, 13.dp),
                                )
                        }
                    }
                }
            }
        }

        if (
            lead != null &&
                (popupVisibility.currentState ||
                    popupVisibility.targetState ||
                    popupTransition.isRunning)
        ) {
            val screen = LocalConfiguration.current
            val popupWidth = (screen.screenWidthDp.dp - 24.dp).coerceIn(1.dp, 296.dp)
            val maxHeight = (screen.screenHeightDp.dp - 56.dp).coerceIn(1.dp, 252.dp)
            val margin = with(density) { 8.dp.roundToPx() }
            var panelOffset by remember { mutableStateOf(0f) }
            val position =
                remember(margin) {
                    object : PopupPositionProvider {
                        override fun calculatePosition(
                            anchorBounds: IntRect,
                            windowSize: IntSize,
                            layoutDirection: LayoutDirection,
                            popupContentSize: IntSize,
                        ): IntOffset {
                            val x = (windowSize.width - popupContentSize.width).coerceAtLeast(0) / 2
                            panelOffset =
                                anchorBounds.left + anchorBounds.width / 2f -
                                    (x + popupContentSize.width / 2f)
                            return IntOffset(
                                x,
                                (anchorBounds.bottom + margin).coerceAtMost(
                                    (windowSize.height - popupContentSize.height).coerceAtLeast(0)
                                ),
                            )
                        }
                    }
                }
            Popup(
                popupPositionProvider = position,
                onDismissRequest = {
                    // ACTION_OUTSIDE can be followed by the same tap arriving at the chip.
                    lastOutsideDismiss = SystemClock.uptimeMillis()
                    expanded = false
                },
                // Lay out below the status bar window without taking focus from the foreground app.
                properties =
                    PopupProperties(
                        flags =
                            LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                                LayoutParams.FLAG_NOT_FOCUSABLE or
                                LayoutParams.FLAG_NOT_TOUCH_MODAL or
                                LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                        dismissOnBackPress = false,
                        dismissOnClickOutside = true,
                        excludeFromSystemGesture = false,
                    ),
            ) {
                val blur = rememberIslandBlur()
                val panelRadius = 24.dp
                val panelShape = RoundedCornerShape(panelRadius)
                fun scale(collapsedSize: Int, expandedSize: Float, progress: Float): Float =
                    progress + (1f - progress) * (collapsedSize / expandedSize.coerceAtLeast(1f))

                Surface(
                    modifier =
                        Modifier.width(popupWidth)
                            .drawBehind {
                                if (blur != null && size.width > 0f && size.height > 0f) {
                                    // Supply the animated bounds and radii in popup coordinates.
                                    // The compositor draws this region independently of the
                                    // Compose layer that scales the panel.
                                    val progress = expansion.coerceIn(0f, 1f)
                                    val scaleX = scale(slot.width, size.width, progress)
                                    val scaleY = scale(slot.height, size.height, progress)
                                    val width = size.width * scaleX
                                    val height = size.height * scaleY
                                    val left =
                                        (size.width - width) / 2f + (1f - progress) * panelOffset
                                    val top = -(1f - progress) * (slot.height + margin)
                                    val radius =
                                        panelRadius
                                            .toPx()
                                            .coerceAtMost(minOf(size.width, size.height) / 2f)
                                    val radiusX = radius * scaleX
                                    val radiusY = radius * scaleY
                                    blur.setCornerRadius(
                                        radiusX,
                                        radiusY,
                                        radiusX,
                                        radiusY,
                                        radiusX,
                                        radiusY,
                                        radiusX,
                                        radiusY,
                                    )
                                    blur.alpha =
                                        ((progress * 2f).coerceAtMost(1f) * 255).roundToInt()
                                    blur.setBounds(
                                        left.roundToInt(),
                                        top.roundToInt(),
                                        (left + width).roundToInt(),
                                        (top + height).roundToInt(),
                                    )
                                    blur.setBlurRadius(28.dp.roundToPx())
                                    drawIntoCanvas { blur.draw(it.nativeCanvas) }
                                }
                            }
                            .graphicsLayer {
                                val progress = expansion.coerceIn(0f, 1f)
                                val remaining = 1f - progress
                                transformOrigin = TransformOrigin(0.5f, 0f)
                                scaleX = scale(slot.width, size.width, progress)
                                scaleY = scale(slot.height, size.height, progress)
                                translationX = remaining * panelOffset
                                translationY = -remaining * (slot.height + margin)
                                alpha = (progress * 2f).coerceAtMost(1f)
                            }
                            .clip(panelShape),
                    shape = panelShape,
                    color =
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                            alpha = if (blur == null) 1f else 0.84f
                        ),
                    border =
                        BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        ),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 3.dp,
                ) {
                    Column(
                        Modifier.heightIn(max = maxHeight)
                            .graphicsLayer {
                                alpha = ((expansion - 0.28f) / 0.72f).coerceIn(0f, 1f)
                            }
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        AnimatedContent(
                            targetState = displayedPage,
                            transitionSpec = {
                                fadeIn(tween(170)) togetherWith fadeOut(tween(100))
                            },
                            label = "Island card",
                        ) { page ->
                            val panelMedia =
                                if (page == IslandPage.Media && media != null) mediaState?.value
                                else null
                            panelMedia?.let {
                                key(it.token) {
                                    MediaContent(
                                        media = it,
                                        onCollapse = { expanded = false },
                                        canInteract = { interactor.canInteract(config.userId) },
                                        onOpen =
                                            it.sessionActivity?.let { intent ->
                                                {
                                                    interactor.openMedia(config.userId, intent)
                                                    expanded = false
                                                }
                                            },
                                    )
                                }
                            }
                            if (page is IslandPage.Activity) {
                                liveActivities
                                    .firstOrNull { it.key == page.key }
                                    ?.let { activity ->
                                        key(activity.key) {
                                            ActivityContent(
                                                activity,
                                                onCollapse = { expanded = false },
                                            )
                                        }
                                    }
                            }
                        }
                        if (activityPosition != null) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { switchPage(-1) }) {
                                    Icon(
                                        if (isRtl) Icons.Filled.ChevronRight
                                        else Icons.Filled.ChevronLeft,
                                        previousLabel,
                                    )
                                }
                                Text(
                                    activityPosition,
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(onClick = { switchPage(1) }) {
                                    Icon(
                                        if (isRtl) Icons.Filled.ChevronLeft
                                        else Icons.Filled.ChevronRight,
                                        nextLabel,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberIslandBlur(): BackgroundBlurDrawable? {
    val view = LocalView.current
    var blur by remember(view) { mutableStateOf<BackgroundBlurDrawable?>(null) }
    DisposableEffect(view) {
        val windowManager = view.context.getSystemService(WindowManager::class.java)
        fun updateBlur(enabled: Boolean) {
            if (enabled) {
                if (blur == null && view.isHardwareAccelerated) {
                    blur =
                        view.viewRootImpl?.createBackgroundBlurDrawable()?.apply {
                            setBlurRadius(0)
                        }
                }
            } else {
                blur?.setBlurRadius(0)
                blur = null
            }
        }
        val listener = Consumer<Boolean> { enabled -> updateBlur(enabled) }
        val attachListener =
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    updateBlur(windowManager?.isCrossWindowBlurEnabled == true)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    updateBlur(false)
                }
            }
        view.addOnAttachStateChangeListener(attachListener)
        updateBlur(windowManager?.isCrossWindowBlurEnabled == true)
        windowManager?.addCrossWindowBlurEnabledListener(listener)
        onDispose {
            windowManager?.removeCrossWindowBlurEnabledListener(listener)
            view.removeOnAttachStateChangeListener(attachListener)
            updateBlur(false)
        }
    }
    return blur
}

@Composable
private fun IslandPanelHeader(
    title: String,
    icon: Int,
    onCollapse: () -> Unit,
    artwork: Bitmap? = null,
    subtitle: String? = null,
    timer: IslandTimer? = null,
    onOpen: (() -> Unit)? = null,
    turnOffFlashlight: (() -> Unit)? = null,
    singleLineDetails: Boolean = false,
) {
    val collapse by rememberUpdatedState(onCollapse)
    val closeLabel = stringResource(R.string.dynamic_island_collapse)
    Row(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            val threshold = 28.dp.toPx()
            var distance = 0f
            detectVerticalDragGestures(
                onDragStart = { distance = 0f },
                onDragEnd = { if (distance <= -threshold) collapse() },
            ) { _, delta ->
                distance += delta
            }
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val openModifier = onOpen?.let { Modifier.clickable(onClick = it) } ?: Modifier
        Row(
            Modifier.weight(1f)
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .then(openModifier),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    IslandArtwork(
                        artwork,
                        icon,
                        if (artwork == null) Modifier.size(22.dp) else Modifier.fillMaxSize(),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = if (singleLineDetails) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (timer != null) {
                    IslandTimerLabel(timer, compact = false)
                } else if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (singleLineDetails) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (turnOffFlashlight != null) {
            FilledIconButton(onClick = turnOffFlashlight) {
                Icon(
                    Icons.Filled.PowerSettingsNew,
                    stringResource(R.string.dynamic_island_turn_off_flashlight),
                )
            }
        }
        IconButton(onClick = onCollapse) {
            Icon(painterResource(R.drawable.ic_close), closeLabel, Modifier.size(20.dp))
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ActivityContent(activity: IslandActivity, onCollapse: () -> Unit) {
    val flashlight = activity.flashlight
    val haptics = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth()) {
        IslandPanelHeader(
            title = activity.title,
            icon = activity.icon,
            onCollapse = onCollapse,
            subtitle =
                if (flashlight != null) stringResource(R.string.dynamic_island_flashlight_on)
                else activity.subtitle?.takeUnless { it == activity.title },
            timer = activity.timer,
            onOpen =
                activity.open?.let { open ->
                    {
                        open()
                        onCollapse()
                    }
                },
            turnOffFlashlight =
                flashlight?.let { torch ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        torch.turnOff()
                    }
                },
        )
        flashlight?.level?.let { level ->
            var dragLevel by remember { mutableStateOf<Float?>(null) }
            val label = stringResource(R.string.dynamic_island_flashlight_brightness)
            val shownLevel = dragLevel ?: level.current.toFloat().coerceIn(1f, level.max.toFloat())
            Row(
                Modifier.fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.BrightnessMedium,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = shownLevel,
                    valueRange = 1f..level.max.toFloat(),
                    steps = (level.max - 2).coerceAtLeast(0),
                    onValueChange = { dragLevel = it },
                    onValueChangeFinished = {
                        dragLevel?.let { level.setLevel(it.roundToInt()) }
                        dragLevel = null
                    },
                    modifier = Modifier.weight(1f).semantics { contentDescription = label },
                )
                Text(
                    stringResource(
                        R.string.dynamic_island_flashlight_level,
                        shownLevel.roundToInt(),
                        level.max,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        if (activity.actions.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                activity.actions.forEach { action ->
                    val onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        action.run()
                    }
                    if (action.kind == IslandActionKind.Default) {
                        FilledTonalButton(onClick = onClick) {
                            Text(action.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        val answer = action.kind == IslandActionKind.Answer
                        Button(
                            onClick = onClick,
                            colors =
                                if (answer) ButtonDefaults.buttonColors()
                                else
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    ),
                        ) {
                            Icon(
                                if (answer) Icons.Filled.Call else Icons.Filled.CallEnd,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IslandTimerLabel(timer: IslandTimer, compact: Boolean) {
    var elapsed by remember(timer) { mutableStateOf(timer.seconds()) }
    LaunchedEffect(timer) {
        while (isActive) {
            elapsed = timer.seconds()
            delay(250)
        }
    }
    val style =
        if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge
    Text(
        DateUtils.formatElapsedTime(elapsed),
        style = style.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
        overflow = TextOverflow.Clip,
    )
}

private fun IslandTimer.seconds(): Long {
    return (SystemClock.elapsedRealtime() - base).coerceAtLeast(0) / 1000
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MediaContent(
    media: IslandMedia,
    onCollapse: () -> Unit,
    canInteract: () -> Boolean,
    onOpen: (() -> Unit)?,
) {
    val playback = media.playback
    val controls = media.controller.transportControls
    val haptics = LocalHapticFeedback.current
    var requestedPlaying by remember(media.token) { mutableStateOf<Boolean?>(null) }
    val playing = requestedPlaying ?: media.playing
    LaunchedEffect(playback) { if (requestedPlaying == media.playing) requestedPlaying = null }
    LaunchedEffect(requestedPlaying) {
        if (requestedPlaying != null) {
            // The app may reject or ignore transport commands. Reconcile with the session.
            delay(1000)
            requestedPlaying = null
        }
    }
    Column(Modifier.fillMaxWidth()) {
        IslandPanelHeader(
            title = media.title,
            icon = R.drawable.ic_music_note,
            onCollapse = onCollapse,
            artwork = media.artwork,
            subtitle = media.artist?.takeUnless { it == media.title },
            onOpen = onOpen,
            singleLineDetails = true,
        )
        if (
            media.duration > 0 &&
                playback.position >= 0 &&
                media.supports(PlaybackState.ACTION_SEEK_TO)
        ) {
            val track = media.trackId ?: media.title
            var position by
                remember(track, media.duration) {
                    mutableStateOf(media.positionAt(SystemClock.elapsedRealtime()))
                }
            var drag by remember(track, media.duration) { mutableStateOf<Float?>(null) }
            var seekStartedAt by remember(track, media.duration) { mutableStateOf<Long?>(null) }
            val sliderLabel = stringResource(R.string.dynamic_island_seek)
            LaunchedEffect(playback, track, media.duration, seekStartedAt) {
                val seek = seekStartedAt
                if (seek != null && playback.lastPositionUpdateTime < seek) {
                    delay((seek + 1000 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                }
                do {
                    position = media.positionAt(SystemClock.elapsedRealtime())
                    if (playback.state != PlaybackState.STATE_PLAYING) break
                    delay(500)
                } while (isActive)
            }
            val seekColors = SliderDefaults.colors()
            val shown = drag?.let { (it * media.duration.toDouble()).toLong() } ?: position
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    DateUtils.formatElapsedTime(shown / 1000),
                    modifier = Modifier.widthIn(max = 64.dp),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Slider(
                    value =
                        drag ?: (position.toDouble() / media.duration).toFloat().coerceIn(0f, 1f),
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        drag?.let {
                            val target =
                                (it * media.duration.toDouble())
                                    .toLong()
                                    .coerceIn(0, media.duration)
                            if (canInteract()) {
                                position = target
                                seekStartedAt = SystemClock.elapsedRealtime()
                                controls.seekTo(target)
                            }
                        }
                        drag = null
                    },
                    modifier = Modifier.weight(1f).semantics { contentDescription = sliderLabel },
                    colors = seekColors,
                    track = { sliderState ->
                        SeekBarTrack(
                            sliderState,
                            playing,
                            seekColors,
                            isThumbEnabled = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                )
                Text(
                    DateUtils.formatElapsedTime(media.duration / 1000),
                    modifier = Modifier.widthIn(max = 64.dp),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val canSkipPrevious = media.supports(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
        val canSkipNext = media.supports(PlaybackState.ACTION_SKIP_TO_NEXT)
        val action = if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        val canToggle = media.supports(action or PlaybackState.ACTION_PLAY_PAUSE)
        if (canSkipPrevious || canSkipNext || canToggle || requestedPlaying != null) {
            Row(
                Modifier.align(Alignment.CenterHorizontally)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canSkipPrevious) {
                    IconButton(
                        onClick = {
                            if (canInteract()) {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                controls.skipToPrevious()
                            }
                        }
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_media_prev),
                            stringResource(R.string.dynamic_island_previous),
                        )
                    }
                }
                if (canToggle || requestedPlaying != null) {
                    val toggleLabel =
                        stringResource(
                            if (playing) R.string.dynamic_island_pause
                            else R.string.dynamic_island_play
                        )
                    FilledIconButton(
                        modifier = Modifier.semantics { contentDescription = toggleLabel },
                        enabled = canToggle,
                        onClick = {
                            if (canInteract()) {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                val shouldPlay = !(requestedPlaying ?: media.playing)
                                requestedPlaying = shouldPlay
                                if (shouldPlay) controls.play() else controls.pause()
                            }
                        },
                    ) {
                        Crossfade(playing, animationSpec = tween(90), label = "Island playback") {
                            active ->
                            Icon(
                                imageVector =
                                    if (active) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = null,
                            )
                        }
                    }
                }
                if (canSkipNext) {
                    IconButton(
                        onClick = {
                            if (canInteract()) {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                controls.skipToNext()
                            }
                        }
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_media_next),
                            stringResource(R.string.dynamic_island_next),
                        )
                    }
                }
            }
        }
    }
}

private sealed interface IslandPage {
    data object Media : IslandPage

    data class Activity(val key: String) : IslandPage
}

@Composable
private fun IslandArtwork(artwork: Bitmap?, icon: Int, modifier: Modifier) {
    if (artwork == null) {
        Icon(painterResource(icon), contentDescription = null, modifier = modifier)
    } else {
        Image(
            bitmap = remember(artwork) { artwork.asImageBitmap() },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(MaterialTheme.shapes.small),
        )
    }
}

@Composable
private fun PlaybackBars(playing: Boolean, animate: Boolean, modifier: Modifier) {
    val framesPerCycle = 36
    var frame by remember(animate) { mutableIntStateOf(0) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        val durationScale = coroutineContext[MotionDurationScale]
        snapshotFlow { durationScale?.scaleFactor != 0f }
            .collectLatest { animationsEnabled ->
                if (!animationsEnabled) return@collectLatest
                // Update at about 30 fps without catching up on missed frames.
                while (isActive) {
                    delay(33)
                    frame = (frame + 1) % framesPerCycle
                }
            }
    }

    val tint = LocalContentColor.current
    Canvas(modifier) {
        val strokeWidth = 2.dp.toPx()
        val phase = frame * (Math.PI / framesPerCycle)
        for (index in 0..3) {
            val fraction =
                if (playing) {
                    0.30f + 0.55f * abs(sin(phase + index * 1.19)).toFloat()
                } else {
                    0.20f
                }
            val x = size.width * (index + 0.5f) / 4f
            val half = size.height * fraction / 2f
            drawLine(
                tint,
                Offset(x, center.y - half),
                Offset(x, center.y + half),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}

private data class IslandMediaPreview(
    val packageName: String,
    val title: String,
    val artwork: Bitmap?,
    val playing: Boolean,
)

private data class IslandLead(
    val icon: Int,
    val title: String,
    val detail: String? = null,
    val timer: IslandTimer? = null,
    val key: String,
)

@Composable
private fun PublishMediaHomeTarget(
    statusBar: View,
    slot: IslandSlot,
    owner: DynamicIslandHomeTarget.MediaOwner?,
) {
    DisposableEffect(statusBar, slot, owner) {
        val publisher = Any()
        if (owner != null && statusBar.isAttachedToWindow && statusBar.isShown) {
            val origin = IntArray(2)
            statusBar.getLocationOnScreen(origin)
            val x = origin[0] + slot.left
            val y = origin[1] + slot.top
            DynamicIslandHomeTarget.publish(
                publisher,
                owner,
                Rect(x, y, x + slot.width, y + slot.height),
            )
        }
        onDispose { DynamicIslandHomeTarget.clear(publisher) }
    }
}

private data class IslandSlot(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val cameraGap: Int = 0,
    val iconClearance: Int = 0,
)

/** Calculate a fixed island anchor from the display, independent of the current icon widths. */
@Composable
private fun rememberIslandSlot(statusBar: View, appHandles: List<Rect>): IslandSlot? {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    var slot by remember(statusBar) { mutableStateOf<IslandSlot?>(null) }
    DisposableEffect(statusBar, density, appHandles, configuration) {
        val contents = statusBar.requireViewById<View>(R.id.status_bar_contents)
        val padding = with(density) { 4.dp.roundToPx() }
        val minimum = with(density) { 48.dp.roundToPx() }
        val maximum = with(density) { 148.dp.roundToPx() }
        val desiredHeight = with(density) { 30.dp.roundToPx() }
        val preferredWing = with(density) { 36.dp.roundToPx() }
        val minimumWing = with(density) { 18.dp.roundToPx() }
        val minimumIconLane = with(density) { 52.dp.roundToPx() }
        val maxCutoutHeight = with(density) { 46.dp.roundToPx() }
        var lastCutout: DisplayCutout? = null
        var cameraBounds: Rect? = null
        val location = IntArray(2)
        fun update() {
            val cutout = statusBar.display?.cutout ?: statusBar.rootWindowInsets?.displayCutout
            if (cutout != lastCutout) {
                lastCutout = cutout
                cameraBounds = cutout?.cameraBounds(maxCutoutHeight, maximum / 2)
            }
            val camera = cameraBounds
            statusBar.getLocationOnScreen(location)
            val left = location[0] + statusBar.paddingLeft + contents.paddingLeft
            val right =
                location[0] + statusBar.width - statusBar.paddingRight - contents.paddingRight
            val height = minOf(desiredHeight, contents.height - contents.paddingTop)
            if (right <= left || height <= 0 || !statusBar.isShown) {
                slot = null
                return
            }
            if (camera != null) {
                val cutoutTop = camera.top - location[1]
                val cutoutBottom = camera.bottom - location[1]
                val gap = camera.width() + 2 * padding
                val bandHeight = maxOf(desiredHeight, camera.height() + 2 * padding)
                val bandTop =
                    (camera.centerY() - location[1] - bandHeight / 2).coerceIn(
                        0,
                        (contents.height - bandHeight).coerceAtLeast(0),
                    )
                val centerX = camera.centerX()
                val gapLeft = centerX - gap / 2
                val gapRight = gapLeft + gap
                val bandTopOnScreen = bandTop + location[1]
                val bandBottomOnScreen = bandTopOnScreen + bandHeight
                // Size both wings from the physical space available around the hole. The
                // native icon containers then measure against the remaining width and overflow.
                val wing =
                    minOf(
                        preferredWing,
                        gapLeft - left - minimumIconLane - padding,
                        right - gapRight - minimumIconLane - padding,
                    )
                if (
                    wing >= minimumWing &&
                        cutoutTop >= bandTop &&
                        cutoutBottom <= bandTop + bandHeight &&
                        bandTop + bandHeight <= contents.height
                ) {
                    val reserved =
                        Rect(
                            gapLeft - wing - padding,
                            bandTopOnScreen,
                            gapRight + wing + padding,
                            bandBottomOnScreen,
                        )
                    if (appHandles.none { Rect.intersects(it, reserved) }) {
                        slot =
                            IslandSlot(
                                gapLeft - wing - location[0],
                                bandTop,
                                gap + wing * 2,
                                bandHeight,
                                gap,
                                padding,
                            )
                        return
                    }
                }
                slot = null
                return
            }

            // An unsupported top cutout cannot safely contain the island. Keep the regular
            // status bar until there is a valid camera anchor instead of jumping to an icon gap.
            if (cutout?.boundingRectTop?.isEmpty == false) {
                slot = null
                return
            }

            val center = location[0] + statusBar.width / 2
            val halfWidth =
                minOf(
                    maximum / 2,
                    center - left - minimumIconLane - padding,
                    right - center - minimumIconLane - padding,
                )
            if (halfWidth * 2 < minimum) {
                slot = null
                return
            }
            val top = (contents.height + contents.paddingTop - height) / 2
            val reserved =
                Rect(
                    center - halfWidth - padding,
                    location[1] + top,
                    center + halfWidth + padding,
                    location[1] + top + height,
                )
            slot =
                if (appHandles.any { Rect.intersects(it, reserved) }) null
                else {
                    IslandSlot(
                        center - halfWidth - location[0],
                        top,
                        halfWidth * 2,
                        height,
                        iconClearance = padding,
                    )
                }
        }
        val listener = ViewTreeObserver.OnGlobalLayoutListener { update() }
        val observer = statusBar.viewTreeObserver
        observer.addOnGlobalLayoutListener(listener)
        update()
        onDispose {
            if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
            else statusBar.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        }
    }
    return slot
}

private fun DisplayCutout.cameraBounds(maxHeight: Int, maxWidth: Int): Rect? {
    val advertised = boundingRectTop.takeUnless { it.isEmpty } ?: return null
    val cameraPath = cutoutPath?.let { AndroidPath(it) }
    // A punch hole can sit inside a much taller top inset. Match the visible camera mask.
    val bounds =
        if (
            cameraPath != null &&
                cameraPath.op(
                    AndroidPath().apply { addRect(RectF(advertised), AndroidPath.Direction.CW) },
                    AndroidPath.Op.INTERSECT,
                ) &&
                !cameraPath.isEmpty
        ) {
            val mask = RectF()
            cameraPath.computeBounds(mask, true)
            Rect().also { mask.roundOut(it) }
        } else advertised
    return bounds.takeIf { it.height() in 1..maxHeight && it.width() in 1..maxWidth }
}
