/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ComponentName
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color.BLUE
import android.graphics.Color.RED
import android.util.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherFiles.getGridDbFile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.WorkspaceFreeMode.freeDbName
import com.android.launcher3.allapps.folders.DrawerFolder
import com.android.launcher3.allapps.folders.FolderApp
import com.android.launcher3.allapps.folders.FolderJson
import com.android.launcher3.allapps.folders.UserType
import com.android.launcher3.customization.IconDatabase
import com.android.launcher3.customization.IconPhotoStore
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@MediumTest
@RunWith(AndroidJUnit4::class)
class LayoutBackupTest {

    @get:Rule val context = SandboxApplication().withModelDependency()

    private val idp: InvariantDeviceProfile = mock()
    private val main = BackupUser(0, 0, UserType.MAIN)
    private var users = listOf(main)
    private var offered = mapOf<String, String?>("grid" to GRID, "other" to OTHER_GRID)
    private var boundWidgets = setOf<Int>()
    private var hidden = setOf<String>()
    private var restarts = 0
    private var onRestart = {}
    private lateinit var prefs: LauncherPrefs
    private lateinit var controller: ModelDbController
    private lateinit var manager: LayoutBackupManager

    @Before
    fun setUp() {
        directory().deleteRecursively()
        clearIcons()
        prefs = LauncherPrefs.get(context)
        prefs.backedUpPrefs.edit().clear().commit()
        prefs.putSync(
            LauncherPrefs.WORKSPACE_SIZE.to("5,8"),
            LauncherPrefs.HOTSEAT_COUNT.to(4),
            LauncherPrefs.DB_FILE.to(GRID),
            LauncherPrefs.GRID_NAME.to("grid"),
        )
        newProcess()
    }

    @After
    fun tearDown() {
        HomePages(prefs) { GRID }.allowMoves()
        directory().deleteRecursively()
        clearIcons()
        prefs.backedUpPrefs.edit().clear().commit()
    }

    private fun directory() = File(context.filesDir, LayoutBackupManager.DIRECTORY)

    private fun photoDirectory() = File(context.filesDir, "icon_photos")

    private fun iconPrefs() = context.getSharedPreferences(IconDatabase.PREF_FILE_NAME, 0)!!

    private fun clearIcons() {
        photoDirectory().deleteRecursively()
        iconPrefs().edit().clear().commit()
        IconDatabase.onValuesChanged()
    }

