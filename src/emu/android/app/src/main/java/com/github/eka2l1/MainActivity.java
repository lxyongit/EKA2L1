/*
 * Copyright (c) 2020 EKA2L1 Team
 *
 * This file is part of EKA2L1 project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.github.eka2l1;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ConfigurationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentManager;

import com.github.eka2l1.applist.AppsListFragment;
import com.github.eka2l1.base.BaseActivity;
import com.github.eka2l1.emu.Emulator;
import java.util.Map;

public class MainActivity extends BaseActivity {

    private static final String[] STORAGE_PERMISSIONS = {Manifest.permission.WRITE_EXTERNAL_STORAGE};

    private final ActivityResultLauncher<String[]> permissionsLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            this::onPermissionResult);
    private final ActivityResultLauncher<Intent> allFilesAccessLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (hasStorageAccess()) {
                    initialize();
                } else {
                    Toast.makeText(this, R.string.error, Toast.LENGTH_SHORT).show();
                    finish();
                }
            });
    private boolean initialized;

    @SuppressLint("NewApi")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Emulator.initializePath(this);

        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        if (hasStorageAccess()) {
            initialize();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requestAllFilesAccess();
        } else {
            permissionsLauncher.launch(STORAGE_PERMISSIONS);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (initialized && ThirdPartyLaunchCoordinator.isLaunchIntent(intent)) {
            ThirdPartyLaunchCoordinator.launch(this, intent);
        } else if (initialized && ThirdPartyLaunchCoordinator.isDeleteIntent(intent)) {
            ThirdPartyLaunchCoordinator.deleteGame(this, intent);
        }
    }

    private boolean hasStorageAccess() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                ? ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
                : Environment.isExternalStorageManager();
    }

    private void requestAllFilesAccess() {
        Intent settingsIntent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        allFilesAccessLauncher.launch(settingsIntent);
    }

    private void initialize() {
        if (initialized) {
            return;
        }
        initialized = true;
        ActivityManager activityManager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ConfigurationInfo configurationInfo = activityManager.getDeviceConfigurationInfo();
        if (configurationInfo.reqGlEsVersion < 0x30000) {
            showOpenGLDialog();
            return;
        }

        Emulator.initializeFolders();
        if (ThirdPartyLaunchCoordinator.isLaunchIntent(getIntent())) {
            ThirdPartyLaunchCoordinator.launch(this, getIntent());
            return;
        }
        if (ThirdPartyLaunchCoordinator.isDeleteIntent(getIntent())) {
            ThirdPartyLaunchCoordinator.deleteGame(this, getIntent());
            return;
        }

        showAppList();
    }

    private void showAppList() {
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        AppsListFragment appsListFragment = new AppsListFragment();
        FragmentManager fragmentManager = getSupportFragmentManager();
        fragmentManager.beginTransaction()
                .replace(R.id.container, appsListFragment).commitNowAllowingStateLoss();
    }

    private void showOpenGLDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.error)
                .setCancelable(false)
                .setMessage(R.string.opengl_required)
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .show();
    }

    private void onPermissionResult(Map<String, Boolean> status) {
        if (!status.containsValue(false)) {
            // Restart to apply theme
            recreate();
        } else {
            Toast.makeText(this, R.string.error, Toast.LENGTH_SHORT).show();
            finish();
        }
    }
}
