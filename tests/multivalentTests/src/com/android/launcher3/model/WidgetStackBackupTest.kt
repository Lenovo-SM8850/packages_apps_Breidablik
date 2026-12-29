/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.appwidget.AppWidgetHost
import android.content.ComponentName
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.launcher3.LauncherApplication
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.allapps.folders.UserType
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.model.LayoutBackupFile.FREE_STORE
import com.android.launcher3.model.LayoutBackupFile.GRID_STORE
import com.android.launcher3.model.LayoutBackupFile.SETTINGS
import com.android.launcher3.model.StackTestStore.FIVE_ANCHOR
import com.android.launcher3.model.StackTestStore.FIVE_EARLY_MEMBER
import com.android.launcher3.model.StackTestStore.FIVE_MEMBER_A
import com.android.launcher3.model.StackTestStore.FIVE_MEMBER_B
import com.android.launcher3.model.StackTestStore.FIVE_PENDING_MEMBER
import com.android.launcher3.model.StackTestStore.HIDDEN_ANCHOR_MEMBER
import com.android.launcher3.model.StackTestStore.TWO_ANCHOR
import com.android.launcher3.model.StackTestStore.TWO_MEMBER
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.provider.LegacyRestoreDbTaskWriteDao
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.widget.WidgetInflater
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.*

@RunWith(AndroidJUnit4::class)
class WidgetStackBackupTest {
    @get:Rule val temp = TemporaryFolder()
    private val provider = ComponentName("pkg", "Widget")
    private val members =
        listOf(FIVE_MEMBER_A, FIVE_MEMBER_B, FIVE_PENDING_MEMBER, FIVE_EARLY_MEMBER)

    private fun store(free: Boolean = false): File {
        val file = temp.newFile(if (free) FREE_STORE else GRID_STORE)
        edit(file) {
            version = DatabaseHelper.SCHEMA_VERSION
            addTableToDb(this, 10, false)
            StackTestStore.write(this, free, 10, provider) { ComponentName("pkg", "App$it") }
        }
        return file
    }

    private fun <T> edit(file: File, action: SQLiteDatabase.() -> T) =
        SQLiteDatabase.openOrCreateDatabase(file, null).use(action)

    private fun SQLiteDatabase.groups() =
        WidgetStackRows.read(SQLiteTable(this, TABLE_NAME)).members

    private fun SQLiteDatabase.value(id: Int, column: String) =
        DatabaseUtils.longForQuery(this, "SELECT $column FROM $TABLE_NAME WHERE $_ID=$id", null)
            .toInt()

    private fun SQLiteDatabase.rows() =
        rawQuery("SELECT * FROM $TABLE_NAME ORDER BY $_ID", null).use { c ->
            buildList { while (c.moveToNext()) add(List(c.columnCount) { c.getString(it) }) }
        }

    private fun lookup(missing: String? = null, bound: Boolean = true) =
        object : WidgetLookup {
            override fun isBound(id: Int, provider: ComponentName, serial: Long) = bound

            override fun hasSetup(provider: ComponentName, serial: Long) = false

            override fun isMissing(provider: ComponentName, serial: Long) =
                provider.packageName == missing && serial == 42L
        }

    private fun manifest() =
        LayoutManifest(
            "stack",
            1,
            BackupKind.MANUAL,
            DatabaseHelper.SCHEMA_VERSION,
            mapOf(
                LauncherPrefs.WORKSPACE_SIZE.sharedPrefKey to "5,5",
                LauncherPrefs.DB_FILE.sharedPrefKey to LauncherFiles.LAUNCHER_DB,
            ),
            listOf(BackupUser(10, 0, UserType.MAIN)),
            JSONObject(),
            "content",
            0,
        )

    private fun archive(): ByteArray {
        temp.root.resolve(SETTINGS).writeText("{}")
        return ByteArrayOutputStream()
            .also { LayoutBackupFile.write(temp.root, manifest(), it) }
            .toByteArray()
    }

    private fun entries(bytes: ByteArray) =
        ZipInputStream(bytes.inputStream()).use { zip ->
            buildMap { while (true) put((zip.nextEntry ?: break).name, zip.readBytes()) }
        }

