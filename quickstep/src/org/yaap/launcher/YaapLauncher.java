/*
 * Copyright (C) 2020 Paranoid Android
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

package org.yaap.launcher;

import android.os.Bundle;

import com.android.launcher3.uioverrides.LauncherUnlockAnimationController;
import com.android.launcher3.uioverrides.QuickstepLauncher;
import com.android.quickstep.SystemUiProxy;

import java.io.FileDescriptor;
import java.io.PrintWriter;

public class YaapLauncher extends QuickstepLauncher {

    private LauncherUnlockAnimationController mUnlockAnimationController;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mUnlockAnimationController = new LauncherUnlockAnimationController(this);
        SystemUiProxy.INSTANCE.get(this).setLauncherUnlockAnimationController(
                getClass().getName(), mUnlockAnimationController);
    }

    @Override
    public void onDestroy() {
        // Do not pass null as the controller: System UI's implementations treat it as non-null.
        // Pair a no-op controller with an activity class that cannot be the current top task.
        SystemUiProxy.INSTANCE.get(this).setLauncherUnlockAnimationController(
                "null", LauncherUnlockAnimationController.getNoOpController());

        if (mUnlockAnimationController != null) {
            mUnlockAnimationController.destroy();
            mUnlockAnimationController = null;
        }

        super.onDestroy();
    }

    @Override
    public void dump(String prefix, FileDescriptor fd, PrintWriter writer, String[] args) {
        super.dump(prefix, fd, writer, args);
        if (mUnlockAnimationController != null) {
            mUnlockAnimationController.dump(prefix + "  ", writer);
        }
    }
}
