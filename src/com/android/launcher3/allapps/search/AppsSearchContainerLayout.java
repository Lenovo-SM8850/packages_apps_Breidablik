/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.launcher3.allapps.search;

import static android.view.View.MeasureSpec.EXACTLY;
import static android.view.View.MeasureSpec.getSize;
import static android.view.View.MeasureSpec.makeMeasureSpec;

import static com.android.launcher3.Utilities.prefixTextWithIcon;
import static com.android.launcher3.icons.IconNormalizer.ICON_VISIBLE_AREA_FACTOR;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.PaintDrawable;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.AttributeSet;
import android.util.SparseBooleanArray;
import android.util.SparseIntArray;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnTouchListener;
import android.view.ViewGroup.MarginLayoutParams;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.graphics.ColorUtils;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.ExtendedEditText;
import com.android.launcher3.Insettable;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherState;
import com.android.launcher3.R;
import com.android.launcher3.deviceprofile.WorkspaceProfile;
import com.android.launcher3.qsb.QsbLayout;
import com.android.launcher3.Utilities;
import com.android.launcher3.allapps.ActivityAllAppsContainerView;
import com.android.launcher3.allapps.AppDrawerStyle;
import com.android.launcher3.allapps.AllAppsStore;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.allapps.PrivateProfileManager;
import com.android.launcher3.allapps.SearchUiManager;
import com.android.launcher3.search.SearchCallback;
import com.android.launcher3.graphics.ThemeManager;
import com.android.launcher3.util.ApiWrapper;
import com.android.launcher3.views.ActivityContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.function.BooleanSupplier;

/**
 * Layout to contain the All-apps search UI.
 */
