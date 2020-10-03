/**
 * Copyright (C) 2018 The LineageOS project
 * Copyright (C) 2019 The PixelExperience project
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

package com.android.internal.util.crdroid.cutout;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.SparseArray;

import com.android.internal.R;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

public class CutoutFullscreenController {
    private final ContentResolver mResolver;
    private final boolean mSupported;
    private final SparseArray<Set<String>> mAppsByUser = new SparseArray<>();

    public CutoutFullscreenController(Context context) {
        mResolver = context.getContentResolver();
        mSupported = !TextUtils.isEmpty(
                context.getString(R.string.config_mainBuiltInDisplayCutout));
        if (mSupported) {
            mResolver.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.FORCE_FULLSCREEN_CUTOUT_APPS),
                    false, new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            synchronized (CutoutFullscreenController.this) {
                                mAppsByUser.clear();
                            }
                        }
                    }, Process.myUid() == Process.SYSTEM_UID
                            ? UserHandle.USER_ALL : UserHandle.myUserId());
        }
    }

    public boolean isSupported() {
        return mSupported;
    }

    public synchronized boolean shouldForceCutoutFullscreen(String packageName, int userId) {
        if (!mSupported) {
            return false;
        }
        Set<String> apps = mAppsByUser.get(userId);
        if (apps == null) {
            apps = readApps(userId);
            mAppsByUser.put(userId, apps);
        }
        return apps.contains(packageName);
    }

    public synchronized boolean setForceCutoutFullscreen(String packageName, int userId,
            boolean enabled) {
        if (!mSupported) {
            return false;
        }
        Set<String> apps = readApps(userId);
        boolean changed = enabled ? apps.add(packageName) : apps.remove(packageName);
        if (changed && !Settings.System.putStringForUser(mResolver,
                Settings.System.FORCE_FULLSCREEN_CUTOUT_APPS,
                String.join(",", new TreeSet<>(apps)), userId)) {
            mAppsByUser.remove(userId);
            return false;
        }
        mAppsByUser.put(userId, apps);
        return true;
    }

    private Set<String> readApps(int userId) {
        final long token = Binder.clearCallingIdentity();
        final String value;
        try {
            value = Settings.System.getStringForUser(mResolver,
                    Settings.System.FORCE_FULLSCREEN_CUTOUT_APPS, userId);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return TextUtils.isEmpty(value) ? new HashSet<>()
                : new HashSet<>(Arrays.asList(value.split(",")));
    }
}
