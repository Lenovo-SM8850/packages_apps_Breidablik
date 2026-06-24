/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.uioverrides

import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.app.smartspace.SmartspaceConfig
import android.app.smartspace.SmartspaceManager
import android.app.smartspace.SmartspaceSession
import android.app.smartspace.SmartspaceTarget
import android.app.smartspace.SmartspaceTargetEvent
import android.appwidget.AppWidgetHostView
import android.content.ComponentName
import android.content.Context
import android.content.IIntentReceiver
import android.content.IIntentSender
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.Rect
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.os.UserHandle
import android.text.TextUtils
import android.util.Log
import android.util.Pair
import android.view.DragAndDropPermissions
import android.view.DragEvent
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.ScreenshotSource.SCREENSHOT_OTHER
import android.view.WindowManager.TAKE_SCREENSHOT_FULLSCREEN
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast
import android.window.RemoteTransition
import android.window.ScreenCapture.ScreenCaptureParams
import android.window.ScreenCaptureInternal
import android.app.smartspace.uitemplatedata.Icon as SmartspaceTemplateIcon
import com.android.internal.util.ScreenshotRequest
import com.android.launcher3.BaseActivity
import com.android.launcher3.Flags.enablePrivateSpace
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.notification.NotificationListener
import com.android.launcher3.pm.UserCache
import com.android.launcher3.proxy.ProxyActivityStarter
import com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController
import com.android.launcher3.util.ApiWrapper
import com.android.launcher3.util.Executors
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.ScreenOnTracker
import com.android.launcher3.util.StartActivityParams
import com.android.quickstep.SystemUiProxy
import com.android.quickstep.util.FadeOutRemoteTransition
import java.util.function.Supplier
import javax.inject.Inject

