/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model;

import static com.android.launcher3.LauncherFiles.getGridDbFile;
import static com.android.launcher3.WorkspaceFreeMode.freeDbName;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.res.XmlResourceParser;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.MediumTest;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherFiles;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.allapps.folders.DrawerFolderStore;
import com.android.launcher3.pm.UserCache;
import com.android.launcher3.provider.RestoreDbTask;
import com.android.launcher3.util.SandboxApplication;
import com.android.launcher3.util.WidgetUtils;
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo;
import com.android.launcher3.widget.custom.CustomWidgetManager;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.xmlpull.v1.XmlPullParser;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;

@MediumTest
@RunWith(AndroidJUnit4.class)
public class GridStoreMigrationTest {
    private static final String SOURCE = getGridDbFile(5, 8);
    private static final String TARGET = getGridDbFile(7, 6);

    @Rule public final SandboxApplication context = new SandboxApplication().withModelDependency();

    private final InvariantDeviceProfile idp = mock(InvariantDeviceProfile.class);
    private final ModelDelegate delegate = mock(ModelDelegate.class);
    private LauncherPrefs prefs;
    private ModelDbController controller;

    @Before
    public void setUp() {
        prefs = LauncherPrefs.get(context);
        prefs.removeSync(LauncherPrefs.WORKSPACE_FREE_MODE);
        prefs.getBackedUpPrefs().edit().remove("EMPTY_DATABASE_CREATED@" + SOURCE)
                .remove("EMPTY_DATABASE_CREATED@" + TARGET).commit();
        prefs.putSync(LauncherPrefs.WORKSPACE_SIZE.to("5,8"), LauncherPrefs.DB_FILE.to(SOURCE));
        openController();
    }

    @After
    public void tearDown() {
        prefs.removeSync(LauncherPrefs.WORKSPACE_FREE_MODE);
    }

    private void openController() {
        openController(prefs);
    }

    private void openController(LauncherPrefs preferences) {
        controller = new ModelDbController(context, idp, preferences,
                UserCache.INSTANCE.get(context),
                new LayoutParserFactory(context), () -> {
                    throw new AssertionError("Unexpected legacy migration");
                });
    }

    private void migrate(int columns, int rows, boolean custom) throws Exception {
        idp.numColumns = columns;
        idp.numRows = rows;
        idp.dbFile = getGridDbFile(columns, rows);
        idp.hasCustomGridSize = custom;
        controller.attemptMigrateDb(null, delegate, new GridFit.Grid(columns, rows, false));
    }

    private void seed(String name, String title) {
        try (DatabaseHelper helper = new DatabaseHelper(context, name, () -> {})) {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.execSQL("INSERT INTO favorites (_id,container,itemType,title,screen,cellX,cellY,"
                    + "spanX,spanY,freeX,freeY,freeScale,freeRotation) VALUES "
                    + "(11,-100,2,?,0,4,7,1,1,32,45,1.25,90)", new Object[]{title});
            db.execSQL("INSERT INTO favorites (_id,container,itemType,icon) "
                    + "VALUES (12,11,0,X'0102')");
            db.execSQL("INSERT INTO favorites (_id,container,itemType,screen,cellX,cellY,"
                    + "spanX,spanY,appWidgetId) VALUES (91,-100,5,0,0,0,9,10,57)");
        }
    }

    private void verify(String name, String title) {
        try (DatabaseHelper helper = new DatabaseHelper(context, name, () -> {});
                Cursor c = helper.getReadableDatabase().rawQuery(
                        "SELECT _id,title,container,hex(icon),appWidgetId,freeX,freeY,"
                                + "freeScale,freeRotation FROM favorites ORDER BY _id", null)) {
            assertEquals(3, c.getCount());
            assertTrue(c.moveToNext());
            assertEquals(11, c.getInt(0));
            assertEquals(title, c.getString(1));
            if (name.endsWith("_free.db")) {
                assertEquals(32, c.getInt(5));
                assertEquals(45, c.getInt(6));
                assertEquals(1.25, c.getDouble(7), 0);
                assertEquals(90, c.getInt(8));
            }
            assertTrue(c.moveToNext());
            assertEquals(12, c.getInt(0));
            assertEquals(11, c.getInt(2));
            assertEquals("0102", c.getString(3));
            assertTrue(c.moveToNext());
            assertEquals(91, c.getInt(0));
            assertEquals(57, c.getInt(4));
        }
    }