    @Test
    fun bothLayoutsRoundTripWithAllMembersAndPlacement() {
        val stores = listOf(store(), store(true))
        val bytes = archive()
        val json = JSONObject(entries(bytes).getValue("manifest.json").decodeToString())
        assertThat(json.getInt("format")).isEqualTo(3)
        assertThat(json.getJSONArray("widgets").length()).isEqualTo(20)
        val target = temp.newFolder()
        LayoutBackupFile.read(bytes.inputStream(), target)
        for (source in stores) {
            val copy = target.resolve(source.name)
            assertThat(copy.readBytes()).isEqualTo(source.readBytes())
            StoreFile.convert(copy, mapOf(10L to 42L), 42, lookup())
            edit(source) { execSQL("UPDATE favorites SET profileId=42") }
            assertThat(edit(copy) { rows() }).isEqualTo(edit(source) { rows() })
            assertThat(edit(copy) { groups()[FIVE_ANCHOR] }).isEqualTo(members)
        }
    }

    @Test
    fun filtersPromoteOnlySurvivorsAndPreservePlainWidget() {
        val file = store(true)
        val removed =
            StoreFile.remove(file) {
                it.packageName == StackTestStore.HIDDEN_PACKAGE ||
                    it.id in setOf(FIVE_ANCHOR, FIVE_MEMBER_A, TWO_MEMBER)
            }
        assertThat(removed).isEqualTo(4)
        edit(file) {
            assertThat(groups()).containsExactly(FIVE_MEMBER_B, members.drop(2))
            assertThat(value(FIVE_MEMBER_B, FREEX)).isEqualTo(1)
            assertThat(value(FIVE_MEMBER_B, FREEY)).isEqualTo(301)
            assertThat(value(TWO_ANCHOR, CONTAINER)).isEqualTo(CONTAINER_DESKTOP)
            assertThat(value(HIDDEN_ANCHOR_MEMBER, CONTAINER)).isEqualTo(CONTAINER_DESKTOP)
            assertThat(value(HIDDEN_ANCHOR_MEMBER, SPANY)).isEqualTo(1)
            assertThat(value(HIDDEN_ANCHOR_MEMBER, FREEX)).isEqualTo(201)
        }
    }

    @Test
    fun missingProfileAndProviderAreFilteredBeforeWidgetReset() {
        val file = store()
        edit(file) {
            execSQL("UPDATE favorites SET profileId=99 WHERE _id IN ($TWO_ANCHOR,$TWO_MEMBER)")
            execSQL(
                "UPDATE favorites SET appWidgetProvider='gone/W' WHERE _id IN ($FIVE_ANCHOR,$FIVE_MEMBER_A)"
            )
        }
        val changes = StoreFile.convert(file, mapOf(10L to 42L), 42, lookup("gone", false))
        assertThat(changes.itemsLeftOut).isEqualTo(4)
        assertThat(changes.widgetsToBind).isEqualTo(6)
        edit(file) {
            assertThat(groups()[FIVE_MEMBER_B]).isEqualTo(members.drop(2))
            assertThat(value(FIVE_MEMBER_B, CELLY)).isEqualTo(3)
            for (id in members.drop(1)) {
                assertThat(value(id, APPWIDGET_ID)).isEqualTo(LauncherAppWidgetInfo.NO_ID)
                assertThat(value(id, RESTORED) and LauncherAppWidgetInfo.FLAG_ID_NOT_VALID)
                    .isNotEqualTo(0)
            }
        }
    }

    @Test
    fun invalidParentCycleAndProfileFailBeforeChangingAnyRow() {
        val file = store()
        for (change in listOf("container=50", "container=$TWO_MEMBER", "profileId=99")) {
            val before =
                edit(file) {
                    execSQL("UPDATE favorites SET $change WHERE _id=$TWO_MEMBER")
                    rows()
                }
            assertThrows(BackupException::class.java) { StoreFile.validate(file, 3) }
            val error =
                assertThrows(BackupException::class.java) {
                    StoreFile.convert(file, mapOf(10L to 42L), 42, lookup())
                }
            assertThat(error.error).isEqualTo(BackupError.DAMAGED)
            assertThat(edit(file) { rows() }).isEqualTo(before)
            edit(file) {
                execSQL(
                    "UPDATE favorites SET container=$TWO_ANCHOR,profileId=10 WHERE _id=$TWO_MEMBER"
                )
            }
        }
    }

