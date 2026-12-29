/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.app.prediction.AppTargetEvent
import android.content.ComponentName
import android.content.pm.PackageInstaller.SessionInfo
import android.os.Process.myUserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.model.PredictionHelper.BUNDLE_KEY_ADDED_APP_WIDGETS
import com.android.launcher3.model.PredictionHelper.BUNDLE_KEY_PIN_EVENTS
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.LauncherLayoutBuilder
import com.android.launcher3.util.LayoutImportExportHelper
import com.android.launcher3.util.ModelTestExtensions.initItems
import com.android.launcher3.util.PackageManagerHelper
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.SandboxApplication
import com.android.quickstep.logging.StatsLogCompatManager
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class WidgetStackReportingTest {
    @get:Rule val context = SandboxApplication().withModelDependency()

    private val model = BgDataModel(mock(), { mock() }, mock(), mock())

    private fun widget(row: Int, page: Int, parent: Int = CONTAINER_DESKTOP) =
        LauncherAppWidgetInfo(row, ComponentName("pkg$row", "Provider$row")).apply {
            id = row
            container = parent
            screenId = page
            cellX = 1
            cellY = 2
            spanX = 3
            spanY = 2
        }

    private val first = widget(3, 7)
    private val other = widget(1, 0)
    private val member =
        widget(4, 0, first.id).apply {
            cellX = 8
            cellY = 9
            spanX = 1
            spanY = 1
        }
    private val otherMember = widget(2, 7, other.id)

    private fun broadcast(vararg pending: String): FirstScreenBroadcastModel {
        val pm = mock<PackageManagerHelper>()
        whenever(pm.getAppInstallerPackage(any())).thenReturn("store")
        val sessions =
            pending.associate { pkg ->
                PackageUserKey(pkg, myUserHandle()) to
                    SessionInfo().apply {
                        installerPackageName = "store"
                        appPackageName = pkg
                        userId = myUserHandle().identifier
                    }
            }
        val items = model.itemsIdMap
        val firstItems =
            items.stream().filter(ModelUtils.currentScreenContentFilter(IntSet.wrap(7))).toList()
        val widgets = FirstScreenBroadcastHelper.widgetsForBroadcast(items)
        return FirstScreenBroadcastHelper(pm)
            .createModelsForFirstScreenBroadcast(firstItems, sessions, widgets, true)
            .single()
    }

    @Test
    fun installedMembersFollowAnchorPage() {
        model.initItems(first, member, other, otherMember)
        assertThat(broadcast().installedWidgets)
            .containsExactly("pkg3", "pkg4", "pkg1", "pkg2")
            .inOrder()
        assertThat(member.screenId).isEqualTo(0)
        assertThat(member.container).isEqualTo(first.id)
    }

    @Test
    fun pendingMembersOnlyOnFirstPage() {
        model.initItems(first, member, other, otherMember)
        val result = broadcast("pkg4", "pkg2")
        assertThat(result.pendingWidgetItems).containsExactly("pkg4")
        assertThat(result.installedWidgets).containsExactly("pkg3", "pkg1").inOrder()
    }

    @Test
    fun ordinaryWidgetsKeepFirstPagePriorityAndCutoff() {
        model.initItems(*(1..72).map { widget(it, if (it == 72) 7 else 0) }.toTypedArray())
        val result = broadcast()
        assertThat(result.getTotalItemCount()).isEqualTo(70)
        assertThat(result.installedWorkspaceItems).containsExactly("pkg72")
        assertThat(result.installedWidgets)
            .containsExactlyElementsIn(listOf("pkg72") + (1..68).map { "pkg$it" })
            .inOrder()
    }

    @Test
    fun widgetOnTheFirstAndAnotherPageKeepsItsPriority() {
        val again = LauncherAppWidgetInfo(9, first.providerName)
        again.id = 9
        again.container = CONTAINER_DESKTOP
        again.screenId = 1
        model.initItems(first, other, again)
        assertThat(broadcast().installedWidgets).containsExactly("pkg3", "pkg1").inOrder()
    }

    @Test
    fun ordinaryWidgetKeepsItsOwnLocationAndSnapshot() {
        model.initItems(first)
        val items = model.itemsIdMap.copy()
        val event =
            PredictionHelper.getBundleForWidgetPredictions(context, model)
                .getParcelableArrayList<AppTargetEvent>(BUNDLE_KEY_ADDED_APP_WIDGETS)!!
                .single()
        assertThat(event.launchLocation).isEqualTo("workspace/7/[1,2]/[3,2]")
        val parent = QuickstepModelDelegate.getContainer(first, items)
        assertThat(StatsLogCompatManager.buildItemProto(first, parent, context, items))
            .isEqualTo(first.buildProto(context))
    }

    @Test
    fun predictorsUseMemberProviderAtAnchorLocationOnlyForWidgets() {
        model.initItems(first, member, other, otherMember, widget(5, 2, CONTAINER_HOTSEAT))
        val events =
            PredictionHelper.getBundleForWidgetPredictions(context, model)
                .getParcelableArrayList<AppTargetEvent>(BUNDLE_KEY_ADDED_APP_WIDGETS)!!
        assertThat(events.associate { it.target!!.className to it.launchLocation })
            .containsExactly(
                "Provider1",
                "workspace/0/[1,2]/[3,2]",
                "Provider2",
                "workspace/0/[1,2]/[3,2]",
                "Provider3",
                "workspace/7/[1,2]/[3,2]",
                "Provider4",
                "workspace/7/[1,2]/[3,2]",
            )
        val dock =
            PredictionHelper.getBundleForHotseatPredictions(context, model)
                .getParcelableArrayList<AppTargetEvent>(BUNDLE_KEY_PIN_EVENTS)!!
        assertThat(dock.map { it.target!!.packageName }).containsExactly("pkg1", "pkg5")
        assertThat(member.cellX).isEqualTo(8)
        assertThat(member.spanX).isEqualTo(1)
    }

    @Test
    fun previewScreenFilterOnlyInflatesAnchor() {
        model.initItems(first, member, other, otherMember)
        val visible = ModelUtils.currentScreenContentFilter(IntSet.wrap(7))
        assertThat(model.itemsIdMap.filter { visible.test(it) }).containsExactly(first)
    }

    @Test
    fun xmlExportsOnlyAnchor() {
        model.initItems(first, member)
        val launcherModel = mock<LauncherModel>()
        val idp =
            mock<InvariantDeviceProfile>().apply {
                numRows = 5
                numColumns = 4
            }
        val helper = LayoutImportExportHelper(context, launcherModel, idp, mock(), mock(), mock())
        val export = helper.exportModelDbAsXmlFuture()
        val task = argumentCaptor<LauncherModel.ModelUpdateTask>()
        verify(launcherModel).enqueueModelUpdateTask(task.capture())
        task.firstValue.execute(mock(), model, mock())
        val expected = LauncherLayoutBuilder(5, 4)
        expected.atWorkspace(1, 2, 7).putWidget("pkg3", "Provider3", 3, 2)
        assertThat(export.getNow(null)).isEqualTo(expected.build())
    }

    @Test
    fun snapshotUsesMemberComponentAndAnchorGeometry() {
        model.initItems(first, member, other, otherMember)
        val items = model.itemsIdMap.copy()
        for (row in listOf(first, member, otherMember)) {
            val place = if (row === otherMember) other else first
            val parent = QuickstepModelDelegate.getContainer(row, items)
            val proto = StatsLogCompatManager.buildItemProto(row, parent, context, items)
            assertThat(proto.widget.componentName)
                .isEqualTo(row.providerName.flattenToShortString())
            assertThat(proto.containerInfo).isEqualTo(place.containerInfo)
            assertThat(proto.widget.spanX).isEqualTo(place.spanX)
            assertThat(proto.widget.spanY).isEqualTo(place.spanY)
        }
        assertThat(member.cellY).isEqualTo(9)
        assertThat(member.spanY).isEqualTo(1)
    }
}
