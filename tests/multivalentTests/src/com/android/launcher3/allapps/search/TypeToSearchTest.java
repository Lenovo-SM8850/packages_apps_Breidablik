/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

import static com.android.launcher3.allapps.search.AppsSearchContainerLayout.KEY_TIMEOUT_MS;
import static com.android.launcher3.allapps.search.AppsSearchContainerLayout.RESULT_TIMEOUT_MS;
import static com.android.launcher3.allapps.search.AppsSearchContainerLayout.isKeyboardPress;
import static com.android.launcher3.allapps.search.AppsSearchContainerLayout.isVisibleCharacter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.android.launcher3.allapps.search.AppsSearchContainerLayout.PendingKeys;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;

@RunWith(AndroidJUnit4.class)
public class TypeToSearchTest {
    private final InputDevice mKeyboard = new InputDevice.Builder()
            .setSources(InputDevice.SOURCE_KEYBOARD)
            .setKeyboardType(InputDevice.KEYBOARD_TYPE_ALPHABETIC).build();
    private final PendingKeys mKeys = new PendingKeys();

    private static KeyEvent down(int code, int meta) {
        return new KeyEvent(10, 10, KeyEvent.ACTION_DOWN, code, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
    }

    @Test
    public void acceptsPlainAndShiftButNotShortcuts() {
        assertTrue(isKeyboardPress(down(KeyEvent.KEYCODE_Z, 0), mKeyboard));
        assertTrue(isKeyboardPress(down(KeyEvent.KEYCODE_Z, KeyEvent.META_SHIFT_LEFT_ON),
                mKeyboard));
        for (int meta : new int[] {KeyEvent.META_CTRL_ON, KeyEvent.META_META_ON,
                KeyEvent.META_ALT_ON, KeyEvent.META_FUNCTION_ON,
                KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON}) {
            assertFalse(isKeyboardPress(down(KeyEvent.KEYCODE_A, meta), mKeyboard));
        }
    }

    @Test
    public void ignoresReleasesRepeatsEnterAndSyntheticKeys() {
        KeyEvent key = down(KeyEvent.KEYCODE_C, 0);
        assertFalse(isKeyboardPress(KeyEvent.changeAction(key, KeyEvent.ACTION_UP), mKeyboard));
        assertFalse(isKeyboardPress(KeyEvent.changeTimeRepeat(key, 20, 1), mKeyboard));
        assertFalse(isKeyboardPress(down(KeyEvent.KEYCODE_ENTER, 0), mKeyboard));
        assertFalse(isKeyboardPress(down(KeyEvent.KEYCODE_NUMPAD_ENTER, 0), mKeyboard));
        for (int flags : new int[] {KeyEvent.FLAG_IS_ACCESSIBILITY_EVENT,
                KeyEvent.FLAG_SOFT_KEYBOARD, KeyEvent.FLAG_CANCELED, KeyEvent.FLAG_FALLBACK}) {
            assertFalse(isKeyboardPress(KeyEvent.changeFlags(key, flags), mKeyboard));
        }
    }

    @Test
    public void requiresKeyboardSourceAndFullKeyboard() {
        KeyEvent key = down(KeyEvent.KEYCODE_C, 0);
        assertFalse(isKeyboardPress(key, null));
        assertFalse(isKeyboardPress(key, new InputDevice.Builder().setIsVirtualDevice(true)
                .setSources(InputDevice.SOURCE_KEYBOARD)
                .setKeyboardType(InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC).build()));
        key.setSource(InputDevice.SOURCE_GAMEPAD);
        assertFalse(isKeyboardPress(key, mKeyboard));
    }

    @Test
    public void onlyVisibleCharactersStartSearch() {
        for (int c : new int[] {'c', 'ㅋ', '日', '!', '7'}) {
            assertTrue(isVisibleCharacter(c));
        }
        for (int c : new int[] {0, '\n', '\t', ' ', 0xa0, 0x200b, 0x7f, 0x301,
                KeyCharacterMap.COMBINING_ACCENT | '^'}) {
            assertFalse(isVisibleCharacter(c));
        }
    }

    @Test
    public void keepsOrderAcrossAsyncCompletionAndNewTyping() {
        KeyEvent first = down(KeyEvent.KEYCODE_C, KeyEvent.META_SHIFT_ON);
        mKeys.add(first, 0);
        mKeys.add(down(KeyEvent.KEYCODE_A, 0), 1);
        KeyEvent sent = mKeys.next(2, true);
        assertNotSame(first, sent);
        assertEquals(KeyEvent.KEYCODE_C, sent.getKeyCode());
        assertTrue(sent.isShiftPressed());
        mKeys.add(down(KeyEvent.KEYCODE_L, 0), 3);
        assertNull(mKeys.next(4, true));
        assertTrue(mKeys.finish(sent, false, true));
        for (int code : new int[] {KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_L}) {
            KeyEvent key = mKeys.next(6, true);
            assertEquals(code, key.getKeyCode());
            assertFalse(mKeys.finish(sent, false, true));
            assertTrue(mKeys.finish(key, false, true));
        }
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void earlierKeyReturningFromOldImePrecedesFreshPreImeKey() {
        mKeys.add(down(KeyEvent.KEYCODE_Z, 0), 0);
        mKeys.addPreIme(down(KeyEvent.KEYCODE_D, 0));
        mKeys.add(down(KeyEvent.KEYCODE_Z, 0), 1);
        for (int code : new int[] {KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_D}) {
            KeyEvent key = mKeys.next(2, true);
            assertEquals(code, key.getKeyCode());
            assertTrue(mKeys.finish(key, false, true));
        }
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void cancellationInvalidatesOldCallbackEvenForSameKey() {
        KeyEvent key = down(KeyEvent.KEYCODE_Z, 0);
        mKeys.add(key, 0);
        mKeys.addPreIme(key);
        KeyEvent old = mKeys.next(2, true);
        mKeys.clear();
        assertNull(mKeys.next(3, true));
        mKeys.add(key, 4);
        KeyEvent current = mKeys.next(5, true);
        assertFalse(mKeys.finish(old, false, true));
        assertTrue(mKeys.finish(current, false, true));
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void noKeyboardAppUsesEditorImmediatelyForRestOfFocus() {
        KeyEvent key = down(KeyEvent.KEYCODE_Z, 0);
        mKeys.add(key, 0);
        mKeys.useEditor();
        assertEquals(KeyEvent.KEYCODE_Z, mKeys.next(0, false).getKeyCode());
        assertTrue(mKeys.isEmpty());
        assertEquals(Boolean.FALSE, mKeys.handleFocusedKey(key, mKeyboard, () -> false));
        assertTrue(mKeys.holdFollowingKey(KeyEvent.changeTimeRepeat(key, 20, 1), mKeyboard, true));
        assertFalse(mKeys.holdFollowingKey(KeyEvent.changeAction(key, KeyEvent.ACTION_UP),
                mKeyboard, true));
        mKeys.clear();
        assertNull(mKeys.handleFocusedKey(key, mKeyboard, () -> false));
    }

    @Test
    public void laterKeysDoNotExtendDeadlineAndEditorDrainsBothQueues() {
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        mKeys.add(down(KeyEvent.KEYCODE_A, 0), KEY_TIMEOUT_MS - 1);
        mKeys.addPreIme(down(KeyEvent.KEYCODE_L, 0));
        assertNull(mKeys.next(KEY_TIMEOUT_MS - 1, false));
        for (int code : new int[] {KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_L}) {
            assertEquals(code, mKeys.next(KEY_TIMEOUT_MS, false).getKeyCode());
            assertTrue(mKeys.usesEditor());
        }
        assertTrue(mKeys.isEmpty());
        assertEquals(Boolean.FALSE, mKeys.handleFocusedKey(down(KeyEvent.KEYCODE_X, 0),
                mKeyboard, () -> false));
    }

    @Test
    public void timeoutDoesNotDuplicateInFlightKeyOrLoseItsFallback() {
        for (boolean handled : new boolean[] {true, false}) {
            mKeys.clear();
            mKeys.add(down(KeyEvent.KEYCODE_A, 0), 0);
            KeyEvent sent = mKeys.next(1, true);
            mKeys.addPreIme(down(KeyEvent.KEYCODE_B, 0));
            assertNull(mKeys.next(KEY_TIMEOUT_MS, false));
            assertEquals(!handled, mKeys.finish(sent, handled, false));
            assertEquals(KeyEvent.KEYCODE_B, mKeys.next(KEY_TIMEOUT_MS, false).getKeyCode());
            assertTrue(mKeys.usesEditor());
            assertTrue(mKeys.isEmpty());
        }
    }

    @Test
    public void editingKeysAndReleasesStayBetweenLetters() {
        for (int code : new int[] {KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_CUT,
                KeyEvent.KEYCODE_PASTE}) {
            mKeys.add(down(KeyEvent.KEYCODE_A, 0), 0);
            KeyEvent edit = down(code, 0);
            assertTrue(mKeys.holdFollowingKey(edit, mKeyboard, true));
            assertTrue(mKeys.holdFollowingKey(KeyEvent.changeAction(edit, KeyEvent.ACTION_UP),
                    mKeyboard, true));
            mKeys.addPreIme(down(KeyEvent.KEYCODE_B, 0));
            mKeys.useEditor();
            assertEquals(KeyEvent.KEYCODE_A, mKeys.next(1, false).getKeyCode());
            for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                KeyEvent event = mKeys.next(1, false);
                assertEquals(code, event.getKeyCode());
                assertEquals(action, event.getAction());
            }
            assertEquals(KeyEvent.KEYCODE_B, mKeys.next(1, false).getKeyCode());
            assertTrue(mKeys.isEmpty());
            mKeys.clear();
        }
    }

    @Test
    public void onlyEditorShortcutsWaitWithPendingText() {
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        for (KeyEvent key : new KeyEvent[] {down(KeyEvent.KEYCODE_ESCAPE, 0),
                down(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_SHIFT_ON),
                down(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON),
                down(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON)}) {
            assertFalse(mKeys.holdFollowingKey(key, mKeyboard, true));
        }
        KeyEvent paste = down(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON);
        assertTrue(mKeys.holdFollowingKey(paste, mKeyboard, true));
        assertTrue(mKeys.holdFollowingKey(KeyEvent.changeAction(paste, KeyEvent.ACTION_UP),
                mKeyboard, true));
    }

    @Test
    public void readyImeDoesNotLetLateKeyBypassInFlightKey() {
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        KeyEvent sent = mKeys.next(1, true);
        mKeys.addPreIme(down(KeyEvent.KEYCODE_L, 0));
        assertEquals(Boolean.TRUE, mKeys.handleFocusedKey(down(KeyEvent.KEYCODE_A, 0),
                mKeyboard, () -> true));
        assertNull(mKeys.next(2, true));
        assertFalse(mKeys.finish(sent, true, true));
        for (int code : new int[] {KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_L}) {
            KeyEvent key = mKeys.next(3, true);
            assertEquals(code, key.getKeyCode());
            assertFalse(mKeys.finish(key, true, true));
        }
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void restartRetriesOnlyUnhandledKeyAheadOfFollowingTyping() {
        for (boolean handled : new boolean[] {true, false}) {
            mKeys.add(down(KeyEvent.KEYCODE_A, 0), 0);
            KeyEvent sent = mKeys.next(1, true);
            mKeys.addPreIme(down(KeyEvent.KEYCODE_B, 0));
            mKeys.onConnectionRestart();
            assertFalse(mKeys.finish(sent, handled, false));
            assertNull(mKeys.next(2, false));
            if (!handled) {
                KeyEvent retry = mKeys.next(3, true);
                assertNotSame(sent, retry);
                assertEquals(KeyEvent.KEYCODE_A, retry.getKeyCode());
                assertFalse(mKeys.finish(sent, false, true));
                assertFalse(mKeys.finish(retry, true, true));
            }
            KeyEvent next = mKeys.next(4, true);
            assertEquals(KeyEvent.KEYCODE_B, next.getKeyCode());
            assertFalse(mKeys.finish(next, true, true));
            assertTrue(mKeys.isEmpty());
        }
    }

    @Test
    public void restartBeforeCallbackDoesNotResetDeadline() {
        mKeys.add(down(KeyEvent.KEYCODE_Z, 0), 0);
        KeyEvent sent = mKeys.next(1, true);
        mKeys.onConnectionRestart();
        assertFalse(mKeys.finish(sent, false, true));
        assertEquals(KeyEvent.KEYCODE_Z, mKeys.next(KEY_TIMEOUT_MS, false).getKeyCode());
        assertTrue(mKeys.usesEditor());
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void readyImeKeepsHeldKeysPastDeadline() {
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        mKeys.add(down(KeyEvent.KEYCODE_A, 0), 1);
        for (int code : new int[] {KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_A}) {
            KeyEvent key = mKeys.next(KEY_TIMEOUT_MS, true);
            assertEquals(code, key.getKeyCode());
            assertFalse(mKeys.usesEditor());
            assertTrue(mKeys.isInFlight(key));
            assertFalse(mKeys.finish(key, true, true));
        }
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void reportOfOlderConnectionCountsUntilItIsClosed() throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AppsSearchContainerLayout view =
                    mock(AppsSearchContainerLayout.class, CALLS_REAL_METHODS);
            doReturn(new Handler(Looper.getMainLooper())).when(view).getHandler();
            // The mock has no timeout runnable to remove.
            doReturn(true).when(view).removeCallbacks(null);
            try {
                Field keys = AppsSearchContainerLayout.class.getDeclaredField("mPendingKeys");
                keys.setAccessible(true);
                keys.set(view, new PendingKeys());
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            // The keyboard app is bound after the first connection was made: the framework
            // makes a second one and then reports the first.
            view.onCreateInputConnection(new EditorInfo());
            view.onCreateInputConnection(new EditorInfo());
            view.onInputConnectionOpenedInternal(
                    mock(InputConnection.class), new EditorInfo(), null);
            assertTrue(view.mConnectionOpened);
            view.onCreateInputConnection(new EditorInfo());
            assertTrue(view.mConnectionOpened);
            view.onInputConnectionClosedInternal();
            assertFalse(view.mConnectionOpened);
            view.onInputConnectionOpenedInternal(
                    mock(InputConnection.class), new EditorInfo(), null);
            assertTrue(view.mConnectionOpened);
        });
    }

    @Test
    public void enterWaitsForLateResults() {
        KeyEvent enter = down(KeyEvent.KEYCODE_ENTER, 0);
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        assertTrue(mKeys.holdFollowingKey(enter, mKeyboard, true));
        assertTrue(mKeys.holdFollowingKey(KeyEvent.changeAction(enter, KeyEvent.ACTION_UP),
                mKeyboard, true));
        mKeys.addPreIme(down(KeyEvent.KEYCODE_A, 0));
        assertFalse(mKeys.waitsForResults(1, false));
        KeyEvent letter = mKeys.next(1, true);
        assertFalse(mKeys.waitsForResults(2, false));
        assertFalse(mKeys.finish(letter, true, true));
        assertTrue(mKeys.waitsForResults(10, false));
        assertTrue(mKeys.waitsForResults(10 + RESULT_TIMEOUT_MS - 1, false));
        assertFalse(mKeys.waitsForResults(10 + RESULT_TIMEOUT_MS - 1, true));
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent key = mKeys.next(20, true);
            assertEquals(KeyEvent.KEYCODE_ENTER, key.getKeyCode());
            assertEquals(action, key.getAction());
            assertFalse(mKeys.finish(key, true, true));
        }
        assertEquals(KeyEvent.KEYCODE_A, mKeys.next(20, true).getKeyCode());
    }

    @Test
    public void enterWithoutResultsIsDroppedWithItsRelease() {
        for (boolean released : new boolean[] {true, false}) {
            for (int code : new int[] {KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER}) {
                mKeys.clear();
                KeyEvent enter = down(code, 0);
                KeyEvent up = KeyEvent.changeAction(enter, KeyEvent.ACTION_UP);
                mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
                assertTrue(mKeys.holdFollowingKey(enter, mKeyboard, true));
                if (released) {
                    assertTrue(mKeys.holdFollowingKey(up, mKeyboard, true));
                }
                mKeys.addPreIme(down(KeyEvent.KEYCODE_B, 0));
                mKeys.useEditor();
                assertEquals(KeyEvent.KEYCODE_C, mKeys.next(1, false).getKeyCode());
                assertTrue(mKeys.waitsForResults(10, false));
                assertFalse(mKeys.waitsForResults(10 + RESULT_TIMEOUT_MS, false));
                assertEquals(KeyEvent.KEYCODE_B, mKeys.next(600, false).getKeyCode());
                assertTrue(mKeys.isEmpty());
                if (!released) {
                    assertTrue(mKeys.holdFollowingKey(up, mKeyboard, true));
                }
                assertFalse(mKeys.holdFollowingKey(up, mKeyboard, true));
            }
        }
    }

    @Test
    public void deleteRepeatsAreSwallowedOnlyWhileKeysAreHeld() {
        for (int code : new int[] {KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL}) {
            mKeys.clear();
            KeyEvent delete = down(code, 0);
            KeyEvent repeat = KeyEvent.changeTimeRepeat(delete, 20, 1);
            mKeys.add(down(KeyEvent.KEYCODE_A, 0), 0);
            assertTrue(mKeys.holdFollowingKey(delete, mKeyboard, true));
            assertTrue(mKeys.holdFollowingKey(repeat, mKeyboard, true));
            mKeys.useEditor();
            mKeys.next(1, false);
            mKeys.next(1, false);
            assertTrue(mKeys.isEmpty());
            assertFalse(mKeys.holdFollowingKey(repeat, mKeyboard, true));
            assertFalse(mKeys.holdFollowingKey(
                    KeyEvent.changeAction(delete, KeyEvent.ACTION_UP), mKeyboard, true));
        }
    }

    @Test
    public void rightAltCharactersWaitWithPendingText() {
        mKeys.add(down(KeyEvent.KEYCODE_A, 0), 0);
        assertTrue(mKeys.holdFollowingKey(down(KeyEvent.KEYCODE_C,
                KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON), mKeyboard, true));
    }

    @Test
    public void focusKeysAndFollowingEnterAreDroppedWhileKeysAreHeld() {
        for (int code : new int[] {KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_TAB}) {
            mKeys.clear();
            mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
            for (int dropped : new int[] {code, KeyEvent.KEYCODE_ENTER}) {
                KeyEvent key = down(dropped, 0);
                assertTrue(mKeys.holdFollowingKey(key, mKeyboard, true));
                assertTrue(mKeys.holdFollowingKey(KeyEvent.changeTimeRepeat(key, 20, 1),
                        mKeyboard, true));
                assertTrue(mKeys.holdFollowingKey(
                        KeyEvent.changeAction(key, KeyEvent.ACTION_UP), mKeyboard, true));
            }
            assertTrue(mKeys.holdFollowingKey(down(KeyEvent.KEYCODE_A, 0), mKeyboard, true));
            for (int letter : new int[] {KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_A}) {
                KeyEvent key = mKeys.next(1, true);
                assertEquals(letter, key.getKeyCode());
                assertFalse(mKeys.finish(key, true, true));
            }
            assertTrue(mKeys.isEmpty());
            // With nothing held, both act as usual again.
            assertFalse(mKeys.holdFollowingKey(down(code, 0), mKeyboard, true));
            assertFalse(mKeys.holdFollowingKey(down(KeyEvent.KEYCODE_ENTER, 0), mKeyboard, true));
            mKeys.add(down(KeyEvent.KEYCODE_C, 0), 2);
            assertTrue(mKeys.holdFollowingKey(down(KeyEvent.KEYCODE_ENTER, 0), mKeyboard, true));
            mKeys.useEditor();
            assertEquals(KeyEvent.KEYCODE_C, mKeys.next(3, false).getKeyCode());
            assertEquals(KeyEvent.KEYCODE_ENTER, mKeys.next(3, false).getKeyCode());
        }
    }

    @Test
    public void enterQueuedBeforeFocusKeyKeepsItsRelease() {
        KeyEvent enter = down(KeyEvent.KEYCODE_ENTER, 0);
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        assertTrue(mKeys.holdFollowingKey(enter, mKeyboard, true));
        assertTrue(mKeys.holdFollowingKey(down(KeyEvent.KEYCODE_DPAD_DOWN, 0), mKeyboard, true));
        assertTrue(mKeys.holdFollowingKey(KeyEvent.changeAction(enter, KeyEvent.ACTION_UP),
                mKeyboard, true));
        mKeys.useEditor();
        assertEquals(KeyEvent.KEYCODE_C, mKeys.next(1, false).getKeyCode());
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent key = mKeys.next(1, false);
            assertEquals(KeyEvent.KEYCODE_ENTER, key.getKeyCode());
            assertEquals(action, key.getAction());
        }
        assertTrue(mKeys.isEmpty());
    }

    @Test
    public void releaseOfDroppedFocusKeyIsSwallowedAfterTheText() {
        KeyEvent focus = down(KeyEvent.KEYCODE_DPAD_DOWN, 0);
        KeyEvent up = KeyEvent.changeAction(focus, KeyEvent.ACTION_UP);
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        assertEquals(Boolean.TRUE, mKeys.handleFocusedKey(focus, mKeyboard, () -> false));
        mKeys.useEditor();
        mKeys.next(1, false);
        assertTrue(mKeys.isEmpty());
        assertEquals(Boolean.TRUE, mKeys.handleFocusedKey(up, mKeyboard, () -> true));
        assertEquals(Boolean.FALSE, mKeys.handleFocusedKey(up, mKeyboard, () -> true));
    }

    @Test
    public void repeatOfFocusKeyPressedBeforeTheTextDoesNotMoveTheFocus() {
        KeyEvent focus = down(KeyEvent.KEYCODE_DPAD_DOWN, 0);
        KeyEvent repeat = KeyEvent.changeTimeRepeat(focus, 20, 1);
        assertFalse(mKeys.holdFollowingKey(focus, mKeyboard, true));
        mKeys.add(down(KeyEvent.KEYCODE_C, 0), 0);
        assertTrue(mKeys.holdFollowingKey(repeat, mKeyboard, true));
        assertFalse(mKeys.holdFollowingKey(KeyEvent.changeAction(focus, KeyEvent.ACTION_UP),
                mKeyboard, true));
        mKeys.useEditor();
        mKeys.next(1, false);
        assertFalse(mKeys.holdFollowingKey(repeat, mKeyboard, true));
    }
}