    @Test
    fun tiedAndExcessMembersSurviveInRowIdOrder() {
        val file = store()
        edit(file) { execSQL("UPDATE favorites SET container=$FIVE_ANCHOR WHERE _id=$TWO_MEMBER") }
        StoreFile.convert(file, mapOf(10L to 42L), 42, lookup())
        assertThat(edit(file) { groups()[FIVE_ANCHOR] }).isEqualTo(listOf(TWO_MEMBER) + members)
    }

    private fun putWidgetInFolder(file: File) {
        edit(file) {
            execSQL(
                """UPDATE $TABLE_NAME
                   SET $CONTAINER=${StackTestStore.FOLDER},$APPWIDGET_PROVIDER=NULL
                   WHERE $_ID=${StackTestStore.PLAIN_WIDGET}"""
            )
        }
        StoreFile.validate(file, format = null)
    }

    @Test
    fun stackInEitherStoreFiltersInvalidLinksInBothCopies() {
        val grid = store()
        val free = store(true)
        StoreFile.remove(grid) { it.id in StackTestStore.MEMBERS }
        for (file in listOf(grid, free)) {
            putWidgetInFolder(file)
            assertThrows(BackupException::class.java) { StoreFile.validate(file, 3) }
        }
        for (format in 1..2) {
            assertThrows(BackupException::class.java) { StoreFile.validate(free, format) }
        }
        val target = temp.newFolder()
        val bytes = archive()
        val saved = LayoutBackupFile.read(bytes.inputStream(), target)
        assertThat(saved.leftOut).isEqualTo(2)
        for (file in listOf(grid, free)) {
            val copy = target.resolve(file.name)
            StoreFile.convert(copy, mapOf(10L to 42L), 42, lookup())
            edit(copy) {
                assertThat(value(StackTestStore.FOLDER, ITEM_TYPE)).isEqualTo(ITEM_TYPE_FOLDER)
                assertThat(
                        DatabaseUtils.queryNumEntries(
                            this,
                            TABLE_NAME,
                            "$_ID=${StackTestStore.PLAIN_WIDGET}",
                        )
                    )
                    .isEqualTo(0)
                if (file == free) assertThat(groups()[FIVE_ANCHOR]).isEqualTo(members)
            }
        }
    }

