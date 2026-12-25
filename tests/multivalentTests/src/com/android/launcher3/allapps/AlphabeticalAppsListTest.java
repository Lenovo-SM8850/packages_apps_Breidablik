/*
 * Copyright (C) 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.allapps;

import static com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_FOLDER;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_ICON;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PRIVATE_SPACE_HEADER;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PRIVATE_SPACE_SYS_APPS_DIVIDER;
import static com.android.launcher3.allapps.SectionDecorationInfo.ROUND_BOTTOM_LEFT;
import static com.android.launcher3.allapps.SectionDecorationInfo.ROUND_BOTTOM_RIGHT;
import static com.android.launcher3.allapps.SectionDecorationInfo.ROUND_NOTHING;
import static com.android.launcher3.allapps.UserProfileManager.STATE_DISABLED;
import static com.android.launcher3.allapps.UserProfileManager.STATE_ENABLED;
import static com.android.launcher3.allapps.UserProfileManager.STATE_TRANSITION;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.AdditionalAnswers.answer;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Process;
import android.os.UserHandle;
import android.platform.test.flag.junit.SetFlagsRule;

import androidx.test.runner.AndroidJUnit4;

import com.android.launcher3.Flags;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.allapps.folders.DrawerFolderStore;
import com.android.launcher3.allapps.folders.UserLookup;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.model.data.DrawerFolderInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.ItemInfoWithIcon;
import com.android.launcher3.util.ComponentKey;
import com.android.launcher3.util.TestActivityContext;
import com.android.launcher3.util.UserIconInfo;
import com.android.users.UserType;

import org.junit.After;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.stream.Stream;

@RunWith(AndroidJUnit4.class)
public class AlphabeticalAppsListTest {

    private static final UserHandle MAIN_HANDLE = Process.myUserHandle();
    private static final UserHandle PRIVATE_HANDLE = new UserHandle(11);

    private static final int PRIVATE_SPACE_HEADER_ITEM_COUNT = 1;
    private static final int MAIN_USER_APP_COUNT = 2;
    private static final int PRIVATE_USER_APP_COUNT = 2;
    private static final int VIEW_AT_END_OF_APP_LIST = 1;
    private static final int NUM_APP_COLS = 4;
    private static final int NUM_APP_ROWS = 3;
    private static final int PRIVATE_SPACE_SYS_APP_SEPARATOR_ITEM_COUNT = 1;

    private AlphabeticalAppsList mAlphabeticalAppsList;

    @Rule public MockitoRule mockitoRule = MockitoJUnit.rule();
    private boolean mSupportsDrawerFolders;
    @Rule public TestActivityContext mContext = new TestActivityContext() {
        @Override
        public boolean supportsDrawerFolders() {
            return mSupportsDrawerFolders;
        }
    };
    private final String mFolderPrefsName = UUID.randomUUID().toString();

    @Mock
    private AllAppsStore mAllAppsStore;
    @Mock
    private PrivateProfileManager mPrivateProfileManager;

    @Rule
    public final SetFlagsRule mSetFlagsRule =
            new SetFlagsRule(SetFlagsRule.DefaultInitValueType.DEVICE_DEFAULT);

    @Before
    public void setUp() {
        when(mPrivateProfileManager.getItemInfoMatcher()).thenReturn(info ->
                info != null && info.user.equals(PRIVATE_HANDLE));
        mAlphabeticalAppsList = new AlphabeticalAppsList(mContext, mAllAppsStore,
                null, mPrivateProfileManager);
        mAlphabeticalAppsList.setNumAppsPerRowAllApps(NUM_APP_COLS);
    }

    @Test
    public void privateProfileEnabled_allPrivateProfileViewsArePresent() {
        mSetFlagsRule.enableFlags(Flags.FLAG_ENABLE_PRIVATE_SPACE);
        when(mAllAppsStore.getApps()).thenReturn(createAppInfoListForMainAndPrivateUser());
        when(mPrivateProfileManager.addPrivateSpaceHeader(any()))
                .thenAnswer(answer(this::addPrivateSpaceHeader));
        when(mPrivateProfileManager.getCurrentState()).thenReturn(STATE_ENABLED);
        when(mPrivateProfileManager.splitIntoUserInstalledAndSystemApps(any()))
                .thenReturn(iteminfo -> iteminfo.componentName == null
                        || !iteminfo.componentName.getPackageName()
                        .equals("com.android.launcher3.tests.camera"));

        mAlphabeticalAppsList.updateItemFilter(info -> info != null
                && info.user.equals(MAIN_HANDLE));

        assertEquals(MAIN_USER_APP_COUNT + PRIVATE_SPACE_HEADER_ITEM_COUNT
                + PRIVATE_USER_APP_COUNT + VIEW_AT_END_OF_APP_LIST,
                mAlphabeticalAppsList.getAdapterItems().size());
        assertEquals(PRIVATE_SPACE_HEADER_ITEM_COUNT,
                mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                        item.viewType == VIEW_TYPE_PRIVATE_SPACE_HEADER).toList().size());
        assertEquals(PRIVATE_USER_APP_COUNT,
                mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                        item.itemInfo != null
                                && item.itemInfo.user.equals(PRIVATE_HANDLE)).toList().size());
    }

    @Test
    public void privateProfileEnabled_privateProfileAppsShownWithSeparator() {
        mSetFlagsRule.enableFlags(Flags.FLAG_ENABLE_PRIVATE_SPACE);
        when(mAllAppsStore.getApps()).thenReturn(createAppInfoListForMainAndPrivateUser());
        when(mPrivateProfileManager.addPrivateSpaceHeader(any()))
                .thenAnswer(answer(this::addPrivateSpaceHeader));
        when(mPrivateProfileManager.addSystemAppsDivider(any()))
                .thenAnswer(answer(this::addSystemAppsDivider));
        when(mPrivateProfileManager.getCurrentState()).thenReturn(STATE_ENABLED);
        when(mPrivateProfileManager.splitIntoUserInstalledAndSystemApps(mContext))
                .thenReturn(iteminfo -> iteminfo.componentName == null
                        || !iteminfo.componentName.getPackageName()
                        .equals("com.android.launcher3.tests.camera"));

        mAlphabeticalAppsList.updateItemFilter(info -> info != null
                && info.user.equals(MAIN_HANDLE));

        assertEquals(MAIN_USER_APP_COUNT + PRIVATE_SPACE_HEADER_ITEM_COUNT
                + PRIVATE_SPACE_SYS_APP_SEPARATOR_ITEM_COUNT + VIEW_AT_END_OF_APP_LIST
                + PRIVATE_USER_APP_COUNT, mAlphabeticalAppsList.getAdapterItems().size());
        assertEquals(PRIVATE_SPACE_HEADER_ITEM_COUNT,
                mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                        item.viewType == VIEW_TYPE_PRIVATE_SPACE_HEADER).toList().size());
        assertEquals(PRIVATE_SPACE_SYS_APP_SEPARATOR_ITEM_COUNT,
                mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                        item.viewType == VIEW_TYPE_PRIVATE_SPACE_SYS_APPS_DIVIDER).toList().size());
        List<BaseAllAppsAdapter.AdapterItem> psApps = mAlphabeticalAppsList.getAdapterItems()
                .stream()
                .filter(item -> item.itemInfo != null && item.itemInfo.user.equals(PRIVATE_HANDLE))
                .toList();
        assertEquals(PRIVATE_USER_APP_COUNT, psApps.size());
        assert psApps.get(0).itemInfo.title != null;
        assertEquals("Private Messenger", psApps.get(0).itemInfo.title.toString());
        assert psApps.get(1).itemInfo.title != null;
        assertEquals("Private Camera", psApps.get(1).itemInfo.title.toString());
    }

    @Test
    public void privateProfileDisabled_onlyPrivateProfileHeaderViewIsPresent() {
        mSetFlagsRule.enableFlags(Flags.FLAG_ENABLE_PRIVATE_SPACE);
        when(mAllAppsStore.getApps()).thenReturn(createAppInfoListForMainAndPrivateUser());
        when(mPrivateProfileManager.addPrivateSpaceHeader(any()))
                .thenAnswer(answer(this::addPrivateSpaceHeader));
        when(mPrivateProfileManager.getCurrentState()).thenReturn(STATE_DISABLED);

        mAlphabeticalAppsList.updateItemFilter(info -> info != null
                && info.user.equals(MAIN_HANDLE));

        assertEquals(MAIN_USER_APP_COUNT + PRIVATE_SPACE_HEADER_ITEM_COUNT +
                        VIEW_AT_END_OF_APP_LIST,
                mAlphabeticalAppsList.getAdapterItems().size());
        assertEquals(PRIVATE_SPACE_HEADER_ITEM_COUNT, mAlphabeticalAppsList
                .getAdapterItems().stream().filter(item ->
                        item.viewType == VIEW_TYPE_PRIVATE_SPACE_HEADER).toList().size());
        assertEquals(0, mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                item.itemInfo != null
                        && item.itemInfo.user.equals(PRIVATE_HANDLE)).toList().size());
    }

    @Test
    public void privateProfileTransitioning_onlyPrivateProfileHeaderViewIsPresent() {
        mSetFlagsRule.enableFlags(Flags.FLAG_ENABLE_PRIVATE_SPACE);
        when(mAllAppsStore.getApps()).thenReturn(createAppInfoListForMainAndPrivateUser());
        when(mPrivateProfileManager.addPrivateSpaceHeader(any()))
                .thenAnswer(answer(this::addPrivateSpaceHeader));
        when(mPrivateProfileManager.getCurrentState()).thenReturn(STATE_TRANSITION);

        mAlphabeticalAppsList.updateItemFilter(info -> info != null
                && info.user.equals(MAIN_HANDLE));

        assertEquals(MAIN_USER_APP_COUNT + PRIVATE_SPACE_HEADER_ITEM_COUNT +
                        VIEW_AT_END_OF_APP_LIST, mAlphabeticalAppsList.getAdapterItems().size());
        assertEquals(PRIVATE_SPACE_HEADER_ITEM_COUNT, mAlphabeticalAppsList
                .getAdapterItems().stream().filter(item ->
                        item.viewType == VIEW_TYPE_PRIVATE_SPACE_HEADER).toList().size());
        assertEquals(0, mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                item.itemInfo != null
                        && item.itemInfo.user.equals(PRIVATE_HANDLE)).toList().size());
    }

    @Test
    public void privateProfileHidden_noPrivateProfileViewIsPresent() {
        mSetFlagsRule.enableFlags(Flags.FLAG_ENABLE_PRIVATE_SPACE);
        when(mAllAppsStore.getApps()).thenReturn(createAppInfoListForMainAndPrivateUser());
        when(mPrivateProfileManager.isPrivateSpaceHidden()).thenReturn(true);

        mAlphabeticalAppsList.updateItemFilter(info -> info != null
                && info.user.equals(MAIN_HANDLE));

        assertEquals(MAIN_USER_APP_COUNT + VIEW_AT_END_OF_APP_LIST,
                mAlphabeticalAppsList.getAdapterItems().size());
        assertEquals(0, mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                item.viewType == VIEW_TYPE_PRIVATE_SPACE_HEADER).toList().size());
        assertEquals(0, mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                item.itemInfo != null
                        && item.itemInfo.user.equals(PRIVATE_HANDLE)).toList().size());
    }

    @Test
    public void privateProfileNotPresent_onlyMainUserViewsArePresent() {
        mSetFlagsRule.enableFlags(Flags.FLAG_ENABLE_PRIVATE_SPACE);
        when(mAllAppsStore.getApps()).thenReturn(createAppInfoListForMainUser());

        mAlphabeticalAppsList.updateItemFilter(info -> info != null
                && info.user.equals(MAIN_HANDLE));

        assertEquals(MAIN_USER_APP_COUNT + VIEW_AT_END_OF_APP_LIST,
                mAlphabeticalAppsList.getAdapterItems().size());
        assertEquals(0, mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                        item.itemInfo != null
                                && item.itemInfo.itemType == VIEW_TYPE_PRIVATE_SPACE_HEADER)
                .toList().size());
        assertEquals(0, mAlphabeticalAppsList.getAdapterItems().stream().filter(item ->
                        item.itemInfo != null && item.itemInfo.user.equals(PRIVATE_HANDLE))
                .toList().size());
    }

    @Test
    public void getRoundRegions_whenIndexIsMiddleOfLastRow_roundNothing() {
        int index = 3;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_NOTHING, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInEndOfLastRow_roundBottomRight() {
        int index = 11;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_BOTTOM_RIGHT, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInBeginningOfLastRow_roundBottomLeft() {
        int index = 8;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_BOTTOM_LEFT, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInMiddleOfLastRow_roundNothing() {
        int index = 9;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_NOTHING, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInMiddleRow_roundNothing() {
        int index = 5;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_NOTHING, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInBeginningOfTopRow_roundNothing() {
        int index = 0;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_NOTHING, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInLastOfTopRow_roundNothing() {
        int index = 3;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index,
                NUM_APP_COLS * NUM_APP_ROWS);

        assertEquals(ROUND_NOTHING, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInMiddleOfLastRowLastItem_roundBottomRight() {
        int index = 9;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index, index+1);

        assertEquals(ROUND_BOTTOM_RIGHT, roundRegions);
    }

    @Test
    public void getRoundRegions_whenIndexIsInBeginningOfLastRowLastItem_roundBottomRight() {
        int index = 8;

        int roundRegions = mAlphabeticalAppsList.getRoundRegions(index, index+1);

        assertEquals(ROUND_BOTTOM_RIGHT | ROUND_BOTTOM_LEFT, roundRegions);
    }

    @After
    public void tearDown() {
        LauncherPrefs.get(mContext).removeSync(
                LauncherPrefs.DRAWER_CATEGORY_FOLDERS, LauncherPrefs.APP_DRAWER_STYLE);
        mContext.deleteSharedPreferences(mFolderPrefsName);
        mContext.deleteSharedPreferences(mFolderPrefsName + "-device");
    }

    @Test
    public void plainList_withoutUserFolders_hasOnlyApps() {
        DrawerFolderStore store = createFolderStore(false /* categories */);
        AppInfo[] apps = createFolderApps();

        List<BaseAllAppsAdapter.AdapterItem> items =
                createList(store, true, apps).getAdapterItems();

        assertViewTypes(items, VIEW_TYPE_ICON, VIEW_TYPE_ICON, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
    }

    @Test
    public void plainList_userFolderComesFirst_andTakesTheFirstLetter() {
        DrawerFolderStore store = createFolderStore(false /* categories */);
        AppInfo[] apps = createFolderApps();
        store.create(keyOf(apps[0]));

        AlphabeticalAppsList list = createList(store, true, apps);

        List<BaseAllAppsAdapter.AdapterItem> items = list.getAdapterItems();
        assertViewTypes(items, VIEW_TYPE_FOLDER, VIEW_TYPE_ICON, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
        assertEquals(List.of("A"), folderApps(items.get(0)));
        ItemInfo copy = items.get(0).folderInfo.getContents().get(0);
        assertNotSame(apps[0], copy);
        assertEquals(CONTAINER_ALL_APPS, copy.container);
        assertEquals(CONTAINER_ALL_APPS, apps[0].container);
        assertEquals(List.of(0, 2, 3), list.getFastScrollerSections().stream()
                .map(section -> section.position).toList());
        assertEquals("B", list.getFastScrollerSections().get(0).sectionName);
    }

    @Test
    public void allAppsInUserFolders_hasNoLetters() {
        DrawerFolderStore store = createFolderStore(false /* categories */);
        AppInfo[] apps = createFolderApps();
        String id = store.create(keyOf(apps[0])).getId();
        store.addApp(id, keyOf(apps[1]));
        store.addApp(id, keyOf(apps[2]));

        AlphabeticalAppsList list = createList(store, true, apps);

        assertViewTypes(list.getAdapterItems(), VIEW_TYPE_FOLDER);
        assertTrue(list.getFastScrollerSections().isEmpty());
    }

    @Test
    public void categories_withoutUserFolders_putsCopiesInTheCategoryFolder() {
        DrawerFolderStore store = createFolderStore(true /* categories */);
        AppInfo[] apps = createFolderApps();

        List<BaseAllAppsAdapter.AdapterItem> items =
                createList(store, true, apps).getAdapterItems();

        assertViewTypes(items, VIEW_TYPE_FOLDER, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
        assertEquals(List.of("A", "B"), folderApps(items.get(0)));
        ItemInfo copy = items.get(0).folderInfo.getContents().get(1);
        assertNotSame(apps[1], copy);
        assertEquals(CONTAINER_ALL_APPS, copy.container);
        assertEquals(1, copy.rank);
        assertEquals(0, apps[1].rank);
    }

    @Test
    public void categories_categoryWithOneApp_isALooseAppUnlessInAUserFolder() {
        DrawerFolderStore store = createFolderStore(true /* categories */);
        AppInfo[] apps = createFolderApps();
        apps = new AppInfo[]{apps[0], apps[2]};

        assertViewTypes(createList(store, true, apps).getAdapterItems(),
                VIEW_TYPE_ICON, VIEW_TYPE_ICON, VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);

        store.create(keyOf(apps[0]));
        List<BaseAllAppsAdapter.AdapterItem> items =
                createList(store, true, apps).getAdapterItems();
        assertViewTypes(items, VIEW_TYPE_FOLDER, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
        assertFalse(((DrawerFolderInfo) items.get(0).folderInfo).isAutomatic());
        assertEquals(apps[1], items.get(1).itemInfo);
    }

    @Test
    public void categories_appInAUserFolder_isInItsCategoryFolderToo() {
        DrawerFolderStore store = createFolderStore(true /* categories */);
        AppInfo[] apps = createFolderApps();
        store.create(keyOf(apps[0]));

        List<BaseAllAppsAdapter.AdapterItem> items =
                createList(store, true, apps).getAdapterItems();

        assertViewTypes(items, VIEW_TYPE_FOLDER, VIEW_TYPE_FOLDER, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
        assertEquals(List.of("A"), folderApps(items.get(0)));
        assertEquals(List.of("A", "B"), folderApps(items.get(1)));
        assertNotSame(items.get(0).folderInfo.getContents().get(0),
                items.get(1).folderInfo.getContents().get(0));
        assertEquals(apps[2], items.get(2).itemInfo);
    }

    @Test
    public void pagedStyle_hasNoFolders_exceptWhereStylesDoNotApply() {
        DrawerFolderStore store = createFolderStore(true /* categories */);
        LauncherPrefs.get(mContext).putSync(
                LauncherPrefs.APP_DRAWER_STYLE.to(AppDrawerStyle.VERTICAL_PAGED));
        AppInfo[] apps = createFolderApps();
        store.create(keyOf(apps[0]));

        assertViewTypes(createList(store, true, apps).getAdapterItems(),
                VIEW_TYPE_ICON, VIEW_TYPE_ICON, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
        // The taskbar list has no styles.
        assertViewTypes(createList(store, false, apps).getAdapterItems(),
                VIEW_TYPE_FOLDER, VIEW_TYPE_ICON, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
    }

    @Test
    public void contextWithoutFolderSupport_hasNoFolders() {
        createFolderStore(true /* categories */);
        mSupportsDrawerFolders = false;
        AppInfo[] apps = createFolderApps();
        when(mAllAppsStore.getApps()).thenReturn(apps);
        AlphabeticalAppsList list =
                new AlphabeticalAppsList(mContext, mAllAppsStore, null, null);

        list.updateItemFilter(info -> true);

        assertViewTypes(list.getAdapterItems(), VIEW_TYPE_ICON, VIEW_TYPE_ICON, VIEW_TYPE_ICON,
                VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO);
    }

    @Test
    public void userFolderItem_isTheSameById_andComparesItsContent() {
        DrawerFolderStore store = createFolderStore(false /* categories */);
        AppInfo[] apps = createFolderApps();
        String id = store.create(keyOf(apps[0])).getId();
        AlphabeticalAppsList list = createList(store, true, apps);
        BaseAllAppsAdapter.AdapterItem first = list.getAdapterItems().get(0);

        list.updateAdapterItems();
        assertTrue(first.isSameAs(list.getAdapterItems().get(0)));
        assertTrue(first.isContentSame(list.getAdapterItems().get(0)));

        store.rename(id, "Renamed", true);
        store.setColor(id, 1);
        store.addApp(id, keyOf(apps[1]));
        list.updateAdapterItems();
        BaseAllAppsAdapter.AdapterItem changed = list.getAdapterItems().get(0);
        assertTrue(first.isSameAs(changed));
        assertFalse(first.isContentSame(changed));

        apps[0].runtimeStatusFlags |= ItemInfoWithIcon.FLAG_ARCHIVED;
        list.updateAdapterItems();
        assertFalse(changed.isContentSame(list.getAdapterItems().get(0)));
    }

    @Test
    public void categoryFolderItem_isTheSameById_andComparesItsApps() {
        DrawerFolderStore store = createFolderStore(true /* categories */);
        AppInfo[] apps = createFolderApps();
        AlphabeticalAppsList list = createList(store, true, apps);
        BaseAllAppsAdapter.AdapterItem first = list.getAdapterItems().get(0);

        list.updateAdapterItems();
        assertTrue(first.isSameAs(list.getAdapterItems().get(0)));
        assertTrue(first.isContentSame(list.getAdapterItems().get(0)));

        // Same size, another app.
        apps[1].componentName = new ComponentName("com.google.dfold.e", "Main");
        list.updateAdapterItems();
        assertTrue(first.isSameAs(list.getAdapterItems().get(0)));
        assertFalse(first.isContentSame(list.getAdapterItems().get(0)));
    }

    @Test
    public void categories_folderTakesColorAndName() {
        DrawerFolderStore store = createFolderStore(true /* categories */);
        AppInfo[] apps = createFolderApps();
        AlphabeticalAppsList list = createList(store, true, apps);
        DrawerFolderInfo folder = (DrawerFolderInfo) list.getAdapterItems().get(0).folderInfo;
        String label = folder.title.toString();
        assertTrue(folder.isAutomatic());

        folder.setColorIndex(1, null);
        folder.setTitle("Mine", null);
        list.updateAdapterItems();
        folder = (DrawerFolderInfo) list.getAdapterItems().get(0).folderInfo;
        assertEquals("Mine", folder.title.toString());
        assertEquals(1, folder.getColorIndex());

        folder.setTitle("", null);
        assertEquals(label, folder.title.toString());
    }

    private DrawerFolderStore createFolderStore(boolean categories) {
        mSupportsDrawerFolders = true;
        LauncherPrefs.get(mContext).putSync(LauncherPrefs.DRAWER_CATEGORY_FOLDERS.to(categories),
                LauncherPrefs.APP_DRAWER_STYLE.to(AppDrawerStyle.NORMAL));
        SharedPreferences prefs =
                mContext.getSharedPreferences(mFolderPrefsName, Context.MODE_PRIVATE);
        SharedPreferences device = mContext.getSharedPreferences(
                mFolderPrefsName + "-device", Context.MODE_PRIVATE);
        UserLookup users = new UserLookup(
                List.of(new UserIconInfo(MAIN_HANDLE, UserType.MAIN, 0)));
        Executor direct = Runnable::run;
        return new DrawerFolderStore(mContext, prefs, device, () -> users, false, direct, direct);
    }

    private AlphabeticalAppsList createList(
            DrawerFolderStore store, boolean hasDrawerStyles, AppInfo[] apps) {
        when(mAllAppsStore.getApps()).thenReturn(apps);
        AlphabeticalAppsList list = new AlphabeticalAppsList(
                mContext, mAllAppsStore, null, null, store, hasDrawerStyles);
        list.setNumAppsPerRowAllApps(NUM_APP_COLS);
        list.updateItemFilter(info -> true);
        return list;
    }

    /** Two apps of one category and one without a category. */
    private AppInfo[] createFolderApps() {
        return new AppInfo[]{
                createFolderApp("com.google.dfold.a", "A"),
                createFolderApp("com.google.dfold.b", "B"),
                createFolderApp("org.example.dfold", "C")};
    }

    private AppInfo createFolderApp(String packageName, String title) {
        AppInfo app = new AppInfo(new ComponentName(packageName, "Main"), title, MAIN_HANDLE,
                new Intent());
        app.container = CONTAINER_ALL_APPS;
        app.sectionName = title;
        return app;
    }

    private static ComponentKey keyOf(AppInfo app) {
        return new ComponentKey(app.componentName, app.user);
    }

    private static List<String> folderApps(BaseAllAppsAdapter.AdapterItem item) {
        return item.folderInfo.getContents().stream()
                .map(app -> app.title.toString()).toList();
    }

    private static void assertViewTypes(
            List<BaseAllAppsAdapter.AdapterItem> items, Integer... viewTypes) {
        assertEquals(Arrays.asList(viewTypes),
                items.stream().map(item -> item.viewType).toList());
    }

    private int addPrivateSpaceHeader(List<BaseAllAppsAdapter.AdapterItem> adapterItemList) {
        adapterItemList.add(new BaseAllAppsAdapter.AdapterItem(VIEW_TYPE_PRIVATE_SPACE_HEADER));
        return adapterItemList.size();
    }

    private int addSystemAppsDivider(List<BaseAllAppsAdapter.AdapterItem> adapterItemList) {
        adapterItemList.add(new BaseAllAppsAdapter
                .AdapterItem(VIEW_TYPE_PRIVATE_SPACE_SYS_APPS_DIVIDER));
        return adapterItemList.size();
    }

    private AppInfo[] createAppInfoListForMainUser() {
        ComponentName gmailComponentName = new ComponentName(mContext,
                "com.android.launcher3.tests.Activity" + "Gmail");
        AppInfo gmailAppInfo = new
                AppInfo(gmailComponentName, "Gmail", MAIN_HANDLE, new Intent());
        ComponentName driveComponentName = new ComponentName(mContext,
                "com.android.launcher3.tests.Activity" + "Drive");
        AppInfo driveAppInfo = new
                AppInfo(driveComponentName, "Drive", MAIN_HANDLE, new Intent());
        return new AppInfo[]{gmailAppInfo, driveAppInfo};
    }

    private AppInfo[] createAppInfoListForPrivateUser() {
        ComponentName privateMessengercomponentName = new ComponentName(mContext,
                "com.android.launcher3.tests.Activity" + "PrivateMessenger");
        AppInfo privateMessengerAppInfo = new AppInfo(privateMessengercomponentName,
                "Private Messenger", PRIVATE_HANDLE, new Intent());
        ComponentName privateCameraComponentName = new ComponentName(
                "com.android.launcher3.tests.camera", "CameraActivity");
        AppInfo privateCameraAppInfo = new AppInfo(privateCameraComponentName,
                "Private Camera", PRIVATE_HANDLE, new Intent());
        return new AppInfo[]{privateMessengerAppInfo, privateCameraAppInfo};
    }

    private AppInfo[] createAppInfoListForMainAndPrivateUser() {
        return Stream.concat(Arrays.stream(createAppInfoListForMainUser()),
                Arrays.stream(createAppInfoListForPrivateUser())).toArray(AppInfo[]::new);
    }

}
