/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.customization

import android.content.ComponentName
import android.content.pm.LauncherApps
import android.content.pm.PackageManager.NameNotFoundException
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class IconPhotoStoreTest {

    @get:Rule val context = SandboxApplication()

    private val main = Process.myUserHandle()
    private val profile = UserHandle.of(main.identifier + 10)
    private var enabledProfiles = listOf(main, profile)

    @Before
    fun setUp() {
        clear()
        val launcherApps = context.spyService(LauncherApps::class.java)
        doAnswer { enabledProfiles }.whenever(launcherApps).profiles
        // As the system does for an app that is not installed and for a disabled profile.
        doAnswer { throw NameNotFoundException() }
            .whenever(launcherApps)
            .getApplicationInfo(any(), any<Int>(), any())
        val userManager = context.spyService(UserManager::class.java)
        doReturn(10L).whenever(userManager).getSerialNumberForUser(profile)
    }

    @After fun tearDown() = clear()

    private fun clear() {
        directory().deleteRecursively()
        context.getSharedPreferences(IconDatabase.PREF_FILE_NAME, 0)!!.edit().clear().commit()
        IconDatabase.onValuesChanged()
    }

    private fun directory() = File(context.filesDir, "icon_photos")

    private fun key(packageName: String, user: UserHandle) =
        ComponentKey(ComponentName(packageName, "$packageName.Main"), user)

    private fun name(digit: Char) = "$digit".repeat(64) + ".webp"

    private fun createFile(digit: Char): File {
        directory().mkdirs()
        return File(directory(), name(digit)).apply { writeText("photo") }
    }

    @Test
    fun photosAreFoundByPackageAndUser() {
        IconDatabase.setPhotoForComponent(context, key("a", main), name('1'))
        IconDatabase.setPhotoForComponent(context, key("a", profile), name('2'))
        IconDatabase.setPhotoForComponent(context, key("a.b", main), name('3'))
        assertThat(IconDatabase.getPhotos(context, "a", main).values).containsExactly(name('1'))
        assertThat(IconDatabase.getPhotos(context, "a", profile).values).containsExactly(name('2'))
        assertThat(IconDatabase.getPhotoState(context, "b", main)).isEmpty()
    }

    @Test
    fun photoStateChangesWithThePhoto() {
        IconDatabase.setPhotoForComponent(context, key("a", main), name('1'))
        val state = IconDatabase.getPhotoState(context, "a", main)
        IconDatabase.setPhotoForComponent(context, key("a", main), name('2'))
        assertThat(IconDatabase.getPhotoState(context, "a", main)).isNotEqualTo(state)
        IconDatabase.resetForComponent(context, key("a", main))
        assertThat(IconDatabase.getPhotoState(context, "a", main)).isEmpty()
    }

    @Test
    fun cleanUpForgetsUninstalledApp() {
        createFile('1')
        IconDatabase.setPhotoForComponent(context, key("a", profile), name('1'))
        IconPhotoStore.cleanUpNow(context)
        assertThat(IconDatabase.getPhoto(context, key("a", profile))).isNull()
    }

    @Test
    fun cleanUpKeepsPhotosOfDisabledProfile() {
        enabledProfiles = listOf(main)
        val file = createFile('1')
        file.setLastModified(0)
        IconDatabase.setPhotoForComponent(context, key("a", profile), name('1'))
        IconPhotoStore.cleanUpNow(context)
        assertThat(IconDatabase.getPhoto(context, key("a", profile))).isEqualTo(name('1'))
        assertThat(file.exists()).isTrue()
    }

    @Test
    fun cleanUpOnlyDeletesOldOrphans() {
        val now = System.currentTimeMillis()
        val old = createFile('1').apply { setLastModified(now - TimeUnit.DAYS.toMillis(2)) }
        val young = createFile('2')
        val future = createFile('3').apply { setLastModified(now + TimeUnit.DAYS.toMillis(2)) }
        IconPhotoStore.cleanUpNow(context)
        assertThat(old.exists()).isFalse()
        assertThat(young.exists()).isTrue()
        assertThat(future.exists()).isTrue()
    }
}
