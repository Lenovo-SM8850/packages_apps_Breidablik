/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.graphics

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.AbstractDeviceProfileTest
import com.android.launcher3.LauncherPrefs
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** The picker drops the whole list unless exactly one option is the default. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class GridOptionListTest : AbstractDeviceProfileTest() {

    private data class Option(
        val name: String,
        val title: String?,
        val columns: Int,
        val rows: Int,
        val isDefault: Boolean,
    )

    @Test
    fun noChosenSize_gridInUseIsDefault() {
        initializePhone()

        val options = queryOptions()

        assertThat(options.filter { it.isDefault }.map { it.name }).containsExactly("5_by_5")
        assertThat(options.map { it.name }).doesNotContain(GridCustomizationsProxy.CUSTOM_SIZE)
    }

    @Test
    fun chosenSize_isAddedAsOnlyDefault() {
        initializePhone()
        val listed = queryOptions()
        chooseSize(6, 7)

        val options = queryOptions()

        assertThat(options.filter { it.isDefault })
            .containsExactly(Option(GridCustomizationsProxy.CUSTOM_SIZE, null, 6, 7, true))
        assertThat(options.filterNot { it.isDefault })
            .containsExactlyElementsIn(listed.map { it.copy(isDefault = false) })
    }

    @Test
    fun chosenSizeOfAnotherGrid_isOnlyDefault() {
        initializePhone()
        assertThat(queryOptions().map { it.columns to it.rows }).contains(5 to 6)
        chooseSize(5, 6)

        assertThat(queryOptions().filter { it.isDefault }.map { it.name })
            .containsExactly(GridCustomizationsProxy.CUSTOM_SIZE)
    }

    @Test
    fun sizeOfGridInUse_isNotAChosenSize() {
        initializePhone()
        chooseSize(5, 5)

        val options = queryOptions()

        assertThat(options.filter { it.isDefault }.map { it.name }).containsExactly("5_by_5")
        assertThat(options.map { it.name }).doesNotContain(GridCustomizationsProxy.CUSTOM_SIZE)
    }

    @Test
    fun tablet_exactlyOneDefault() {
        initializeVarsForTablet(
            deviceSpec = deviceSpecs["tablet"]!!,
            isLandscape = true,
            gridName = "tablet_normal",
        )
        assertThat(queryOptions().filter { it.isDefault }.map { it.name })
            .containsExactly("tablet_normal")

        // The second size is the one of another tablet grid.
        for ((columns, rows) in listOf(7 to 6, 5 to 8)) {
            chooseSize(columns, rows)
            assertThat(queryOptions().filter { it.isDefault })
                .containsExactly(
                    Option(GridCustomizationsProxy.CUSTOM_SIZE, null, columns, rows, true)
                )
        }
    }

    private fun initializePhone() =
        initializeVarsForPhone(deviceSpec = deviceSpecs["phone"]!!, gridName = "5_by_5")

    private fun chooseSize(columns: Int, rows: Int) {
        context.appComponent.launcherPrefs.putSync(
            LauncherPrefs.GRID_COLUMNS.to(columns),
            LauncherPrefs.GRID_ROWS.to(rows),
        )
        context.appComponent.idp.reset()
    }

    private fun queryOptions(): List<Option> =
        context.appComponent.gridCustomizationsProxy
            .query(Uri.parse("content://launcher/list_options"), null, null, null, null)!!
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            Option(
                                cursor.getString(cursor.getColumnIndexOrThrow("name")),
                                cursor.getString(cursor.getColumnIndexOrThrow("grid_title")),
                                cursor.getInt(cursor.getColumnIndexOrThrow("cols")),
                                cursor.getInt(cursor.getColumnIndexOrThrow("rows")),
                                // The picker reads it the same way.
                                cursor
                                    .getString(cursor.getColumnIndexOrThrow("is_default"))
                                    .toBoolean(),
                            )
                        )
                    }
                }
            }
}