/** A wrapper for the hidden API calls */
@LauncherAppSingleton
open class SystemApiWrapper @Inject constructor(@ApplicationContext context: Context?) :
    ApiWrapper(context) {

    private data class StatusLineInfo(
        val text: CharSequence,
        val icon: Drawable?,
        val shouldTintIcon: Boolean,
    )

    private data class TimerLineInfo(
        val text: CharSequence,
        val icon: Drawable?,
        val shouldTintIcon: Boolean,
        val baseElapsedRealtime: Long = -1L,
        val shouldCountDown: Boolean = false,
    )

    private val homeSmartspace = HomeSmartspace()

    companion object {
        private const val TAG = "SystemApiWrapper"
        private const val HOME_SMARTSPACE_SURFACE = "home"
        private const val LOCKSCREEN_SMARTSPACE_SURFACE = "lockscreen"
    }

    override fun getPersons(si: ShortcutInfo) = si.persons ?: Utilities.EMPTY_PERSON_ARRAY

    override fun getActivityOverrides(): Map<String, LauncherActivityInfo> =
        mContext.getSystemService(LauncherApps::class.java)!!.activityOverrides

    override fun createFadeOutAnimOptions(): ActivityOptions =
        ActivityOptions.makeBasic().apply {
            remoteTransition = RemoteTransition(FadeOutRemoteTransition(), "FadeOut")
        }

    override fun getAppMarketActivityIntent(packageName: String, user: UserHandle): Intent =
        if (enablePrivateSpace())
            ProxyActivityStarter.getLaunchIntent(
                mContext,
                StartActivityParams(null as PendingIntent?, 0).apply {
                    intentSender =
                        mContext
                            .getSystemService(LauncherApps::class.java)!!
                            .getAppMarketActivityIntent(packageName, user)
                    options =
                        ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                            .toBundle()
                    requireActivityResult = false
                },
            )
        else super.getAppMarketActivityIntent(packageName, user)

    /** Returns an intent which can be used to open Private Space Settings. */
    override fun takeScreenshot() {
        SystemUiProxy.INSTANCE[mContext].takeScreenshot(
            ScreenshotRequest.Builder(TAKE_SCREENSHOT_FULLSCREEN, SCREENSHOT_OTHER).build()
        )
    }

    override fun getPrivateSpaceSettingsIntent(): Intent? =
        if (enablePrivateSpace())
            ProxyActivityStarter.getLaunchIntent(
                mContext,
                StartActivityParams(null as PendingIntent?, 0).apply {
                    intentSender =
                        mContext
                            .getSystemService(LauncherApps::class.java)
                            ?.privateSpaceSettingsIntent ?: return null
                    options =
                        ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                            .toBundle()
                    requireActivityResult = false
                },
            )
        else null

    override fun isNonResizeableActivity(lai: LauncherActivityInfo) =
        lai.activityInfo.resizeMode == ActivityInfo.RESIZE_MODE_UNRESIZEABLE

    override fun supportsMultiInstance(lai: LauncherActivityInfo): Boolean {
        return try {
            super.supportsMultiInstance(lai) || lai.supportsMultiInstance()
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Starts an Activity which can be used to set this Launcher as the HOME app, via a consent
     * screen. In case the consent screen cannot be shown, or the user does not set current Launcher
     * as HOME app, a toast asking the user to do the latter is shown.
     */
    override fun assignDefaultHomeRole(context: Context) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (
            (roleManager!!.isRoleAvailable(RoleManager.ROLE_HOME) &&
                !roleManager.isRoleHeld(RoleManager.ROLE_HOME))
        ) {
            val roleRequestIntent = roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)
            val pendingIntent =
                PendingIntent(
                    object : IIntentSender.Stub() {
                        override fun send(
                            code: Int,
                            intent: Intent,
                            resolvedType: String?,
                            allowlistToken: IBinder?,
                            finishedReceiver: IIntentReceiver?,
                            requiredPermission: String?,
                            options: Bundle?,
                        ) {
                            if (code != -1) {
                                Executors.MAIN_EXECUTOR.execute {
                                    Toast.makeText(
                                            context,
                                            context.getString(
                                                R.string.set_default_home_app,
                                                context.getString(R.string.derived_app_name),
                                            ),
                                            Toast.LENGTH_LONG,
                                        )
                                        .show()
                                }
                            }
                        }
                    }
                )
            val params = StartActivityParams(pendingIntent, 0)
            params.intent = roleRequestIntent
            context.startActivity(ProxyActivityStarter.getLaunchIntent(context, params))
        }
    }

    override fun createStatusBarTouchController(
        launcher: BaseActivity,
        isEnabledCheck: Supplier<Boolean>,
    ): StatusBarTouchController? {
        return StatusBarTouchController(launcher, isEnabledCheck)
    }

    override fun captureSnapshot(host: SurfaceControlViewHost, width: Int, height: Int): Bitmap =
        ScreenCaptureInternal.captureLayers(
                ScreenCaptureInternal.LayerCaptureArgs.Builder(host.surfacePackage!!.surfaceControl)
                    .setSourceCrop(Rect(0, 0, width, height))
                    .setProtectedContentPolicy(ScreenCaptureParams.PROTECTED_CONTENT_POLICY_CAPTURE)
                    .setPreserveDisplayColors(true)
                    .build()
            )
            .asBitmap()
            .copy(Bitmap.Config.ARGB_8888, true)

    override fun requestDragAndDropPermissions(event: DragEvent): DragAndDropPermissions? =
        DragAndDropPermissions.obtain(event)

    override fun createWeatherDataProvider(): WeatherDataProvider = SmartspaceWeatherDataProvider()

    override fun createMediaDataProvider(): MediaDataProvider = ActiveMediaDataProvider()

    override fun createCardDataProvider(): CardDataProvider = SmartspaceCardDataProvider()

    private fun createSmartspaceSession(
        smartspaceManager: SmartspaceManager,
        surface: String,
        listener: SmartspaceSession.OnTargetsAvailableListener,
    ): SmartspaceSession {
        return smartspaceManager.createSmartspaceSession(
            SmartspaceConfig.Builder(mContext, surface)
                .setSmartspaceTargetCount(8)
                .build()
        ).also { session ->
            session.addOnTargetsAvailableListener(Executors.MAIN_EXECUTOR, listener)
        }
    }

    private fun closeSmartspaceSession(
        session: SmartspaceSession?,
        listener: SmartspaceSession.OnTargetsAvailableListener,
    ) {
        if (session == null) {
            return
        }
        try {
            session.removeOnTargetsAvailableListener(listener)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister smartspace listener", e)
        }
        try {
            session.close()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to close smartspace session", e)
        }
    }

    /** The home screen session, open while anything listens. Used on the main thread only. */
    private inner class HomeSmartspace {
        private val listeners = LinkedHashSet<(List<SmartspaceTarget>) -> Unit>()
        private var session: SmartspaceSession? = null
        private var targets: List<SmartspaceTarget> = emptyList()
        private val targetsListener =
            SmartspaceSession.OnTargetsAvailableListener { newTargets ->
                // An update may still be queued when the session closes.
                if (session != null) {
                    Log.d(
                        TAG,
                        "Received ${newTargets.size} home targets, feature types " +
                            newTargets.map { it.featureType },
                    )
                    targets = newTargets
                    listeners.toList().forEach { it(newTargets) }
                }
            }

        /** Returns the targets received so far. The listener is called for later ones only. */
        fun addListener(listener: (List<SmartspaceTarget>) -> Unit): List<SmartspaceTarget> {
            if (session == null) {
                val smartspaceManager = mContext.getSystemService(SmartspaceManager::class.java)
                session =
                    smartspaceManager?.let {
                        createSmartspaceSession(it, HOME_SMARTSPACE_SURFACE, targetsListener)
                    }
            }
            listeners.add(listener)
            return targets
        }

        fun removeListener(listener: (List<SmartspaceTarget>) -> Unit) {
            listeners.remove(listener)
            if (listeners.isEmpty()) {
                closeSmartspaceSession(session, targetsListener)
                session = null
                targets = emptyList()
            }
        }

        fun notifyEvent(
            eventType: Int,
            target: SmartspaceTarget? = null,
            actionId: String? = null,
        ) {
            val event =
                SmartspaceTargetEvent.Builder(eventType)
                    .apply {
                        target?.let { setSmartspaceTarget(it) }
                        actionId?.let { setSmartspaceActionId(it) }
                    }
                    .build()
            try {
                session?.notifySmartspaceEvent(event)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to report smartspace event $eventType", e)
            }
        }
    }

    private inner class SmartspaceCardDataProvider : CardDataProvider {
        private var callback: CardInfoListener? = null
        private var isStarted = false
        private var targets: List<SmartspaceTarget> = emptyList()
        private var cardTargets: Map<String, SmartspaceTarget> = emptyMap()
        /** Kept until reported as hidden, as a card can expire while it is shown. */
        private val shownTargets = HashMap<String, SmartspaceTarget>()
        private var userChanges: SafeCloseable? = null
        private val refresh = Runnable { dispatchCards() }
        private val targetsListener: (List<SmartspaceTarget>) -> Unit = {
            targets = it
            dispatchCards()
        }
        /** Sensitive cards depend on the lock state, and timers do not run in deep sleep. */
        private val screenOnListener =
            object : ScreenOnTracker.ScreenOnListener {
                override fun onScreenOnChanged(isOn: Boolean) = dispatchCards()

                override fun onUserPresent() = dispatchCards()
            }

        override fun setCallback(callback: CardInfoListener?) {
            this.callback = callback
        }

        override fun start() {
            if (isStarted) {
                return
            }
            isStarted = true
            try {
                targets = homeSmartspace.addListener(targetsListener)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start card smartspace session", e)
            }
            ScreenOnTracker.INSTANCE[mContext].addListener(screenOnListener)
            userChanges =
                UserCache.INSTANCE[mContext].userChanges.forEach(Executors.MAIN_EXECUTOR) {
                    dispatchCards()
                }
            dispatchCards()
        }

        override fun stop() {
            if (!isStarted) {
                return
            }
            isStarted = false
            Executors.MAIN_EXECUTOR.handler.removeCallbacks(refresh)
            userChanges?.close()
            userChanges = null
            ScreenOnTracker.INSTANCE[mContext].removeListener(screenOnListener)
            homeSmartspace.removeListener(targetsListener)
            targets = emptyList()
            cardTargets = emptyMap()
            shownTargets.clear()
        }

        override fun onSurfaceVisibilityChanged(isVisible: Boolean) {
            if (isStarted) {
                homeSmartspace.notifyEvent(
                    if (isVisible) SmartspaceTargetEvent.EVENT_UI_SURFACE_SHOWN
                    else SmartspaceTargetEvent.EVENT_UI_SURFACE_HIDDEN
                )
                // An app may have been hidden while At a Glance was not visible.
                if (isVisible) dispatchCards()
            }
        }

        override fun onCardShown(cardId: String) {
            val target = cardTargets[cardId] ?: return
            shownTargets[cardId] = target
            homeSmartspace.notifyEvent(SmartspaceTargetEvent.EVENT_TARGET_SHOWN, target)
        }

        override fun onCardHidden(cardId: String) {
            val target = shownTargets.remove(cardId) ?: return
            homeSmartspace.notifyEvent(SmartspaceTargetEvent.EVENT_TARGET_HIDDEN, target)
        }

        override fun onCardTapped(cardId: String) {
            val target = cardTargets[cardId] ?: return
            homeSmartspace.notifyEvent(
                SmartspaceTargetEvent.EVENT_TARGET_INTERACTION,
                target,
                SmartspaceCardFilter.getTap(target)?.actionId ?: target.headerAction?.id,
            )
        }

        override fun setTapHandler(
            hostView: AppWidgetHostView,
            launcher: Launcher,
            launchView: View,
            onTap: Runnable,
        ) {
            hostView.setInteractionHandler(
                RemoteViews.InteractionHandler { view, pendingIntent, response ->
                    if (launcher.isSplitSelectionActive) {
                        launcher.handleIncorrectSplitTargetSelection()
                        return@InteractionHandler true
                    }
                    onTap.run()
                    val options = launcher.getActivityLaunchOptions(launchView, null).options
                    options.setPendingIntentLaunchFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (!pendingIntent.isActivity) {
                        // A broadcast or service may open the activity, so animate the next one.
                        try {
                            ActivityTaskManager.getService()
                                .registerRemoteAnimationForNextActivityStart(
                                    pendingIntent.creatorPackage,
                                    options.remoteAnimationAdapter,
                                    options.launchCookie?.binder,
                                )
                        } catch (e: RemoteException) {
                            Log.w(TAG, "Failed to register card launch animation", e)
                        }
                    }
                    val fillInIntent = response.getLaunchOptions(view).first
                    RemoteViews.startPendingIntent(
                        launchView,
                        pendingIntent,
                        Pair.create(fillInIntent, options),
                    )
                }
            )
        }

        private fun dispatchCards() {
            val handler = Executors.MAIN_EXECUTOR.handler
            handler.removeCallbacks(refresh)
            if (!isStarted) {
                return
            }
            val now = System.currentTimeMillis()
            val keyguardManager = mContext.getSystemService(KeyguardManager::class.java)
            val hiddenApps = HiddenApps.INSTANCE[mContext]
            val selected =
                SmartspaceCardFilter.select(
                    targets,
                    now,
                    isDeviceLocked = { keyguardManager?.isDeviceLocked(it.identifier) == true },
                    isUserAvailable = ::isUserAvailable,
                    isAppHidden = hiddenApps::isHidden,
                )
            cardTargets = selected.associateBy { it.smartspaceTargetId }
            SmartspaceCardFilter.getNextChange(targets, now)?.let {
                handler.postDelayed(refresh, it - now)
            }
            callback?.onCardsUpdated(selected.map(::createCardInfo))
        }

        private fun isUserAvailable(user: UserHandle): Boolean {
            val userCache = UserCache.INSTANCE[mContext]
            return !userCache.isPrivate(user) &&
                !userCache.userManagerState.isUserQuiet(user) &&
                userCache.isUserUnlocked(user)
        }

        private fun createCardInfo(target: SmartspaceTarget): CardInfo {
            val templateData = target.templateData
            val templateIcon = templateData?.subtitleItem?.icon ?: templateData?.primaryItem?.icon
            val tap = SmartspaceCardFilter.getTap(target)
            return CardInfo(
                target.smartspaceTargetId,
                SmartspaceCardFilter.getTitle(target) ?: "",
                SmartspaceCardFilter.getSubtitle(target),
                (templateIcon?.icon ?: target.headerAction?.icon)?.loadDrawable(mContext),
                templateIcon?.shouldTint() ?: true,
                tap?.intent,
                tap?.pendingIntent,
                tap?.user ?: target.userHandle,
                target.remoteViews,
            )
        }
    }

    private inner class SmartspaceWeatherDataProvider : WeatherDataProvider {
        private var callback: WeatherInfoListener? = null
        private var isStarted = false
        private var lockscreenSmartspaceSession: SmartspaceSession? = null
        private var homeTargets: List<SmartspaceTarget> = emptyList()
        private var lockscreenTargets: List<SmartspaceTarget> = emptyList()
        private val homeListener: (List<SmartspaceTarget>) -> Unit = { targets ->
            homeTargets = targets
            dispatchStatusInfo()
        }
        private val lockscreenListener =
            SmartspaceSession.OnTargetsAvailableListener { targets ->
                lockscreenTargets = targets
                dispatchStatusInfo()
            }

        override fun setCallback(callback: WeatherInfoListener?) {
            this.callback = callback
        }

        override fun start() {
            if (isStarted) {
                return
            }
            val smartspaceManager = mContext.getSystemService(SmartspaceManager::class.java)
            if (smartspaceManager == null) {
                callback?.onWeatherInfoUpdated(null)
                return
            }
            isStarted = true
            try {
                homeTargets = homeSmartspace.addListener(homeListener)
                lockscreenSmartspaceSession =
                    createSmartspaceSession(
                        smartspaceManager,
                        LOCKSCREEN_SMARTSPACE_SURFACE,
                        lockscreenListener,
                    )
                // The home session may already be open for the cards.
                if (homeTargets.any { it.featureType == SmartspaceTarget.FEATURE_WEATHER }) {
                    dispatchStatusInfo()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start weather smartspace session", e)
                callback?.onWeatherInfoUpdated(null)
            }
        }

        override fun stop() {
            isStarted = false
            homeSmartspace.removeListener(homeListener)
            closeSmartspaceSession(lockscreenSmartspaceSession, lockscreenListener)
            lockscreenSmartspaceSession = null
            homeTargets = emptyList()
            lockscreenTargets = emptyList()
        }

        private fun dispatchStatusInfo() {
            callback?.onWeatherInfoUpdated(extractWeatherInfo(homeTargets, lockscreenTargets))
        }

        private fun extractWeatherInfo(
            homeTargets: List<SmartspaceTarget>,
            lockscreenTargets: List<SmartspaceTarget>,
        ): WeatherInfo? {
            val activeHomeTargets = homeTargets.filter(::isActiveTarget)
            val activeLockscreenTargets = lockscreenTargets.filter(::isActiveTarget)
            val weatherTarget =
                findFirstTargetByFeatures(
                    activeHomeTargets,
                    SmartspaceTarget.FEATURE_WEATHER,
                ) ?: findFirstTargetByFeatures(
                    activeLockscreenTargets,
                    SmartspaceTarget.FEATURE_WEATHER,
                )
            val timerTarget =
                findFirstTargetByFeatures(
                    activeLockscreenTargets,
                    SmartspaceTarget.FEATURE_TIMER,
                    SmartspaceTarget.FEATURE_STOPWATCH,
                    SmartspaceTarget.FEATURE_CROSS_DEVICE_TIMER,
                ) ?: findFirstTargetByFeatures(
                    activeHomeTargets,
                    SmartspaceTarget.FEATURE_TIMER,
                    SmartspaceTarget.FEATURE_STOPWATCH,
                    SmartspaceTarget.FEATURE_CROSS_DEVICE_TIMER,
                )
                // Some timer/stopwatch targets are rendered by SystemUI without relying on
                // creation/expiry timestamps, so fall back to the raw targets if active filtering
                // strips them out.
                ?: findFirstTargetByFeatures(
                    lockscreenTargets,
                    SmartspaceTarget.FEATURE_TIMER,
                    SmartspaceTarget.FEATURE_STOPWATCH,
                    SmartspaceTarget.FEATURE_CROSS_DEVICE_TIMER,
                ) ?: findFirstTargetByFeatures(
                    homeTargets,
                    SmartspaceTarget.FEATURE_TIMER,
                    SmartspaceTarget.FEATURE_STOPWATCH,
                    SmartspaceTarget.FEATURE_CROSS_DEVICE_TIMER,
                )

            val weather = weatherTarget?.let(::extractWeatherLineInfo)
            val forecastText = weatherTarget?.let(::extractForecastText)
            val timer = timerTarget?.let(::extractTimerLineInfo)
            if (weather == null && timer == null) {
                return null
            }

            return WeatherInfo(
                weather?.text,
                weather?.icon,
                weather?.shouldTintIcon ?: true,
                forecastText,
                timer?.text,
                timer?.icon,
                timer?.shouldTintIcon ?: true,
                timer?.baseElapsedRealtime ?: -1L,
                timer?.shouldCountDown ?: false,
            )
        }

        private fun extractWeatherLineInfo(target: SmartspaceTarget): StatusLineInfo? {
            return weatherInfoFromHeaderAction(target) ?: weatherInfoFromTemplate(target)
        }

        private fun findFirstTargetByFeatures(
            targets: List<SmartspaceTarget>,
            vararg featureTypes: Int,
        ): SmartspaceTarget? {
            return targets.firstOrNull { target -> featureTypes.any { it == target.featureType } }
        }

        private fun weatherInfoFromHeaderAction(target: SmartspaceTarget): StatusLineInfo? {
            val action = target.headerAction ?: return null
            val text = action.title
            if (TextUtils.isEmpty(text)) {
                return null
            }
            return StatusLineInfo(
                text,
                loadDrawable(action.icon),
                false,
            )
        }

        private fun weatherInfoFromTemplate(target: SmartspaceTarget): StatusLineInfo? {
            val subtitleItem = target.templateData?.subtitleItem ?: return null
            val text = subtitleItem.text?.text ?: return null
            if (TextUtils.isEmpty(text)) {
                return null
            }
            val icon = subtitleItem.icon
            return StatusLineInfo(
                text,
                loadDrawable(icon),
                icon?.shouldTint() ?: true,
            )
        }

        private fun extractForecastText(target: SmartspaceTarget): CharSequence? {
            val extras = target.baseAction?.extras ?: return null
            val temperatures = extras.getStringArray("temperatureValues").orEmpty()
            val timestamps = extras.getStringArray("timestamps").orEmpty()
            val maxCount = maxOf(temperatures.size, timestamps.size)
            for (index in 0 until maxCount) {
                val timestamp = timestamps.getOrNull(index)
                val temperature = temperatures.getOrNull(index)
                val forecast = listOfNotNull(timestamp?.takeIf { it.isNotBlank() }, temperature?.takeIf { it.isNotBlank() })
                    .joinToString(" ")
                if (forecast.isNotBlank()) {
                    return forecast
                }
            }
            return null
        }

        private fun extractTimerLineInfo(target: SmartspaceTarget): TimerLineInfo? {
            extractTimerLineInfoFromRemoteViews(target)?.let {
                return it
            }
            val templateData = target.templateData
            val text =
                firstNonEmptyText(
                    target.headerAction?.title,
                    target.headerAction?.subtitle,
                    templateData?.primaryItem?.text?.text,
                    templateData?.subtitleItem?.text?.text,
                    templateData?.subtitleSupplementalItem?.text?.text,
                    target.baseAction?.subtitle,
                ) ?: return null
            return TimerLineInfo(
                text,
                loadDrawable(target.headerAction?.icon) ?: loadDrawable(target.baseAction?.icon),
                true,
            )
        }

        private fun extractTimerLineInfoFromRemoteViews(target: SmartspaceTarget): TimerLineInfo? {
            val remoteViews = target.remoteViews ?: return null
            return try {
                val host = FrameLayout(mContext)
                val root = remoteViews.apply(mContext, host)
                val chronometer = findFirstVisibleChronometer(root)
                if (chronometer != null) {
                    val text = chronometer.text?.takeIf { it.isNotBlank() } ?: "00:00"
                    return TimerLineInfo(
                        text = text,
                        icon = null,
                        shouldTintIcon = true,
                        baseElapsedRealtime = chronometer.base,
                        shouldCountDown = chronometer.isCountDown,
                    )
                }
                val textView = findFirstVisibleTextView(root) ?: return null
                val text = textView.text?.takeIf { it.isNotBlank() } ?: return null
                TimerLineInfo(
                    text = text,
                    icon = null,
                    shouldTintIcon = true,
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse timer remote views", e)
                null
            }
        }

        private fun findFirstVisibleChronometer(view: View): Chronometer? {
            if (view.visibility != View.VISIBLE) {
                return null
            }
            if (view is Chronometer) {
                return view
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    findFirstVisibleChronometer(view.getChildAt(index))?.let {
                        return it
                    }
                }
            }
            return null
        }

        private fun findFirstVisibleTextView(view: View): TextView? {
            if (view.visibility != View.VISIBLE) {
                return null
            }
            if (view is Chronometer && !view.text.isNullOrBlank()) {
                return view
            }
            if (view is TextView && !view.text.isNullOrBlank()) {
                return view
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    findFirstVisibleTextView(view.getChildAt(index))?.let {
                        return it
                    }
                }
            }
            return null
        }

        private fun firstNonEmptyText(vararg values: CharSequence?): CharSequence? {
            return values.firstOrNull { !TextUtils.isEmpty(it) }
        }

        private fun isActiveTarget(target: SmartspaceTarget): Boolean {
            val now = System.currentTimeMillis()
            val created = target.creationTimeMillis
            val expires = target.expiryTimeMillis
            return now >= created && (expires <= 0L || now <= expires)
        }

        private fun loadDrawable(icon: android.graphics.drawable.Icon?): Drawable? {
            return icon?.loadDrawable(mContext)
        }

        private fun loadDrawable(icon: SmartspaceTemplateIcon?): Drawable? {
            return icon?.icon?.loadDrawable(mContext)
        }
    }

    private inner class ActiveMediaDataProvider : MediaDataProvider {
        private var callback: MediaInfoListener? = null
        private val mediaSessionManager = mContext.getSystemService(MediaSessionManager::class.java)
        private val listenerComponent = ComponentName(mContext, NotificationListener::class.java)
        private var mediaController: MediaController? = null
        private val sessionsListener =
            MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                updateActiveController(controllers.orEmpty())
            }
        private val mediaCallback =
            object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    dispatchCurrentMedia()
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    dispatchCurrentMedia()
                }

                override fun onSessionDestroyed() {
                    clearController()
                    callback?.onMediaInfoUpdated(null)
                }
            }

        override fun setCallback(callback: MediaInfoListener?) {
            this.callback = callback
        }

        override fun start() {
            if (mediaSessionManager == null) {
                callback?.onMediaInfoUpdated(null)
                return
            }
            try {
                mediaSessionManager.addOnActiveSessionsChangedListener(sessionsListener, null)
                updateActiveController(mediaSessionManager.getActiveSessions(null))
            } catch (e: SecurityException) {
                try {
                    mediaSessionManager.addOnActiveSessionsChangedListener(
                        sessionsListener,
                        listenerComponent,
                    )
                    updateActiveController(mediaSessionManager.getActiveSessions(listenerComponent))
                } catch (inner: SecurityException) {
                    Log.w(TAG, "Failed to register active media sessions listener", inner)
                    callback?.onMediaInfoUpdated(null)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start media session monitoring", e)
                callback?.onMediaInfoUpdated(null)
            }
        }

        override fun stop() {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister active media sessions listener", e)
            }
            clearController()
        }

        private fun updateActiveController(controllers: List<MediaController>) {
            val best = pickBestController(controllers)
            if (best?.sessionToken == mediaController?.sessionToken) {
                dispatchCurrentMedia()
                return
            }
            clearController()
            mediaController = best
            best?.registerCallback(mediaCallback, android.os.Handler(mContext.mainLooper))
            dispatchCurrentMedia()
        }

        private fun pickBestController(controllers: List<MediaController>): MediaController? {
            var fallback: MediaController? = null
            controllers.forEach { controller ->
                val state = controller.playbackState?.state ?: PlaybackState.STATE_NONE
                if (state == PlaybackState.STATE_PLAYING) {
                    return controller
                }
                if (fallback == null && controller.metadata != null) {
                    fallback = controller
                }
            }
            return fallback ?: controllers.firstOrNull()
        }

        private fun dispatchCurrentMedia() {
            callback?.onMediaInfoUpdated(extractMediaInfo(mediaController))
        }

        private fun extractMediaInfo(controller: MediaController?): MediaInfo? {
            val currentController = controller ?: return null
            val playbackState = currentController.playbackState ?: return null
            if (!playbackState.isActiveCompat()) {
                return null
            }

            val metadata = currentController.metadata
            val description = metadata?.description
            val title =
                firstNonEmpty(
                    metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
                    description?.title,
                    metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                ) ?: return null
            val subtitle =
                firstNonEmpty(
                    metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
                    description?.subtitle,
                    metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                    metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM),
                )

            return MediaInfo(
                title,
                subtitle,
                loadMediaDrawable(metadata, description),
                currentController.packageName,
                false,
            )
        }

        private fun firstNonEmpty(vararg texts: CharSequence?): CharSequence? {
            return texts.firstOrNull { !TextUtils.isEmpty(it) }
        }

        private fun loadMediaDrawable(
            metadata: MediaMetadata?,
            description: MediaDescription?
        ): Drawable? {
            val bitmap =
                metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                    ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: description?.iconBitmap
            if (bitmap != null) {
                return BitmapDrawable(mContext.resources, bitmap)
            }

            val uri =
                firstNonEmpty(
                    metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI),
                    metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
                    metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI),
                    description?.iconUri?.toString(),
                )
            return uri?.let(::loadMediaDrawableFromUri)
        }

        private fun loadMediaDrawableFromUri(uriString: CharSequence): Drawable? {
            return try {
                mContext.contentResolver.openInputStream(Uri.parse(uriString.toString()))?.use {
                    Drawable.createFromStream(it, uriString.toString())
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load media artwork from uri", e)
                null
            }
        }

        private fun clearController() {
            mediaController?.unregisterCallback(mediaCallback)
            mediaController = null
        }
    }

    private fun PlaybackState.isActiveCompat(): Boolean {
        return when (state) {
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
            else -> false
        }
    }
}
