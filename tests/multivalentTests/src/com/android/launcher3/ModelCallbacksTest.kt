/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.model.AbstractWorkspaceModelTest
import com.android.launcher3.model.HomePages
import com.android.launcher3.util.IntArray
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.ModelTestExtensions.setModelLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class ModelCallbacksTest : AbstractWorkspaceModelTest() {

    private val launcher: Launcher = mock()
    private val workspace: Workspace<*> = mock()
    private lateinit var callbacks: ModelCallbacks
    private lateinit var pages: HomePages

    @Before
    override fun setup() {
        super.setup()
        mTargetContext.setModelLayout(mLayoutBuilder)
        doReturn(mTargetContext).whenever(launcher).applicationContext
        doReturn(model).whenever(launcher).model
        doReturn(workspace).whenever(launcher).workspace
        doReturn(HomePageActions(launcher)).whenever(launcher).homePageActions
        whenever(workspace.getScreenPair(5)).thenCallRealMethod()
        pages = HomePages(mTargetContext)
        pages.setMain(5)
        callbacks = ModelCallbacks(launcher)
    }

    private fun setTwoPanels(enabled: Boolean) {
        val profile: DeviceProfile = mock()
        val properties = mIdp.supportedProfiles.first().deviceProperties
        doReturn(properties.copy(isTwoPanels = enabled)).whenever(profile).deviceProperties
        doReturn(profile).whenever(launcher).deviceProfile
    }

    @Test
    fun freshBindUsesMainButSavedPageTakesPriority() {
        setTwoPanels(false)
        val ids = IntArray.wrap(0, 2, 5)
        assertThat(callbacks.getPagesToBindSynchronously(ids)).isEqualTo(IntSet.wrap(5))
        callbacks.pagesToBindSynchronously = IntSet.wrap(2)
        assertThat(callbacks.getPagesToBindSynchronously(ids)).isEqualTo(IntSet.wrap(2))
    }

    @Test
    fun missingMainLeavesDefaultAndKeepsTheMark() {
        setTwoPanels(true)
        val bound = callbacks.getPagesToBindSynchronously(IntArray.wrap(0, 4))
        assertThat(bound.isEmpty).isTrue()
        assertThat(pages.main()).isEqualTo(5)
    }

    @Test
    fun freshBindStartsOnLeftEvenWhenOnlyRightHasRows() {
        setTwoPanels(true)
        val bound = callbacks.getPagesToBindSynchronously(IntArray.wrap(0, 5))
        assertThat(bound).isEqualTo(IntSet.wrap(4, 5))
        assertThat(bound.first()).isEqualTo(4)
    }
}
