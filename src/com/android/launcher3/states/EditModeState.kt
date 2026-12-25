/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.launcher3.states

import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherUiState
import com.android.launcher3.R
import com.android.launcher3.homeedit.HomeEditController
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.views.ActivityContext

/** Shared by home page editing and legacy multi-select. */
class EditModeState(id: Int) : LauncherState(id, StatsLogManager.LAUNCHER_STATE_HOME, STATE_FLAGS) {

    companion object {
        const val DEPTH_15_PERCENT = 0.15f

        private val STATE_FLAGS = FLAG_MULTI_PAGE or FLAG_WORKSPACE_HAS_BACKGROUNDS
    }

    override fun getTransitionDuration(context: ActivityContext, isToState: Boolean) =
        if (context !is Launcher || !context.homeEditController.isActive) 150
        else if (isToState) 350 else 300

    override fun getTitle() = R.string.edit_home_screen

    override fun getVisibleElements(launcherUiState: LauncherUiState) =
        if (HomeEditController.isEditing(launcherUiState)) WORKSPACE_PAGE_INDICATOR
        else super.getVisibleElements(launcherUiState)

    override fun getDepthUnchecked(context: ActivityContext): Float {
        return DEPTH_15_PERCENT
    }

    override fun getWorkspaceScaleAndTranslation(launcher: Launcher): ScaleAndTranslation {
        val edit = launcher.homeEditController
        if (!edit.isActive) {
            val scale = launcher.deviceProfile.getWorkspaceSpringLoadScale(launcher)
            return ScaleAndTranslation(scale, 0f, 0f)
        }
        val layout = edit.layout
        return ScaleAndTranslation(layout.scale, layout.translationX, layout.translationY)
    }

    override fun getHotseatScaleAndTranslation(launcher: Launcher): ScaleAndTranslation {
        val edit = launcher.homeEditController
        if (!edit.isActive) return getWorkspaceScaleAndTranslation(launcher)
        return ScaleAndTranslation(1f, 0f, edit.dotsTranslationY())
    }

    override fun getWorkspaceBackgroundAlpha(launcher: Launcher): Float {
        return 0.2f
    }

    override fun onBackStarted(launcher: Launcher) {
        when (launcher.homeEditController.mode) {
            Mode.NONE -> super.onBackStarted(launcher)
            Mode.PAGES -> launcher.stateManager.onBackStarted(NORMAL)
            Mode.SELECTING -> Unit
        }
    }

    override fun onBackProgressed(launcher: Launcher, backProgress: Float) {
        when (launcher.homeEditController.mode) {
            Mode.NONE -> super.onBackProgressed(launcher, backProgress)
            Mode.PAGES -> launcher.stateManager.onBackProgressed(NORMAL, backProgress)
            Mode.SELECTING -> Unit
        }
    }

    override fun onBackCancelled(launcher: Launcher) {
        when (launcher.homeEditController.mode) {
            Mode.NONE -> super.onBackCancelled(launcher)
            Mode.PAGES -> launcher.stateManager.onBackCancelled(NORMAL)
            Mode.SELECTING -> Unit
        }
    }

    override fun onBackInvoked(launcher: Launcher) {
        val edit = launcher.homeEditController
        if (edit.isActive) edit.onBackInvoked() else launcher.workspaceSelection.close()
    }
}