public class AppsSearchContainerLayout extends ExtendedEditText
        implements SearchUiManager, SearchCallback<AdapterItem>,
        AllAppsStore.OnUpdateListener, Insettable {

    // Allow a cold IME to bind, but never replay typing into a later search.
    static final long KEY_TIMEOUT_MS = 1000;
    // How long a held Enter or focus key waits for the results of the text.
    static final long RESULT_TIMEOUT_MS = 500;

    private final ActivityContext mLauncher;
    private final AllAppsSearchBarController mSearchBarController;
    private final PendingKeys mPendingKeys = new PendingKeys();
    private KeyEvent mDeadKey;
    @VisibleForTesting
    boolean mConnectionOpened;
    private boolean mInputReleased;
    // The text whose results are shown, null while there are none.
    private String mResultQuery;
    private final Runnable mKeyTimeout = this::onKeyTimeout;
    private final Runnable mDispatchKeys = this::dispatchNextKey;

    private ActivityAllAppsContainerView<?> mAppsView;

    private boolean mEnterDown;

    // The amount of pixels to shift down and overlap with the rest of the content.
    private final int mContentOverlap;

    public AppsSearchContainerLayout(Context context) {
        this(context, null);
    }

    public AppsSearchContainerLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AppsSearchContainerLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        mLauncher = ActivityContext.lookupContext(context);
        mSearchBarController = new AllAppsSearchBarController();

        mContentOverlap =
                getResources().getDimensionPixelSize(R.dimen.all_apps_search_bar_content_overlap);
        if (AppDrawerStyle.isCustomColorEnabled(context)) {
            float radius = getResources().getDimension(R.dimen.rounded_button_radius);
            PaintDrawable background = new PaintDrawable(
                    AppDrawerStyle.getSearchBackgroundColor(context));
            background.setCornerRadius(radius);
            setClipToOutline(radius > 0);
            setBackground(background);
            int contentColor = AppDrawerStyle.getSearchContentColor(context, getCurrentTextColor());
            setTextColor(contentColor);
            setHintTextColor(ColorUtils.setAlphaComponent(contentColor, AppDrawerStyle.HINT_ALPHA));
        }
    }

    private Drawable tintMonochromeIcon(Drawable drawable) {
        if (drawable == null || !AppDrawerStyle.isCustomColorEnabled(getContext())) {
            return drawable;
        }
        Drawable copy = drawable.mutate();
        copy.setTint(AppDrawerStyle.getSearchContentColor(getContext(), getCurrentTextColor()));
        return copy;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAppsView != null) {
            mAppsView.getAppsStore().addUpdateListener(this);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPendingKeys();
        mConnectionOpened = false;
        super.onDetachedFromWindow();
        mAppsView.getAppsStore().removeUpdateListener(this);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Update the width to match the grid padding
        if (mAppsView == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        // The active recycler view can be null while the paged drawer is rebuilding its pages.
        View widthSource = mAppsView.getActiveRecyclerView();
        if (widthSource == null) {
            widthSource = mAppsView.getAppsRecyclerViewContainer();
        }
        if (widthSource == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        DeviceProfile dp = mLauncher.getDeviceProfile();
        int myRequestedWidth = getSize(widthMeasureSpec);
        int rowWidth = myRequestedWidth - widthSource.getPaddingLeft()
                - widthSource.getPaddingRight();

        if (mAppsView != null) {
            WorkspaceProfile workspaceProfile = dp.getBaseGridWorkspaceProfile();
            int cellWidth = DeviceProfile.calculateCellWidth(rowWidth,
                    workspaceProfile.getCellLayoutBorderSpacePx().x,
                    dp.getHotseatProfile().getNumShownIcons());
            int iconVisibleSize =
                    Math.round(ICON_VISIBLE_AREA_FACTOR * workspaceProfile.getIconSizePx());
            int iconPadding = cellWidth - iconVisibleSize;

            int myWidth = rowWidth - iconPadding + getPaddingLeft() + getPaddingRight();
            super.onMeasure(makeMeasureSpec(myWidth, EXACTLY), heightMeasureSpec);
        } else {
            // Fallback to default measurement if mAppsView is not initialized yet
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);

        Drawable gIcon = getContext().getDrawable(R.drawable.ic_allapps_g_color);
        Drawable gIconThemed = getContext().getDrawable(R.drawable.ic_allapps_g_themed);
        Drawable sIcon = getContext().getDrawable(R.drawable.ic_allapps_search);
        Drawable actions = getContext().getDrawable(R.drawable.ic_allapps_actions_color);
        Drawable actionsThemed = getContext().getDrawable(R.drawable.ic_allapps_actions_themed);

        // Shift the widget horizontally so that its centered in the parent (b/63428078)
        View parent = (View) getParent();
        if (parent != null) {
            int availableWidth = parent.getWidth() - parent.getPaddingLeft()
                    - parent.getPaddingRight();
            int myWidth = right - left;
            int expectedLeft = parent.getPaddingLeft() + (availableWidth - myWidth) / 2;
            int shift = expectedLeft - left;
            setTranslationX(shift);
        }

        boolean showQSB = Utilities.showQSB(getContext());
        boolean isDockThemed = ThemeManager.INSTANCE.get(getContext()).isIconThemeEnabled();
        boolean hasGoogleApp = Utilities.isGSAEnabled(getContext());

        if (showQSB) {
            if (!isDockThemed) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(gIcon, null, actions, null);
            } else {
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                        tintMonochromeIcon(gIconThemed), null, tintMonochromeIcon(actionsThemed),
                        null);
            }
        } else {
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                    tintMonochromeIcon(sIcon), null, actions, null);
        }

        int leftSlotWidth = getResources().getDimensionPixelSize(R.dimen.qsb_icon_tap_size);
        int actionSlotWidth = getResources().getDimensionPixelSize(R.dimen.qsb_icon_tap_size);
        int rightGroupWidth = actionSlotWidth * 2;
        int rightGroupStart = getWidth() - getPaddingEnd() - rightGroupWidth;

        setOnTouchListener(new OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_UP) {
                    float touchX = getLayoutDirection() == LAYOUT_DIRECTION_RTL
                            ? getWidth() - event.getX() : event.getX();
                    Drawable rightDrawable = getCompoundDrawablesRelative()[2];
                    Drawable leftDrawable = getCompoundDrawablesRelative()[0];

                    // Left slot (G icon when showQSB)
                    if (leftDrawable != null && touchX <= (getPaddingStart() + leftSlotWidth)) {
                        if (hasGoogleApp && showQSB) {
                            Intent gIntent = getContext().getPackageManager()
                                    .getLaunchIntentForPackage(Utilities.GSA_PACKAGE);
                            if (gIntent != null) {
                                gIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                                getContext().startActivity(gIntent);
                                return true;
                            }
                        }
                        return false;
                    }

                    // Right two slots: mic then lens
                    if (rightDrawable != null && touchX >= rightGroupStart) {
                        if (touchX < (rightGroupStart + actionSlotWidth)) {
                            // Mic slot – voice search
                            String searchPackage = QsbLayout.getSearchPackage(getContext());
                            if (searchPackage != null) {
                                Intent voiceIntent = new Intent(
                                        Utilities.GSA_PACKAGE.equals(searchPackage)
                                                ? "com.google.android.googlequicksearchbox.action.CLASSIC_GSA_VOICE_SEARCH"
                                                : Intent.ACTION_VOICE_COMMAND)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        .setPackage(searchPackage);
                                try {
                                    getContext().startActivity(voiceIntent);
                                } catch (android.content.ActivityNotFoundException
                                        | SecurityException e) {
                                    android.util.Log.w("AppsSearchContainer",
                                            "Unable to launch voice search", e);
                                }
                            }
                        } else {
                            // Lens slot
                            if (hasGoogleApp) {
                                Intent lensIntent = new Intent(Intent.ACTION_VIEW)
                                        .setPackage(Utilities.GSA_PACKAGE)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        .setData(Uri.parse(Utilities.LENS_URI))
                                        .putExtra("LensHomescreenShortcut", true);
                                try {
                                    getContext().startActivity(lensIntent);
                                } catch (android.content.ActivityNotFoundException
                                        | SecurityException e) {
                                    android.util.Log.w("AppsSearchContainer",
                                            "Unable to launch Google Lens", e);
                                }
                            }
                        }
                        return true;
                    }

                    // Middle area – Pixel Search if installed
                    if (touchX > (getPaddingStart() + leftSlotWidth) && touchX < rightGroupStart) {
                        Intent pixelSearchIntent = getContext().getPackageManager()
                                .getLaunchIntentForPackage("rk.android.app.pixelsearch");
                        if (pixelSearchIntent != null) {
                            pixelSearchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            getContext().startActivity(pixelSearchIntent);
                            return true;
                        }
                        return false;
                    }
                }
                return false;
            }
        });

        offsetTopAndBottom(mContentOverlap);
    }

    @Override
    public void initializeSearch(ActivityAllAppsContainerView<?> appsView) {
        mAppsView = appsView;
        mSearchBarController.initialize(
                new DefaultAppSearchAlgorithm(getContext(), mLauncher.getUiExecutor(), true),
                this, mLauncher, this);
    }

    @Override
    public void onAppsUpdated() {
        mSearchBarController.refreshSearchResult();
    }

    @Override
    public void resetSearch() {
        cancelPendingKeys();
        mSearchBarController.reset();
    }

    /**
     * The input method keeps a view that lost the focus as its target until another one takes over,
     * which no view on Home does in touch mode. Typing would go to the field of the closed drawer.
     */
    public void releaseInput() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm == null || !imm.isActive(this)) {
            return;
        }
        clearFocus();
        mInputReleased = true;
        imm.restartInput(this);
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo info) {
        return mInputReleased ? handleCreateInputConnection(null)
                : super.onCreateInputConnection(info);
    }

    @Override
    public boolean focusSearchField() {
        // The drawer-open preference also calls this during a keyboard-initiated transition.
        return mPendingKeys.isEmpty() && mSearchBarController.focusSearchField();
    }

    @Override
    public boolean isSearchQueryEmpty() {
        String query = Utilities.trim(getEditableText().toString());
        return query.isEmpty();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isEnter(keyCode)) {
            mEnterDown = true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (isEnter(keyCode)) {
            boolean enterDown = mEnterDown;
            mEnterDown = false;
            if (!enterDown) {
                // The keyboard app used the press to commit the text being composed. Keep the
                // focus, or the text that it commits after this is lost.
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }

    private static boolean isEnter(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    static boolean isKeyboardPress(KeyEvent event, InputDevice device) {
        return isHardwareKeyDown(event, device) && !isEnter(event.getKeyCode())
                && (event.hasNoModifiers() || event.hasModifiers(KeyEvent.META_SHIFT_ON));
    }

    private static boolean isHardwareKeyDown(KeyEvent event, InputDevice device) {
        return event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                && !event.isCanceled()
                && (event.getFlags() & (KeyEvent.FLAG_SOFT_KEYBOARD
                        | KeyEvent.FLAG_IS_ACCESSIBILITY_EVENT | KeyEvent.FLAG_FALLBACK)) == 0
                && event.isFromSource(InputDevice.SOURCE_KEYBOARD)
                && !event.isFromSource(InputDevice.SOURCE_GAMEPAD)
                && device != null && device.isFullKeyboard();
    }

    static boolean isVisibleCharacter(int c) {
        return c > 0 && Character.isValidCodePoint(c) && !Character.isISOControl(c)
                && !Character.isWhitespace(c) && !Character.isSpaceChar(c)
                && Character.getType(c) != Character.FORMAT
                && Character.getType(c) != Character.NON_SPACING_MARK
                && Character.getType(c) != Character.ENCLOSING_MARK;
    }

    /** The original event is already past ViewRootImpl's IME stage. */
    public boolean handleSearchKey(KeyEvent event, @Nullable Launcher home) {
        if (home == null && isFocused()) {
            Boolean handled = mPendingKeys.handleFocusedKey(event, event.getDevice(),
                    this::isImeReady);
            if (handled != null) {
                return handled;
            }
        }
        if (!isKeyboardPress(event, event.getDevice())) {
            return false;
        }
        int c = event.getUnicodeChar();
        if ((c & KeyCharacterMap.COMBINING_ACCENT) != 0) {
            mDeadKey = new KeyEvent(event);
            removeCallbacks(mKeyTimeout);
            postDelayed(mKeyTimeout, KEY_TIMEOUT_MS);
            return true;
        }
        KeyEvent accent = mDeadKey;
        mDeadKey = null;
        removeCallbacks(mKeyTimeout);
        if (!isVisibleCharacter(c)) {
            return false;
        }
        if (accent != null && accent.getDeviceId() == event.getDeviceId()
                && KeyEvent.getDeadChar(accent.getUnicodeChar()
                        & KeyCharacterMap.COMBINING_ACCENT_MASK, c) != 0) {
            mPendingKeys.add(accent, SystemClock.uptimeMillis());
        }
        mPendingKeys.add(event, SystemClock.uptimeMillis());
        postDelayed(mKeyTimeout, KEY_TIMEOUT_MS);
        if (home != null) {
            // Establish the focus path before the next hardware event reaches pre-IME.
            home.getStateManager().goToState(LauncherState.ALL_APPS, false);
        }
        if (!isShown() || !requestFocusExplicitly()) {
            cancelPendingKeys();
            return false;
        }
        if (Settings.Secure.getInt(getContext().getContentResolver(),
                Settings.Secure.SHOW_IME_WITH_HARD_KEYBOARD, 0) != 0) {
            showKeyboard();
        }
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm == null || imm.getCurrentInputMethodInfo() == null) {
            mPendingKeys.useEditor();
        }
        dispatchNextKey();
        return true;
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        // Keep new typing from overtaking the key that requested focus.
        return mPendingKeys.holdFollowingKey(event, event.getDevice(), true)
                || super.onKeyPreIme(keyCode, event);
    }

    @Override
    public void onInputConnectionOpenedInternal(InputConnection ic, EditorInfo info,
            Handler handler) {
        // Taskbar's view looper can differ from the input method manager's looper.
        Handler viewHandler = getHandler();
        if (viewHandler == null) {
            return;
        }
        if (!viewHandler.getLooper().isCurrentThread()) {
            viewHandler.post(() -> onInputConnectionOpenedInternal(ic, info, handler));
            return;
        }
        super.onInputConnectionOpenedInternal(ic, info, handler);
        mConnectionOpened = true;
        dispatchNextKey();
    }

    // Unlike the creation of a connection, which the framework may throw away, this is only
    // reported for the connection in use, before the one that replaces it is opened.
    @Override
    public void onInputConnectionClosedInternal() {
        Handler viewHandler = getHandler();
        if (viewHandler == null) {
            return;
        }
        if (!viewHandler.getLooper().isCurrentThread()) {
            viewHandler.post(this::onInputConnectionClosedInternal);
            return;
        }
        super.onInputConnectionClosedInternal();
        mConnectionOpened = false;
        mPendingKeys.onConnectionRestart();
    }

    private boolean isEditorTarget() {
        return isFocused() && isShown() && hasWindowFocus() && mAppsView.isAllAppsSearchActive()
                && mAppsView.getCurrentPage() != ActivityAllAppsContainerView.AdapterHolder.WORK;
    }

    private boolean isImeReady() {
        if (!mConnectionOpened) {
            return false;
        }
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        return imm != null && imm.hasActiveInputConnection(this);
    }

    private void onKeyTimeout() {
        mDeadKey = null;
        dispatchNextKey();
    }

    private void dispatchNextKey() {
        while (!mPendingKeys.isEmpty()) {
            if (!isEditorTarget()) {
                cancelPendingKeys();
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (mPendingKeys.waitsForResults(now, getText().toString().equals(mResultQuery))) {
                postDelayed(mDispatchKeys, RESULT_TIMEOUT_MS);
                return;
            }
            KeyEvent key = mPendingKeys.next(now, isImeReady());
            if (key == null) {
                return;
            }
            if (mPendingKeys.usesEditor()) {
                dispatchToEditor(key);
                continue;
            }
            int result = getContext().getSystemService(InputMethodManager.class)
                    .dispatchInputEvent(key, key, this::onKeyFinished, getHandler());
            if (result == InputMethodManager.DISPATCH_IN_PROGRESS) {
                return;
            }
            finishKey(key, result == InputMethodManager.DISPATCH_HANDLED);
        }
        if (mDeadKey == null) {
            removeCallbacks(mKeyTimeout);
        }
    }

    private void onKeyFinished(Object token, boolean handled) {
        if (mPendingKeys.isInFlight(token)) {
            finishKey((KeyEvent) token, handled);
            // This can run before the text that the keyboard app sent for the key is applied.
            post(mDispatchKeys);
        }
    }

    private void finishKey(KeyEvent key, boolean handled) {
        if (mPendingKeys.finish(key, handled, isImeReady()) && isEditorTarget()) {
            dispatchToEditor(key);
        }
    }

    private void dispatchToEditor(KeyEvent key) {
        if (!super.dispatchKeyEvent(key) && key.getAction() == KeyEvent.ACTION_DOWN
                && key.isCtrlPressed()) {
            super.dispatchKeyShortcutEvent(key);
        }
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, Rect previous) {
        boolean restart = focused && mInputReleased;
        if (restart) {
            mInputReleased = false;
        }
        super.onFocusChanged(focused, direction, previous);
        if (restart) {
            // Still the target, so the focus alone does not connect it again.
            getContext().getSystemService(InputMethodManager.class).restartInput(this);
        }
        if (!focused) {
            cancelPendingKeys();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) {
            cancelPendingKeys();
        }
    }

    /** Discard typing when the search field is no longer the destination. */
    public void cancelPendingKeys() {
        removeCallbacks(mKeyTimeout);
        removeCallbacks(mDispatchKeys);
        mDeadKey = null;
        mPendingKeys.clear();
    }

    /** One outstanding IME request at a time so editor fallback stays in typing order. */
    static final class PendingKeys {
        // Events returning from the old IME were pressed before those caught at pre-IME.
        private final ArrayDeque<KeyEvent> mQueue = new ArrayDeque<>();
        private final ArrayDeque<KeyEvent> mPreIme = new ArrayDeque<>();
        private final SparseIntArray mHeldKeys = new SparseIntArray();
        // Dropped keys whose release is still to come.
        private final SparseBooleanArray mDroppedKeys = new SparseBooleanArray();
        private long mDeadline;
        private long mResultDeadline;
        private KeyEvent mInFlight;
        private boolean mRestarted;
        private boolean mUseEditor;
        private boolean mFocusKeyDropped;

        boolean isEmpty() {
            return mInFlight == null && mQueue.isEmpty() && mPreIme.isEmpty();
        }

        // Leaving touch mode can focus the field after the event passed the IME.
        // Return null to let that key start a new search.
        @Nullable
        Boolean handleFocusedKey(KeyEvent event, InputDevice device, BooleanSupplier imeReady) {
            boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0;
            if (!isEmpty() || (!pressed && mDroppedKeys.get(event.getKeyCode()))) {
                return holdFollowingKey(event, device, false);
            }
            if (mUseEditor || imeReady.getAsBoolean()) {
                return false;
            }
            return null;
        }

        boolean holdFollowingKey(KeyEvent event, InputDevice device, boolean preIme) {
            int code = event.getKeyCode();
            if (mDroppedKeys.get(code)) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    mDroppedKeys.delete(code);
                    mHeldKeys.delete(code);
                    return true;
                }
                if (event.getRepeatCount() != 0) {
                    return true;
                }
                mDroppedKeys.delete(code);
            }
            if (isEmpty()) {
                mFocusKeyDropped = false;
            }
            if (!isEmpty() && isFocusKey(code) && event.getRepeatCount() != 0) {
                // Pressed before the text, and still down.
                return true;
            }
            boolean held = mHeldKeys.get(code, Integer.MIN_VALUE) == event.getDeviceId();
            if (held && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() != 0) {
                // Holding a delete key keeps deleting once the held keys are through.
                return !isEmpty() || (code != KeyEvent.KEYCODE_DEL
                        && code != KeyEvent.KEYCODE_FORWARD_DEL);
            }
            if (held && event.getAction() == KeyEvent.ACTION_UP) {
                mHeldKeys.delete(code);
                if (isEmpty()) {
                    return false;
                }
            } else if (isEmpty() || !isHardwareKeyDown(event, device) || !actsOnText(event)) {
                return false;
            }
            // Moving the focus now would lose the text still held, and an Enter that follows is
            // meant for what would have got the focus, not for the first result.
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (isFocusKey(code) || (mFocusKeyDropped && isEnter(code)))) {
                mFocusKeyDropped = true;
                mDroppedKeys.put(code, true);
                return true;
            }
            if (preIme) {
                addPreIme(event);
            } else {
                add(event, SystemClock.uptimeMillis());
            }
            return true;
        }

        private static boolean actsOnText(KeyEvent event) {
            int code = event.getKeyCode();
            if (isFocusKey(code)) {
                return event.hasNoModifiers() || (code == KeyEvent.KEYCODE_TAB
                        && event.hasModifiers(KeyEvent.META_SHIFT_ON));
            }
            // AltGr
            if ((event.getMetaState() & KeyEvent.META_ALT_RIGHT_ON) != 0
                    && !event.isCtrlPressed() && !event.isMetaPressed()) {
                int c = event.getUnicodeChar();
                if (isVisibleCharacter(c) || (c & KeyCharacterMap.COMBINING_ACCENT) != 0) {
                    return true;
                }
            }
            if (event.hasModifiers(KeyEvent.META_CTRL_ON)) {
                return switch (code) {
                    case KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_V,
                            KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_Y, KeyEvent.KEYCODE_Z,
                            KeyEvent.KEYCODE_INSERT, KeyEvent.KEYCODE_DEL,
                            KeyEvent.KEYCODE_FORWARD_DEL -> true;
                    default -> false;
                };
            }
            if (event.hasModifiers(KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON)) {
                return code == KeyEvent.KEYCODE_Z || code == KeyEvent.KEYCODE_V;
            }
            if (!event.hasNoModifiers() && !event.hasModifiers(KeyEvent.META_SHIFT_ON)) {
                return event.hasModifiers(KeyEvent.META_ALT_ON)
                        && (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL);
            }
            if (isEnter(code) || code == KeyEvent.KEYCODE_DEL
                    || code == KeyEvent.KEYCODE_FORWARD_DEL
                    || code == KeyEvent.KEYCODE_CUT || code == KeyEvent.KEYCODE_COPY
                    || code == KeyEvent.KEYCODE_PASTE
                    || (code == KeyEvent.KEYCODE_INSERT && event.isShiftPressed())) {
                return true;
            }
            int c = event.getUnicodeChar();
            return isVisibleCharacter(c) || c == ' ' || (c & KeyCharacterMap.COMBINING_ACCENT) != 0;
        }

        static boolean isFocusKey(int code) {
            return switch (code) {
                case KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true;
                default -> false;
            };
        }

        void add(KeyEvent event, long now) {
            if (isEmpty()) {
                mDeadline = now + KEY_TIMEOUT_MS;
            }
            enqueue(mQueue, event);
        }

        void addPreIme(KeyEvent event) {
            enqueue(mPreIme, event);
        }

        private void enqueue(ArrayDeque<KeyEvent> queue, KeyEvent event) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                mHeldKeys.put(event.getKeyCode(), event.getDeviceId());
            }
            queue.addLast(new KeyEvent(event));
        }

        private ArrayDeque<KeyEvent> head() {
            return mQueue.isEmpty() ? mPreIme : mQueue;
        }

        /**
         * Whether the next key is an Enter that still waits for the results of the text. It is
         * dropped with its release when they are too late: opening nothing is better than opening
         * the wrong app.
         */
        boolean waitsForResults(long now, boolean hasResults) {
            while (mInFlight == null) {
                ArrayDeque<KeyEvent> queue = head();
                KeyEvent key = queue.peekFirst();
                if (key == null || key.getAction() != KeyEvent.ACTION_DOWN || hasResults
                        || !isEnter(key.getKeyCode())) {
                    break;
                }
                if (mResultDeadline == 0) {
                    mResultDeadline = now + RESULT_TIMEOUT_MS;
                }
                if (now < mResultDeadline) {
                    return true;
                }
                mResultDeadline = 0;
                queue.removeFirst();
                int code = key.getKeyCode();
                if (!removeRelease(mQueue, code) && !removeRelease(mPreIme, code)) {
                    mDroppedKeys.put(code, true);
                }
            }
            mResultDeadline = 0;
            return false;
        }

        private static boolean removeRelease(ArrayDeque<KeyEvent> queue, int code) {
            for (KeyEvent key : queue) {
                if (key.getKeyCode() == code && key.getAction() == KeyEvent.ACTION_UP) {
                    return queue.removeFirstOccurrence(key);
                }
            }
            return false;
        }

        void useEditor() {
            mUseEditor = true;
        }

        boolean usesEditor() {
            return mUseEditor;
        }

        KeyEvent next(long now, boolean imeReady) {
            if (isEmpty()) {
                return null;
            }
            if (now >= mDeadline && !imeReady) {
                useEditor();
            }
            // An event already sent to the IME may still commit text. Wait for its result.
            if (mInFlight != null || (!mUseEditor && !imeReady)) {
                return null;
            }
            KeyEvent key = head().removeFirst();
            if (!mUseEditor) {
                mInFlight = key;
            }
            return key;
        }

        void onConnectionRestart() {
            mRestarted = mInFlight != null;
        }

        boolean isInFlight(Object token) {
            return mInFlight != null && mInFlight == token;
        }

        /** Returns whether the editor should handle the finished key now. */
        boolean finish(KeyEvent key, boolean handled, boolean imeReady) {
            if (!isInFlight(key)) {
                return false;
            }
            mInFlight = null;
            boolean retry = mRestarted || !imeReady;
            mRestarted = false;
            if (!handled && retry && !mUseEditor) {
                mQueue.addFirst(new KeyEvent(key));
                return false;
            }
            return !handled;
        }

        void clear() {
            mQueue.clear();
            mPreIme.clear();
            mHeldKeys.clear();
            mDroppedKeys.clear();
            mResultDeadline = 0;
            mInFlight = null;
            mRestarted = false;
            mUseEditor = false;
            mFocusKeyDropped = false;
        }
    }

    @Override
    public void onSearchResult(String query, ArrayList<AdapterItem> items) {
        if (query.equalsIgnoreCase(getContext().getString(R.string.private_space_label))) {
            privateSpaceQuery();
            return;
        }
        if (items != null) {
            mAppsView.setSearchResults(items);
            mResultQuery = query;
            if (!mPendingKeys.isEmpty()) {
                post(mDispatchKeys);
            }
        }
    }

    @Override
    public void clearSearchResult() {
        mResultQuery = null;
        mAppsView.onClearSearchResult();
    }

    @Override
    public void setInsets(Rect insets) {
        if (mAppsView == null) {
            return;
        }
        MarginLayoutParams mlp = (MarginLayoutParams) getLayoutParams();
        if (mAppsView.getSearchUiDelegate().isSearchBarFloating()) {
            mlp.topMargin = insets.top;
        } else {
            mlp.topMargin = getResources().getDimensionPixelSize(
                    R.dimen.all_apps_search_bar_margin_top);
        }
        requestLayout();
    }

    @Override
    public ExtendedEditText getEditText() {
        return this;
    }

    private void privateSpaceQuery() {
        PrivateProfileManager privateProfileManager = mAppsView.getPrivateProfileManager();
        if (privateProfileManager.isPrivateSpaceHidden()) {
            privateProfileManager.setQuietMode(false);
        } else if (!mAppsView.hasPrivateProfile()) {
            final Intent privateSpaceSettingsIntent =
                    ApiWrapper.INSTANCE.get(getContext()).getPrivateSpaceSettingsIntent();
            if (privateSpaceSettingsIntent != null) {
                mLauncher.startActivitySafely(mAppsView, privateSpaceSettingsIntent, null);
            }
        }
    }
}
