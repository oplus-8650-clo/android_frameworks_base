/*
 * SPDX-FileCopyrightText: 2026 The Paranoid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.dynamicisland

import android.app.ActivityTaskManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.SystemClock
import android.provider.Settings.Secure
import android.service.notification.StatusBarNotification
import android.view.Display
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.flashlight.domain.interactor.FlashlightInteractor
import com.android.systemui.flashlight.flags.FlashlightStrength
import com.android.systemui.flashlight.shared.model.FlashlightModel
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.ShadeController
import com.android.systemui.shade.display.domain.interactor.ShadeExpansionTargetDisplayInteractor
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.headsup.HeadsUpManager
import com.android.systemui.statusbar.notification.headsup.OnHeadsUpChangedListener
import com.android.systemui.statusbar.notification.shared.CallType
import com.android.systemui.statusbar.policy.FlashlightController
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SettingsProxyExt.observerFlow
import dagger.Lazy
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

internal data class IslandSettings(
    val userId: Int,
    val media: Boolean,
    val notifications: Boolean,
    val flashlight: Boolean,
    val landscape: Boolean,
)

internal data class IslandActivity(
    val key: String,
    val icon: Int,
    val title: String,
    val packageName: String? = null,
    val subtitle: String? = null,
    val timer: IslandTimer? = null,
    val open: (() -> Unit)? = null,
    val actions: List<IslandAction> = emptyList(),
    val flashlight: IslandFlashlight? = null,
)

internal data class IslandFlashlight(val turnOff: () -> Unit, val level: IslandFlashlightLevel?)

internal data class IslandFlashlightLevel(
    val current: Int,
    val max: Int,
    val setLevel: (Int) -> Unit,
)

internal data class IslandAction(
    val label: String,
    val kind: IslandActionKind,
    val run: () -> Unit,
)

internal enum class IslandActionKind {
    Default,
    Answer,
    Decline,
    HangUp,
}

private data class NotificationControl(
    val label: String,
    val intent: PendingIntent,
    val kind: IslandActionKind = IslandActionKind.Default,
)

internal data class IslandTimer(val base: Long)

@SysUISingleton
class DynamicIslandInteractor
@Inject
constructor(
    @Main private val mainExecutor: Executor,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val settings: SecureSettings,
    private val userTracker: UserTracker,
    private val keyguard: KeyguardInteractor,
    private val shade: ShadeInteractor,
    private val shadeController: Lazy<ShadeController>,
    private val shadeExpansionTarget: ShadeExpansionTargetDisplayInteractor,
    power: PowerInteractor,
    private val activities: ActivityStarter,
    private val flashlight: FlashlightController,
    private val flashlightInteractor: Lazy<FlashlightInteractor>,
    private val headsUpManager: HeadsUpManager,
    private val notifications: ActiveNotificationsInteractor,
    private val notifPipeline: NotifPipeline,
    internal val mediaSource: DynamicIslandMediaSource,
) {
    // Null during a user switch so the window and any private content are torn down immediately.
    private val users =
        callbackFlow {
                val callback =
                    object : UserTracker.Callback {
                        override fun onBeforeUserSwitching(newUser: Int) {
                            trySend(null)
                        }

                        override fun onUserChanged(newUser: Int, userContext: Context) {
                            trySend(newUser)
                        }
                    }
                userTracker.addCallback(callback, mainExecutor)
                trySend(userTracker.userId.takeUnless { userTracker.isUserSwitching })
                awaitClose { userTracker.removeCallback(callback) }
            }
            .distinctUntilChanged()

    internal val configuration: Flow<IslandSettings?> =
        users
            .flatMapLatest { userId ->
                if (userId == null) {
                    flowOf(null)
                } else {
                    settings
                        .observerFlow(userId, *SETTING_KEYS)
                        .onStart { emit(Unit) }
                        .map {
                            fun enabled(key: String, default: Int = 1) =
                                settings.getIntForUser(key, default, userId) != 0
                            if (!enabled(Secure.STATUS_BAR_SHOW_DYNAMIC_ISLAND, 0)) {
                                null
                            } else {
                                IslandSettings(
                                    userId,
                                    enabled(Secure.DYNAMIC_ISLAND_MEDIA),
                                    enabled(Secure.DYNAMIC_ISLAND_NOTIFICATIONS),
                                    enabled(Secure.DYNAMIC_ISLAND_SYSTEM_EVENTS),
                                    enabled(Secure.DYNAMIC_ISLAND_LANDSCAPE, 0),
                                )
                            }
                        }
                        .onStart { emit(null) }
                        .flowOn(backgroundDispatcher)
                }
            }
            .distinctUntilChanged()

    private val headsUpShowing =
        callbackFlow {
                val listener =
                    object : OnHeadsUpChangedListener {
                        override fun onHeadsUpPinnedModeChanged(inPinnedMode: Boolean) {
                            trySend(inPinnedMode)
                        }
                    }
                headsUpManager.addListener(listener)
                trySend(headsUpManager.hasPinnedHeadsUp())
                awaitClose { headsUpManager.removeListener(listener) }
            }
            .conflate()

    internal val canShow: Flow<Boolean> =
        combine(
                keyguard.isKeyguardShowing,
                keyguard.isDozing,
                shade.isAnyExpanded,
                power.isAwake,
                headsUpShowing,
            ) { showing, dozing, expanded, awake, headsUp ->
                awake && !showing && !dozing && !expanded && !headsUp
            }
            .distinctUntilChanged()

    internal fun canInteract(userId: Int): Boolean =
        userTracker.userId == userId &&
            !userTracker.isUserSwitching &&
            !keyguard.isKeyguardShowing.value &&
            !keyguard.isDozing.value &&
            !shade.isAnyExpanded.value &&
            !headsUpManager.hasPinnedHeadsUp()

    internal fun openQuickSettings(userId: Int) {
        if (!canInteract(userId) || !shade.isQsEnabled.value) return
        shadeExpansionTarget.updateShadeDisplayIfNeeded(Display.DEFAULT_DISPLAY)
        shadeController.get().animateExpandQs()
    }

    internal fun foregroundPackage(userId: Int): Flow<String?> =
        callbackFlow {
                val listeners = TaskStackChangeListeners.getInstance()
                val listener =
                    object : TaskStackChangeListener {
                        override fun onTaskStackChanged() {
                            trySend(Unit)
                        }
                    }
                listeners.registerTaskStackListener(listener)
                trySend(Unit)
                awaitClose { listeners.unregisterTaskStackListener(listener) }
            }
            .conflate()
            .map {
                withContext(backgroundDispatcher) {
                    try {
                        ActivityTaskManager.getInstance()
                            .getTasks(1, false, false, Display.DEFAULT_DISPLAY)
                            .firstOrNull()
                            ?.takeIf { it.userId == userId }
                            ?.topActivity
                            ?.packageName
                    } catch (_: SecurityException) {
                        null
                    }
                }
            }
            .distinctUntilChanged()

    internal fun openMedia(userId: Int, intent: PendingIntent) {
        if (canInteract(userId)) activities.postStartActivityDismissingKeyguard(intent)
    }

    internal fun torch(context: Context, userId: Int): Flow<IslandActivity?> {
        val title = context.getString(R.string.dynamic_island_flashlight)
        fun activity(level: IslandFlashlightLevel? = null, disable: () -> Unit) =
            IslandActivity(
                key = "flashlight",
                icon = R.drawable.vd_flashlight,
                title = title,
                flashlight =
                    IslandFlashlight(
                        turnOff = { if (canInteract(userId)) disable() },
                        level = level,
                    ),
            )

        if (FlashlightStrength.isEnabled) {
            val flashlightInteractor = flashlightInteractor.get()
            return flashlightInteractor.state.map { state ->
                if (state !is FlashlightModel.Available || !state.enabled) return@map null
                val level =
                    (state as? FlashlightModel.Available.Level)
                        ?.takeIf { it.max > 1 }
                        ?.let { level ->
                            IslandFlashlightLevel(level.level, level.max) { requested ->
                                val current = flashlightInteractor.state.value
                                if (
                                    canInteract(userId) &&
                                        current is FlashlightModel.Available.Level &&
                                        current.enabled &&
                                        requested in 1..current.max
                                )
                                    flashlightInteractor.setLevel(requested)
                            }
                        }
                activity(level) { flashlightInteractor.setEnabled(false) }
            }
        }

        return callbackFlow {
                if (!flashlight.hasFlashlight()) {
                    trySend(null)
                    close()
                    return@callbackFlow
                }
                val model = activity { if (flashlight.isAvailable) flashlight.setFlashlight(false) }
                val listener =
                    object : FlashlightController.FlashlightListener {
                        override fun onFlashlightChanged(enabled: Boolean) {
                            trySend(model.takeIf { enabled && flashlight.isAvailable })
                        }

                        override fun onFlashlightAvailabilityChanged(available: Boolean) {
                            trySend(model.takeIf { available && flashlight.isEnabled })
                        }

                        override fun onFlashlightError() {
                            trySend(null)
                        }
                    }
                flashlight.addCallback(listener)
                awaitClose { flashlight.removeCallback(listener) }
            }
            .conflate()
    }

    private val notificationChanges =
        callbackFlow {
                val listener =
                    object : NotifCollectionListener {
                        override fun onEntryUpdated(entry: NotificationEntry) {
                            trySend(Unit)
                        }

                        override fun onEntryRemoved(entry: NotificationEntry, reason: Int) {
                            trySend(Unit)
                        }
                    }
                notifPipeline.addCollectionListener(listener)
                trySend(Unit)
                awaitClose { notifPipeline.removeCollectionListener(listener) }
            }
            .conflate()

    internal fun notificationActivities(
        context: Context,
        config: IslandSettings,
    ): Flow<List<IslandActivity>> =
        combine(notifications.allRepresentativeNotifications, notificationChanges) { models, _ ->
            // Use the shade's filtered list and additionally require the current user's
            // notification.
            // Never retain work profile or old-user content in the overlay during a user switch.
            models.values
                .mapNotNull { model ->
                    val entry = notifPipeline.getEntry(model.key) ?: return@mapNotNull null
                    val sbn = entry.sbn
                    if (sbn.user.identifier != config.userId || entry.isRowDismissed)
                        return@mapNotNull null
                    val notification = sbn.notification
                    val content = model.promotedContent?.privateVersion
                    if (
                        model.packageName in CLOCK_PACKAGES ||
                            notification.category == Notification.CATEGORY_STOPWATCH ||
                            notification.category == Notification.CATEGORY_ALARM
                    )
                        return@mapNotNull null
                    val telegramActions =
                        if (model.callType == CallType.None || model.callType == CallType.Unknown) {
                            telegramCallActions(context, sbn)
                        } else emptyList()
                    val call =
                        config.notifications &&
                            (telegramActions.isNotEmpty() ||
                                model.callType == CallType.Incoming ||
                                model.callType == CallType.Ongoing ||
                                model.callType == CallType.Screening ||
                                (sbn.isOngoing &&
                                    notification.category == Notification.CATEGORY_CALL))
                    val sports =
                        sbn.isOngoing &&
                            (model.packageName in SPORTS_PACKAGES ||
                                (model.packageName == "com.google.android.googlequicksearchbox" &&
                                    sbn.groupKey.contains("::sports", ignoreCase = true)))
                    val liveUpdate =
                        config.notifications &&
                            !model.isSuppressedFromStatusBar &&
                            (!content?.shortCriticalText.isNullOrBlank() || sports)
                    if (!call && !liveUpdate) return@mapNotNull null

                    val icon =
                        when {
                            call -> R.drawable.ic_call
                            else -> R.drawable.ic_notifications_active
                        }
                    val title =
                        content?.title?.toString().clean()
                            ?: notification.extras
                                .getCharSequence(Notification.EXTRA_TITLE)
                                ?.toString()
                                .clean()
                            ?: model.appName
                    val subtitle =
                        content?.shortCriticalText.clean()
                            ?: content?.text?.toString().clean()
                            ?: notification.extras
                                .getCharSequence(Notification.EXTRA_TEXT)
                                ?.toString()
                                .clean()
                    val timer =
                        if (
                            model.callType == CallType.Ongoing &&
                                notification.`when` > 0 &&
                                notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
                        ) {
                            val elapsed =
                                (System.currentTimeMillis() - notification.`when`).coerceIn(
                                    0,
                                    MAX_TIMER_DELTA_MS,
                                )
                            IslandTimer(SystemClock.elapsedRealtime() - elapsed)
                        } else null

                    IslandActivity(
                        key = model.key,
                        icon = icon,
                        title = title,
                        packageName = model.packageName.takeUnless { call },
                        subtitle = subtitle,
                        timer = timer,
                        open =
                            notification.contentIntent
                                ?.takeIf { it.isActivity }
                                ?.let { intent ->
                                    {
                                        if (
                                            canInteract(config.userId) &&
                                                notifPipeline
                                                    .getEntry(model.key)
                                                    ?.sbn
                                                    ?.notification
                                                    ?.contentIntent == intent
                                        ) {
                                            activities.postStartActivityDismissingKeyguard(intent)
                                        }
                                    }
                                },
                        actions =
                            telegramActions
                                .ifEmpty { notificationActions(context, notification, call) }
                                .map { (label, intent, kind) ->
                                    IslandAction(label, kind) {
                                        val current =
                                            notifPipeline
                                                .getEntry(model.key)
                                                ?.takeIf {
                                                    !it.isRowDismissed &&
                                                        it.sbn.user.identifier == config.userId
                                                }
                                                ?.sbn
                                        if (
                                            canInteract(config.userId) &&
                                                current != null &&
                                                (if (telegramActions.isNotEmpty()) {
                                                        telegramCallActions(context, current)
                                                    } else {
                                                        notificationActions(
                                                            context,
                                                            current.notification,
                                                            call,
                                                        )
                                                    })
                                                    .any { it.intent == intent }
                                        ) {
                                            val requiresAuthentication =
                                                current.notification.actions.orEmpty().any {
                                                    it.actionIntent == intent &&
                                                        it.isAuthenticationRequired
                                                }
                                            if (
                                                call || intent.isActivity || requiresAuthentication
                                            ) {
                                                // Route through the same starter as notification
                                                // actions, including
                                                // call broadcasts and services that open the call
                                                // UI.
                                                activities.startPendingIntentDismissingKeyguard(
                                                    intent
                                                )
                                            } else {
                                                try {
                                                    intent.send()
                                                } catch (_: PendingIntent.CanceledException) {
                                                    // The app replaced or removed the notification.
                                                }
                                            }
                                        }
                                    }
                                },
                    )
                }
                .sortedBy { it.icon != R.drawable.ic_call }
                .take(MAX_NOTIFICATION_ACTIVITIES)
        }

    private fun telegramCallActions(
        context: Context,
        sbn: StatusBarNotification,
    ): List<NotificationControl> {
        val packageName = sbn.packageName
        val notification = sbn.notification
        if (
            packageName !in TELEGRAM_PACKAGES ||
                (notification.category != Notification.CATEGORY_CALL && !sbn.isOngoing)
        )
            return emptyList()

        // Legacy Telegram builds use explicit broadcasts instead of CallStyle actions.
        val intents =
            notification.actions
                .orEmpty()
                .mapNotNull { action ->
                    val pending = action.actionIntent ?: return@mapNotNull null
                    if (
                        !pending.isBroadcast ||
                            pending.creatorPackage != packageName ||
                            !action.remoteInputs.isNullOrEmpty()
                    )
                        return@mapNotNull null
                    val intent =
                        runCatching { pending.intent }.getOrNull() ?: return@mapNotNull null
                    val component = intent.component ?: return@mapNotNull null
                    if (
                        component.packageName != packageName ||
                            component.className != "org.telegram.messenger.voip.VoIPActionsReceiver"
                    )
                        return@mapNotNull null
                    val operation = intent.action ?: return@mapNotNull null
                    operation to pending
                }
                .toMap()

        val answer = intents["$packageName.ANSWER_CALL"]
        val decline = intents["$packageName.DECLINE_CALL"]
        if (
            notification.category == Notification.CATEGORY_CALL && answer != null && decline != null
        ) {
            return listOf(
                NotificationControl(
                    context.getString(R.string.dynamic_island_answer),
                    answer,
                    IslandActionKind.Answer,
                ),
                NotificationControl(
                    context.getString(R.string.dynamic_island_decline),
                    decline,
                    IslandActionKind.Decline,
                ),
            )
        }
        val hangUp = intents["$packageName.END_CALL"]
        val contentAction = runCatching { notification.contentIntent?.intent?.action }.getOrNull()
        return if (sbn.isOngoing && hangUp != null && contentAction == "voip") {
            listOf(
                NotificationControl(
                    context.getString(R.string.dynamic_island_hang_up),
                    hangUp,
                    IslandActionKind.HangUp,
                )
            )
        } else emptyList()
    }

    private fun notificationActions(
        context: Context,
        notification: Notification,
        call: Boolean,
    ): List<NotificationControl> {
        if (call) {
            val actions =
                listOf(
                        Triple(
                            Notification.EXTRA_ANSWER_INTENT,
                            R.string.dynamic_island_answer,
                            IslandActionKind.Answer,
                        ),
                        Triple(
                            Notification.EXTRA_DECLINE_INTENT,
                            R.string.dynamic_island_decline,
                            IslandActionKind.Decline,
                        ),
                        Triple(
                            Notification.EXTRA_HANG_UP_INTENT,
                            R.string.dynamic_island_hang_up,
                            IslandActionKind.HangUp,
                        ),
                    )
                    .mapNotNull { (extra, label, kind) ->
                        notification.extras.getParcelable(extra, PendingIntent::class.java)?.let {
                            NotificationControl(context.getString(label), it, kind)
                        }
                    }
            if (actions.isNotEmpty()) return actions
        }

        return notification.actions
            .orEmpty()
            .asSequence()
            .filter { it.remoteInputs.isNullOrEmpty() }
            .mapNotNull { action ->
                val label = action.title?.toString().clean() ?: return@mapNotNull null
                val intent = action.actionIntent ?: return@mapNotNull null
                NotificationControl(label, intent)
            }
            .take(2)
            .toList()
    }

    private fun String?.clean() = this?.trim()?.takeIf { it.isNotEmpty() }?.take(200)

    private companion object {
        const val MAX_NOTIFICATION_ACTIVITIES = 4
        const val MAX_TIMER_DELTA_MS = 365L * 24 * 60 * 60 * 1000
        val SPORTS_PACKAGES =
            setOf(
                "com.espn.score_center",
                "com.fivemobile.thescore",
                "com.sofascore.app",
                "com.fotmob",
                "com.foxsports.android",
                "com.cbs.sports.android",
                "com.bleacherreport.android.teamstream",
                "com.nbaimd.gametime.nba2011",
                "com.mlb.atbat",
                "com.nhl.gc1112.free",
                "livescore.livesportsmedia.com",
                "com.flashscore.en",
                "com.365scores.android",
            )
        val TELEGRAM_PACKAGES =
            setOf(
                "org.telegram.messenger",
                "org.telegram.messenger.web",
                "org.telegram.messenger.beta",
            )
        val CLOCK_PACKAGES = setOf("com.android.deskclock", "com.google.android.deskclock")
        val SETTING_KEYS =
            arrayOf(
                Secure.STATUS_BAR_SHOW_DYNAMIC_ISLAND,
                Secure.DYNAMIC_ISLAND_MEDIA,
                Secure.DYNAMIC_ISLAND_NOTIFICATIONS,
                Secure.DYNAMIC_ISLAND_SYSTEM_EVENTS,
                Secure.DYNAMIC_ISLAND_LANDSCAPE,
            )
    }
}
