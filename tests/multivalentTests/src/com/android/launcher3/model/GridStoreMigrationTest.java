/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model;

import static com.android.launcher3.LauncherFiles.getGridDbFile;
import static com.android.launcher3.WorkspaceFreeMode.freeDbName;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import android.content.res.XmlResourceParser;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.MediumTest;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherFiles;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.pm.UserCache;
import com.android.launcher3.util.SandboxApplication;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.xmlpull.v1.XmlPullParser;

import java.util.HashSet;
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
        controller = new ModelDbController(context, idp, prefs, UserCache.INSTANCE.get(context),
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
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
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
    public void mismatchedSourceMetadataLeavesTargetAlone() {
        seed(SOURCE, "grid");
        seed(TARGET, "old");
        prefs.putSync(LauncherPrefs.WORKSPACE_SIZE.to("4,4"));
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
        verify(TARGET, "old");
        verify(SOURCE, "grid");
    }

    @Test
    public void missingSourceLeavesTargetAlone() {
        seed(TARGET, "old");
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
        verify(TARGET, "old");
        assertEquals(SOURCE, new DeviceGridState(prefs).getDbFile());
    }

    @Test
    public void emptySecondSourceLeavesBothTargetsAlone() {
        seed(SOURCE, "grid");
        try (DatabaseHelper helper = new DatabaseHelper(context, freeDbName(SOURCE), () -> {})) {
            helper.getWritableDatabase();
        }
        seed(TARGET, "old");
        seed(freeDbName(TARGET), "old free");
        assertThrows(CancellationException.class, () -> migrate(7, 6, true));
        verify(TARGET, "old");
        verify(freeDbName(TARGET), "old free");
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
