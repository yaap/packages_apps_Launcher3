/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.quickstep.util;

import android.view.View;

import com.android.app.animation.Interpolators;
import com.android.launcher3.CellLayout;
import com.android.launcher3.Hotseat;
import com.android.launcher3.Launcher;
import com.android.launcher3.R;
import com.android.launcher3.ShortcutAndWidgetContainer;
import com.android.launcher3.Utilities;
import com.android.launcher3.Workspace;
import com.android.launcher3.celllayout.CellLayoutLayoutParams;

import java.util.ArrayList;
import java.util.List;

/**
 * Animates the workspace and hotseat in during the unlock transition.
 *
 * <p>The animation is driven by an unlock amount in the range [0, 1]. At amount 0 the workspace
 * content is invisible and slightly smaller and lower than its resting position. At amount 1 it
 * is fully visible and in its resting position.</p>
 */
public class WorkspaceUnlockAnim {

    /** Scale for the workspace items at the beginning of the animation. */
    private static final float START_SCALE = 0.85f;

    /**
     * Starting translation Y values for the animation. We use a larger value if we're animating
     * in from a swipe, since there is more perceived upward movement when we unlock from a swipe.
     */
    private static final int START_TRANSLATION_DP = 20;
    private static final int START_TRANSLATION_SWIPE_DP = 60;

    /**
     * Maximum fraction of the animation by which the top row is delayed. The bottom row and
     * hotseat start immediately, so the reveal travels upward.
     */
    private static final float MAX_STAGGER_FRACTION = 0.30f;

    private final Launcher mLauncher;

    private final List<ViewState> mAnimatedViews = new ArrayList<>();
    private final List<CellLayout> mAnimatedPages = new ArrayList<>();
    private final List<Boolean> mPageClipChildren = new ArrayList<>();
    private final List<Boolean> mPageClipToPadding = new ArrayList<>();

    private Workspace<?> mWorkspace;
    private Hotseat mHotseat;
    private boolean mWorkspaceClipChildren;
    private boolean mWorkspaceClipToPadding;
    private boolean mHotseatClipChildren;
    private boolean mHotseatClipToPadding;
    private boolean mPrepared;

    public WorkspaceUnlockAnim(Launcher launcher) {
        mLauncher = launcher;
    }

    /**
     * Sets up the workspace for the unlock animation. This is called from the binder thread by
     * {@code LauncherUnlockAnimationController} while its caller waits, so it should not do
     * anything expensive.
     */
    public void prepareForUnlock() {
        finish();

        Workspace<?> workspace = mLauncher.getWorkspace();
        if (workspace == null || workspace.getWidth() == 0 || workspace.getHeight() == 0) {
            return;
        }
        mWorkspace = workspace;

        final int[] workspaceLocation = new int[2];
        workspace.getLocationOnScreen(workspaceLocation);
        final float targetX = workspaceLocation[0] + workspace.getWidth() / 2f;
        final float targetY = workspaceLocation[1] + workspace.getHeight() / 2f;

        mWorkspaceClipChildren = workspace.getClipChildren();
        mWorkspaceClipToPadding = workspace.getClipToPadding();
        workspace.setClipChildren(false);
        workspace.setClipToPadding(false);

        final int totalRows = Math.max(1, mLauncher.getDeviceProfile().inv.numRows);
        workspace.forEachVisiblePage(page -> {
            CellLayout cellLayout = (CellLayout) page;
            mAnimatedPages.add(cellLayout);
            mPageClipChildren.add(cellLayout.getClipChildren());
            mPageClipToPadding.add(cellLayout.getClipToPadding());
            cellLayout.setClipChildren(false);
            cellLayout.setClipToPadding(false);

            ShortcutAndWidgetContainer container = cellLayout.getShortcutsAndWidgets();
            for (int i = 0; i < container.getChildCount(); i++) {
                View child = container.getChildAt(i);
                if (child.getId() == R.id.search_container_workspace) {
                    // A smartspace widget is animated separately.
                    continue;
                }
                addViewForAnimation(child, targetX, targetY,
                        getStaggerStart(child, totalRows));
            }
        });

        Hotseat hotseat = mLauncher.getHotseat();
        if (hotseat != null) {
            mHotseat = hotseat;
            mHotseatClipChildren = hotseat.getClipChildren();
            mHotseatClipToPadding = hotseat.getClipToPadding();
            hotseat.setClipChildren(false);
            hotseat.setClipToPadding(false);
            addViewForAnimation(hotseat, targetX, targetY, 0f);
        }

        mPrepared = !mAnimatedViews.isEmpty();
    }

