/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import android.graphics.RectF
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class ContentSelectionsTest {
    private val hello = content(type = 1, text = "Hello", line = 0, left = 10f)
    private val world = content(type = 1, text = " world", line = 0, left = 50f)
    private val image = content(type = 2, text = "chip", line = 0, left = 100f)

    @Test
    fun parse_readsWordsAndImagesOnce() {
        val contents =
            ContentSelections.parse(answer(listOf(hello, world), listOf(hello, world, image)))

        assertThat(contents)
            .containsExactly(
                SelectableContent("Hello", 0, RectF(10f, 0f, 40f, 20f)),
                SelectableContent(" world", 0, RectF(50f, 0f, 80f, 20f)),
                SelectableContent(null, 0, RectF(100f, 0f, 130f, 20f)),
            )
            .inOrder()
    }

    @Test
    fun parse_skipsWhatCannotBeSelected() {
        val barcode = content(type = 3, text = "123", line = 0, left = 0f)
        val blank = content(type = 1, text = " ", line = 0, left = 0f)

        assertThat(ContentSelections.parse(answer(listOf(barcode, blank)))).isEmpty()
        assertThat(ContentSelections.parse(Bundle())).isEmpty()
    }

    @Test
    fun joinText_breaksLines() {
        val words = listOf(word("Hello", 0), word(" world", 0), word(" next", 1), word("4", 2))

        assertThat(ContentSelections.joinText(words)).isEqualTo("Hello world\nnext\n4")
    }

    private fun word(text: String, line: Int) = SelectableContent(text, line, RectF())

    private fun content(type: Int, text: String, line: Int, left: Float) =
        Bundle().apply {
            putString("text", text)
            putInt("lineId", line)
            putBundle("contentType", Bundle().apply { putInt("value", type) })
            putBundle(
                "rect",
                Bundle().apply {
                    putFloat("left", left)
                    putFloat("top", 0f)
                    putFloat("width", 30f)
                    putFloat("height", 20f)
                },
            )
        }

    private fun answer(vararg groups: List<Bundle>) =
        Bundle().apply {
            putBundle(
                "Contents",
                Bundle().apply {
                    putParcelableArrayList(
                        "contentGroups",
                        ArrayList(
                            groups.map {
                                Bundle().apply {
                                    putParcelableArrayList("contentRects", ArrayList(it))
                                }
                            }
                        ),
                    )
                },
            )
        }
}
