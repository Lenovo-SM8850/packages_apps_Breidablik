package com.android.launcher3.customization;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.UserHandle;

import androidx.annotation.Nullable;

import com.android.launcher3.BuildConfig;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.dagger.LauncherComponentProvider;
import com.android.launcher3.util.ComponentKey;
import com.android.launcher3.util.Executors;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public class IconDatabase {

    public static final String PREF_FILE_NAME = BuildConfig.APPLICATION_ID + ".ICON_DATABASE";
    public static final String KEY_ICON_PACK = "pref_icon_pack";
    public static final String VALUE_DEFAULT = "";
    private static final String DRAWABLE_SEPARATOR = "::";
    /** In the place of an icon pack. No package can have this name. */
    private static final String PHOTO_PACK = "#photo";

    /** The photos of each package and user in {@link #sIndexedPrefs}, for {@link #getPhotos}. */
    private static Map<String, Map<String, String>> sPhotoIndex = Collections.emptyMap();
    /** The packs chosen for apps of each package and user, for {@link #getPacks}. */
    private static Map<String, Set<String>> sPackIndex = Collections.emptyMap();
    /** Null if the index is outdated. */
    @Nullable private static SharedPreferences sIndexedPrefs;

    public static String getGlobal(Context context) {
        return LauncherPrefs.getPrefs(context).getString(KEY_ICON_PACK, VALUE_DEFAULT);
    }

    public static String getGlobalLabel(Context context) {
        final String defaultLabel = context.getString(R.string.icon_pack_default_label);
        final String pkgName = getGlobal(context);
        if (VALUE_DEFAULT.equals(pkgName)) {
            return defaultLabel;
        }

        final PackageManager pm = context.getPackageManager();
        try {
            final ApplicationInfo ai = pm.getApplicationInfo(pkgName, 0);
            return (String) pm.getApplicationLabel(ai);
        } catch (PackageManager.NameNotFoundException e) {
            return defaultLabel;
        }
    }

    public static void setGlobal(Context context, String value) {
        LauncherPrefs.getPrefs(context).edit().putString(KEY_ICON_PACK, value).apply();
    }

    public static void resetGlobal(Context context) {
        LauncherPrefs.getPrefs(context).edit().remove(KEY_ICON_PACK).apply();
    }

    /** Returns the icon pack of the app. A photo is not a pack, see {@link #getPhoto}. */
    public static String getByComponent(Context context, ComponentKey key) {
        String raw = getIconPackPrefs(context).getString(key.toString(), null);
        if (raw == null || isPhoto(raw)) {
            return getGlobal(context);
        }
        return toPack(raw);
    }

    /** Returns the icon packs that are selected for icons of the package. */
    public static Set<String> getPacks(Context context, String packageName, UserHandle user) {
        Set<String> packs = new TreeSet<>(getPackIndex(getIconPackPrefs(context))
                .getOrDefault(toIndexKey(packageName, user), Collections.emptySet()));
        packs.add(getGlobal(context));
        packs.remove(VALUE_DEFAULT);
        return packs;
    }

    /** Whether an icon pack is selected, globally or for any app. */
    public static boolean usesPacks(Context context) {
        return !getGlobal(context).isEmpty()
                || !getPackIndex(getIconPackPrefs(context)).isEmpty();
    }

    public static void setForComponent(Context context, ComponentKey key, String value) {
        put(context, key.toString(), value);
    }

    public static void setExplicitIconForComponent(
            Context context, ComponentKey key, String packPackage, String drawableName) {
        put(context, key.toString(), packPackage + DRAWABLE_SEPARATOR + drawableName);
    }

    public static String getExplicitDrawableForComponent(Context context, ComponentKey key) {
        String raw = getIconPackPrefs(context).getString(key.toString(), null);
        if (raw == null || isPhoto(raw)) return null;
        int idx = raw.indexOf(DRAWABLE_SEPARATOR);
        return idx == -1 ? null : raw.substring(idx + DRAWABLE_SEPARATOR.length());
    }

    public static void resetForComponent(Context context, ComponentKey key) {
        put(context, key.toString(), null);
    }

    /** Whether the app has an icon of its own, from an icon pack or a photo. */
    public static boolean hasOverride(Context context, ComponentKey key) {
        return getIconPackPrefs(context).contains(key.toString());
    }

    /** Makes a photo of {@link IconPhotoStore} the icon of the app. */
    static void setPhotoForComponent(Context context, ComponentKey key, String photo) {
        put(context, key.toString(), PHOTO_PACK + DRAWABLE_SEPARATOR + photo);
    }

    /** Returns the name of the photo that is the icon of the app, or null. */
    @Nullable
    public static String getPhoto(Context context, ComponentKey key) {
        return toPhoto(getIconPackPrefs(context).getString(key.toString(), null));
    }

    /** Returns the names of all photos by the text of the {@link ComponentKey} of the app. */
    static Map<String, String> getPhotos(Context context) {
        return getPhotos(getIconPackPrefs(context).getAll());
    }

    /** Returns those of {@code values}, which are values of this database, that are photos. */
    public static Map<String, String> getPhotos(Map<String, ?> values) {
        Map<String, String> photos = new TreeMap<>();
        values.forEach((key, value) -> {
            String photo = value instanceof String raw ? toPhoto(raw) : null;
            if (photo != null) {
                photos.put(key, photo);
            }
        });
        return photos;
    }

    /** Like {@link #getPhotos(Context)} for the components of one package. Do not change it. */
    static Map<String, String> getPhotos(Context context, String packageName, UserHandle user) {
        return getPhotoIndex(getIconPackPrefs(context))
                .getOrDefault(toIndexKey(packageName, user), Collections.emptyMap());
    }

    private static String toIndexKey(String packageName, UserHandle user) {
        return packageName + "#" + user.hashCode();
    }

    private static synchronized Map<String, Map<String, String>> getPhotoIndex(
            SharedPreferences prefs) {
        updateIndex(prefs);
        return sPhotoIndex;
    }

    private static synchronized Map<String, Set<String>> getPackIndex(SharedPreferences prefs) {
        updateIndex(prefs);
        return sPackIndex;
    }

    /** Loading the icons asks for the choices of every app, so this does not read all each time. */
    private static synchronized void updateIndex(SharedPreferences prefs) {
        if (sIndexedPrefs == prefs) return;
        Map<String, Map<String, String>> photos = new HashMap<>();
        Map<String, Set<String>> packs = new HashMap<>();
        prefs.getAll().forEach((key, value) -> {
            int packageEnd = key.indexOf('/');
            int userStart = key.lastIndexOf('#');
            // A restored backup can have any text as a key.
            if (packageEnd < 0 || userStart < packageEnd || !(value instanceof String raw)) return;
            String app = key.substring(0, packageEnd) + key.substring(userStart);
            if (isPhoto(raw)) {
                String photo = toPhoto(raw);
                if (photo != null) {
                    photos.computeIfAbsent(app, k -> new TreeMap<>()).put(key, photo);
                }
            } else if (!toPack(raw).equals(VALUE_DEFAULT)) {
                packs.computeIfAbsent(app, k -> new TreeSet<>()).add(toPack(raw));
            }
        });
        sPhotoIndex = photos;
        sPackIndex = packs;
        sIndexedPrefs = prefs;
    }

    /** Has to be called after every change of the stored values. */
    public static synchronized void onValuesChanged() {
        sIndexedPrefs = null;
    }

    /** Shows the icon that the user chose for the app, or its own icon after a reset. */
    public static void notifyIconChosen(Context context, ComponentKey key) {
        String packageName = key.componentName.getPackageName();
        Context app = context.getApplicationContext();
        Executors.MODEL_EXECUTOR.execute(() -> {
            // An update keeps the cached icon of an archived app, which is the previous choice.
            LauncherAppState.getInstance(app).getIconCache()
                    .removeIconsForPkg(packageName, key.user);
            LauncherComponentProvider.get(app).getIconChangeTracker()
                    .notifyIconChanged(packageName, key.user);
        });
    }

    /** Returns a text that changes with the photos of the package. Empty without photos. */
    public static String getPhotoState(Context context, String packageName, UserHandle user) {
        Map<String, String> photos = getPhotos(context, packageName, user);
        return photos.isEmpty() ? "" : photos.toString();
    }

    /** Resets the apps with the given {@link ComponentKey} texts. */
    static void removePhotos(Context context, Collection<String> keys) {
        keys.forEach(key -> put(context, key, null));
    }

    /** Waits until all changes are on the disk. Returns whether that worked. */
    static boolean flush(Context context) {
        return getIconPackPrefs(context).edit().commit();
    }

    /** Returns the pack of a stored value that is not a photo. */
    private static String toPack(String raw) {
        int idx = raw.indexOf(DRAWABLE_SEPARATOR);
        return idx == -1 ? raw : raw.substring(0, idx);
    }

    private static boolean isPhoto(String raw) {
        return raw.startsWith(PHOTO_PACK + DRAWABLE_SEPARATOR);
    }

    @Nullable
    private static String toPhoto(@Nullable String raw) {
        if (raw == null || !isPhoto(raw)) return null;
        String name = raw.substring((PHOTO_PACK + DRAWABLE_SEPARATOR).length());
        return IconPhotoStore.isValidName(name) ? name : null;
    }

    /** Every change of an app goes through this, so that no photo stays behind. */
    private static void put(Context context, String key, @Nullable String value) {
        SharedPreferences prefs = getIconPackPrefs(context);
        String oldPhoto = toPhoto(prefs.getString(key, null));
        // A null value removes the key.
        prefs.edit().putString(key, value).apply();
        onValuesChanged();
        if (oldPhoto != null && !oldPhoto.equals(toPhoto(value))) {
            IconPhotoStore.deleteIfUnused(context, oldPhoto);
        }
    }

    private static SharedPreferences getIconPackPrefs(Context context) {
        return context.getSharedPreferences(PREF_FILE_NAME, Context.MODE_PRIVATE);
    }
}
