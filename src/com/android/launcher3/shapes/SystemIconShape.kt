/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.shapes

import android.content.Context
import android.provider.Settings
import android.util.Log
import androidx.annotation.WorkerThread
import com.android.internal.util.synkaeon.ThemeUtils
import com.android.launcher3.derpfest.DerpFestUtils
import org.json.JSONException
import org.json.JSONObject

/** Keeps the icon mask of the system in step with the shape picked for the launcher. */
object SystemIconShape {

    private const val TAG = "SystemIconShape"

    /**
     * Overlays that draw the same outline as a launcher shape. Any other shape leaves the system on
     * its default mask.
     */
    private val overlayPackages =
        mapOf(
            ShapesProvider.ARCH_KEY to "com.android.theme.icon.arch",
            ShapesProvider.CLOUDY_KEY to "com.android.theme.icon.cloudy",
            ShapesProvider.CYLINDRICAL_KEY to "com.android.theme.icon.cylinder",
            ShapesProvider.FLOWER_KEY to "com.android.theme.icon.flower",
            ShapesProvider.FOUR_SIDED_COOKIE_KEY to "com.android.theme.icon.fourcookie",
            ShapesProvider.HEART_KEY to "com.android.theme.icon.heart",
            ShapesProvider.IOS_ROUNDED_SQUARE_KEY to "com.android.theme.icon.ios",
            ShapesProvider.LEAF_KEY to "com.android.theme.icon.leaf",
            ShapesProvider.MEOW_KEY to "com.android.theme.icon.meow",
            ShapesProvider.PEBBLE_KEY to "com.android.theme.icon.pebble",
            ShapesProvider.PURE_SQUARE_KEY to "com.android.theme.icon.square",
            ShapesProvider.RICE_BALLS_KEY to "com.android.theme.icon.samsung",
            ShapesProvider.ROUNDED_HEXAGON_KEY to "com.android.theme.icon.roundedhexagon",
            ShapesProvider.ROUNDED_RECT_KEY to "com.android.theme.icon.roundedrect",
            ShapesProvider.SEVEN_SIDED_COOKIE_KEY to "com.android.theme.icon.sevencookie",
            ShapesProvider.STRETCHED_KEY to "com.android.theme.icon.stretched",
            ShapesProvider.TAPERED_RECT_KEY to "com.android.theme.icon.taperedrect",
            ShapesProvider.TEARDROP_KEY to "com.android.theme.icon.teardrop",
            ShapesProvider.VESSEL_KEY to "com.android.theme.icon.vessel",
        )

    /** Returns the key of the launcher shape the system currently uses, if there is one. */
    @JvmStatic
    fun getCurrentShapeKey(context: Context): String? {
        val current = readOverlays(context)?.optString(ThemeUtils.ICON_SHAPE_KEY)
        return overlayPackages.entries
            .firstOrNull { it.value == current && DerpFestUtils.isPackageEnabled(context, current) }
            ?.key
    }

    /**
     * Only writes the setting: SystemUI then switches the shape in the same overlay transaction as
     * the theme colors. Enabling the overlay here as well would relaunch every activity twice.
     */
    @JvmStatic
    @WorkerThread
    fun apply(context: Context, shapeKey: String) {
        val overlays = readOverlays(context) ?: return
        val overlay =
            overlayPackages[shapeKey]?.takeIf { DerpFestUtils.isPackageEnabled(context, it) }
        if (overlay.orEmpty() == overlays.optString(ThemeUtils.ICON_SHAPE_KEY)) return
        // Putting null removes the key.
        overlays.put(ThemeUtils.ICON_SHAPE_KEY, overlay)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES,
            overlays.toString(),
        )
    }

    /** Returns null if the setting cannot be parsed, so that it is never overwritten then. */
    private fun readOverlays(context: Context): JSONObject? {
        val json =
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES,
            )
        if (json.isNullOrEmpty()) return JSONObject()
        return try {
            JSONObject(json)
        } catch (e: JSONException) {
            Log.e(TAG, "Unable to read the theme overlays", e)
            null
        }
    }
}
