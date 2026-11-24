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
package com.android.launcher3.uioverrides;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.os.Looper;
import android.util.Log;

import com.android.app.animation.Interpolators;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherState;
import com.android.launcher3.Utilities;
import com.android.quickstep.util.WorkspaceUnlockAnim;
import com.android.systemui.shared.system.smartspace.ILauncherUnlockAnimationController;

import java.io.PrintWriter;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Implements the Launcher side of the in-window unlock animation.
 *
 * <p>System UI calls this controller while the keyguard is going away. The workspace is first
 * made invisible and then animated back in, either frame-by-frame for a swipe or with a canned
 * animator for biometric unlocks.</p>
 */
public final class LauncherUnlockAnimationController
        extends ILauncherUnlockAnimationController.Stub {

    private static final String TAG = "LauncherUnlockAnimation";

    /**
     * Controller used to clear the real registration when the Launcher activity is destroyed.
     *
     * <p>The smartspace AIDL declares the controller argument as a non-null reference, and the
     * System UI implementations treat it as such. Passing {@code null} would therefore throw on
     * the System UI binder thread. Registering a no-op controller together with a class name that
     * cannot match the running task safely disconnects the real controller.</p>
     */
    private static final ILauncherUnlockAnimationController NO_OP_CONTROLLER =
            new ILauncherUnlockAnimationController.Stub() {
                @Override
                public void prepareForUnlock(boolean animateSmartspace,
                        Rect lockscreenSmartspaceBounds, int selectedPage) { }

                @Override
                public void setUnlockAmount(float amount, boolean forceIfAnimating) { }

                @Override
                public void playUnlockAnimation(boolean unlocked, long duration,
                        long startDelay) { }

                @Override
                public void setSmartspaceSelectedPage(int selectedPage) { }

                @Override
                public void setSmartspaceVisibility(int visibility) { }

                @Override
                public void dispatchSmartspaceStateToSysui() { }
            };

    /**
     * Maximum time to wait for the main thread to prepare the workspace. System UI blocks on
     * {@link #prepareForUnlock}, so keep this short. If it times out we skip the preparation
     * instead of leaving a pending task that could blank the workspace after the animation
     * started.
     */
    private static final long PREPARE_TIMEOUT_MS = 100;

    private final Launcher mLauncher;
    private final WorkspaceUnlockAnim mWorkspaceUnlockAnim;
    private final ValueAnimator mWorkspaceAnimator;

    private boolean mPrepared;
    private boolean mAnimatorCanceled;
    private volatile boolean mDestroyed;

    public LauncherUnlockAnimationController(Launcher launcher) {
        mLauncher = launcher;
        mWorkspaceUnlockAnim = new WorkspaceUnlockAnim(launcher);

        mWorkspaceAnimator = ValueAnimator.ofFloat(0f, 1f);
        mWorkspaceAnimator.setInterpolator(Interpolators.LINEAR);
        mWorkspaceAnimator.addUpdateListener(animation -> {
            float amount = (float) animation.getAnimatedValue();
            mWorkspaceUnlockAnim.setUnlockAmount(amount, false);
        });
        mWorkspaceAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                mAnimatorCanceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnimatorCanceled) {
                    mAnimatorCanceled = false;
                    return;
                }
                if (mDestroyed) {
                    return;
                }
                mWorkspaceUnlockAnim.setUnlockAmount(1f, false);
                mWorkspaceUnlockAnim.finish();
                mPrepared = false;
            }
        });
    }

    @Override
    public void prepareForUnlock(boolean animateSmartspace, Rect lockscreenSmartspaceBounds,
            int selectedPage) {
        if (mDestroyed) {
            return;
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            prepareNow();
            return;
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean canceled = new AtomicBoolean(false);
        MAIN_EXECUTOR.execute(() -> {
            try {
                if (!canceled.get() && !mDestroyed) {
                    prepareNow();
                }
            } finally {
                latch.countDown();
            }
        });

        try {
            if (!latch.await(PREPARE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                canceled.set(true);
                Log.w(TAG, "Timed out preparing the workspace for unlock");
            }
        } catch (InterruptedException e) {
            canceled.set(true);
            Thread.currentThread().interrupt();
            Log.w(TAG, "Interrupted while preparing the workspace for unlock", e);
        }
    }

    @Override
    public void setUnlockAmount(float amount, boolean forceIfAnimating) {
        if (mDestroyed) {
            return;
        }

        MAIN_EXECUTOR.execute(() -> {
            if (mDestroyed || !mPrepared) {
                return;
            }
            if (mWorkspaceAnimator.isStarted() && !forceIfAnimating) {
                return;
            }
            boolean fromSwipe = !mWorkspaceAnimator.isStarted();
            if (mWorkspaceAnimator.isStarted()) {
                mWorkspaceAnimator.cancel();
            }

            float boundedAmount = Utilities.boundToRange(amount, 0f, 1f);
            mWorkspaceUnlockAnim.setUnlockAmount(boundedAmount, fromSwipe);
            if (boundedAmount >= 1f) {
                mWorkspaceUnlockAnim.finish();
                mPrepared = false;
            }
        });
    }

    @Override
    public void playUnlockAnimation(boolean unlocked, long duration, long startDelay) {
        if (mDestroyed) {
            return;
        }

        final long safeDuration = Math.max(0, duration);
        final long safeStartDelay = Math.max(0, startDelay);
        MAIN_EXECUTOR.execute(() -> {
            if (mDestroyed) {
                return;
            }
            if (!mPrepared) {
                prepareNow();
            }
            if (!mPrepared) {
                Log.w(TAG, "Skipping unlock animation because the workspace was not prepared");
                return;
            }

            mWorkspaceAnimator.cancel();
            mAnimatorCanceled = false;
            // Ensure a replay starts from the hidden state even if the previous animation was
            // interrupted before it could reset the workspace.
            mWorkspaceUnlockAnim.setUnlockAmount(0f, false);
            mWorkspaceAnimator.setStartDelay(safeStartDelay);
            mWorkspaceAnimator.setDuration(safeDuration);
            mWorkspaceAnimator.start();

            if (!unlocked) {
                Log.w(TAG, "playUnlockAnimation called with unlocked=false; animating to unlocked");
            }
        });
    }

    @Override
    public void setSmartspaceSelectedPage(int selectedPage) {
        // Smartspace is not part of the in-window animation.
    }

    @Override
    public void setSmartspaceVisibility(int visibility) {
        // Smartspace is not part of the in-window animation.
    }

    @Override
    public void dispatchSmartspaceStateToSysui() {
        // Do not report a visible smartspace state. This keeps System UI from attempting the
        // smartspace shared element transition, which Launcher does not implement here.
    }

    /**
     * Returns a no-op controller that can be registered while destroying the Launcher activity.
     */
    public static ILauncherUnlockAnimationController getNoOpController() {
        return NO_OP_CONTROLLER;
    }

    /** Cancels any running animation and restores the workspace to its resting state. */
    public void destroy() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroyNow();
        } else {
            MAIN_EXECUTOR.execute(this::destroyNow);
        }
    }

    public void dump(String prefix, PrintWriter writer) {
        writer.println(prefix + "LauncherUnlockAnimationController:");
        writer.println(prefix + "\tprepared=" + mPrepared);
        writer.println(prefix + "\tanimatorRunning=" + mWorkspaceAnimator.isRunning());
        writer.println(prefix + "\tdestroyed=" + mDestroyed);
    }

    private void prepareNow() {
        if (mDestroyed || mLauncher.isDestroyed()) {
            mPrepared = false;
            return;
        }

        // The in-window animation only makes sense when the home screen is what will be
        // revealed. If the Launcher is in another state (All Apps, Overview, etc.), leave it
        // alone and let System UI show the surface as-is.
        if (mLauncher.getStateManager().getState() != LauncherState.NORMAL
                || mLauncher.areDesktopTasksVisible()) {
            mWorkspaceAnimator.cancel();
            mWorkspaceUnlockAnim.finish();
            mPrepared = false;
            return;
        }

        mWorkspaceAnimator.cancel();
        try {
            mWorkspaceUnlockAnim.prepareForUnlock();
            mPrepared = mWorkspaceUnlockAnim.isPrepared();
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to prepare the workspace for unlock", e);
            mWorkspaceUnlockAnim.finish();
            mPrepared = false;
        }
        Log.d(TAG, "Prepared for unlock: " + mPrepared);
    }

    private void destroyNow() {
        if (mDestroyed) {
            return;
        }
        mDestroyed = true;
        mWorkspaceAnimator.cancel();
        if (mPrepared) {
            mWorkspaceUnlockAnim.finish();
            mPrepared = false;
        }
    }
}