    /** Stores a photo as the icon of [app] and returns its name. */
    private fun setPhoto(app: String, color: Int): String {
        val out = ByteArrayOutputStream()
        val photo = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        photo.eraseColor(color)
        photo.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 75, out)
        val name = photoName(out.toByteArray())
        val file = File(context.cacheDir, name)
        file.writeBytes(out.toByteArray())
        IconPhotoStore.add(context, file)
        file.delete()
        iconPrefs().edit().putString("$app/$app.Main#0", "#photo::$name").commit()
        return name
    }

    private fun photoName(content: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(content).joinToString("", postfix = ".webp") {
            "%02x".format(it)
        }

    /** The model and the stores as the next start has them. */
    private fun newProcess() {
        HomePages(prefs) { GRID }.allowMoves()
        controller =
            ModelDbController(
                context,
                idp,
                prefs,
                UserCache.INSTANCE.get(context),
                LayoutParserFactory(context),
            ) {
                throw AssertionError("Unexpected legacy migration")
            }
        manager =
            LayoutBackupManager(
                context,
                prefs,
                { controller },
                { users },
                { name, _ -> name in hidden },
                object : LayoutBackupManager.GridLookup {
                    override fun stores(isFixedLandscape: Boolean) = offered

                    override fun fitsCustomSize(columns: Int, rows: Int) = columns <= 8
                },
                object : WidgetLookup {
                    override fun isBound(id: Int, provider: ComponentName, serial: Long) =
                        id in boundWidgets

                    override fun hasSetup(provider: ComponentName, serial: Long) = true
                },
                {
                    restarts++
                    onRestart()
                },
            )
    }

    private fun insert(
        id: Int,
        title: String,
        serial: Long = 0,
        container: Int = -100,
        type: Int = 0,
        intent: String? = "#Intent;component=$title/.Main;end",
        widget: Int = -1,
        provider: String? = null,
    ) {
        controller.db.execSQL(
            "INSERT INTO favorites (_id, title, profileId, container, itemType, intent, " +
                "appWidgetId, appWidgetProvider, screen, cellX, cellY, spanX, spanY, icon, " +
                "freeX, freeScale) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 1, 2, 1, 1, X'0102', 32, 1.25)",
            arrayOf<Any?>(id, title, serial, container, type, intent, widget, provider),
        )
    }

    private fun titles(): List<String> =
        controller.query(arrayOf("title"), null, null, "_id").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    private fun number(sql: String): Long = DatabaseUtils.longForQuery(controller.db, sql, null)

    private fun clear() = controller.db.execSQL("DELETE FROM favorites")

    private fun file(backup: LayoutBackup) = File(directory(), backup.id)

    private fun assertFails(error: BackupError, block: () -> Unit) {
        assertThat(assertThrows(BackupException::class.java) { block() }.error).isEqualTo(error)
    }

    private fun importBytes(bytes: ByteArray) = manager.importFrom(ByteArrayInputStream(bytes))

    /** The backup again, with [edit] applied to its entries. */
    private fun rewrite(
        backup: LayoutBackup,
        edit: (MutableMap<String, ByteArray>) -> Unit,
    ): ByteArray {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(file(backup).inputStream()).use { zip ->
            while (true) entries[(zip.nextEntry ?: break).name] = zip.readBytes()
        }
        edit(entries)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
            }
        }
        return out.toByteArray()
    }

    private fun MutableMap<String, ByteArray>.editManifest(edit: (JSONObject) -> Unit) {
        val json = JSONObject(getValue("manifest.json").decodeToString())
        edit(json)
        put("manifest.json", json.toString().toByteArray())
    }

    @Test
    fun roundTripWithSettingsPagesAndFolders() {
        insert(11, "a")
        val folders =
            FolderJson.encode(
                listOf(
                    DrawerFolder(
                        "f",
                        "Folder",
                        true,
                        0,
                        false,
                        listOf(FolderApp(ComponentName("a", "a.Main"), 0, UserType.MAIN)),
                    )
                )
            )
        val pages = """{"$GRID":{"main":2,"keep":[2]},"$OTHER_GRID":{"main":1}}"""
        prefs.putSync(
            LauncherPrefs.DRAWER_FOLDERS.to(folders),
            LauncherPrefs.HOME_PAGES.to(pages),
            LauncherPrefs.ICON_SIZE.to(120),
        )
        val backup = manager.create("  My \n layout ")
        assertThat(backup.manifest!!.name).isEqualTo("My layout")

        clear()
        insert(12, "b")
        prefs.removeSync(LauncherPrefs.DRAWER_FOLDERS, LauncherPrefs.HOME_PAGES)
        prefs.putSync(LauncherPrefs.ICON_SIZE.to(80), LauncherPrefs.LOOP_PAGES.to(true))
        prefs.backedUpPrefs.edit().putBoolean("EMPTY_DATABASE_CREATED@$GRID", true).commit()
        manager.restore(backup.id)
        assertThat(restarts).isEqualTo(1)

        newProcess()
        assertThat(titles()).containsExactly("a")
        assertThat(controller.loadDefaultFavoritesIfNecessary()).isFalse()
        assertThat(number("SELECT freeX FROM favorites")).isEqualTo(32)
        assertThat(number("SELECT icon = X'0102' FROM favorites")).isEqualTo(1)
        assertThat(prefs.get(LauncherPrefs.DRAWER_FOLDERS)).isEqualTo(folders)
        assertThat(prefs.get(LauncherPrefs.ICON_SIZE)).isEqualTo(120)
        assertThat(prefs.get(LauncherPrefs.LOOP_PAGES)).isFalse()
        val restoredPages = JSONObject(prefs.get(LauncherPrefs.HOME_PAGES))
        assertThat(restoredPages.getJSONObject(GRID).getInt("main")).isEqualTo(2)
        assertThat(restoredPages.has(OTHER_GRID)).isFalse()

        // The layout from before the restore can be put back.
        val safety = manager.list().single { it.manifest!!.kind == BackupKind.SAFETY }
        manager.restore(safety.id)
        newProcess()
        assertThat(titles()).containsExactly("b")
    }

    @Test
    fun pageOrderIsSavedAndRestored() {
        insert(11, "a")
        val pages = """{"$GRID":{"main":1,"order":[1,0]}}"""
        prefs.putSync(LauncherPrefs.HOME_PAGES.to(pages))
        val backup = manager.create("")

        // A change of the order alone is a change of the layout.
        prefs.putSync(LauncherPrefs.HOME_PAGES.to("""{"$GRID":{"main":1}}"""))
        assertThat(manager.create("").manifest!!.content).isNotEqualTo(backup.manifest!!.content)

        manager.restore(backup.id)
        assertThat(prefs.get(LauncherPrefs.HOME_PAGES)).isEqualTo(pages)
        // This process still shows the replaced layout.
        assertThat(HomePages(prefs) { GRID }.setMain(0)).isFalse()
        assertThat(prefs.get(LauncherPrefs.HOME_PAGES)).isEqualTo(pages)
    }

    @Test
    fun backupWithoutOrderLeavesNoOrderBehind() {
        insert(11, "a")
        val pages = """{"$GRID":{"main":1}}"""
        prefs.putSync(LauncherPrefs.HOME_PAGES.to(pages))
        val backup = manager.create("")

        prefs.putSync(LauncherPrefs.HOME_PAGES.to("""{"$GRID":{"main":1,"order":[1,0]}}"""))
        manager.restore(backup.id)

        assertThat(prefs.get(LauncherPrefs.HOME_PAGES)).isEqualTo(pages)
    }

    @Test
    fun bothCopiesOfTheGridAreKept() {
        insert(11, "grid")
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true))
        controller.switchActiveStore()
        controller.db.execSQL("UPDATE favorites SET title = 'free'")
        val backup = manager.create("")

        clear()
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(false))
        controller.switchActiveStore()
        clear()
        manager.restore(backup.id)

        newProcess()
        assertThat(controller.databaseName).isEqualTo(freeDbName(GRID))
        assertThat(titles()).containsExactly("free")
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(false))
        controller.switchActiveStore()
        assertThat(titles()).containsExactly("grid")
    }

    @Test
    fun restoreOnAnotherGridReturnsToTheGridOfTheBackup() {
        insert(11, "a")
        val backup = manager.create("")
        prefs.putSync(
            LauncherPrefs.WORKSPACE_SIZE.to("6,8"),
            LauncherPrefs.DB_FILE.to(OTHER_GRID),
            LauncherPrefs.GRID_NAME.to("other"),
        )
        newProcess()
        insert(12, "b")
        assertThat(manager.preview(backup.id).changesGrid).isTrue()
        manager.restore(backup.id)
        newProcess()
        assertThat(controller.databaseName).isEqualTo(GRID)
        assertThat(prefs.get(LauncherPrefs.GRID_NAME)).isEqualTo("grid")
        assertThat(prefs.get(LauncherPrefs.WORKSPACE_SIZE)).isEqualTo("5,8")
        assertThat(titles()).containsExactly("a")
    }

    @Test
    fun damagedFilesAreRefused() {
        insert(11, "a")
        val backup = manager.create("")
        val bytes = file(backup).readBytes()

        assertFails(BackupError.DAMAGED) {
            importBytes(rewrite(backup) { it.getValue("layout.db")[5000] = 77 })
        }
        assertFails(BackupError.DAMAGED) { importBytes(bytes.copyOf(bytes.size / 2)) }
        assertFails(BackupError.DAMAGED) { importBytes(ByteArray(100)) }
        assertFails(BackupError.DAMAGED) {
            importBytes(rewrite(backup) { it["more.txt"] = ByteArray(1) })
        }
        assertFails(BackupError.DAMAGED) {
            importBytes(rewrite(backup) { it["../layout_free.db"] = ByteArray(1) })
        }
        assertThat(File(directory(), "layout_free.db").exists()).isFalse()
        assertFails(BackupError.DAMAGED) { importBytes(rewrite(backup) { it.remove("layout.db") }) }
        assertThat(manager.list()).hasSize(1)
        assertThat(directory().list()).hasLength(1)
    }

    @Test
    fun photosAreRestored() {
        insert(11, "a")
        val name = setPhoto("a", RED)
        val icons = iconPrefs().all
        val content = File(photoDirectory(), name).readBytes()
        val backup = manager.create("")

        clearIcons()
        setPhoto("b", BLUE)
        manager.restore(backup.id)
        newProcess()
        assertThat(titles()).containsExactly("a")
        assertThat(iconPrefs().all).isEqualTo(icons)
        assertThat(File(photoDirectory(), name).readBytes()).isEqualTo(content)
    }

    @Test
    fun exportHasNoPhotosOfHiddenApps() {
        insert(11, "a")
        val name = setPhoto("a", RED)
        val hiddenName = setPhoto("secret", BLUE)
        val backup = manager.create("")
        hidden = setOf("secret")
        val out = ByteArrayOutputStream()
        manager.export(backup.id, out)

        val imported = importBytes(out.toByteArray())
        rewrite(imported) {
            assertThat(it.keys).contains(name)
            assertThat(it.keys).doesNotContain(hiddenName)
        }
    }

    @Test
    fun noBackupWithoutItsPhotos() {
        insert(11, "a")
        val photo = File(photoDirectory(), setPhoto("a", RED))
        val backup = manager.create("")
        val content = photo.readBytes()

        photo.writeBytes(content.copyOf(content.size - 1))
        assertFails(BackupError.FAILED) { manager.create("") }
        photo.delete()
        assertFails(BackupError.FAILED) { manager.create("") }
        // The safety copy would not be complete either.
        assertFails(BackupError.FAILED) { manager.restore(backup.id) }
        assertThat(restarts).isEqualTo(0)
        assertThat(manager.list()).hasSize(1)
    }

    @Test
    fun damagedPhotosAreRefused() {
        insert(11, "a")
        val name = setPhoto("a", RED)
        val backup = manager.create("")

        assertFails(BackupError.DAMAGED) {
            importBytes(rewrite(backup) { it[name] = it.getValue(name) + 0.toByte() })
        }
        // A file whose hash is right, but that is only the start of an image.
        val part = File(photoDirectory(), name).readBytes().let { it.copyOf(it.size / 2) }
        val file = File(context.cacheDir, photoName(part))
        file.writeBytes(part)
        assertThat(IconPhotoStore.isValidFile(file)).isFalse()
        file.delete()
        assertFails(BackupError.DAMAGED) {
            importBytes(
                rewrite(backup) { entries ->
                    entries.remove(name)
                    entries.editManifest { it.getJSONObject("entries").remove(name) }
                }
            )
        }
        assertThat(manager.list()).hasSize(1)
    }

    @Test
    fun newerVersionIsRefused() {
        insert(11, "a")
        val backup = manager.create("")
        assertFails(BackupError.NEWER_VERSION) {
            importBytes(
                rewrite(backup) { entries ->
                    entries.editManifest { it.put("format", LayoutBackupFile.FORMAT + 1) }
                    entries["new.json"] = ByteArray(1)
                }
            )
        }
        assertFails(BackupError.NEWER_VERSION) {
            importBytes(
                rewrite(backup) { entries ->
                    entries.editManifest { it.put("schema", DatabaseHelper.SCHEMA_VERSION + 1) }
                }
            )
        }
    }

    @Test
    fun settingOfAnotherTypeIsRefused() {
        insert(11, "a")
        prefs.putSync(LauncherPrefs.ICON_SIZE.to(120))
        val backup = manager.create("")
        prefs.backedUpPrefs.edit().putString(LauncherPrefs.ICON_SIZE.sharedPrefKey, "120").commit()
        assertFails(BackupError.DAMAGED) { manager.restore(backup.id) }
        assertThat(titles()).containsExactly("a")
        assertThat(restarts).isEqualTo(0)
    }

    @Test
    fun unsupportedGridIsRefused() {
        insert(11, "a")
        val backup = manager.create("")
        offered = mapOf("other" to OTHER_GRID)
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.preview(backup.id) }
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.restore(backup.id) }
        assertThat(titles()).containsExactly("a")
        assertThat(manager.list()).hasSize(1)
    }

    @Test
    fun customSizeOutsideTheFittingRangeIsNotRefused() {
        // The lookup of this test fits no more than 8 columns.
        val backup = customBackup(9, 9)
        manager.preview(backup.id)
        manager.restore(backup.id)
        assertThat(restarts).isEqualTo(1)
    }

    @Test
    fun customSizeBeyondTheLimitsIsRefused() {
        val backup = customBackup(9, 9)
        // These have no store name, so the file is not read.
        for ((columns, rows) in listOf(1 to 1, 11 to 11)) {
            assertFails(BackupError.DAMAGED) { importBytes(resized(backup, columns, rows)) }
        }
        // 11x5 has one.
        val large = importBytes(resized(backup, 11, 5))
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.preview(large.id) }
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.restore(large.id) }
        assertThat(restarts).isEqualTo(0)
    }

    @Test
    fun customSizeWithWrongStoreNameIsRefused() {
        val backup = customBackup(9, 9)
        val wrong = importBytes(resized(backup, 9, 8, getGridDbFile(9, 9)))
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.preview(wrong.id) }
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.restore(wrong.id) }
        assertThat(restarts).isEqualTo(0)
    }

    /** A backup of a chosen grid size. */
    private fun customBackup(columns: Int, rows: Int): LayoutBackup {
        val database = getGridDbFile(columns, rows)
        prefs.putSync(
            LauncherPrefs.WORKSPACE_SIZE.to("$columns,$rows"),
            LauncherPrefs.DB_FILE.to(database),
        )
        prefs.backedUpPrefs.edit().putString(CUSTOM_GRID, database).commit()
        newProcess()
        insert(11, "a")
        return manager.create("")
    }

    /** [backup] with another chosen size in its manifest. */
    private fun resized(
        backup: LayoutBackup,
        columns: Int,
        rows: Int,
        database: String = getGridDbFile(columns, rows),
    ) =
        rewrite(backup) { entries ->
            entries.editManifest {
                val grid = it.getJSONObject("grid")
                fun set(key: String, value: String) =
                    grid.put(key, JSONArray().put("string").put(value))
                set(LauncherPrefs.WORKSPACE_SIZE.sharedPrefKey, "$columns,$rows")
                set(LauncherPrefs.DB_FILE.sharedPrefKey, database)
                set(CUSTOM_GRID, database)
            }
        }

    @Test
    fun cloneUserIsMapped() {
        users = listOf(main, BackupUser(10, 10, UserType.CLONE))
        insert(11, "a")
        insert(12, "b", serial = 10)
        val backup = manager.create("")
        users = listOf(main, BackupUser(12, 12, UserType.CLONE))
        assertThat(manager.preview(backup.id).shown.itemsLeftOut).isEqualTo(0)
        manager.restore(backup.id)
        newProcess()
        assertThat(titles()).containsExactly("a", "b").inOrder()
        assertThat(number("SELECT profileId FROM favorites WHERE _id = 12")).isEqualTo(12)
    }

    @Test
    fun usersThatSwappedSerialsKeepTheirItems() {
        users = listOf(main, BackupUser(10, 10, UserType.CLONE), BackupUser(11, 11, UserType.WORK))
        insert(11, "clone", serial = 10)
        insert(12, "work", serial = 11)
        val backup = manager.create("")
        users = listOf(main, BackupUser(11, 11, UserType.CLONE), BackupUser(10, 10, UserType.WORK))
        manager.restore(backup.id)
        newProcess()
        assertThat(number("SELECT profileId FROM favorites WHERE _id = 11")).isEqualTo(11)
        assertThat(number("SELECT profileId FROM favorites WHERE _id = 12")).isEqualTo(10)
    }

    @Test
    fun itemsOfMissingUserAreCountedWithTheirGroups() {
        users = listOf(main, BackupUser(10, 10, UserType.CLONE))
        insert(11, "a")
        insert(12, "b", serial = 10)
        insert(20, "pair", type = 10, intent = null)
        insert(21, "c", container = 20)
        insert(22, "d", container = 20, serial = 10)
        insert(30, "folder", type = 2, intent = null)
        insert(31, "e", container = 30, serial = 10)
        val backup = manager.create("")
        users = listOf(main)
        val before = number("SELECT COUNT(*) FROM favorites")
        val leftOut = manager.preview(backup.id).shown.itemsLeftOut
        manager.restore(backup.id)
        newProcess()
        assertThat(titles()).containsExactly("a")
        assertThat(before - leftOut).isEqualTo(1)
    }

    @Test
    fun rowsOfOtherUsersAreNeverWritten() {
        insert(11, "a")
        insert(12, "private", serial = 11)
        val backup = manager.create("")
        assertThat(backup.manifest!!.leftOut).isEqualTo(1)
        rewrite(backup) {
            assertThat(it.getValue("layout.db").toString(Charsets.ISO_8859_1))
                .doesNotContain("private/.Main")
        }
        assertThat(titles()).containsExactly("a", "private")
    }

    @Test
    fun boundWidgetKeepsItsIdAndAnotherOneIsBoundAgain() {
        insert(11, "kept", type = 4, intent = null, widget = 57, provider = "pkg/.A")
        insert(12, "cleared", type = 4, intent = null, widget = 58, provider = "pkg/.B")
        val backup = manager.create("")
        boundWidgets = setOf(57)
        assertThat(manager.preview(backup.id).shown).isEqualTo(StoreChanges(0, 1, 1))
        manager.restore(backup.id)
        newProcess()
        assertThat(number("SELECT appWidgetId FROM favorites WHERE _id = 11")).isEqualTo(57)
        assertThat(number("SELECT restored FROM favorites WHERE _id = 11")).isEqualTo(0)
        assertThat(number("SELECT appWidgetId FROM favorites WHERE _id = 12")).isEqualTo(-1)
        assertThat(
                number("SELECT restored FROM favorites WHERE _id = 12").toInt() and
                    LauncherAppWidgetInfo.FLAG_ID_NOT_VALID
            )
            .isNotEqualTo(0)
    }

    @Test
    fun gridChangeRetriesReplaceOneBackupEvenOnFailure() {
        insert(11, "a")
        controller.db.execSQL("UPDATE favorites SET cellX = 4")
        val older = List(3) { manager.beforeGridChange(idp).id }
        val target = target(4, 6)
        var calls = 0
        whenever(idp.forGridChange("other", 0, 0)).thenAnswer {
            // Invalidate the profile after each of the first two captures.
            if (++calls == 2 || calls == 4) idp.supportedProfiles = ArrayList()
            target
        }
        fun change() = GridChangePlanner.change(
            context, idp, null, name = "other", db = controller, backups = manager,
        )
        assertThat(change()).isNull()
        assertThat(calls).isEqualTo(6)
        val saved = manager.list().map { it.id }
        assertThat(saved).hasSize(3)
        assertThat(saved.intersect(older.toSet())).hasSize(2)
        manager.preview(saved.single { it !in older })

        var failedCalls = 0
        whenever(idp.forGridChange("other", 0, 0)).thenAnswer {
            if (++failedCalls % 2 == 0) idp.supportedProfiles = ArrayList()
            target
        }
        assertThrows(IllegalStateException::class.java) { change() }
        assertThat(failedCalls).isEqualTo(6)
        val afterFailure = manager.list().map { it.id }
        assertThat(afterFailure).containsExactlyElementsIn(saved)
    }

    @Test
    fun failedRotationDoesNotUndoSavedGridChange() {
        insert(11, "a")
        controller.db.execSQL("UPDATE favorites SET cellX = 4")
        val approved = checkNotNull(changeSize(4, 6))
        manager = spy(manager)
        doAnswer { throw IllegalStateException() }.whenever(manager).finishGridChange(any())
        assertThat(changeSize(4, 6, approved)).isNull()
        verify(manager).finishGridChange(any())
        assertThat(prefs.get(LauncherPrefs.GRID_COLUMNS)).isEqualTo(4)
        assertThat(prefs.get(LauncherPrefs.GRID_ROWS)).isEqualTo(6)
        manager.preview(manager.list().single().id)
    }

    @Test
    fun missingPreviousCopyDoesNotDiscardVerifiedReplacement() {
        insert(11, "a")
        val previous = manager.beforeGridChange(idp)
        manager.delete(previous.id)
        val replacement = manager.beforeGridChange(idp, previous)
        assertThat(manager.list().single().id).isEqualTo(replacement.id)
        manager.preview(replacement.id)
    }

    @Test
    fun failedReopenOnRetryKeepsTheVerifiedCopyAndOlderBackups() {
        insert(11, "a")
        val older = List(3) { manager.beforeGridChange(idp).id }
        val verified = manager.beforeGridChange(idp, null)
        val grids = offered
        offered = emptyMap()
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.beforeGridChange(idp, verified) }
        offered = grids
        assertThat(manager.list().map { it.id }).containsExactlyElementsIn(older + verified.id)
        manager.preview(verified.id)
    }

    @Test
    fun changedApprovalOnRetryDiscardsOnlyThisRequestsBackup() {
        insert(11, "a")
        controller.db.execSQL("UPDATE favorites SET cellX = 4")
        val older = List(3) { manager.beforeGridChange(idp).id }
        val next = target(4, 6)
        val approved = controller.previewGridChange(next)
        var calls = 0
        whenever(idp.forGridChange("grid", 4, 6)).thenAnswer {
            if (++calls == 2) controller.db.execSQL("UPDATE favorites SET cellY = 3")
            next
        }
        val refused = GridChangePlanner.change(
            context, idp, Size(4, 6), approved, db = controller, backups = manager,
        )
        assertThat(checkNotNull(refused)).isNotEqualTo(approved)
        assertThat(calls).isEqualTo(3)
        assertThat(manager.list().map { it.id }).containsExactlyElementsIn(older)
    }

    private fun target(columns: Int, rows: Int) = mock<InvariantDeviceProfile>().also {
        it.dbFile = getGridDbFile(columns, rows)
        it.numColumns = columns
        it.numRows = rows
        it.numDatabaseHotseatIcons = 4
    }

    private fun changeSize(
        columns: Int, rows: Int, approved: GridChangePlanner.Review? = null,
        next: InvariantDeviceProfile = target(columns, rows), defer: Boolean = false,
    ): GridChangePlanner.Review? {
        whenever(idp.forGridChange("grid", columns, rows)).thenReturn(next)
        doAnswer {
            prefs.putSync(LauncherPrefs.GRID_COLUMNS.to(columns), LauncherPrefs.GRID_ROWS.to(rows))
            idp.gridUpdatePending = defer
            if (!defer) {
                idp.dbFile = next.dbFile
                idp.numColumns = columns
                idp.numRows = rows
            }
            true
        }.whenever(idp).setGridSize(columns, rows)
        return GridChangePlanner.change(
            context, idp, Size(columns, rows), approved, db = controller, backups = manager,
        )
    }

    @Test
    fun staleApprovalDoesNotSaveOrBackUp() {
        insert(11, "a")
        controller.db.execSQL("UPDATE favorites SET cellX = 4")
        val first = checkNotNull(changeSize(4, 6))
        controller.db.execSQL("UPDATE favorites SET cellY = 3")
        val second = checkNotNull(changeSize(4, 6, first))
        assertThat(second.moved).isEqualTo(first.moved)
        assertThat(second).isNotEqualTo(first)
        assertThat(manager.list()).isEmpty()
        assertThat(prefs.get(LauncherPrefs.GRID_COLUMNS)).isEqualTo(0)
        assertThat(changeSize(4, 6, second)).isNull()
        assertThat(manager.list()).hasSize(1)
    }

    @Test
    fun loadBeforeProfileUpdateWaitsForSameFileAndDifferentFile() {
        insert(11, "a")
        idp.dbFile = GRID
        idp.numColumns = 5
        idp.numRows = 8
        for (file in listOf(GRID, getGridDbFile(4, 6))) {
            val next = target(4, 6).also { it.dbFile = file }
            assertThat(changeSize(4, 6, next = next, defer = true)).isNull()
            assertWaitingForProfile()
            assertThat(idp.pendingGridChange).isEqualTo(GridChangePlanner.Pending(next))
        }
        idp.gridUpdatePending = false
        idp.dbFile = getGridDbFile(4, 6)
        idp.numColumns = 4
        idp.numRows = 6
        controller.attemptMigrateDb(null, mock())
        assertThat(idp.pendingGridChange).isNull()
        assertThat(DeviceGridState(prefs).dbFile).isEqualTo(idp.dbFile)
    }

    @Test
    fun backToPublishedWhileAnotherProfileIsStillApplied() {
        insert(11, "a")
        assertThat(changeSize(4, 6)).isNull()
        assertThat(changeSize(5, 8, defer = true)).isNull()
        assertThat(idp.pendingGridChange).isNull()
        assertWaitingForProfile()
        assertThat(context.getDatabasePath(idp.dbFile).exists()).isFalse()
    }

    private fun assertWaitingForProfile() {
        val before = prefs.backedUpPrefs.all
        assertThrows(CancellationException::class.java) { controller.attemptMigrateDb(null, mock()) }
        assertThat(prefs.backedUpPrefs.all).isEqualTo(before)
        assertThat(controller.databaseName).isEqualTo(GRID)
    }

    @Test
    fun secondPickBeforeLoadUsesPublishedGridAndCanGoBack() {
        insert(11, "a")
        assertThat(changeSize(4, 5)).isNull()
        assertThat(idp.pendingGridChange).isEqualTo(GridChangePlanner.Pending(target(4, 5)))
        assertThat(changeSize(6, 8)).isNull()
        assertThat(idp.pendingGridChange).isEqualTo(GridChangePlanner.Pending(OTHER_GRID, 6, 8))
        assertThat(DeviceGridState(prefs).dbFile).isEqualTo(GRID)
        assertThat(changeSize(5, 8)).isNull()
        assertThat(idp.pendingGridChange).isNull()
        assertThat(prefs.get(LauncherPrefs.GRID_COLUMNS)).isEqualTo(5)
        assertThat(manager.list()).isEmpty()
    }

    @Test
    fun sameGridDoesNotPlanRepairsOrMakeABackup() {
        insert(11, "a")
        controller.db.execSQL("UPDATE favorites SET cellX = 9")
        idp.dbFile = GRID
        idp.numColumns = 5
        idp.numRows = 8
        assertThat(changeSize(5, 8)).isNull()
        val current = target(5, 8)
        whenever(idp.forGridChange("grid", 0, 0)).thenReturn(current)
        assertThat(GridChangePlanner.change(
            context, idp, null, name = "grid", db = controller, backups = manager,
        )).isNull()
        assertThat(idp.pendingGridChange).isNull()
        assertThat(manager.list()).isEmpty()
    }

    @Test
    fun overlayBaseCountsPreviewTheNamedGrid() {
        prefs.putSync(LauncherPrefs.FIXED_LANDSCAPE_MODE.to(false))
        val profile = InvariantDeviceProfile.INSTANCE.get(context)
        val name = profile.parseAllGridOptions(context).first().name
        val base = profile.forGridChange(name, 0, 0)
        // Simulate counts supplied by a partner, different from the named grid's own.
        base.baseNumColumns = if (base.numColumns == 4) 5 else 4
        base.baseNumRows = 6
        val preview = base.forGridChange(name, base.baseNumColumns, base.baseNumRows)
        assertThat(preview.hasCustomGridSize).isFalse()
        assertThat(GridChangePlanner.Pending(preview)).isEqualTo(GridChangePlanner.Pending(base))
    }

    @Test
    fun restartIgnoresMissingOrUnrelatedChoices() {
        val next = target(4, 6)
        prefs.putSync(LauncherPrefs.DEVICE_TYPE.to(next.deviceType))
        fun pending(name: String? = "grid") = GridChangePlanner.pendingAfterRestart(prefs, next, name)
        assertThat(pending()).isNotNull()
        assertThat(pending(null)).isNull()
        assertThat(pending("other")).isNull()
        next.dbFile = null
        assertThat(pending()).isNull()
        next.dbFile = GRID
        assertThat(pending()).isNull() // A display override alone.
        next.dbFile = OTHER_GRID
        next.isFixedLandscape = true
        assertThat(pending()).isNull()
        next.isFixedLandscape = false
        prefs.putSync(LauncherPrefs.DEVICE_TYPE.to(next.deviceType + 1))
        assertThat(pending()).isNull()
        prefs.putSync(LauncherPrefs.DEVICE_TYPE.to(next.deviceType), LauncherPrefs.DB_FILE.to(""))
        assertThat(pending()).isNull()
        prefs.putSync(LauncherPrefs.DB_FILE.to(GRID))
        RestoreDbTask.setPending(context)
        assertThat(pending()).isNull()
        assertThrows(IllegalStateException::class.java) { changeSize(5, 8) }
    }

    @Test
    fun namedGridAlreadyInUseIgnoresDockChange() {
        insert(11, "a", container = -101)
        controller.db.execSQL("UPDATE favorites SET screen = 4")
        prefs.putSync(LauncherPrefs.HOTSEAT_COUNT.to(5))
        idp.dbFile = GRID
        idp.numColumns = 5
        idp.numRows = 8
        idp.numDatabaseHotseatIcons = 4
        val current = target(5, 8)
        whenever(idp.forGridChange("grid", 0, 0)).thenReturn(current)
        assertThat(GridChangePlanner.change(
            context, idp, null, name = "grid", db = controller, backups = manager,
        )).isNull()
        assertThat(manager.list()).isEmpty()
        assertThat(idp.pendingGridChange).isNull()
    }

    @Test
    fun namedChoiceThatNeverLoadedKeepsItsBackupAndMark() {
        insert(11, "a")
        controller.db.execSQL("UPDATE favorites SET cellX = 4")
        val next = target(4, 6)
        whenever(idp.forGridChange("grid", 0, 0)).thenReturn(next)
        assertThat(GridChangePlanner.change(
            context, idp, null, name = "grid", db = controller, backups = manager,
        )).isNull()
        assertThat(manager.list()).hasSize(1)
        assertThat(idp.pendingGridChange).isEqualTo(GridChangePlanner.Pending(next))
    }

    @Test
    fun smallerDockOnThePublishedGridNeedsApprovalAndMovesTheIcon() {
        insert(11, "a", container = -101)
        controller.db.execSQL("UPDATE favorites SET screen = 4")
        prefs.putSync(LauncherPrefs.HOTSEAT_COUNT.to(5))
        idp.dbFile = GRID
        idp.numColumns = 5
        idp.numRows = 8
        idp.numDatabaseHotseatIcons = 4
        val larger = target(5, 8).also { it.numDatabaseHotseatIcons = 5 }
        val smaller = target(5, 8)
        whenever(idp.forGridChange("grid", 5, 8)).thenReturn(larger, smaller)
        val review = checkNotNull(GridChangePlanner.change(
            context, idp, Size(5, 8), db = controller, backups = manager,
        ))
        assertThat(review.moved).isEqualTo(1)
        assertThat(changeSize(5, 8, review)).isNull()
        controller.attemptMigrateDb(null, mock(), review.grid)
        assertThat(controller.fitWorkspace(review.grid)).isEqualTo(4)
        assertThat(number("SELECT screen FROM favorites WHERE _id=11")).isEqualTo(0L)
        assertThat(DeviceGridState(prefs).numHotseat).isEqualTo(4)
    }

    @Test
    fun onlyHiddenDockMovesBackUpWithoutConfirmation() {
        insert(11, "a", container = -101)
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true))
        controller.switchActiveStore()
        controller.db.execSQL("UPDATE favorites SET screen = 4")
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(false))
        controller.switchActiveStore()
        val review = controller.previewGridChange(target(4, 6))
        assertThat(review.moved).isEqualTo(0)
        assertThat(review.stores.getValue(freeDbName(review.active)).dockMoves).isEqualTo(1)
        assertThat(changeSize(4, 6)).isNull()
        assertThat(count(BackupKind.GRID_CHANGE)).isEqualTo(1)
        idp.numDatabaseHotseatIcons = 4
        idp.hasCustomGridSize = true
        controller.attemptMigrateDb(null, mock(), review.grid)
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true))
        controller.switchActiveStore()
        assertThat(number("SELECT screen FROM favorites WHERE _id=11")).isEqualTo(0L)
    }

    @Test
    fun onlyInactiveLayoutMovesBackUpWithoutConfirmation() {
        idp.dbFile = GRID
        insert(11, "a")
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true))
        controller.switchActiveStore()
        controller.db.execSQL("UPDATE favorites SET cellX = 4")
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(false))
        controller.switchActiveStore()

        val target = mock<InvariantDeviceProfile>()
        target.dbFile = getGridDbFile(4, 6)
        target.numColumns = 4
        target.numRows = 6
        val review = controller.previewGridChange(target)
        assertThat(review.moved).isEqualTo(0)
        assertThat(review.shrunk).isEqualTo(0)
        assertThat(review.grown).isEqualTo(0)
        val ready = review.prepare(interactive = true, approved = null) {
            manager.beforeGridChange(target)
        }
        assertThat(ready).isTrue()
        assertThat(count(BackupKind.GRID_CHANGE)).isEqualTo(1)
        assertThat(manager.preview(manager.list().single().id).other).isNotNull()
    }

    @Test
    fun olderLauncherSeesManualBackupWithoutGridChangeReason() {
        insert(11, "a")
        val backup = manager.beforeGridChange(idp)
        assertThat(manager.list().single().manifest!!.kind).isEqualTo(BackupKind.GRID_CHANGE)
        val legacy = rewrite(backup) { entries ->
            entries.editManifest {
                assertThat(it.getString("kind")).isEqualTo("MANUAL")
                assertThat(it.getBoolean("beforeGridChange")).isTrue()
                it.remove("beforeGridChange")
            }
        }
        file(backup).writeBytes(legacy)
        assertThat(manager.list().single().manifest!!.kind).isEqualTo(BackupKind.MANUAL)
    }

    @Test
    fun gridChangesKeepThreeCopiesWithoutRemovingRestoreBackups() {
        insert(11, "a")
        val manual = manager.create("")
        repeat(LayoutBackupManager.MAX_SAFETY) {
            manager.restore(manual.id)
            newProcess()
        }
        fun safetyIds() = manager.list().filter { it.manifest?.kind == BackupKind.SAFETY }
            .map { it.id }.toSet()
        val safety = safetyIds()
        assertThat(safety).hasSize(3)
        repeat(5) {
            val backup = manager.beforeGridChange(idp)
            manager.finishGridChange(backup)
            assertThat(manager.preview(backup.id).manifest.kind).isEqualTo(BackupKind.GRID_CHANGE)
        }
        assertThat(count(BackupKind.GRID_CHANGE)).isEqualTo(3)
        assertThat(safetyIds()).isEqualTo(safety)
    }

    @Test
    fun gridChangeRequiresAReadableBackup() {
        insert(11, "a")
        offered = emptyMap()
        assertFails(BackupError.UNSUPPORTED_GRID) { manager.beforeGridChange(idp) }
        assertThat(manager.list()).isEmpty()
    }

    @Test
    fun rotationOnlyDeletesAutomaticAndSafetyCopies() {
        insert(11, "a")
        val manual = manager.create("")
        for (i in 0..6) {
            controller.db.execSQL("UPDATE favorites SET title = 'a$i'")
            assertThat(manager.backUpAutomatically(i.toLong())).isNotNull()
        }
        assertThat(count(BackupKind.AUTOMATIC)).isEqualTo(LayoutBackupManager.MAX_AUTOMATIC)
        for (i in 0..4) {
            manager.restore(manual.id)
            newProcess()
        }
        assertThat(count(BackupKind.SAFETY)).isEqualTo(LayoutBackupManager.MAX_SAFETY)

        for (i in 2..LayoutBackupManager.MAX_MANUAL) manager.create("")
        assertFails(BackupError.TOO_MANY) { manager.create("") }
        assertThat(count(BackupKind.MANUAL)).isEqualTo(LayoutBackupManager.MAX_MANUAL)
    }

    private fun count(kind: BackupKind) = manager.list().count { it.manifest!!.kind == kind }

    @Test
    fun automaticBackupNeedsAChangeOfTheLayout() {
        insert(11, "a")
        assertThat(manager.backUpAutomatically(1)).isNotNull()
        controller.db.execSQL("UPDATE favorites SET modified = 5")
        assertThat(manager.backUpAutomatically(2)).isNull()
        assertThat(prefs.get(LauncherPrefs.LAST_LAYOUT_BACKUP)).isEqualTo(2)
        HomePages(prefs) { GRID }.setMain(0)
        assertThat(manager.backUpAutomatically(3)).isNotNull()
    }

    @Test
    fun exportLeavesOutHiddenApps() {
        insert(11, "a")
        insert(12, "secret")
        val backup = manager.create("")
        hidden = setOf("secret")
        val out = ByteArrayOutputStream()
        assertThat(manager.export(backup.id, out)).isEqualTo(1)
        val imported = importBytes(out.toByteArray())
        assertThat(imported.manifest!!.kind).isEqualTo(BackupKind.MANUAL)
        rewrite(imported) {
            assertThat(it.getValue("layout.db").toString(Charsets.ISO_8859_1))
                .doesNotContain("secret")
        }
    }

    private fun exportCurrent(): ByteArray =
        ByteArrayOutputStream().also { manager.exportCurrent(it) }.toByteArray()

    @Test
    fun currentLayoutIsExportedWithoutAnEntry() {
        insert(11, "a")
        insert(12, "secret")
        repeat(LayoutBackupManager.MAX_MANUAL) { manager.create("") }
        hidden = setOf("secret")
        val out = ByteArrayOutputStream()
        assertThat(manager.exportCurrent(out)).isEqualTo(1)
        assertThat(directory().list()).hasLength(LayoutBackupManager.MAX_MANUAL)
        assertThat(titles()).containsExactly("a", "secret")

        manager.restoreFrom(ByteArrayInputStream(out.toByteArray())) {}
        newProcess()
        assertThat(titles()).containsExactly("a")
    }

    @Test
    fun streamIsRestoredWithoutAnEntry() {
        users = listOf(main, BackupUser(10, 10, UserType.CLONE))
        insert(11, "a")
        insert(12, "b", serial = 10)
        val bytes = exportCurrent()
        users = listOf(main)
        clear()
        insert(13, "c")

        val results = mutableListOf<Int?>()
        manager.restoreFrom(ByteArrayInputStream(bytes)) {
            // The caller needs the result while the process still runs.
            assertThat(restarts).isEqualTo(0)
            results.add(it)
        }
        assertThat(results).containsExactly(1)
        assertThat(restarts).isEqualTo(1)
        newProcess()
        assertThat(titles()).containsExactly("a")

        // Only the layout from before the restore is in the list.
        val safety = manager.list().single()
        assertThat(safety.manifest!!.kind).isEqualTo(BackupKind.SAFETY)
        manager.restore(safety.id)
        newProcess()
        assertThat(titles()).containsExactly("c")
    }

    @Test
    fun secondRestoreIsRefusedUntilTheProcessEnds() {
        insert(11, "a")
        val backup = manager.create("")
        val bytes = exportCurrent()
        var refused = 0
        onRestart = {
            assertThat(LayoutBackupManager.isRestoring()).isTrue()
            assertFails(BackupError.BUSY) {
                manager.restoreFrom(ByteArrayInputStream(bytes)) { throw AssertionError() }
            }
            assertFails(BackupError.BUSY) { manager.restore(backup.id) }
            refused++
        }
        manager.restoreFrom(ByteArrayInputStream(bytes)) {}
        newProcess()
        manager.restore(backup.id)
        assertThat(refused).isEqualTo(2)
        assertThat(restarts).isEqualTo(2)
    }

    @Test
    fun damagedStreamLeavesTheLayoutAlone() {
        insert(11, "a")
        val bytes = exportCurrent()
        clear()
        insert(12, "b")
        for (damaged in listOf(bytes.copyOf(bytes.size / 2), ByteArray(100), ByteArray(0))) {
            assertFails(BackupError.DAMAGED) {
                manager.restoreFrom(ByteArrayInputStream(damaged)) { throw AssertionError() }
            }
        }
        assertThat(restarts).isEqualTo(0)
        assertThat(LayoutBackupManager.isRestoring()).isFalse()
        assertThat(titles()).containsExactly("b")
        assertThat(directory().list()).isEmpty()
    }

    /** Replaces "old" by "new" and stops like a killed process, in or after the commit. */
    private fun interruptedRestore(isCommitted: Boolean) {
        insert(11, "new")
        val restored = File(context.filesDir, "restored.db")
        controller.exportStore(GRID, restored)
        controller.db.execSQL("UPDATE favorites SET title = 'old'")
        directory().mkdirs()
        // Without its sections the app data cannot be applied, which leaves the marker.
        val appData = JSONObject()
        val files = mapOf(GRID to restored)
        if (isCommitted) {
            controller.replaceStores(GRID, files, appData) { putInt("test", 1) }
        } else {
            assertThrows(ModelDbController.RestoreInterrupted::class.java) {
                controller.replaceStores(GRID, files, appData) { throw IllegalStateException() }
            }
            assertThat(context.getDatabasePath("$GRID.before").exists()).isTrue()
        }
        assertThat(File(directory(), "restore.json").exists()).isTrue()
        newProcess()
    }

    @Test
    fun markerWithoutCommitPutsTheOldLayoutBack() {
        interruptedRestore(isCommitted = false)
        assertThat(titles()).containsExactly("old")
        assertThat(File(directory(), "restore.json").exists()).isFalse()
        assertThat(context.getDatabasePath("$GRID.before").exists()).isFalse()
        newProcess()
        assertThat(titles()).containsExactly("old")
    }

    @Test
    fun markerWithCommitKeepsTheNewLayout() {
        interruptedRestore(isCommitted = true)
        assertThat(titles()).containsExactly("new")
        assertThat(prefs.backedUpPrefs.getInt("test", 0)).isEqualTo(1)
    }

    @Test
    fun replacedUnreadableStoreIsKept() {
        insert(11, "a")
        val backup = manager.create("")
        val free = context.getDatabasePath(freeDbName(GRID))
        free.writeText("not a database")
        manager.restore(backup.id)
        assertThat(free.exists()).isFalse()
        assertThat(context.getDatabasePath(freeDbName(GRID) + ".kept").readText())
            .isEqualTo("not a database")
        SQLiteDatabase.deleteDatabase(context.getDatabasePath(freeDbName(GRID) + ".kept"))
    }

    private companion object {
        private const val CUSTOM_GRID = "custom_grid_db"
        val GRID: String = getGridDbFile(5, 8)
        val OTHER_GRID: String = getGridDbFile(6, 8)
    }
}