    @Test
    fun legacyStoresWithWidgetsInFoldersCanBeReadAndConverted() {
        val stores = listOf(store(), store(true))
        for (file in stores) {
            StoreFile.remove(file) { it.id in StackTestStore.MEMBERS }
            putWidgetInFolder(file)
        }
        val original = stores.associateWith { it.readBytes() }
        val entries = entries(archive())
        // Photos are optional in format 2. Use identical store bytes in both formats.
        for (format in 1..2) {
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                for ((name, data) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    if (name == "manifest.json") {
                        val json = JSONObject(data.decodeToString()).put("format", format)
                        zip.write(json.toString().toByteArray())
                    } else zip.write(data)
                    zip.closeEntry()
                }
            }
            val target = temp.newFolder()
            LayoutBackupFile.read(bytes.toByteArray().inputStream(), target)
            for (store in stores) {
                val copy = target.resolve(store.name)
                assertThat(copy.readBytes()).isEqualTo(original.getValue(store))
                StoreFile.convert(copy, mapOf(10L to 42L), 42, lookup())
                edit(copy) {
                    assertThat(value(StackTestStore.PLAIN_WIDGET, CONTAINER))
                        .isEqualTo(StackTestStore.FOLDER)
                }
            }
        }
    }

    @Test
    fun noStackKeepsLegacyManifestAndEntryBytesAfterFiltering() {
        val grid = store()
        val free = store(true)
        StoreFile.remove(grid) { it.id in StackTestStore.MEMBERS }
        assertThat(
                JSONObject(entries(archive()).getValue("manifest.json").decodeToString())
                    .getInt("format")
            )
            .isEqualTo(3)
        StoreFile.remove(free) { it.id in StackTestStore.MEMBERS }
        putWidgetInFolder(grid)
        putWidgetInFolder(free)
        val files = mutableListOf(grid, free, temp.root.resolve(SETTINGS))
        for (format in 1..2) {
            if (format == 2)
                files.add(temp.newFile("a".repeat(64) + ".webp").apply { writeText("photo") })
            val widgets = JSONArray()
            val hashes = JSONObject()
            val bytesWritten = archive()
            val actual = entries(bytesWritten)
            for (file in files) {
                val bytes = file.readBytes()
                assertThat(actual.getValue(file.name)).isEqualTo(bytes)
                if (file == grid || file == free)
                    StoreFile.widgets(file).forEach { widgets.put(it) }
                val hash =
                    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                        "%02x".format(it)
                    }
                hashes.put(file.name, JSONObject().put("size", bytes.size).put("sha256", hash))
            }
            val expected = manifest().toJson(format, widgets, hashes).toString().toByteArray()
            assertThat(actual.getValue("manifest.json")).isEqualTo(expected)
            // ZipOutputStream timestamps entries with the current clock.
            val legacy = ByteArrayOutputStream()
            ZipInputStream(bytesWritten.inputStream()).use { source ->
                ZipOutputStream(legacy).use { zip ->
                    for (name in listOf("manifest.json") + files.map { it.name }) {
                        zip.putNextEntry(ZipEntry(name).apply { time = source.nextEntry.time })
                        zip.write(
                            if (name == "manifest.json") expected
                            else temp.root.resolve(name).readBytes()
                        )
                        zip.closeEntry()
                    }
                }
            }
            assertThat(bytesWritten).isEqualTo(legacy.toByteArray())
        }
    }

    @Test
    fun failedRestoreDiscardsOtherGridsButKeepsTheSourceWithOrWithoutStacks() {
        val app = mock<LauncherApplication>()
        val component = mock<LauncherAppComponent>()
        val prefs = mock<LauncherPrefs>()
        whenever(app.applicationContext).thenReturn(app)
        whenever(app.appComponent).thenReturn(component)
        whenever(component.launcherPrefs).thenReturn(prefs)
        whenever(prefs.has(LauncherPrefs.RESTORE_DEVICE)).thenReturn(true)
        whenever(prefs.get(LauncherPrefs.WORKSPACE_SIZE)).thenReturn("5,5")
        whenever(prefs.get(LauncherPrefs.HOTSEAT_COUNT)).thenReturn(5)
        whenever(prefs.get(LauncherPrefs.DEVICE_TYPE)).thenReturn(0)
        whenever(prefs.get(LauncherPrefs.GRID_TYPE)).thenReturn(0)
        whenever(prefs.get(LauncherPrefs.DB_FILE)).thenReturn(LauncherFiles.LAUNCHER_DB)
        val failed = mock<SQLiteDatabase>()
        doThrow(SQLiteException("restore")).whenever(failed).beginTransaction()
        val file = store()
        for (stack in listOf(true, false)) {
            if (!stack) StoreFile.remove(file) { it.id in StackTestStore.MEMBERS }
            edit(file) {
                val controller = mock<ModelDbController>()
                val table = SQLiteTable(this, TABLE_NAME)
                @Suppress("DEPRECATION") whenever(controller.db).thenReturn(failed)
                whenever(controller.getTable()).thenReturn(table)
                whenever(controller.newTransaction()).thenAnswer { table.newTransaction() }
                RestoreDbTask.createRestoreTask(app).accept(controller)
                verify(controller, times(if (stack) 0 else 1)).createEmptyDB()
                if (stack) assertThat(groups()[FIVE_ANCHOR]).isEqualTo(members)
            }
        }
        verify(app, never()).deleteDatabase(LauncherFiles.LAUNCHER_DB)
        for (name in LauncherFiles.GRID_DB_FILES - LauncherFiles.LAUNCHER_DB) {
            verify(app, times(2)).deleteDatabase(name)
        }
        verify(prefs, times(2))
            .removeSync(LauncherPrefs.APP_WIDGET_IDS, LauncherPrefs.OLD_APP_WIDGET_IDS)
        verify(prefs, times(2)).removeSync(LauncherPrefs.RESTORE_DEVICE)
    }

    @Test
    fun failedAndroidRestoreInvalidatesOldIdsForAnchorAndMembers() {
        edit(store()) {
            val table = SQLiteTable(this, TABLE_NAME)
            val controller = mock<ModelDbController>()
            whenever(controller.getTable()).thenReturn(table)
            whenever(controller.newTransaction()).thenAnswer { table.newTransaction() }
            assertThrows(SQLiteException::class.java) {
                RestoreDbTask.restoreTransaction(this) {
                    execSQL("UPDATE $TABLE_NAME SET $RESTORED=1")
                    throw SQLiteException("restore")
                }
            }
            assertThat(value(FIVE_ANCHOR, RESTORED)).isEqualTo(0)
            RestoreDbTask.recoverFailedRestore(controller)
            verify(controller, never()).createEmptyDB()
            assertThat(inTransaction()).isFalse()
            assertThat(groups()[FIVE_ANCHOR]).isEqualTo(members)
            val flags =
                LauncherAppWidgetInfo.FLAG_ID_NOT_VALID or
                    LauncherAppWidgetInfo.FLAG_PROVIDER_NOT_READY or
                    LauncherAppWidgetInfo.FLAG_UI_NOT_READY
            val inflater =
                WidgetInflater(InstrumentationRegistry.getInstrumentation().targetContext, false)
            for (id in listOf(FIVE_ANCHOR) + members) {
                val info = LauncherAppWidgetInfo(value(id, APPWIDGET_ID), provider)
                info.restoreStatus = value(id, RESTORED)
                assertThat(info.restoreStatus and flags).isEqualTo(flags)
                assertThat(info.isWidgetIdAllocated).isFalse()
                if (id == FIVE_ANCHOR) {
                    assertThat(inflater.inflateAppWidget(info).type)
                        .isEqualTo(WidgetInflater.TYPE_PENDING)
                }
            }
        }
    }

    @Test
    fun androidRestoreMapsEveryWidgetAndReleasesOnlyAfterCommit() {
        edit(store(true)) {
            val dao = LegacyRestoreDbTaskWriteDao(this)
            val controller = mock<ModelDbController>()
            val host = mock<AppWidgetHost>()
            doAnswer {
                    check(!inTransaction())
                    if (it.getArgument<Int>(0) == 999) host.deleteAppWidgetId(999)
                    Unit
                }
                .whenever(controller)
                .releaseWidgetId(any(), eq(host))
            val ids = listOf(FIVE_ANCHOR) + members
            val release = Runnable {
                RestoreDbTask.releaseUnused(controller, host, setOf(999, 998))
            }
            val before = rows()
            assertThrows(SQLiteException::class.java) {
                RestoreDbTask.restoreTransaction(this) {
                    dao.migrateProfileId(10, 42)
                    execSQL("UPDATE favorites SET _id=$FIVE_ANCHOR WHERE _id=$TWO_ANCHOR")
                    release
                }
            }
            assertThat(rows()).isEqualTo(before)
            verifyNoInteractions(host)
            RestoreDbTask.restoreTransaction(this) {
                dao.deleteItemsFromUnrestoredProfiles(listOf(10L))
                dao.migrateProfileId(10, 42)
                dao.updateDefaultProfileId(42)
                dao.bulkUpdateRestoredFlag(
                    LauncherAppWidgetInfo.FLAG_ID_NOT_VALID,
                    ITEM_TYPE_APPWIDGET,
                )
                ids.forEachIndexed { index, id ->
                    val old = StackTestStore.widgetId(id, true)
                    val new = StackTestStore.widgetId(ids[(index + 1) % ids.size], true)
                    check(
                        dao.updateAppWidgetId(old, new, LauncherAppWidgetInfo.FLAG_UI_NOT_READY, 42)
                    )
                }
                verifyNoInteractions(host)
                release
            }
            verify(host).deleteAppWidgetId(999)
            verify(host, never()).deleteAppWidgetId(998)
            assertThat(groups()[FIVE_ANCHOR]).isEqualTo(members)
            ids.forEachIndexed { index, id ->
                assertThat(value(id, APPWIDGET_ID))
                    .isEqualTo(StackTestStore.widgetId(ids[(index + 1) % ids.size], true))
                assertThat(value(id, RESTORED)).isEqualTo(LauncherAppWidgetInfo.FLAG_UI_NOT_READY)
                assertThat(value(id, PROFILE_ID)).isEqualTo(42)
            }
        }
    }
}