    /**
     * Updates the workspace to the provided unlock amount.
     *
     * @param amount value in the range [0, 1], where 0 is fully hidden and 1 is fully visible
     * @param fromSwipe whether the unlock is being driven by a swipe gesture
     */
    public void setUnlockAmount(float amount, boolean fromSwipe) {
        if (!mPrepared) {
            return;
        }

        final float boundedAmount = Utilities.boundToRange(amount, 0f, 1f);
        final int startTranslation = fromSwipe
                ? START_TRANSLATION_SWIPE_DP : START_TRANSLATION_DP;
        final float startTranslationPx = Utilities.dpToPx(startTranslation);

        for (ViewState state : mAnimatedViews) {
            final float localAmount = getLocalAmount(
                    boundedAmount, state.staggerStart, fromSwipe);
            final float amountInverse = 1f - localAmount;
            final float scale = START_SCALE + (1f - START_SCALE) * localAmount;
            final float translationY = startTranslationPx * amountInverse;

            View view = state.view;
            view.setScaleX(state.scaleX * scale);
            view.setScaleY(state.scaleY * scale);
            view.setAlpha(state.alpha * localAmount);
            view.setTranslationY(state.translationY + translationY);
        }

        if (boundedAmount >= 1f) {
            finish();
        }
    }

    /**
     * Restores the workspace and hotseat to their resting state and restores any clipping that
     * was disabled for the animation.
     */
    public void finish() {
        for (ViewState state : mAnimatedViews) {
            View view = state.view;
            view.setScaleX(state.scaleX);
            view.setScaleY(state.scaleY);
            view.setAlpha(state.alpha);
            view.setTranslationY(state.translationY);
            view.setPivotX(state.pivotX);
            view.setPivotY(state.pivotY);
        }

        if (mWorkspace != null) {
            mWorkspace.setClipChildren(mWorkspaceClipChildren);
            mWorkspace.setClipToPadding(mWorkspaceClipToPadding);
        }

        for (int i = 0; i < mAnimatedPages.size(); i++) {
            CellLayout page = mAnimatedPages.get(i);
            page.setClipChildren(mPageClipChildren.get(i));
            page.setClipToPadding(mPageClipToPadding.get(i));
        }

        if (mHotseat != null) {
            mHotseat.setClipChildren(mHotseatClipChildren);
            mHotseat.setClipToPadding(mHotseatClipToPadding);
        }

        mAnimatedViews.clear();
        mAnimatedPages.clear();
        mPageClipChildren.clear();
        mPageClipToPadding.clear();
        mWorkspace = null;
        mHotseat = null;
        mPrepared = false;
    }

    public boolean isPrepared() {
        return mPrepared;
    }

    private static float getStaggerStart(View view, int totalRows) {
        if (!(view.getLayoutParams() instanceof CellLayoutLayoutParams)) {
            return 0f;
        }
        CellLayoutLayoutParams lp = (CellLayoutLayoutParams) view.getLayoutParams();
        int row = lp.getCellY() + lp.cellVSpan;
        float rowFraction = Utilities.boundToRange(row / (float) totalRows, 0f, 1f);
        return MAX_STAGGER_FRACTION * (1f - rowFraction);
    }

    private static float getLocalAmount(float amount, float staggerStart, boolean fromSwipe) {
        if (fromSwipe) {
            // Follow the user's swipe directly.
            return amount;
        }

        float localAmount = amount;
        if (staggerStart > 0f) {
            localAmount = Utilities.boundToRange(
                    (amount - staggerStart) / (1f - staggerStart), 0f, 1f);
        }
        return Interpolators.LINEAR_OUT_SLOW_IN.getInterpolation(localAmount);
    }

    private void addViewForAnimation(View view, float targetX, float targetY,
            float staggerStart) {
        ViewState state = new ViewState(view, staggerStart);
        mAnimatedViews.add(state);

        view.setAlpha(0f);
        view.setScaleX(state.scaleX * START_SCALE);
        view.setScaleY(state.scaleY * START_SCALE);
        view.setTranslationY(state.translationY + Utilities.dpToPx(START_TRANSLATION_DP));

        final int[] location = new int[2];
        view.getLocationOnScreen(location);
        final float centerX = location[0] + view.getWidth() / 2f;
        final float centerY = location[1] + view.getHeight() / 2f;
        final float offsetX = targetX - centerX;
        final float offsetY = targetY - centerY;
        final float clipX = Math.min(view.getWidth() / 2f, Math.abs(offsetX));
        final float clipY = Math.min(view.getHeight() / 2f, Math.abs(offsetY));
        view.setPivotX(view.getWidth() / 2f + (offsetX > 0 ? clipX : -clipX));
        view.setPivotY(view.getHeight() / 2f + (offsetY > 0 ? clipY : -clipY));
    }

    /**
     * Saved view properties so the unlock animation does not overwrite state such as hidden
     * workspace items or a partially transparent hotseat.
     */
    private static final class ViewState {
        final View view;
        final float alpha;
        final float scaleX;
        final float scaleY;
        final float translationY;
        final float pivotX;
        final float pivotY;
        final float staggerStart;

        ViewState(View view, float staggerStart) {
            this.view = view;
            this.staggerStart = staggerStart;
            alpha = view.getAlpha();
            scaleX = view.getScaleX();
            scaleY = view.getScaleY();
            translationY = view.getTranslationY();
            pivotX = view.getPivotX();
            pivotY = view.getPivotY();
        }
    }
}
