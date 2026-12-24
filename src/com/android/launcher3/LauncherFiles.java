package com.android.launcher3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Central list of files the Launcher writes to the application data directory.
 *
 * To add a new Launcher file, create a String constant referring to the filename, and add it to
 * ALL_FILES, as shown below.
 */
public class LauncherFiles {

    private static final String XML = ".xml";

    public static final String LAUNCHER_DB = "launcher.db";
    public static final String LAUNCHER_5_BY_10_DB = "launcher_5_by_10.db";
    public static final String LAUNCHER_5_BY_8_DB = "launcher_5_by_8.db";
    public static final String LAUNCHER_6_BY_10_DB = "launcher_6_by_10.db";
    public static final String LAUNCHER_6_BY_8_DB = "launcher_6_by_8.db";
    public static final String LAUNCHER_5_BY_7_DB = "launcher_5_by_7.db";
    public static final String LAUNCHER_6_BY_6_DB = "launcher_6_by_6.db";
    public static final String LAUNCHER_6_BY_5_DB = "launcher_6_by_5.db";
    public static final String LAUNCHER_4_BY_5_DB = "launcher_4_by_5.db";
    public static final String LAUNCHER_4_BY_6_DB = "launcher_4_by_6.db";
    public static final String LAUNCHER_5_BY_6_DB = "launcher_5_by_6.db";
    public static final String LAUNCHER_4_BY_4_DB = "launcher_4_by_4.db";
    public static final String LAUNCHER_3_BY_3_DB = "launcher_3_by_3.db";
    public static final String LAUNCHER_2_BY_2_DB = "launcher_2_by_2.db";
    public static final String LAUNCHER_7_BY_3_DB = "launcher_7_by_3.db";
    public static final String LAUNCHER_8_BY_3_DB = "launcher_8_by_3.db";
    public static final String LAUNCHER_10_BY_5_DB = "launcher_10_by_5.db";
    public static final String LAUNCHER_11_BY_5_DB = "launcher_11_by_5.db";
    public static final String LAUNCHER_13_BY_6_DB = "launcher_13_by_6.db";
    public static final String LAUNCHER_16_BY_8_DB = "launcher_16_by_8.db";
    public static final String LAUNCHER_22_BY_11_DB = "launcher_22_by_11.db";

    public static final String BACKUP_DB = "backup.db";
    public static final String SHARED_PREFERENCES_KEY = "com.android.launcher3.prefs";
    public static final String MANAGED_USER_PREFERENCES_KEY =
            "com.android.launcher3.managedusers.prefs";
    // This preference file is not backed up to cloud.
    public static final String DEVICE_PREFERENCES_KEY = "com.android.launcher3.device.prefs";

    public static final String WIDGET_PREVIEWS_DB = "widgetpreviews.db";
    public static final String APP_ICONS_DB = "app_icons.db";

    public static String getGridDbFile(int columns, int rows) {
        return columns == 5 && rows == 5
                ? LAUNCHER_DB : "launcher_" + columns + "_by_" + rows + ".db";
    }

    private static List<String> createGridDbFiles() {
        ArrayList<String> files = new ArrayList<>();
        for (int columns = 2; columns <= 10; columns++) {
            for (int rows = 2; rows <= 10; rows++) {
                files.add(getGridDbFile(columns, rows));
            }
        }
        Collections.addAll(files, LAUNCHER_11_BY_5_DB, LAUNCHER_13_BY_6_DB,
                LAUNCHER_16_BY_8_DB, LAUNCHER_22_BY_11_DB);
        return Collections.unmodifiableList(files);
    }

    public static final List<String> GRID_DB_FILES = createGridDbFiles();

    public static final List<String> OTHER_FILES = Collections.unmodifiableList(Arrays.asList(
            BACKUP_DB,
            SHARED_PREFERENCES_KEY + XML,
            WIDGET_PREVIEWS_DB,
            MANAGED_USER_PREFERENCES_KEY + XML,
            DEVICE_PREFERENCES_KEY + XML,
            APP_ICONS_DB));

    private static List<String> createAllFiles() {
        ArrayList<String> result = new ArrayList<>();
        result.addAll(GRID_DB_FILES);
        result.addAll(OTHER_FILES);
        return Collections.unmodifiableList(result);
    }

    public static final List<String> ALL_FILES = createAllFiles();
}
