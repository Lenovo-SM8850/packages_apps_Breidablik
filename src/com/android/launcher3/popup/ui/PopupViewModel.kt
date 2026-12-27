/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.launcher3.popup.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.popup.PopupCategory
import com.android.launcher3.popup.PopupPopulator
import com.android.launcher3.popup.ui.PopupMenuItemDimens.popupMenuItemHeight
import kotlin.math.max
import kotlin.math.min

/** Represents the currently expanded section within the collapsible popup menu. */
enum class ExpandedSection {
    /** Indicates that the system shortcuts section is expanded. */
    SYSTEM,
    /** Indicates that the deep shortcuts section is expanded. */
    DEEP,
}

/**
 * ViewModel for managing the UI state and interactions of the Launcher3 popup menu.
 *
 * This class holds the [PopupUiState] which determines how the popup content is rendered and
 * manages the expansion state of the sections. It also handles the loading of deep shortcuts
 * asynchronously.
 */
class PopupViewModel {

    /** The current UI state of the popup */
    var state: PopupUiState by mutableStateOf(PopupUiState())
        private set

    /** The currently expanded section in an accordion popup menu, or null if none are expanded. */
    var expandedSection: ExpandedSection? by mutableStateOf(null)
        private set

    /** The maximum number of rows that can be displayed */
    private var maxRows = DEFAULT_MAX_ROWS

    /** The number of rows the height of the display has room for. */
    private var rowsOnScreen = 0

    /** The [LauncherPrefs] used to persist the state of the popup menu. */
    private lateinit var launcherPrefs: LauncherPrefs

    /**
     * Initializes the ViewModel with the initial set of system shortcuts and a placeholder count
     * for deep shortcuts. This method determines the initial [PopupUiState].
     *
     * @param systemShortcuts The list of available system shortcuts.
     * @param deepShortcutCount The initial count of deep shortcuts. Actual deep shortcuts are
     *   loaded asynchronously later.
     * @param availableHeightDp The available height of the display in dp.
     * @param launcherPrefs The [LauncherPrefs] to use for persisting UI state.
     */
    fun init(
        systemShortcuts: List<PopupItem>,
        deepShortcutCount: Int,
        availableHeightDp: Float,
        launcherPrefs: LauncherPrefs,
    ) {
        this.launcherPrefs = launcherPrefs
        rowsOnScreen = (availableHeightDp / popupMenuItemHeight.value).toInt()
        maxRows = min(DEFAULT_MAX_ROWS, rowsOnScreen)
        updateState(systemShortcuts, deepShortcutCount)
    }

    /**
     * Updates the [PopupUiState] based on the number of deep shortcuts.
     *
     * This method determines whether the popup should display only a list, an accordion, and if we
     * should show compact system shortcuts.
     *
     * @param systemShortcuts The list of available system shortcuts.
     * @param deepShortcutCount The number of deep shortcuts to consider for the current state.
     */
    private fun updateState(systemShortcuts: List<PopupItem>, deepShortcutCount: Int) {
        val numDeep = min(deepShortcutCount, PopupPopulator.MAX_SHORTCUTS)
        val deepPlaceholder = List(numDeep) { null }
        expandedSection = null

        // Scenario where we don't surpass the max amount of rows with the items we have.
        if (systemShortcuts.size + numDeep <= maxRows) {
            state =
                PopupUiState(
                    standardSystemShortcuts = systemShortcuts,
                    deepShortcuts = deepPlaceholder,
                )
            return
        }

        val maxStandardItemsAccordion = maxRows - 1

        // Here we determine if we should show the accordion, which should only show up if
        // there are at least DEEP_SHORTCUTS_ACCORDION_THRESHOLD deep shortcuts. We also determine
        // which system shortcuts should be compact: the ones of the state of the app, and of the
        // others the last ones, as few as possible.
        val isAccordion = numDeep >= DEEP_SHORTCUTS_ACCORDION_THRESHOLD

        val compactIndices =
            if (systemShortcuts.size <= maxStandardItemsAccordion) {
                emptyList()
            } else {
                val (appState, others) =
                    systemShortcuts.indices
                        .filter { systemShortcuts[it].category == PopupCategory.SYSTEM_SHORTCUT }
                        .partition { systemShortcuts[it].isAppState }
                // The rows next to the compact ones and the button or list of deep shortcuts.
                val otherRows = if (isAccordion) 2 else 1 + numDeep
                val standardCount = systemShortcuts.size - appState.size
                // Rather a longer menu than more icons than fit side by side, if there is room.
                val numWanted =
                    min(
                        standardCount - (maxRows - otherRows),
                        max(0, MAX_COMPACT_ITEMS - appState.size),
                    )
                val numNeeded =
                    standardCount - (max(maxRows, rowsOnScreen - SCREEN_EDGE_ROWS) - otherRows)
                appState +
                    others.takeLast(max(numWanted, numNeeded).coerceIn(0, others.size))
            }
        val compactSystemShortcuts = compactIndices.map { systemShortcuts[it] }
        val standardSystemShortcuts =
            systemShortcuts.filterIndexed { index, _ -> index !in compactIndices }

        if (isAccordion) {
            expandedSection = launcherPrefs.get(LauncherPrefs.EXPANDED_POPUP_MENU_SECTION)
        }

        state =
            PopupUiState(
                compactSystemShortcuts = compactSystemShortcuts,
                standardSystemShortcuts = standardSystemShortcuts,
                deepShortcuts = deepPlaceholder,
                mainSegmentsStyle =
                    if (isAccordion) MainSegmentsStyle.ACCORDION else MainSegmentsStyle.LIST,
            )
    }

    /**
     * Called when the actual deep shortcuts have been loaded asynchronously. This updates the
     * [PopupUiState] with the concrete deep shortcut items.
     *
     * @param deepShortcuts The list of loaded [ItemInfoWithIcon] for deep shortcuts.
     */
    fun onDeepShortcutsLoaded(deepShortcuts: List<ItemInfoWithIcon>) {
        state = state.copy(deepShortcuts = deepShortcuts)
    }

    /**
     * Expands a specific section (System or Deep Shortcuts). This method only has an effect if the
     * current [PopupUiState.mainSegmentsStyle] is ACCORDION and if the [sectionToExpand] is not
     * already expanded.
     *
     * @param sectionToExpand The section to expand.
     */
    fun expandSection(sectionToExpand: ExpandedSection) {
        if (
            state.mainSegmentsStyle == MainSegmentsStyle.ACCORDION &&
                expandedSection != sectionToExpand
        ) {
            expandedSection = sectionToExpand
            launcherPrefs.putSync(LauncherPrefs.EXPANDED_POPUP_MENU_SECTION.to(sectionToExpand))
        }
    }

    companion object {
        /** The default maximum number of rows that can be displayed */
        private const val DEFAULT_MAX_ROWS = 7

        /** The number of compact items that fit side by side at their full size. */
        private const val MAX_COMPACT_ITEMS = 4

        /** The rows to leave free on the screen by a menu of more than the default number. */
        private const val SCREEN_EDGE_ROWS = 2

        /** The minimum number of deep shortcuts that can trigger the accordion layout. */
        private const val DEEP_SHORTCUTS_ACCORDION_THRESHOLD = 2
    }
}
