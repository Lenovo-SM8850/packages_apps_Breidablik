package com.android.launcher3.util;

import android.content.Context;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.os.UserHandle;
import android.os.UserManager;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherModel;
import com.android.launcher3.customization.IconDatabase;
import com.android.launcher3.dagger.LauncherComponentProvider;
import com.android.launcher3.icons.pack.IconPackManager;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

public class AppReloader {
    public static AppReloader get(Context context) {
        return new AppReloader(context);
    }

    /**
     * Drops every cached icon and reloads the model. Icons loaded from an icon pack are only
     * rebuilt during a model load, so an in-place cache update would leave an already rendered
     * preview or workspace showing the previous icons.
     */
    public static void reloadIcons(Context context) {
        LauncherAppState appState = LauncherAppState.getInstance(context);
        InvariantDeviceProfile idp = LauncherAppState.getIDP(context);
        LauncherComponentProvider.get(context).getIconPool().clear();
        appState.getIconCache().updateIconParams(idp.fillResIconDpi, idp.iconBitmapSize);
        appState.getModel().reloadIfActive("icon-pack-changed");
    }

    private final Context mContext;
    private final LauncherModel mModel;
    private final UserManager mUsers;
    private final LauncherApps mApps;

    private AppReloader(Context context) {
        mContext = context;
        mModel = LauncherAppState.getInstance(context).getModel();
        mUsers = context.getSystemService(UserManager.class);
        mApps = context.getSystemService(LauncherApps.class);
        IconPackManager.get(context);
    }

    public Set<ComponentKey> withIconPack(String iconPack) {
        Set<ComponentKey> reloadKeys = new HashSet<>();
        for (UserHandle user : mUsers.getUserProfiles()) {
            for (LauncherActivityInfo info : mApps.getActivityList(null, user)) {
                ComponentKey key = new ComponentKey(info.getComponentName(), info.getUser());
                if (IconDatabase.getByComponent(mContext, key).equals(iconPack)) {
                    reloadKeys.add(key);
                }
            }
        }
        return reloadKeys;
    }

    public void reload() {
        for (UserHandle user : mUsers.getUserProfiles()) {
            Set<String> pkgsSet = new HashSet<>();
            for (LauncherActivityInfo info : mApps.getActivityList(null, user)) {
                pkgsSet.add(info.getComponentName().getPackageName());
            }
            for (String pkg : pkgsSet) {
                reload(user, pkg);
            }
        }
    }

    public void reload(ComponentKey key) {
        reload(key.user, key.componentName.getPackageName());
    }

    public void reload(Collection<ComponentKey> keys) {
        for (ComponentKey key : keys) {
            reload(key);
        }
    }

    private void reload(UserHandle user, String pkg) {
        mModel.newModelCallbacks().onPackageChanged(pkg, user);
    }
}
