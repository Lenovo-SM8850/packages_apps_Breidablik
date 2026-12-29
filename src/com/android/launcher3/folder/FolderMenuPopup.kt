/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.folder

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.util.Pair
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.R
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.popup.ArrowPopup
import com.android.launcher3.settings.SettingsActivity
import com.android.launcher3.settings.SettingsIcons
import com.android.launcher3.shortcuts.DeepShortcutView
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.BaseDragLayer
import com.android.launcher3.views.Dialog

/** Popup of the open [folder] at the menu button next to its name. [Folder] closes it. */
abstract class FolderPopup(context: Context, protected val folder: Folder) :
    ArrowPopup<ActivityContext>(context) {

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = BaseDragLayer.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
    }

    /** Name of the popup for screen readers. */
    @get:StringRes protected abstract val titleResId: Int

    override fun getTargetObjectLocation(outPos: Rect) {
        popupContainer.getDescendantRectRelativeToSelf(folder.menuButton, outPos)
    }

    override fun shouldAddArrow(): Boolean = false

    override fun requestFocusOnOpened(): Boolean = true

    // PopupContainer.getOpen() expects every TYPE_ACTION_POPUP to be a PopupContainer.
    override fun isOfType(type: Int): Boolean = (type and TYPE_OPTIONS_POPUP) != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action != MotionEvent.ACTION_DOWN || popupContainer.isEventOverView(this, ev)) {
            return false
        }
        close(true)
        return true
    }

    override fun getAccessibilityTarget(): Pair<View, String> =
        Pair.create(this, context.getString(titleResId))
}

/** The menu of an open folder. */
@SuppressLint("ViewConstructor")
class FolderMenuPopup(context: Context, folder: Folder) : FolderPopup(context, folder) {

    override val titleResId: Int
        get() = R.string.widget_picker_widget_options_button_description

    private val entries: ViewGroup = inflateAndAdd(R.layout.system_shortcut_rows_container, this)

    init {
        (mActivityContext as? Launcher)
            ?.takeIf { FolderAppsSheet.canEdit(folder.info) }
            ?.let { launcher ->
                addEntry(R.drawable.ic_apps, R.string.folder_add_apps) {
                    val info = folder.info
                    AbstractFloatingView.closeAllOpenViews(launcher)
                    FolderAppsSheet.show(launcher, info)
                }
            }
        if (FolderColors.canEdit(folder.info)) {
            // The window of the taskbar, which has the dock folders, cannot show dialogs.
            if (mActivityContext.asContext() is Activity || folder.info is DrawerFolderInfo) {
                addEntry(
                    R.drawable.ic_home_screen_files_context_menu_rename,
                    R.string.rename_app_label,
                ) {
                    Dialog(mActivityContext, FolderRenameDialogViewModel(mActivityContext, folder))
                        .show()
                }
            }
            addEntry(R.drawable.ic_palette, R.string.folder_appearance) {
                folder.showPopup(FolderAppearancePopup(context, folder))
            }
        }
        addEntry(R.drawable.ic_setting, R.string.folder_settings) { openSettings() }
    }

    private fun addEntry(@DrawableRes icon: Int, @StringRes label: Int, action: () -> Unit) {
        val view: DeepShortcutView = inflateAndAdd(R.layout.system_shortcut, entries)
        view.iconView.setBackgroundResource(icon)
        view.bubbleText.setText(label)
        view.setOnClickListener {
            if (!isOpen) return@setOnClickListener
            // First, as the end of the opening animation takes the focus.
            close(true)
            if (label != R.string.folder_settings && !FolderColors.canEdit(folder.info)) {
                LockedDragNotice.show(mActivityContext)
                return@setOnClickListener
            }
            action()
        }
    }

    private fun openSettings() {
        // The windows of the taskbar would stay above the page.
        if (mActivityContext.asContext() !is Activity) {
            AbstractFloatingView.closeAllOpenViews(mActivityContext)
        }
        context.startActivity(
            Intent(context, SettingsIcons::class.java)
                .putExtra(
                    SettingsActivity.EXTRA_FRAGMENT_HIGHLIGHT_KEY,
                    ThemeManager.PREF_FOLDER_FOLLOWS_ICON_SHAPE.sharedPrefKey,
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    override fun getAccessibilityInitialFocusView(): View = entries.getChildAt(0)
}