    private void roundTrip(int x, int y, boolean free) throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        String target = getGridDbFile(x, y);
        seed(target, "old");
        seed(freeDbName(target), "old free");
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(free));
        prefs.getBackedUpPrefs().edit().putBoolean("EMPTY_DATABASE_CREATED@" + target, true)
                .putBoolean("EMPTY_DATABASE_CREATED@" + freeDbName(target), true).commit();
        migrate(x, y, true);
        assertEquals(target, new DeviceGridState(prefs).getDbFile());
        assertEquals(free ? freeDbName(target) : target, controller.getDatabaseName());
        assertFalse(controller.loadDefaultFavoritesIfNecessary());
        assertTrue(controller.generateNewItemId() > 91);
        verify(target, "grid");
        verify(freeDbName(target), "free");
        verify(SOURCE, "grid");
        verify(freeDbName(SOURCE), "free");
        controller.getDb().execSQL("UPDATE favorites SET title='changed' WHERE _id=11");
        migrate(5, 8, false);
        assertEquals(SOURCE, new DeviceGridState(prefs).getDbFile());
        verify(SOURCE, free ? "grid" : "changed");
        verify(freeDbName(SOURCE), free ? "changed" : "free");
    }

    @Test
    public void fitDoesNotConsumeAnotherGridsMark() throws Exception {
        seed(SOURCE, "grid");
        for (GridChangePlanner.Pending pending : List.of(
                new GridChangePlanner.Pending(TARGET, 5, 8),
                new GridChangePlanner.Pending(SOURCE, 4, 8),
                new GridChangePlanner.Pending(SOURCE, 5, 7))) {
            idp.pendingGridChange = pending;
            migrate(5, 8, false);
            controller.fitWorkspace(new GridFit.Grid(5, 8, false));
            assertEquals(pending, idp.pendingGridChange);
        }
    }

    @Test
    public void widgetMinimumAfterRestartAcrossFiles() throws Exception {
        checkWidgetMigration(getGridDbFile(4, 5), true);
    }

    @Test
    public void widgetMinimumAfterRestartFromCustomToNamedInSameFile() throws Exception {
        prefs.getBackedUpPrefs().edit().putString("custom_grid_db", SOURCE).commit();
        checkWidgetMigration(SOURCE, false);
    }

    @Test
    public void widgetMinimumAfterRestartFromNamedToCustomInSameFile() throws Exception {
        String named = getGridDbFile(4, 5);
        prefs.putSync(LauncherPrefs.DB_FILE.to(named));
        checkWidgetMigration(named, true);
    }

    private void seedWidgetBelowMinimum() {
        ComponentName provider = new ComponentName("test", "test.Widget");
        AppWidgetManager widgets = context.spyService(AppWidgetManager.class);
        doReturn(List.of(WidgetUtils.createAppWidgetProviderInfo(provider)))
                .when(widgets)
                .getInstalledProvidersForProfile(Process.myUserHandle());
        LauncherAppWidgetProviderInfo info =
                CustomWidgetManager.INSTANCE.get(context).getWidgetProvider(provider);
        info.label = "Widget";
        info.minSpanX = 3;
        info.minSpanY = 3;
        long serial = UserCache.INSTANCE.get(context).getSerialNumberForUser(Process.myUserHandle());
        String published = new DeviceGridState(prefs).getDbFile();
        try (DatabaseHelper helper = new DatabaseHelper(context, published, () -> {})) {
            helper.getWritableDatabase().execSQL("INSERT INTO favorites (_id,container,itemType,"
                    + "screen,cellX,cellY,spanX,spanY,appWidgetId,appWidgetProvider,profileId) "
                    + "VALUES (91,-100,5,0,0,7,5,1,-101,?,?)",
                    new Object[]{provider.flattenToString(), serial});
        }
    }

    @Test
    public void dockChangeAfterRestartLeavesCustomGridWidgetAlone() throws Exception {
        seedWidgetBelowMinimum();
        idp.dbFile = SOURCE;
        idp.numColumns = 5;
        idp.numRows = 8;
        idp.hasCustomGridSize = true;
        idp.numDatabaseHotseatIcons = 4;
        prefs.putSync(LauncherPrefs.GRID_NAME.to("grid"),
                LauncherPrefs.DEVICE_TYPE.to(idp.deviceType), LauncherPrefs.HOTSEAT_COUNT.to(5),
                LauncherPrefs.GRID_COLUMNS.to(5), LauncherPrefs.GRID_ROWS.to(8));
        prefs.getBackedUpPrefs().edit().putString("custom_grid_db", SOURCE).commit();
        openController();
        idp.pendingGridChange = GridChangePlanner.pendingAfterRestart(prefs, idp, "grid");
        assertNull(idp.pendingGridChange);
        GridFit.Grid grid = new GridFit.Grid(5, 8, false);
        controller.attemptMigrateDb(null, delegate, grid);
        controller.fitWorkspace(grid);
        assertEquals(4, new DeviceGridState(prefs).getNumHotseat());
        try (Cursor c = controller.getDb().rawQuery(
                "SELECT screen,cellX,cellY,spanX,spanY FROM favorites WHERE _id=91", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0, c.getInt(0));
            assertEquals(0, c.getInt(1));
            assertEquals(7, c.getInt(2));
            assertEquals(5, c.getInt(3));
            assertEquals(1, c.getInt(4));
        }
    }

    @Test
    public void fitStandInKeepsWidgetMinimumForRetry() throws Exception {
        seedWidgetBelowMinimum();
        try (DatabaseHelper helper = new DatabaseHelper(context, TARGET, () -> {})) {
            helper.getWritableDatabase().execSQL("CREATE TRIGGER reject_copy BEFORE INSERT "
                    + "ON favorites BEGIN SELECT RAISE(ABORT, 'reject'); END");
        }
        GridChangePlanner.Pending pending = new GridChangePlanner.Pending(TARGET, 7, 6);
        idp.pendingGridChange = pending;
        migrate(7, 6, true);
        assertTrue(controller.isStandInStore());
        controller.fitWorkspace(new GridFit.Grid(7, 6, false));
        assertEquals(pending, idp.pendingGridChange);
        controller.getDb().execSQL("DROP TRIGGER reject_copy");
        migrate(7, 6, true);
        assertFalse(controller.isStandInStore());
        assertNull(idp.pendingGridChange);
        try (Cursor c = controller.getDb().rawQuery(
                "SELECT spanY FROM favorites WHERE _id=91", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(3, c.getInt(0));
        }
    }

    private void checkWidgetMigration(String target, boolean custom) throws Exception {
        seedWidgetBelowMinimum();
        String published = new DeviceGridState(prefs).getDbFile();
        idp.dbFile = target;
        idp.numColumns = 4;
        idp.numRows = 5;
        idp.hasCustomGridSize = custom;
        GridChangePlanner.Review review = controller.previewGridChange(idp);
        assertEquals(3, review.getStores().get(target).getMinimums().get(91).getHeight());
        assertEquals(1, review.getMoved());
        assertEquals(1, review.getShrunk());
        assertEquals(1, review.getGrown());

        prefs.putSync(LauncherPrefs.GRID_NAME.to("grid"),
                LauncherPrefs.DEVICE_TYPE.to(idp.deviceType),
                LauncherPrefs.GRID_COLUMNS.to(custom ? 4 : 0),
                LauncherPrefs.GRID_ROWS.to(custom ? 5 : 0));
        openController();
        idp.pendingGridChange = GridChangePlanner.pendingAfterRestart(prefs, idp, "grid");
        assertEquals(new GridChangePlanner.Pending(target, 4, 5), idp.pendingGridChange);
        controller.attemptMigrateDb(null, delegate, review.getGrid());
        if (target.equals(published)) {
            assertEquals(new GridChangePlanner.Pending(target, 4, 5), idp.pendingGridChange);
            try (Cursor c = controller.getDb().rawQuery(
                    "SELECT spanY FROM favorites WHERE _id=91", null)) {
                assertTrue(c.moveToFirst());
                assertEquals(1, c.getInt(0));
            }
        }
        controller.fitWorkspace(review.getGrid());
        assertEquals("4,5", prefs.get(LauncherPrefs.WORKSPACE_SIZE));
        assertNull(idp.pendingGridChange);
        assertNull(GridChangePlanner.pendingAfterRestart(prefs, idp, "grid"));
        try (Cursor c = controller.getDb().rawQuery(
                "SELECT screen,cellX,cellY,spanX,spanY FROM favorites WHERE _id=91", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(review.getMoved(),
                    c.getInt(0) != 0 || c.getInt(1) != 0 || c.getInt(2) != 7 ? 1 : 0);
            assertEquals(review.getShrunk(), c.getInt(3) < 5 ? 1 : 0);
            assertEquals(review.getGrown(), c.getInt(4) > 1 ? 1 : 0);
            assertEquals(4, c.getInt(3));
            assertEquals(3, c.getInt(4));
        }
    }

    @Test
    public void announcedCountsMatchOnlyTheShownStoreAfterRepair() throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        try (DatabaseHelper helper = new DatabaseHelper(context, freeDbName(SOURCE), () -> {})) {
            helper.getWritableDatabase().execSQL("UPDATE favorites SET cellY=2 WHERE _id=11");
        }
        idp.dbFile = SOURCE;
        InvariantDeviceProfile target = mock(InvariantDeviceProfile.class);
        target.dbFile = TARGET;
        target.numColumns = 7;
        target.numRows = 6;
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true));
        GridChangePlanner.Review free = controller.previewGridChange(target);
        assertEquals(freeDbName(TARGET), free.getActive());
        assertEquals(0, free.getMoved());
        assertEquals(1, free.getShrunk());
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(false));
        GridChangePlanner.Review grid = controller.previewGridChange(target);
        assertEquals(TARGET, grid.getActive());
        assertTrue(grid.getBlocked().isEmpty());
        assertTrue(grid.getMoved() > 0);
        assertEquals(1, grid.getShrunk());

        idp.dbFile = TARGET;
        idp.pendingGridChange = new GridChangePlanner.Pending(TARGET, 7, 6);
        idp.numColumns = 7;
        idp.numRows = 6;
        idp.hasCustomGridSize = true;
        controller.attemptMigrateDb(null, delegate, grid.getGrid());
        controller.fitWorkspace(grid.getGrid());
        for (GridChangePlanner.Review review : new GridChangePlanner.Review[]{grid, free}) {
            int moved = 0;
            int shrunk = 0;
            int folderY = review == grid ? 7 : 2;
            try (DatabaseHelper helper = new DatabaseHelper(context, review.getActive(), () -> {});
                    Cursor c = helper.getReadableDatabase().rawQuery(
                            "SELECT _id,screen,cellX,cellY,spanX,spanY FROM favorites "
                                    + "WHERE container=-100", null)) {
                assertEquals(2, c.getCount());
                while (c.moveToNext()) {
                    boolean folder = c.getInt(0) == 11;
                    if (c.getInt(1) != 0 || c.getInt(2) != (folder ? 4 : 0)
                            || c.getInt(3) != (folder ? folderY : 0)) moved++;
                    if (c.getInt(4) < (folder ? 1 : 9) || c.getInt(5) < (folder ? 1 : 10)) {
                        shrunk++;
                    }
                }
            }
            assertEquals(review.getMoved(), moved);
            assertEquals(review.getShrunk(), shrunk);
        }
    }

    @Test
    public void listedCustomAndBack() throws Exception {
        roundTrip(6, 8, true);
    }

    @Test
    public void unlistedCustomAndBack() throws Exception {
        roundTrip(7, 6, false);
    }

    @Test
    public void secondStoreCorruptionRollsBackAndRetryUsesOriginal() throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        String freeTarget = freeDbName(TARGET);
        seed(freeTarget, "old");
        try (DatabaseHelper helper = new DatabaseHelper(context, freeTarget, () -> {})) {
            helper.getWritableDatabase().execSQL("CREATE TRIGGER corrupt AFTER UPDATE OF cellX "
                    + "ON favorites BEGIN UPDATE favorites SET title='wrong' WHERE _id=11; END");
        }
        when(idp.setGridSize(5, 8)).thenReturn(true);
        idp.pendingGridChange = new GridChangePlanner.Pending(TARGET, 7, 6);
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
        assertNull(idp.pendingGridChange);
        assertEquals(SOURCE, controller.getDatabaseName());
        assertEquals(SOURCE, new DeviceGridState(prefs).getDbFile());
        assertEquals("5,8", prefs.get(LauncherPrefs.WORKSPACE_SIZE));
        verify(SOURCE, "grid");
        verify(freeDbName(SOURCE), "free");
        verify(freeTarget, "old");
        try (DatabaseHelper helper = new DatabaseHelper(context, freeTarget, () -> {})) {
            helper.getWritableDatabase().execSQL("DROP TRIGGER corrupt");
        }
        controller.getDb().execSQL("UPDATE favorites SET title='new' WHERE _id=11");
        migrate(7, 6, true);
        verify(TARGET, "new");
        verify(freeTarget, "free");
    }

    /** Stores [pages] and opens a controller whose writes of them can be made to fail. */
    private HomePagesTest.FailingStorage openWithFailingPages(String pages) {
        prefs.putSync(LauncherPrefs.HOME_PAGES.to(pages));
        HomePagesTest.FailingStorage storage =
                new HomePagesTest.FailingStorage(prefs.getBackedUpPrefs());
        LauncherPrefs failing = spy(prefs);
        doReturn(storage).when(failing).getBackedUpPrefs();
        openController(failing);
        return storage;
    }

    @Test
    public void freeStoreIsNotMadeWithoutItsPages() {
        seed(SOURCE, "grid");
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true));
        String pages = "{\"" + SOURCE + "\":{\"order\":[1,0]}}";
        openWithFailingPages(pages).setFailures(1);
        assertEquals(SOURCE, controller.getDatabaseName());
        assertFalse(context.getDatabasePath(freeDbName(SOURCE)).exists());
        assertEquals(pages, prefs.get(LauncherPrefs.HOME_PAGES));
    }

    @Test
    public void switchToFreeStoreWithoutItsPagesStaysOnTheOpenStore() {
        seed(SOURCE, "grid");
        String pages = "{\"" + SOURCE + "\":{\"order\":[1,0]}}";
        HomePagesTest.FailingStorage storage = openWithFailingPages(pages);
        assertEquals(SOURCE, controller.getDatabaseName());
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true));
        storage.setFailures(1);
        controller.switchActiveStore();
        assertEquals(SOURCE, controller.getDatabaseName());
        assertFalse(context.getDatabasePath(freeDbName(SOURCE)).exists());
        assertEquals(pages, prefs.get(LauncherPrefs.HOME_PAGES));
    }

    @Test
    public void gridChangeWithoutItsPagesIsGivenUp() throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        seed(TARGET, "old");
        String pages = "{\"" + SOURCE + "\":{\"order\":[1,0]},\"" + TARGET
                + "\":{\"keep\":[7]}}";
        HomePagesTest.FailingStorage storage = openWithFailingPages(pages);
        when(idp.setGridSize(5, 8)).thenReturn(true);
        storage.setFailures(1);
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
        assertEquals(SOURCE, new DeviceGridState(prefs).getDbFile());
        assertEquals(pages, prefs.get(LauncherPrefs.HOME_PAGES));
        verify(TARGET, "old");
        verify(SOURCE, "grid");
        verify(freeDbName(SOURCE), "free");

        migrate(7, 6, true);
        verify(TARGET, "grid");
        JSONObject stored = new JSONObject(prefs.get(LauncherPrefs.HOME_PAGES));
        assertEquals("{\"order\":[1,0]}", stored.getJSONObject(TARGET).toString());
        assertEquals("{\"order\":[1,0]}", stored.getJSONObject(SOURCE).toString());
    }

    @Test
    public void restartWithBothCopiesButOldStateReplaysSource() throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        migrate(7, 6, true);
        controller.getDb().close();
        // Simulate process death after both commits but before preference publication.
        prefs.getBackedUpPrefs().edit()
                .putString(LauncherPrefs.DB_FILE.getSharedPrefKey(), SOURCE)
                .putString(LauncherPrefs.WORKSPACE_SIZE.getSharedPrefKey(), "5,8")
                .remove("custom_grid_db").commit();
        openController();
        controller.getDb().execSQL("UPDATE favorites SET title='new' WHERE _id=11");
        migrate(7, 6, true);
        verify(TARGET, "new");
        verify(freeDbName(TARGET), "free");
        assertTrue(controller.generateNewItemId() > 91);
    }

    @Test
    public void sameFileWithStaleFlagIsNotReset() throws Exception {
        seed(SOURCE, "grid");
        prefs.getBackedUpPrefs().edit().putBoolean("EMPTY_DATABASE_CREATED@" + SOURCE, true)
                .commit();
        migrate(5, 8, true);
        assertFalse(controller.loadDefaultFavoritesIfNecessary());
        verify(SOURCE, "grid");
        migrate(5, 8, false);
        verify(SOURCE, "grid");
    }

    @Test
    public void goGridWithOverriddenDimensionsMigratesToCustom() throws Exception {
        String go = LauncherFiles.LAUNCHER_DB;
        seed(go, "grid");
        seed(TARGET, "old");
        prefs.putSync(LauncherPrefs.DB_FILE.to(go), LauncherPrefs.WORKSPACE_SIZE.to("4,4"));
        migrate(7, 6, true);
        assertEquals(TARGET, controller.getDatabaseName());
        verify(TARGET, "grid");
        verify(go, "grid");
    }

    @Test
    public void missingSourceLeavesTargetAloneAndNextLoadOpensOriginalGrid() throws Exception {
        seed(TARGET, "old");
        when(idp.setGridSize(5, 8)).thenReturn(true);
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
        verify(TARGET, "old");
        assertEquals(SOURCE, new DeviceGridState(prefs).getDbFile());

        // Simulate the profile rollback scheduled by the cancelled migration.
        migrate(5, 8, false);
        assertEquals(SOURCE, controller.getDatabaseName());
        assertTrue(prefs.getBackedUpPrefs().getBoolean("EMPTY_DATABASE_CREATED@" + SOURCE, false));
        verify(TARGET, "old");
    }

    @Test
    public void emptySecondSourceReplacesStaleFreeRows() throws Exception {
        seed(SOURCE, "grid");
        try (DatabaseHelper helper = new DatabaseHelper(context, freeDbName(SOURCE), () -> {})) {
            helper.getWritableDatabase();
        }
        seed(TARGET, "old");
        seed(freeDbName(TARGET), "old free");
        migrate(7, 6, true);
        verify(TARGET, "grid");
        try (DatabaseHelper helper = new DatabaseHelper(context, freeDbName(TARGET), () -> {})) {
            assertEquals(0, android.database.DatabaseUtils.queryNumEntries(
                    helper.getReadableDatabase(), "favorites"));
        }
    }

    @Test
    public void freeOnlySourceSeedsBothListedStores() throws Exception {
        seed(freeDbName(SOURCE), "free");
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true));
        assertEquals(freeDbName(SOURCE), controller.getDatabaseName());
        migrate(6, 8, false);
        verify(getGridDbFile(6, 8), "free");
        verify(freeDbName(getGridDbFile(6, 8)), "free");
        verify(freeDbName(SOURCE), "free");
    }

    @Test
    public void listedToListedCopiesBothWithoutLegacyMigration() throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        migrate(6, 8, false);
        verify(getGridDbFile(6, 8), "grid");
        verify(freeDbName(getGridDbFile(6, 8)), "free");
    }

    @Test
    public void compatibleOverrideKeepsRows() throws Exception {
        seed(SOURCE, "grid");
        prefs.putSync(LauncherPrefs.WORKSPACE_SIZE.to("4,4"));
        idp.numColumns = 4;
        idp.numRows = 4;
        idp.dbFile = SOURCE;
        controller.attemptMigrateDb(null, delegate, new GridFit.Grid(4, 4, false));
        verify(SOURCE, "grid");
    }

    @Test
    public void emptyGridIsNotRepopulated() throws Exception {
        try (DatabaseHelper helper = new DatabaseHelper(context, SOURCE, () -> {})) {
            helper.getWritableDatabase();
        }
        seed(TARGET, "old");
        migrate(7, 6, true);
        assertFalse(controller.loadDefaultFavoritesIfNecessary());
        assertEquals(0, android.database.DatabaseUtils.queryNumEntries(
                controller.getDb(), "favorites"));
    }

    @Test
    public void olderSourceWithFewerColumnsAndOlderTarget() throws Exception {
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(
                context.getDatabasePath(SOURCE), null)) {
            db.execSQL("CREATE TABLE favorites "
                    + "(_id INTEGER PRIMARY KEY, title TEXT, container INTEGER)");
            db.execSQL("INSERT INTO favorites VALUES (15, 'kept', 11)");
            db.setVersion(DatabaseHelper.SCHEMA_VERSION - 1);
        }
        seed(TARGET, "old");
        try (DatabaseHelper helper = new DatabaseHelper(context, TARGET, () -> {})) {
            helper.getWritableDatabase().setVersion(DatabaseHelper.SCHEMA_VERSION - 1);
        }
        migrate(7, 6, true);
        try (Cursor c = controller.getDb().rawQuery(
                "SELECT title FROM favorites WHERE _id=15", null)) {
            assertTrue(c.moveToFirst());
            assertEquals("kept", c.getString(0));
        }
    }

    @Test
    public void newerActiveStoreUsesNormalDowngrade() throws Exception {
        seed(SOURCE, "grid");
        try (DatabaseHelper helper = new DatabaseHelper(context, SOURCE, () -> {})) {
            helper.getWritableDatabase().setVersion(DatabaseHelper.SCHEMA_VERSION + 1);
        }
        assertEquals(SOURCE, controller.getDatabaseName());
        assertEquals(DatabaseHelper.SCHEMA_VERSION, controller.getDb().getVersion());
        migrate(5, 8, false);
    }

    @Test
    public void newerSourceIsUntouchedAndDestinationGetsDefaults() throws Exception {
        seed(SOURCE, "grid");
        try (DatabaseHelper helper = new DatabaseHelper(context, SOURCE, () -> {})) {
            helper.getWritableDatabase().setVersion(DatabaseHelper.SCHEMA_VERSION + 1);
        }
        migrate(7, 6, true);
        assertEquals(TARGET, controller.getDatabaseName());
        assertEquals(TARGET, new DeviceGridState(prefs).getDbFile());
        assertTrue(needsDefaults(TARGET));
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(
                context.getDatabasePath(SOURCE), null)) {
            assertEquals(DatabaseHelper.SCHEMA_VERSION + 1, db.getVersion());
        }
        migrate(5, 8, false);
        assertEquals(SOURCE, controller.getDatabaseName());
        assertTrue(context.getDatabasePath(SOURCE + ".kept").exists());
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                context.getDatabasePath(SOURCE + ".kept").getPath(), null,
                SQLiteDatabase.OPEN_READONLY);
                Cursor c = db.rawQuery("SELECT title FROM favorites WHERE _id=11", null)) {
            assertEquals(DatabaseHelper.SCHEMA_VERSION + 1, db.getVersion());
            assertTrue(c.moveToFirst());
            assertEquals("grid", c.getString(0));
        }
    }

    @Test
    public void unreadableSourceIsNotRepairedOrReplaced() throws Exception {
        seed(SOURCE, "grid");
        try (DatabaseHelper helper = new DatabaseHelper(context, SOURCE, () -> {})) {
            helper.getWritableDatabase().execSQL("ALTER TABLE favorites RENAME TO saved");
        }
        when(idp.setGridSize(5, 8)).thenReturn(true);
        migrate(7, 6, true);
        assertEquals(TARGET, controller.getDatabaseName());
        assertEquals(TARGET, new DeviceGridState(prefs).getDbFile());
        assertTrue(needsDefaults(TARGET));
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(
                context.getDatabasePath(SOURCE), null);
                Cursor c = db.rawQuery("SELECT title FROM saved WHERE _id=11", null)) {
            assertTrue(c.moveToFirst());
            assertEquals("grid", c.getString(0));
        }
    }

    private void failCopyInFixedLandscape() throws Exception {
        seed(SOURCE, "grid");
        seed(TARGET, "old");
        prefs.getBackedUpPrefs().edit().putString("custom_grid_db", SOURCE).commit();
        idp.isFixedLandscape = true;
        try (DatabaseHelper helper = new DatabaseHelper(context, TARGET, () -> {})) {
            helper.getWritableDatabase().execSQL("CREATE TRIGGER reject_copy BEFORE INSERT "
                    + "ON favorites BEGIN SELECT RAISE(ABORT, 'reject'); END");
        }
        migrate(7, 6, false);
        assertEquals(TARGET, controller.getOpenStoreName());
        assertEquals(SOURCE, new DeviceGridState(prefs).getDbFile());
        assertEquals("5,8", prefs.get(LauncherPrefs.WORKSPACE_SIZE));
        assertEquals(SOURCE, prefs.getBackedUpPrefs().getString("custom_grid_db", null));
        verify(TARGET, "old");
        verify(SOURCE, "grid");
    }

    @Test
    public void standInIsNeverThePreviewSource() throws Exception {
        failCopyInFixedLandscape();
        controller.getDb().execSQL("DELETE FROM favorites");
        GridChangePlanner.Review review = controller.previewGridChange(idp);
        assertEquals(SOURCE, review.getSource());
        assertEquals(2, review.getStores().get(TARGET).getItems().size());
        assertTrue(controller.isStandInStore());
        verify(SOURCE, "grid");
    }

    @Test
    public void fixedLandscapeCopyFailureRetriesOnNextLoad() throws Exception {
        failCopyInFixedLandscape();
        controller.getDb().execSQL("DROP TRIGGER reject_copy");
        migrate(7, 6, false);
        assertEquals(TARGET, new DeviceGridState(prefs).getDbFile());
        verify(TARGET, "grid");
        verify(SOURCE, "grid");
    }

    @Test
    public void unpublishedGridSwitchesItsOwnLayoutAndReturnsToOriginalWidgets() throws Exception {
        failCopyInFixedLandscape();
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true));
        controller.switchActiveStore();
        assertEquals(freeDbName(TARGET), controller.getDatabaseName());
        controller.clearFreeStore();
        assertEquals(freeDbName(TARGET), controller.getOpenStoreName());
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(false));
        controller.switchActiveStore();
        assertEquals(TARGET, controller.getDatabaseName());
        migrate(5, 8, false);
        assertEquals(SOURCE, controller.getDatabaseName());
        verify(SOURCE, "grid");
    }

    @Test
    public void unpublishedGridSkipsGhostCleanup() throws Exception {
        failCopyInFixedLandscape();
        // Any cleanup query against this session would fail.
        controller.getDb().execSQL("ALTER TABLE favorites RENAME TO saved");
        controller.removeGhostWidgets();
        verify(SOURCE, "grid");
    }

    @Test
    public void corruptTargetSiblingIsMovedAside() throws Exception {
        seed(SOURCE, "grid");
        seed(freeDbName(SOURCE), "free");
        String sibling = freeDbName(TARGET);
        seed(sibling, "old");
        try (DatabaseHelper helper = new DatabaseHelper(context, sibling, () -> {})) {
            helper.getWritableDatabase().execSQL("ALTER TABLE favorites RENAME TO saved");
        }
        migrate(7, 6, true);
        verify(TARGET, "grid");
        verify(sibling, "free");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                context.getDatabasePath(sibling + ".kept").getPath(), null,
                SQLiteDatabase.OPEN_READONLY);
                Cursor c = db.rawQuery("SELECT title FROM saved WHERE _id=11", null)) {
            assertTrue(c.moveToFirst());
            assertEquals("old", c.getString(0));
        }
    }

    @Test
    public void newerSameGridRestoreUsesHelperDowngrade() throws Exception {
        seed(SOURCE, "grid");
        seed(TARGET, "old");
        try (DatabaseHelper helper = new DatabaseHelper(context, SOURCE, () -> {})) {
            helper.getWritableDatabase().setVersion(DatabaseHelper.SCHEMA_VERSION + 1);
        }
        RestoreDbTask.setPending(context);
        migrate(5, 8, false);
        assertFalse(RestoreDbTask.isPending(context));
        assertFalse(context.getDatabasePath(TARGET).exists());
        assertEquals(DatabaseHelper.SCHEMA_VERSION, controller.getDb().getVersion());
    }

    @Test
    public void customGridReturnsToGoDefault() throws Exception {
        seed(SOURCE, "grid");
        migrate(7, 6, true);
        idp.dbFile = LauncherFiles.LAUNCHER_DB;
        idp.numColumns = 4;
        idp.numRows = 4;
        idp.hasCustomGridSize = false;
        controller.attemptMigrateDb(null, delegate, new GridFit.Grid(4, 4, false));
        assertEquals(LauncherFiles.LAUNCHER_DB, new DeviceGridState(prefs).getDbFile());
        verify(LauncherFiles.LAUNCHER_DB, "grid");
    }

    private void migrateWithBadSibling(boolean free, boolean restore) throws Exception {
        String sibling = free ? SOURCE : freeDbName(SOURCE);
        seed(free ? freeDbName(SOURCE) : SOURCE, "active");
        seed(sibling, "inactive");
        try (DatabaseHelper helper = new DatabaseHelper(context, sibling, () -> {})) {
            helper.getWritableDatabase().execSQL("ALTER TABLE favorites RENAME TO saved");
        }
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(free));
        if (restore) RestoreDbTask.setPending(context);
        migrate(7, 6, true);
        assertFalse(RestoreDbTask.isPending(context));
        verify(TARGET, "active");
        verify(freeDbName(TARGET), "active");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                context.getDatabasePath(sibling).getPath(), null, SQLiteDatabase.OPEN_READONLY);
                Cursor c = db.rawQuery("SELECT title FROM saved WHERE _id=11", null)) {
            assertTrue(c.moveToFirst());
            assertEquals("inactive", c.getString(0));
        }
    }

    @Test
    public void badFreeSiblingUsesActiveGrid() throws Exception {
        migrateWithBadSibling(false, false);
    }

    @Test
    public void badGridSiblingUsesActiveFreeStore() throws Exception {
        migrateWithBadSibling(true, false);
    }

    @Test
    public void restoreWithBadGridSiblingUsesActiveFreeStore() throws Exception {
        migrateWithBadSibling(true, true);
    }

    @Test
    public void newerTargetIsRecreatedFromSource() throws Exception {
        seed(SOURCE, "grid");
        seed(TARGET, "old");
        try (DatabaseHelper helper = new DatabaseHelper(context, TARGET, () -> {})) {
            helper.getWritableDatabase().setVersion(DatabaseHelper.SCHEMA_VERSION + 1);
        }
        migrate(7, 6, true);
        verify(SOURCE, "grid");
        verify(TARGET, "grid");
        assertEquals(TARGET, controller.getDatabaseName());
        assertTrue(context.getDatabasePath(TARGET + ".kept").exists());
    }

    private boolean needsDefaults(String name) {
        return prefs.getBackedUpPrefs().getBoolean("EMPTY_DATABASE_CREATED@" + name, false);
    }

    @Test
    public void flaggedEmptyGridCarriesDefaultsAcrossMigration() throws Exception {
        assertEquals(SOURCE, controller.getDatabaseName());
        assertTrue(needsDefaults(SOURCE));
        migrate(7, 6, true);
        assertTrue(needsDefaults(TARGET));
    }

    @Test
    public void firstFreeCopyNeedsDefaults() throws Exception {
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(true));
        assertEquals(freeDbName(SOURCE), controller.getDatabaseName());
        assertTrue(needsDefaults(freeDbName(SOURCE)));
    }

    @Test
    public void emptyFileNameReplacesPreviouslyOpenedHelper() throws Exception {
        seed(SOURCE, "grid");
        assertEquals(SOURCE, controller.getDatabaseName());
        prefs.putSync(LauncherPrefs.DB_FILE.to(""));
        migrate(7, 6, true);
        assertEquals(TARGET, controller.getDatabaseName());
        verify(SOURCE, "grid");
    }

    @Test
    public void emptyFileNameWithPendingRestoreOpensDestination() throws Exception {
        prefs.putSync(LauncherPrefs.DB_FILE.to(""));
        RestoreDbTask.setPending(context);
        migrate(7, 6, true);
        assertFalse(RestoreDbTask.isPending(context));
        assertEquals(TARGET, controller.getDatabaseName());
        assertTrue(needsDefaults(TARGET));
    }

    @Test
    public void missingRestoreSourceUsesClampedDestination() throws Exception {
        prefs.putSync(LauncherPrefs.DB_FILE.to(getGridDbFile(10, 10)),
                LauncherPrefs.WORKSPACE_SIZE.to("10,10"));
        RestoreDbTask.setPending(context);
        when(idp.setGridSize(10, 10)).thenReturn(true);
        migrate(7, 6, true);
        assertFalse(RestoreDbTask.isPending(context));
        assertEquals(TARGET, controller.getDatabaseName());
        assertTrue(needsDefaults(TARGET));
    }

    @Test
    public void fixedLandscapeIgnoresRollbackAndKeepsExistingDestination() throws Exception {
        idp.isFixedLandscape = true;
        when(idp.setGridSize(5, 8)).thenReturn(true);
        seed(TARGET, "old");
        migrate(7, 6, false);
        assertEquals(TARGET, controller.getDatabaseName());
        assertFalse(needsDefaults(TARGET));
        verify(TARGET, "old");
    }

    @Test
    public void failedRollbackCommitStillOpensDestination() throws Exception {
        when(idp.setGridSize(5, 8)).thenReturn(false);
        migrate(7, 6, true);
        assertEquals(TARGET, controller.getDatabaseName());
        assertTrue(needsDefaults(TARGET));
    }

    @Test
    public void xmlPreviewWithNullDestinationOpensDatabase() throws Exception {
        prefs.putSync(LauncherPrefs.DB_FILE.to(""));
        idp.dbFile = null;
        idp.numColumns = 5;
        idp.numRows = 8;
        controller.attemptMigrateDb(null, delegate, new GridFit.Grid(5, 8, false));
        assertTrue(controller.getDb().isOpen());
    }

    @Test
    public void restoreSchedulesFolderRelinkIndependently() {
        RestoreDbTask.setPending(context);
        prefs.putSync(LauncherPrefs.IS_FIRST_LOAD_AFTER_RESTORE.to(false));
        assertTrue(prefs.get(DrawerFolderStore.RELINK_PENDING));
    }

    @Test
    public void gridFilesMatchBackup() throws Exception {
        Set<String> expected = new HashSet<>();
        for (int x = 2; x <= 10; x++) {
            for (int y = 2; y <= 10; y++) {
                assertTrue(expected.add(getGridDbFile(x, y)));
            }
        }
        assertTrue(expected.contains("launcher.db"));
        expected.addAll(java.util.Arrays.asList("launcher_11_by_5.db", "launcher_13_by_6.db",
                "launcher_16_by_8.db", "launcher_22_by_11.db"));
        assertEquals(expected, new HashSet<>(LauncherFiles.GRID_DB_FILES));
        assertEquals(expected.size(), LauncherFiles.GRID_DB_FILES.size());
        Set<String> backup = new HashSet<>();
        try (XmlResourceParser xml = context.getResources().getXml(R.xml.backupscheme)) {
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.getEventType() == XmlPullParser.START_TAG
                        && "database".equals(xml.getAttributeValue(null, "domain"))) {
                    assertTrue(backup.add(xml.getAttributeValue(null, "path")));
                }
            }
        }
        assertEquals(expected, backup);
    }
}
