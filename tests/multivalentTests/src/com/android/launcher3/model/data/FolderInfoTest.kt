/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.data.FolderInfo.COLOR_COUNT
import com.android.launcher3.model.data.FolderInfo.COLOR_DEFAULT
import com.android.launcher3.model.data.FolderInfo.FLAG_MANUAL_FOLDER_NAME
import com.android.launcher3.model.data.FolderInfo.FLAG_MULTI_PAGE_ANIMATION
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

/** Tests for the color stored in [FolderInfo.options]. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class FolderInfoTest {

    private val otherFlags = FLAG_MULTI_PAGE_ANIMATION or FLAG_MANUAL_FOLDER_NAME or (1 shl 12)
    private val folder = FolderInfo().apply { options = otherFlags }

    @Test
    fun colorIndex_isDefaultWhenUnset() {
        assertThat(folder.colorIndex).isEqualTo(COLOR_DEFAULT)
    }

    @Test
    fun setColorIndex_keepsOtherFlags() {
        for (index in 0 until COLOR_COUNT) {
            folder.setColorIndex(index, null)

            assertThat(folder.colorIndex).isEqualTo(index)
            assertThat(folder.options).isEqualTo(otherFlags or (index shl 8))
        }
    }

    @Test
    fun setColorIndex_default_clearsOnlyTheColor() {
        folder.setColorIndex(COLOR_COUNT - 1, null)
        folder.setColorIndex(COLOR_DEFAULT, null)

        assertThat(folder.colorIndex).isEqualTo(COLOR_DEFAULT)
        assertThat(folder.options).isEqualTo(otherFlags)
    }

    @Test
    fun setOption_keepsColor() {
        folder.setColorIndex(5, null)
        folder.setOption(FLAG_MULTI_PAGE_ANIMATION, false, null)

        assertThat(folder.colorIndex).isEqualTo(5)
    }

    @Test
    fun colorIndex_unknownValueIsDefault() {
        folder.options = COLOR_COUNT shl 8
        assertThat(folder.colorIndex).isEqualTo(COLOR_DEFAULT)

        folder.options = 0xF shl 8
        assertThat(folder.colorIndex).isEqualTo(COLOR_DEFAULT)
    }

    @Test
    fun setColorIndex_writesOnlyChanges() {
        val writer = mock<IModelWriter>()

        folder.setColorIndex(3, writer)
        folder.setColorIndex(3, writer)

        verify(writer, times(1)).updateItemInDatabase(folder)
    }

    @Test
    fun sourceId_isOnlyThatOfAnAppListFolder() {
        for (id in listOf("auto:game", "auto:game:work", UUID.randomUUID().toString())) {
            folder.sourceId = id
            assertThat(folder.sourceId).isEqualTo(id)
        }
        for (id in listOf(null, "", "auto:", "auto::work", "user", "1-1-1-1-1", "#Intent;end")) {
            folder.sourceId = "auto:game"
            folder.sourceId = id
            assertThat(folder.sourceId).isNull()
        }
    }

    @Test
    fun sourceId_isKeptByCopies() {
        folder.sourceId = "auto:game"

        assertThat((folder.makeShallowCopy() as FolderInfo).sourceId).isEqualTo("auto:game")
        assertThat(FolderInfo().apply { copyFrom(folder) }.sourceId).isEqualTo("auto:game")
    }
}
