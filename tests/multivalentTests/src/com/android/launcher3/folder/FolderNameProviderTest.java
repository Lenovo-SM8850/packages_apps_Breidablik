/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.launcher3.folder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserHandle;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.model.data.WorkspaceItemInfo;
import com.android.launcher3.util.Executors;
import com.android.launcher3.util.SandboxApplication;
import com.android.launcher3.util.TestActivityContext;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;

@SmallTest
@RunWith(AndroidJUnit4.class)
public final class FolderNameProviderTest {
    @Rule
    public TestActivityContext mContext = new TestActivityContext();
    @Rule
    public SandboxApplication mSandbox = new SandboxApplication();

    private WorkspaceItemInfo mItem1;
    private WorkspaceItemInfo mItem2;

    @Before
    public void setUp() {
        int workUserId = Process.myUserHandle().hashCode() + 1;
        mItem1 = new WorkspaceItemInfo(new AppInfo(
                new ComponentName("a.b.c", "a.b.c/a.b.c.d"),
                "title1",
                UserHandle.of(workUserId),
                new Intent().setComponent(new ComponentName("a.b.c", "a.b.c/a.b.c.d"))
        ));
        mItem2 = new WorkspaceItemInfo(new AppInfo(
                new ComponentName("a.b.c", "a.b.c/a.b.c.d"),
                "title2",
                UserHandle.of(workUserId),
                new Intent().setComponent(new ComponentName("a.b.c", "a.b.c/a.b.c.d"))
        ));
    }

    @Test
    public void getSuggestedFolderName_workAssignedToEnd() throws Exception {
        ArrayList<WorkspaceItemInfo> list = new ArrayList<>();
        list.add(mItem1);
        list.add(mItem2);
        FolderNameInfos nameInfos = new FolderNameInfos();
        Executors.MODEL_EXECUTOR.submit(() ->
                new FolderNameProvider().getSuggestedFolderName(mContext, list, nameInfos)).get();
        assertEquals("Work", nameInfos.getLabels()[0]);

        nameInfos.setLabel(0, "candidate1", 1.0f);
        nameInfos.setLabel(1, "candidate2", 1.0f);
        nameInfos.setLabel(2, "candidate3", 1.0f);
        Executors.MODEL_EXECUTOR.submit(() ->
                new FolderNameProvider().getSuggestedFolderName(mContext, list, nameInfos)).get();
        assertEquals("Work", nameInfos.getLabels()[3]);
        assertTrue(nameInfos.hasSuggestions());
        assertTrue(nameInfos.hasPrimary());
    }

    @Test
    public void getSuggestedFolderName_majorityCategoryIsNotPrimary() throws Exception {
        UserHandle user = Process.myUserHandle();
        FolderNameInfos nameInfos = suggest(
                app("game.one", user, ApplicationInfo.CATEGORY_GAME),
                app("game.two", user, ApplicationInfo.CATEGORY_GAME),
                app("map.one", user, ApplicationInfo.CATEGORY_MAPS));

        assertNull(nameInfos.getLabels()[0]);
        assertEquals(categoryTitle(ApplicationInfo.CATEGORY_GAME), nameInfos.getLabels()[1]);
        assertNull(nameInfos.getLabels()[2]);
        assertTrue(nameInfos.hasSuggestions());
        assertFalse(nameInfos.hasPrimary());
    }

    @Test
    public void getSuggestedFolderName_tiedCategoriesFollowFolderOrder() throws Exception {
        UserHandle user = Process.myUserHandle();
        FolderNameInfos nameInfos = suggest(
                app("map.one", user, ApplicationInfo.CATEGORY_MAPS),
                app("game.one", user, ApplicationInfo.CATEGORY_GAME),
                app("game.two", user, ApplicationInfo.CATEGORY_GAME),
                app("map.two", user, ApplicationInfo.CATEGORY_MAPS));

        assertEquals(categoryTitle(ApplicationInfo.CATEGORY_MAPS), nameInfos.getLabels()[1]);
        assertEquals(categoryTitle(ApplicationInfo.CATEGORY_GAME), nameInfos.getLabels()[2]);
    }

    @Test
    public void getSuggestedFolderName_noCategory() throws Exception {
        UserHandle user = Process.myUserHandle();
        FolderNameInfos nameInfos = suggest(
                app("plain.one", user, ApplicationInfo.CATEGORY_UNDEFINED),
                app("plain.two", user, ApplicationInfo.CATEGORY_UNDEFINED));

        assertFalse(nameInfos.hasSuggestions());
    }

    @Test
    public void getSuggestedFolderName_mixedUsersReadTheirOwnInfo() throws Exception {
        UserHandle user = Process.myUserHandle();
        UserHandle workUser = UserHandle.of(user.hashCode() + 1);
        WorkspaceItemInfo personal =
                app("game.one", user, ApplicationInfo.CATEGORY_UNDEFINED);
        WorkspaceItemInfo work = app("game.one", workUser, ApplicationInfo.CATEGORY_GAME);
        WorkspaceItemInfo otherWork = app("game.two", workUser, ApplicationInfo.CATEGORY_GAME);

        FolderNameInfos nameInfos = suggest(personal, work, otherWork);

        assertEquals(categoryTitle(ApplicationInfo.CATEGORY_GAME), nameInfos.getLabels()[1]);
    }

    private WorkspaceItemInfo app(String packageName, UserHandle user, int category)
            throws PackageManager.NameNotFoundException {
        ApplicationInfo info = new ApplicationInfo();
        info.packageName = packageName;
        info.enabled = true;
        info.flags = ApplicationInfo.FLAG_INSTALLED;
        info.category = category;
        LauncherApps launcherApps = mSandbox.spyService(LauncherApps.class);
        doReturn(info).when(launcherApps)
                .getApplicationInfo(eq(packageName), anyInt(), eq(user));

        ComponentName component = new ComponentName(packageName, packageName + ".Main");
        return new WorkspaceItemInfo(new AppInfo(
                component, packageName, user, new Intent().setComponent(component)));
    }

    private FolderNameInfos suggest(WorkspaceItemInfo... items) throws Exception {
        ArrayList<WorkspaceItemInfo> list = new ArrayList<>(Arrays.asList(items));
        FolderNameInfos nameInfos = new FolderNameInfos();
        Executors.MODEL_EXECUTOR.submit(() ->
                new FolderNameProvider().getSuggestedFolderName(mSandbox, list, nameInfos)).get();
        return nameInfos;
    }

    private CharSequence categoryTitle(int category) {
        return ApplicationInfo.getCategoryTitle(mSandbox, category);
    }
}
