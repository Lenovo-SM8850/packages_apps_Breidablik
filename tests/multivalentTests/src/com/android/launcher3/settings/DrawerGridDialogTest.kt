/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.util.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.model.LayoutBackupManager
import com.android.launcher3.util.SandboxApplication
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions

@SmallTest
@RunWith(AndroidJUnit4::class)
class DrawerGridDialogTest {
    @get:Rule val context = SandboxApplication().withModelDependency()

    @Test
    fun okAndDefaultOnlySaveTheDrawer() {
        val directory = File(context.filesDir, LayoutBackupManager.DIRECTORY)
        val before = directory.list().orEmpty().toSet()
        val idp = mock<InvariantDeviceProfile>()
        idp.displayInfo = InvariantDeviceProfile.INSTANCE[context].displayInfo
        idp.numDrawerColumns = 5
        val dialog: GridSizeDialog = DrawerGridDialog()
        dialog.applySize(context, idp, Size(5, 4))
        dialog.applySize(context, idp, null)
        verify(idp).setDrawerGridSize(5, 0)
        verify(idp).setDrawerGridSize(0, 0)
        verifyNoMoreInteractions(idp)
        assertEquals(before, directory.list().orEmpty().toSet())
    }
}
