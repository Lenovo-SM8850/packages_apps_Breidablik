/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.celllayout.CellPosMapper.TwoPanelCellPosMapper
import com.android.launcher3.model.AbstractWorkspaceModelTest
import com.android.launcher3.model.HomePages
import com.android.launcher3.pageindicators.PageIndicatorDots
import com.android.launcher3.util.IntArray
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.ModelTestExtensions.setModelLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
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
    fun emptyMainIsIncludedBeforeChoosingTheSynchronousPage() {
        setTwoPanels(false)
        val db = model.modelDbController.openStoreName
        assertThat(pages.restore("""{"$db":{"main":0,"order":[2,1,0]}}""")).isTrue()
        val ids = callbacks.orderedScreenIds(IntArray.wrap(1, 2))
        assertThat(ids.toList()).containsExactly(2, 1, 0).inOrder()
        assertThat(callbacks.getPagesToBindSynchronously(ids)).isEqualTo(IntSet.wrap(0))
    }

    @Test
    fun pairsFollowTheFirstListedHalfAndSupplyMissingPanels() {
        setTwoPanels(true)
        doReturn(2).whenever(workspace).panelCount
        doReturn(mock<PageIndicatorDots>()).whenever(workspace).pageIndicator
        val db = model.modelDbController.openStoreName
        assertThat(pages.restore("""{"$db":{"order":[5,1,2,4,0]}}""")).isTrue()
        val ids = callbacks.orderedScreenIds(IntArray.wrap(2, 5))
        assertThat(ids.toList()).containsExactly(5, 0, 2).inOrder()
        callbacks.bindScreens(ids, IntSet())
        inOrder(workspace).apply {
            verify(workspace).insertNewWorkspaceScreen(4)
            verify(workspace).insertNewWorkspaceScreen(5)
            verify(workspace).bindAndInitFirstWorkspaceScreen()
            verify(workspace).insertNewWorkspaceScreen(1)
            verify(workspace).insertNewWorkspaceScreen(2)
            verify(workspace).insertNewWorkspaceScreen(3)
        }
        assertThat(pages.kept().isEmpty).isTrue()
    }

    @Test
    fun mergedRestoredPageWithOnlyOddRowsUsesTheEvenView() {
        setTwoPanels(true)
        val mapper = TwoPanelCellPosMapper(5)
        doReturn(mapper).whenever(launcher).cellPosMapper
        doReturn(mapper).whenever(workspace).cellPosMapper
        doReturn(1).whenever(workspace).panelCount
        doReturn(mock<PageIndicatorDots>()).whenever(workspace).pageIndicator
        whenever(workspace.getScreenPair(4)).thenCallRealMethod()
        whenever(workspace.getPageIndexForModelScreenId(5)).thenCallRealMethod()
        doReturn(1).whenever(workspace).getPageIndexForScreenId(4)
        callbacks.pagesToBindSynchronously = IntSet.wrap(4)
        val ids = callbacks.orderedScreenIds(IntArray.wrap(5))
        val bound = callbacks.getPagesToBindSynchronously(ids)
        assertThat(bound).isEqualTo(IntSet.wrap(5))
        callbacks.bindScreens(ids, bound)
        verify(workspace).insertNewWorkspaceScreen(4)
        verify(workspace, never()).insertNewWorkspaceScreen(5)
        verify(workspace).setCurrentPage(1, 1)

        callbacks.pagesToBindSynchronously = IntSet()
        assertThat(callbacks.getPagesToBindSynchronously(IntArray.wrap(0, 4)))
            .isEqualTo(IntSet.wrap(4))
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
