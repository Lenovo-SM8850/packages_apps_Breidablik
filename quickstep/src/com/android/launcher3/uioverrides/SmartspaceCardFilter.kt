/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.uioverrides

import android.app.PendingIntent
import android.app.smartspace.SmartspaceTarget
import android.content.Intent
import android.os.UserHandle

/** Decides which home screen targets become At a Glance cards, and reads their content. */
object SmartspaceCardFilter {

    /** Shown on the date and weather page, or on the media page. */
    private val FEATURES_SHOWN_ELSEWHERE =
        setOf(
            SmartspaceTarget.FEATURE_WEATHER,
            SmartspaceTarget.FEATURE_STEP_DATE,
            SmartspaceTarget.FEATURE_UPCOMING_ALARM,
            SmartspaceTarget.FEATURE_TIMER,
            SmartspaceTarget.FEATURE_STOPWATCH,
            SmartspaceTarget.FEATURE_CROSS_DEVICE_TIMER,
            SmartspaceTarget.FEATURE_MEDIA,
        )

    /** What a tap on a card opens. */
    class CardTap(
        val actionId: String?,
        val intent: Intent?,
        val pendingIntent: PendingIntent?,
        private val targetUser: UserHandle?,
    ) {
        /** A pending intent always opens for the user who created it. */
        val user: UserHandle?
            get() = pendingIntent?.creatorUserHandle ?: targetUser

        val packageName: String?
            get() =
                pendingIntent?.creatorPackage ?: intent?.component?.packageName ?: intent?.`package`
    }

    /**
     * Returns the targets to show as cards. Targets come ranked, and keep their order.
     *
     * @param isUserAvailable false for users whose cards must not be shown
     * @param isAppHidden whether the user hides the given app from the launcher
     */
    fun select(
        targets: List<SmartspaceTarget>,
        now: Long,
        isDeviceLocked: (UserHandle) -> Boolean,
        isUserAvailable: (UserHandle) -> Boolean,
        isAppHidden: (String, UserHandle) -> Boolean,
    ): List<SmartspaceTarget> =
        targets
            .filter { target ->
                val tap = getTap(target)
                val user = tap?.user ?: target.userHandle
                target.featureType !in FEATURES_SHOWN_ELSEWHERE &&
                    (target.remoteViews != null || hasBasicLayout(target)) &&
                    isActive(target, now) &&
                    !(target.isSensitive && isDeviceLocked(target.userHandle)) &&
                    isUserAvailable(target.userHandle) &&
                    isUserAvailable(user) &&
                    !isAppHidden(target.componentName.packageName, target.userHandle) &&
                    // The component can be a placeholder. This may only be the provider, though.
                    target.remoteViews?.`package`?.let { isAppHidden(it, target.userHandle) } !=
                        true &&
                    tap?.packageName?.let { isAppHidden(it, user) } != true
            }
            .distinctBy { it.smartspaceTargetId }
            // A provider can send one event several times, each with its own id.
            .distinctBy(::getContentKey)

    /** Returns when the result of [select] changes next without new targets, null if never. */
    fun getNextChange(targets: List<SmartspaceTarget>, now: Long): Long? =
        targets
            .flatMap { target ->
                // A target is still active in the millisecond it expires.
                val expired = target.expiryTimeMillis.takeIf { it > 0L }?.plus(1)
                listOfNotNull(target.creationTimeMillis, expired)
            }
            .filter { it > now }
            .minOrNull()

    /** Equal for cards that look the same. The content of a remote view is not known. */
    private fun getContentKey(target: SmartspaceTarget): Any =
        if (target.remoteViews != null) target.smartspaceTargetId
        else
            listOf(
                target.userHandle,
                target.featureType,
                getTitle(target)?.toString(),
                getSubtitle(target)?.toString(),
            )

    fun getTitle(target: SmartspaceTarget): CharSequence? =
        target.templateData?.primaryItem?.text?.text.orNullIfBlank()
            ?: target.headerAction?.title.orNullIfBlank()

    fun getSubtitle(target: SmartspaceTarget): CharSequence? =
        target.templateData?.subtitleItem?.text?.text.orNullIfBlank()
            ?: target.headerAction?.subtitle.orNullIfBlank()

    fun getTap(target: SmartspaceTarget): CardTap? {
        val templateData = target.templateData
        val templateTaps =
            listOfNotNull(
                    templateData?.primaryItem?.tapAction,
                    templateData?.subtitleItem?.tapAction,
                )
                .map { CardTap(it.id?.toString(), it.intent, it.pendingIntent, it.userHandle) }
        val actionTaps =
            listOfNotNull(target.baseAction, target.headerAction).map {
                CardTap(it.id, it.intent, it.pendingIntent, it.userHandle)
            }
        return (templateTaps + actionTaps).firstOrNull {
            it.intent != null || it.pendingIntent != null
        }
    }

    /** Whether the target can be drawn as an icon, a title and a subtitle. */
    private fun hasBasicLayout(target: SmartspaceTarget): Boolean =
        target.widget == null &&
            target.sliceUri == null &&
            target.templateData?.templateType != SmartspaceTarget.UI_TEMPLATE_COMBINED_CARDS &&
            getTitle(target) != null

    private fun isActive(target: SmartspaceTarget, now: Long): Boolean =
        now >= target.creationTimeMillis &&
            (target.expiryTimeMillis <= 0L || now <= target.expiryTimeMillis)

    private fun CharSequence?.orNullIfBlank(): CharSequence? = this?.takeIf { it.isNotBlank() }
}
