/*
 * Copyright (c) 2026 EKA2L1 Team
 *
 * This file is part of EKA2L1 project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.github.eka2l1;

import static com.github.eka2l1.emu.Constants.KEY_APP_IS_SHORTCUT;
import static com.github.eka2l1.emu.Constants.KEY_APP_NAME;
import static com.github.eka2l1.emu.Constants.KEY_APP_UID;
import static com.github.eka2l1.emu.Constants.KEY_DEVICE_CODE;

import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;

import com.github.eka2l1.emu.Emulator;
import com.github.eka2l1.emu.EmulatorActivity;
import com.github.eka2l1.settings.AppDataStore;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Coordinates an installation request received from another Android application. */
public final class ThirdPartyLaunchCoordinator {
    private static final String LOG_TAG = "EKA2L1-External";
    private static final String DIAGNOSTIC_VERSION = "ngage2-external-launch-v1";

    public static final String ACTION_LAUNCH_GAME = "com.gzhuaiyun.eka2l1.action.LAUNCH_GAME";
    public static final String ACTION_DELETE_GAME = "com.gzhuaiyun.eka2l1.action.DELETE_GAME";
    public static final String EXTRA_SYSTEM = "system";
    public static final String EXTRA_GAME = "game";
    public static final String EXTRA_GAME_TITLE = "gameTitle";
    public static final String EXTRA_RETRO_GAME_ID = "retroGameId";

    private static final String RETRO_PACKAGE_NAME = "com.gzhuaiyun.retro";
    private static final String RETRO_MAIN_ACTIVITY_NAME = "com.gzhuaiyun.retro.MainActivity";
    private static final String ACTION_RETRO_GAME_DELETED =
            "com.gzhuaiyun.retro.action.SYMBIAN_GAME_DELETED";

    private static final String GAME_UID_PREF_PREFIX = "external-game-uid-";
    private static final String GAME_PRE_INSTALL_UIDS_PREF_PREFIX = "external-game-pre-install-uids-";
    private static final String GAME_PRE_INSTALL_PACKAGE_UIDS_PREF_PREFIX =
            "external-game-pre-install-package-uids-";
    private static final String GAME_NGAGE2_STAGED_PATH_PREF_PREFIX =
            "external-ngage2-staged-path-";
    private static final String GAME_NGAGE2_REPAIR_ATTEMPTED_PREF_PREFIX =
            "external-ngage2-repair-attempted-";
    private static final long NGAGE2_LAUNCHER_UID = 0x20007B39L;
    private static final String NGAGE2_LAUNCHER_URL =
            "https://cdn.lxyong.com/static/nokia/N-Gage%202.0%20v1.40.1557%20by%20BodyZ,%20Fixed%20by%20FROST_A-52.sis";
    private static final String NGAGE2_LAUNCHER_FILENAME =
            "N-Gage 2.0 v1.40.1557 by BodyZ, Fixed by FROST_A-52.sis";
    // Android's native configuration uses "data" as its storage root, so this
    // is the host path mounted as the current device's E: n-gage directory.
    private static final String NGAGE2_STAGING_DIRECTORY = "data/drives/e/n-gage";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Firmware> FIRMWARES = new HashMap<>();

    static {
        addFirmware("S60v3", "Nokia 5320d-1 (05.01)",
                "https://cdn.lxyong.com/static/nokia/5320%20(S60v3).zip", true);
        addFirmware("S60v5", "5800 XpressMusic",
                "https://cdn.lxyong.com/static/nokia/5800%20(S60v5).zip", true);
        addFirmware("S60v2", "V 5.0609.2.0.1",
                "https://cdn.lxyong.com/static/nokia/N70%20(S60v2)-2.zip", true);
        addFirmware("S60v1", "V 04.10",
                "https://cdn.lxyong.com/static/nokia/S60V1.zip", false);
        addFirmware("Symbian3", "X7-00",
                "https://cdn.lxyong.com/static/nokia/X7%20(Symbian%5E3).zip", true);
    }

    private ThirdPartyLaunchCoordinator() {
    }

    private static void addFirmware(String system, String deviceName, String url, boolean requiresRpkg) {
        FIRMWARES.put(system.toLowerCase(Locale.ROOT), new Firmware(system, deviceName, url, requiresRpkg));
    }

    /** An explicit launch with both extras is supported in addition to the documented action. */
    public static boolean isLaunchIntent(Intent intent) {
        return intent != null && !ACTION_DELETE_GAME.equals(intent.getAction())
                && intent.hasExtra(EXTRA_SYSTEM) && intent.hasExtra(EXTRA_GAME);
    }

    public static boolean isDeleteIntent(Intent intent) {
        return intent != null && ACTION_DELETE_GAME.equals(intent.getAction())
                && intent.hasExtra(EXTRA_SYSTEM) && intent.hasExtra(EXTRA_GAME);
    }

    public static void launch(@NonNull MainActivity activity, @NonNull Intent intent) {
        String requestedSystem = intent.getStringExtra(EXTRA_SYSTEM);
        String game = intent.getStringExtra(EXTRA_GAME);
        String gameTitle = intent.getStringExtra(EXTRA_GAME_TITLE);
        Log.i(LOG_TAG, "launch " + DIAGNOSTIC_VERSION
                + " git=" + BuildConfig.GIT_HASH
                + " action=" + intent.getAction()
                + " system=" + requestedSystem
                + " game=" + game
                + " title=" + gameTitle);
        Firmware firmware = requestedSystem == null ? null
                : FIRMWARES.get(requestedSystem.trim().toLowerCase(Locale.ROOT));
        if (firmware == null || game == null || game.trim().isEmpty()) {
            Log.e(LOG_TAG, "invalid launch request: firmware=" + (firmware != null)
                    + " gamePresent=" + (game != null && !game.trim().isEmpty()));
            showError(activity, activity.getString(R.string.external_launch_request_invalid));
            return;
        }
        Log.i(LOG_TAG, "matched firmware system=" + firmware.system
                + " device=" + firmware.deviceName
                + " requiresRpkg=" + firmware.requiresRpkg
                + " url=" + firmware.url);

        LaunchProgressDialog dialog = new LaunchProgressDialog(activity);
        dialog.showLoading(activity.getString(R.string.external_launch_preparing, firmware.system));

        new Thread(() -> {
            try {
                // On a first run, native boot correctly reports failure because no
                // device exists yet.  It still creates the launcher required by the
                // firmware installer, so continue and reboot after installing it.
                Emulator.initializeForExternalInstall(activity);
                DeviceInstallation deviceInstallation = ensureFirmware(activity, firmware, dialog);
                // A freshly installed device, or a request for another
                // device, must be handled by a new native instance. Switching
                // devices in-place can leave the old kernel and servers
                // attached, which used to make a later system installation
                // appear stuck at "Setting up".
                if (deviceInstallation.installedNow
                        || Emulator.getCurrentDevice() != deviceInstallation.index) {
                    // Persist the selected device without attempting a live
                    // kernel switch; the restart below loads it safely.
                    Emulator.setCurrentDevice(deviceInstallation.index, false);
                    MAIN.post(() -> restartForInstalledFirmware(activity, intent, dialog));
                    return;
                }
                int deviceIndex = deviceInstallation.index;
                String gameStateKey = firmware.system + "\n" + game;
                if (isNGage2Package(game)) {
                    // N-Gage 2.0 installs the package only after its Games app
                    // starts. Record the current registry before that first
                    // launch so later requests can target the installed game,
                    // rather than asking Games to install the package again.
                    Game installedNGage2Game = findInstalledGame(game, gameTitle, gameStateKey);
                    if (installedNGage2Game != null) {
                        clearNGage2RepairAttempt(gameStateKey);
                        Game gameToLaunch = installedNGage2Game;
                        int deviceToUse = deviceIndex;
                        MAIN.post(() -> {
                            dialog.dismiss();
                            startGame(activity, gameToLaunch, deviceToUse);
                        });
                        return;
                    }

                    Game ngage2Launcher = findNGage2Launcher();
                    if (ngage2Launcher == null) {
                        installNGage2Launcher(activity, dialog);
                        MAIN.post(() -> restartForInstalledGame(activity, intent, dialog));
                        return;
                    }

                    if (hasPendingGameInstallation(gameStateKey)) {
                        if (!hasNGage2RepairAttempted(gameStateKey)) {
                            Log.w(LOG_TAG, "N-Gage 2.0 game has no app entry; reinstalling launcher");
                            installNGage2Launcher(activity, dialog);
                            removeStagedNGage2Game(gameStateKey);
                            markNGage2RepairAttempted(gameStateKey);
                            MAIN.post(() -> restartForInstalledGame(activity, intent, dialog));
                            return;
                        }

                        // N-Gage 2.0 games do not always expose a separate
                        // Symbian application icon. The package has already
                        // been consumed, so open Games without staging it again.
                        Game launcherToRun = ngage2Launcher;
                        int deviceToUse = deviceIndex;
                        MAIN.post(() -> {
                            dialog.dismiss();
                            startGame(activity, launcherToRun, deviceToUse);
                        });
                        return;
                    }

                    File stagedGame = getStagedNGage2Game(gameStateKey);
                    if (stagedGame == null) {
                        String gamePath = materializeGame(activity, game, dialog);
                        if (gamePath == null) {
                            throw new IOException(activity.getString(
                                    R.string.external_launch_game_source_invalid));
                        }
                        stagedGame = stageNGage2Game(gameStateKey, gamePath);
                    }
                    savePreInstallState(gameStateKey, Emulator.getApps(), Emulator.getPackages());

                    Game launcherToRun = ngage2Launcher;
                    int deviceToUse = deviceIndex;
                    Log.i(LOG_TAG, "launch N-Gage 2.0 app=" + launcherToRun.uid
                            + " game=" + stagedGame.getAbsolutePath());
                    MAIN.post(() -> {
                        dialog.dismiss();
                        startGame(activity, launcherToRun, deviceToUse);
                    });
                    return;
                }
                // Package registrations are device-specific. The requested
                // device is now the one loaded by this native instance.
                Game installedGame = findInstalledGame(game, gameTitle, gameStateKey);
                if (installedGame == null) {
                    if (hasPendingGameInstallation(gameStateKey)) {
                        throw new IOException(activity.getString(R.string.external_launch_entry_missing));
                    }
                    String gamePath = materializeGame(activity, game, dialog);
                    if (gamePath == null) {
                        throw new IOException(activity.getString(R.string.external_launch_game_source_invalid));
                    }
                    String[] beforeApps = Emulator.getApps();
                    String[] beforePackages = Emulator.getPackages();
                    savePreInstallState(gameStateKey, beforeApps, beforePackages);
                    File folderGameRoot = findFolderGameRoot(gamePath);
                    int result;
                    if (folderGameRoot != null) {
                        Log.i(LOG_TAG, "install folder game app=" + gamePath
                                + " root=" + folderGameRoot.getAbsolutePath());
                        result = Emulator.installNGageGame(folderGameRoot.getAbsolutePath());
                    } else {
                        result = Emulator.installApp(gamePath);
                    }
                    if (result != 0) {
                        throw new IOException(activity.getString(R.string.external_launch_game_install_failed,
                                result));
                    }
                    MAIN.post(() -> restartForInstalledGame(activity, intent, dialog));
                    return;
                }
                Game gameToLaunch = installedGame;
                int deviceToUse = deviceIndex;
                MAIN.post(() -> {
                    dialog.dismiss();
                    startGame(activity, gameToLaunch, deviceToUse);
                });
            } catch (Exception e) {
                Log.e(LOG_TAG, "external launch failed", e);
                MAIN.post(() -> {
                    dialog.dismiss();
                    showError(activity, e.getMessage() == null
                            ? activity.getString(R.string.external_launch_failed) : e.getMessage());
                });
            }
        }, "external-game-launch").start();
    }

    /** Removes the Symbian package associated with a game request from another app. */
    public static void deleteGame(@NonNull MainActivity activity, @NonNull Intent intent) {
        String requestedSystem = intent.getStringExtra(EXTRA_SYSTEM);
        String game = intent.getStringExtra(EXTRA_GAME);
        String gameTitle = intent.getStringExtra(EXTRA_GAME_TITLE);
        Firmware firmware = requestedSystem == null ? null
                : FIRMWARES.get(requestedSystem.trim().toLowerCase(Locale.ROOT));
        if (firmware == null || game == null || game.trim().isEmpty()) {
            showError(activity, activity.getString(R.string.external_launch_request_invalid));
            return;
        }

        LaunchProgressDialog dialog = new LaunchProgressDialog(activity);
        dialog.showLoading(activity.getString(R.string.external_launch_preparing, firmware.system));
        new Thread(() -> {
            try {
                Emulator.initializeForExternalInstall(activity);
                int deviceIndex = findDevice(firmware.deviceName);
                if (deviceIndex < 0) {
                    throw new IOException(activity.getString(R.string.external_launch_device_missing));
                }

                // Load the target ROM before touching its package registry.
                if (Emulator.getCurrentDevice() != deviceIndex) {
                    Emulator.setCurrentDevice(deviceIndex, false);
                    MAIN.post(() -> restartForInstalledFirmware(activity, intent, dialog));
                    return;
                }

                String gameStateKey = firmware.system + "\n" + game;
                InstalledPackage installedPackage = findInstalledPackage(activity, game, gameTitle,
                        gameStateKey);
                if (installedPackage != null) {
                    Emulator.uninstallPackage(installedPackage.uid, installedPackage.index);
                }
                // A package without a launchable app entry cannot always be
                // associated after EKA2L1's own metadata was reset. Treat it
                // as already absent for this external deletion request so
                // Retro can complete its local cleanup instead of getting
                // stuck on the launch-icon lookup error.
                clearExternalGameState(gameStateKey);
                MAIN.post(() -> returnToRetroAfterDeletingGame(activity, intent, dialog));
            } catch (Exception e) {
                MAIN.post(() -> {
                    dialog.dismiss();
                    showError(activity, e.getMessage() == null
                            ? activity.getString(R.string.external_launch_failed) : e.getMessage());
                });
            }
        }, "external-game-delete").start();
    }

    private static DeviceInstallation ensureFirmware(MainActivity activity, Firmware firmware, LaunchProgressDialog dialog)
            throws IOException {
        int existingDevice = findDevice(firmware.deviceName);
        if (existingDevice >= 0) {
            Log.i(LOG_TAG, "device already installed index=" + existingDevice
                    + " name=" + firmware.deviceName);
            return new DeviceInstallation(existingDevice, false);
        }

        File firmwareRoot = new File(Emulator.getEmulatorDir(), "downloads/firmware/" + firmware.system);
        File archive = new File(firmwareRoot, "firmware.zip");
        Log.i(LOG_TAG, "firmware cache root=" + firmwareRoot.getAbsolutePath()
                + " archive=" + fileInfo(archive));
        if (!archive.exists() || archive.length() == 0) {
            dialog.showDownload(activity.getString(R.string.external_launch_firmware_downloading,
                    firmware.system));
            download(activity, firmware.url, archive, dialog);
        }

        dialog.showLoading(activity.getString(R.string.external_launch_firmware_extracting,
                firmware.system));
        File extracted = new File(firmwareRoot, "extracted");
        if (!extracted.exists() || extracted.list() == null || extracted.list().length == 0) {
            unzip(activity, archive, extracted);
        }
        File rom = findFileWithExtension(extracted, ".rom");
        File rpkg = findFileWithExtension(extracted, ".rpkg");
        Log.i(LOG_TAG, "extracted payload rom=" + fileInfo(rom)
                + " rpkg=" + fileInfo(rpkg));
        if (!isValidRom(rom) || (firmware.requiresRpkg && !isValidRpkg(rpkg))) {
            Log.w(LOG_TAG, "cached payload invalid; deleting cache and retrying download");
            // Older app versions could cache a failed download or reject a
            // valid legacy RPK2 package.  Discard just this system's managed
            // download cache and give the current URL one clean retry.
            if (!deleteRecursively(firmwareRoot)) {
                throw new IOException(activity.getString(R.string.external_launch_firmware_files_missing));
            }
            dialog.showDownload(activity.getString(R.string.external_launch_firmware_downloading,
                    firmware.system));
            archive = new File(firmwareRoot, "firmware.zip");
            download(activity, firmware.url, archive, dialog);
            extracted = new File(firmwareRoot, "extracted");
            dialog.showLoading(activity.getString(R.string.external_launch_firmware_extracting,
                    firmware.system));
            unzip(activity, archive, extracted);
            rom = findFileWithExtension(extracted, ".rom");
            rpkg = findFileWithExtension(extracted, ".rpkg");
            Log.i(LOG_TAG, "retried payload rom=" + fileInfo(rom)
                    + " rpkg=" + fileInfo(rpkg));
            if (!isValidRom(rom) || (firmware.requiresRpkg && !isValidRpkg(rpkg))) {
                Log.e(LOG_TAG, "retried firmware payload is still invalid");
                throw new IOException(activity.getString(R.string.external_launch_firmware_files_missing));
            }
        }

        dialog.showLoading(activity.getString(R.string.external_launch_firmware_installing,
                firmware.system));
        // Match the Devices page's device-dump route. Self-contained legacy ROMs
        // use a dedicated ROM entry point so they can never be mistaken for VPL
        // firmware merely because no RPKG is present.
        boolean includeRpkg = firmware.requiresRpkg && rpkg != null;
        String rpkgPath = includeRpkg ? rpkg.getAbsolutePath() : "";
        Log.i(LOG_TAG, "install start entry=" + (includeRpkg ? "ROM_RPKG" : "ROM_DIRECT")
                + " rom=" + fileInfo(rom)
                + " rpkg=" + fileInfo(rpkg));
        int result = includeRpkg
                ? Emulator.installDevice(rpkgPath, rom.getAbsolutePath(), true)
                : Emulator.installRomDevice(rom.getAbsolutePath());
        Log.i(LOG_TAG, "install result entry=" + (includeRpkg ? "ROM_RPKG" : "ROM_DIRECT")
                + " code=" + result);
        if (result != Emulator.INSTALL_DEVICE_ERROR_NONE
                && result != Emulator.INSTALL_DEVICE_ERROR_ALREADY_EXIST) {
            throw new IOException(activity.getString(R.string.external_launch_firmware_install_failed,
                    result));
        }

        // installDevice() has already inserted the device into the current
        // device manager.  Calling rescanDevices() here is unsafe on a first
        // run: the native system has no loaded kernel to reset yet.  The
        // controlled process restart below performs the normal rescan.
        int deviceIndex = findDevice(firmware.deviceName);
        if (deviceIndex < 0) {
            String[] devices = Emulator.getDevices();
            deviceIndex = devices.length - 1;
            if (deviceIndex < 0) {
                throw new IOException(activity.getString(R.string.external_launch_device_missing));
            }
            Emulator.setDeviceName(deviceIndex, firmware.deviceName);
        }
        return new DeviceInstallation(deviceIndex, true);
    }

    private static String fileInfo(File file) {
        if (file == null) {
            return "<missing>";
        }
        return file.getAbsolutePath() + "{exists=" + file.exists()
                + ",file=" + file.isFile() + ",size=" + file.length() + "}";
    }

    private static int findDevice(String expectedName) {
        String[] devices = Emulator.getDevices();
        for (int i = 0; i < devices.length; i++) {
            if (expectedName.equalsIgnoreCase(devices[i])) {
                return i;
            }
        }
        return -1;
    }

    private static Game findInstalledGame(String game, String gameTitle, String gameStateKey) {
        String[] apps = Emulator.getApps();
        AppDataStore store = AppDataStore.getAndroidStore();
        String savedUid = store.getString(GAME_UID_PREF_PREFIX + hash(gameStateKey), null);
        String legacySavedUid = store.getString(GAME_UID_PREF_PREFIX + hash(game), null);
        for (int i = 0; i + 1 < apps.length; i += 2) {
            long uid = Long.parseLong(apps[i]);
            String title = apps[i + 1];
            if ((savedUid != null && savedUid.equals(apps[i])
                    || legacySavedUid != null && legacySavedUid.equals(apps[i]))
                    || sameUid(game, uid) || gameMatchesTitle(game, title)
                    || gameMatchesTitle(gameTitle, title)) {
                saveGameUid(gameStateKey, uid);
                return new Game(uid, title);
            }
        }

        String[] packageApps = Emulator.getPackageAppUids();
        for (int i = 0; i + 2 < packageApps.length; i += 3) {
            if (gameMatchesTitle(game, packageApps[i + 2])
                    || gameMatchesTitle(gameTitle, packageApps[i + 2])) {
                long uid = Long.parseLong(packageApps[i + 1]);
                saveGameUid(gameStateKey, uid);
                return new Game(uid, packageApps[i + 2]);
            }
        }
        return findGameAddedSinceInstall(game, gameTitle, gameStateKey, apps, store);
    }

    private static Game findNGage2Launcher() {
        String[] apps = Emulator.getApps();
        for (int i = 0; i + 1 < apps.length; i += 2) {
            if (Long.toString(NGAGE2_LAUNCHER_UID).equals(apps[i])) {
                return new Game(NGAGE2_LAUNCHER_UID, apps[i + 1]);
            }
        }
        return null;
    }

    private static void installNGage2Launcher(Context context, LaunchProgressDialog dialog)
            throws IOException {
        File launcher = new File(Emulator.getEmulatorDir(),
                "downloads/ngage2/" + NGAGE2_LAUNCHER_FILENAME);
        if (!launcher.isFile() || launcher.length() == 0) {
            dialog.showDownload(context.getString(R.string.external_launch_ngage2_downloading));
            download(context, NGAGE2_LAUNCHER_URL, launcher, dialog);
        }

        Log.i(LOG_TAG, "install N-Gage 2.0 launcher=" + fileInfo(launcher));
        int result = Emulator.installApp(launcher.getAbsolutePath());
        if (result != 0) {
            throw new IOException(context.getString(R.string.external_launch_game_install_failed,
                    result));
        }
    }

    private static File getStagedNGage2Game(String gameStateKey) throws IOException {
        String path = AppDataStore.getAndroidStore().getString(
                GAME_NGAGE2_STAGED_PATH_PREF_PREFIX + hash(gameStateKey), null);
        if (path == null || path.isEmpty()) {
            return null;
        }
        File game = new File(path);
        if (!game.isFile() || game.length() == 0) {
            return null;
        }

        File stagingDirectory = new File(Emulator.getEmulatorDir(), NGAGE2_STAGING_DIRECTORY)
                .getCanonicalFile();
        if (stagingDirectory.equals(game.getParentFile().getCanonicalFile())) {
            return game;
        }
        // Versions before this path was corrected put packages in
        // <emulator>/drives/e/n-gage. Preserve already-imported content by
        // moving it to the directory that is actually mounted as E:.
        return stageNGage2Game(gameStateKey, game.getAbsolutePath());
    }

    private static File stageNGage2Game(String gameStateKey, String gamePath) throws IOException {
        File source = new File(gamePath).getCanonicalFile();
        if (!source.isFile() || !isNGage2Package(source.getName())) {
            throw new IOException("Invalid N-Gage 2.0 package");
        }

        File destinationDirectory = new File(Emulator.getEmulatorDir(), NGAGE2_STAGING_DIRECTORY);
        if (!destinationDirectory.exists() && !destinationDirectory.mkdirs()) {
            throw new IOException("Can't create N-Gage 2.0 package directory");
        }
        File destination = new File(destinationDirectory, source.getName());
        if (!source.equals(destination.getCanonicalFile())) {
            try (InputStream input = new BufferedInputStream(new FileInputStream(source));
                 FileOutputStream output = new FileOutputStream(destination)) {
                copy(input, output);
            }
        }

        AppDataStore store = AppDataStore.getAndroidStore();
        store.putString(GAME_NGAGE2_STAGED_PATH_PREF_PREFIX + hash(gameStateKey),
                destination.getAbsolutePath());
        store.save();
        return destination;
    }

    private static void removeStagedNGage2Game(String gameStateKey) throws IOException {
        AppDataStore store = AppDataStore.getAndroidStore();
        String path = store.getString(GAME_NGAGE2_STAGED_PATH_PREF_PREFIX + hash(gameStateKey), null);
        if (path != null && !path.isEmpty()) {
            File game = new File(path);
            if (game.isFile() && !game.delete()) {
                throw new IOException("Can't remove installed N-Gage 2.0 package");
            }
        }
        store.putString(GAME_NGAGE2_STAGED_PATH_PREF_PREFIX + hash(gameStateKey), "");
        store.save();
    }

    private static Game findGameAddedSinceInstall(String game, String gameTitle, String gameStateKey,
                                                  String[] apps, AppDataStore store) {
        String value = store.getString(GAME_PRE_INSTALL_UIDS_PREF_PREFIX + hash(gameStateKey), null);
        if (value == null) {
            return null;
        }
        ArrayList<String> previousUids = splitUids(value);

        Game newGame = null;
        for (int i = 0; i + 1 < apps.length; i += 2) {
            if (!previousUids.contains(apps[i])) {
                Game candidate = new Game(Long.parseLong(apps[i]), apps[i + 1]);
                if (gameMatchesTitle(game, candidate.title)
                        || gameMatchesTitle(gameTitle, candidate.title)) {
                    saveGameUid(gameStateKey, candidate.uid);
                    clearPendingGameInstallation(gameStateKey);
                    return candidate;
                }
                newGame = newGame == null ? candidate : null;
            }
        }

        // A SIS package UID is normally also the UID of its application entry,
        // but a game's file name and shown title often have no relation.  Use
        // the package registry as a second source of truth after a restart.
        String previousPackages = store.getString(
                GAME_PRE_INSTALL_PACKAGE_UIDS_PREF_PREFIX + hash(gameStateKey), null);
        if (previousPackages != null) {
            ArrayList<String> previousPackageUids = splitUids(previousPackages);
            String[] packages = Emulator.getPackages();
            for (int i = 0; i + 2 < packages.length; i += 3) {
                String packageUid = packages[i];
                if (previousPackageUids.contains(packageUid)) {
                    continue;
                }
                Game registeredApp = findAppByUid(apps, packageUid);
                if (registeredApp != null &&
                        (gameMatchesTitle(game, packages[i + 2])
                                || gameMatchesTitle(gameTitle, packages[i + 2])
                                || newGame == null)) {
                    saveGameUid(gameStateKey, registeredApp.uid);
                    clearPendingGameInstallation(gameStateKey);
                    return registeredApp;
                }
            }

            // Suite installers commonly use one UID for the package and a
            // different UID for the executable.  The native package registry
            // exposes that executable SID, so it remains possible to launch
            // the game even when those two UIDs differ.
            String[] packageApps = Emulator.getPackageAppUids();
            for (int i = 0; i + 2 < packageApps.length; i += 3) {
                if (previousPackageUids.contains(packageApps[i])) {
                    continue;
                }
                Game registeredApp = findAppByUid(apps, packageApps[i + 1]);
                // N-Gage 2.0 games may intentionally hide their application
                // registration. getPackageAppUids() still exposes the game's
                // secure ID, which launchApp can use even though getApps()
                // omits the hidden icon.
                Game packageApp = registeredApp != null ? registeredApp
                        : new Game(Long.parseLong(packageApps[i + 1]), packageApps[i + 2]);
                if (gameMatchesTitle(game, packageApps[i + 2])
                        || gameMatchesTitle(gameTitle, packageApps[i + 2])
                        || newGame == null) {
                    saveGameUid(gameStateKey, packageApp.uid);
                    clearPendingGameInstallation(gameStateKey);
                    return packageApp;
                }
            }
        }
        if (newGame != null) {
            saveGameUid(gameStateKey, newGame.uid);
            clearPendingGameInstallation(gameStateKey);
        }
        return newGame;
    }

    private static boolean hasPendingGameInstallation(String gameStateKey) {
        String value = AppDataStore.getAndroidStore().getString(
                GAME_PRE_INSTALL_UIDS_PREF_PREFIX + hash(gameStateKey), null);
        // An empty list is still meaningful: the selected device may not have
        // shown any applications before the first game installation.
        return value != null;
    }

    private static Game findAppByUid(String[] apps, String uid) {
        for (int i = 0; i + 1 < apps.length; i += 2) {
            if (uid.equals(apps[i])) {
                return new Game(Long.parseLong(uid), apps[i + 1]);
            }
        }
        return null;
    }

    private static ArrayList<String> splitUids(String value) {
        ArrayList<String> uids = new ArrayList<>();
        if (value == null || value.isEmpty()) {
            return uids;
        }
        for (String uid : value.split(",")) {
            if (!uid.isEmpty()) {
                uids.add(uid);
            }
        }
        return uids;
    }

    private static void savePreInstallState(String gameStateKey, String[] apps, String[] packages) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i + 1 < apps.length; i += 2) {
            if (value.length() > 0) {
                value.append(',');
            }
            value.append(apps[i]);
        }
        AppDataStore store = AppDataStore.getAndroidStore();
        store.putString(GAME_PRE_INSTALL_UIDS_PREF_PREFIX + hash(gameStateKey), value.toString());
        StringBuilder packageValue = new StringBuilder();
        for (int i = 0; i + 2 < packages.length; i += 3) {
            if (packageValue.length() > 0) {
                packageValue.append(',');
            }
            packageValue.append(packages[i]);
        }
        store.putString(GAME_PRE_INSTALL_PACKAGE_UIDS_PREF_PREFIX + hash(gameStateKey),
                packageValue.toString());
        store.save();
    }

    private static void clearPendingGameInstallation(String gameStateKey) {
        AppDataStore store = AppDataStore.getAndroidStore();
        store.putString(GAME_PRE_INSTALL_UIDS_PREF_PREFIX + hash(gameStateKey), "");
        store.putString(GAME_PRE_INSTALL_PACKAGE_UIDS_PREF_PREFIX + hash(gameStateKey), "");
        store.save();
    }

    private static boolean hasNGage2RepairAttempted(String gameStateKey) {
        return AppDataStore.getAndroidStore().getBoolean(
                GAME_NGAGE2_REPAIR_ATTEMPTED_PREF_PREFIX + hash(gameStateKey), false);
    }

    private static void markNGage2RepairAttempted(String gameStateKey) {
        AppDataStore store = AppDataStore.getAndroidStore();
        store.putBoolean(GAME_NGAGE2_REPAIR_ATTEMPTED_PREF_PREFIX + hash(gameStateKey), true);
        store.save();
    }

    private static void clearNGage2RepairAttempt(String gameStateKey) {
        AppDataStore store = AppDataStore.getAndroidStore();
        store.putBoolean(GAME_NGAGE2_REPAIR_ATTEMPTED_PREF_PREFIX + hash(gameStateKey), false);
        store.save();
    }

    private static void clearExternalGameState(String gameStateKey) {
        AppDataStore store = AppDataStore.getAndroidStore();
        store.putString(GAME_UID_PREF_PREFIX + hash(gameStateKey), "");
        store.putString(GAME_PRE_INSTALL_UIDS_PREF_PREFIX + hash(gameStateKey), "");
        store.putString(GAME_PRE_INSTALL_PACKAGE_UIDS_PREF_PREFIX + hash(gameStateKey), "");
        store.putString(GAME_NGAGE2_STAGED_PATH_PREF_PREFIX + hash(gameStateKey), "");
        store.putBoolean(GAME_NGAGE2_REPAIR_ATTEMPTED_PREF_PREFIX + hash(gameStateKey), false);
        store.save();
    }

    private static InstalledPackage findInstalledPackage(Context context, String game, String gameTitle,
                                                         String gameStateKey) {
        AppDataStore store = AppDataStore.getAndroidStore();
        String savedUid = store.getString(GAME_UID_PREF_PREFIX + hash(gameStateKey), null);
        String legacySavedUid = store.getString(GAME_UID_PREF_PREFIX + hash(game), null);
        String[] packages = Emulator.getPackages();
        String[] packageApps = Emulator.getPackageAppUids();
        for (int i = 0; i + 2 < packageApps.length; i += 3) {
            if (packageApps[i + 1].equals(savedUid) || packageApps[i + 1].equals(legacySavedUid)
                    || gameMatchesTitle(game, packageApps[i + 2])
                    || gameMatchesTitle(gameTitle, packageApps[i + 2])) {
                return findInstalledPackageByUid(packages, packageApps[i]);
            }
        }

        for (int i = 0; i + 2 < packages.length; i += 3) {
            if (packages[i].equals(savedUid) || packages[i].equals(legacySavedUid)
                    || gameMatchesTitle(game, packages[i + 2])
                    || gameMatchesTitle(gameTitle, packages[i + 2])) {
                return new InstalledPackage(parseSymbianUid(packages[i]), Integer.parseInt(packages[i + 1]));
            }
        }

        Long sisPackageUid = readSisPackageUid(game);
        if (sisPackageUid != null) {
            String expectedUid = Long.toString(sisPackageUid);
            for (int i = 0; i + 2 < packages.length; i += 3) {
                if (expectedUid.equals(packages[i])) {
                    return new InstalledPackage(parseSymbianUid(packages[i]),
                            Integer.parseInt(packages[i + 1]));
                }
            }
        }

        // A valid SIS package is not required to expose a launchable application
        // icon. In that case there is no app UID to save, but the package can
        // still be identified from the registry delta captured before install.
        String previousPackageValue = store.getString(
                GAME_PRE_INSTALL_PACKAGE_UIDS_PREF_PREFIX + hash(gameStateKey), null);
        if (previousPackageValue != null) {
            ArrayList<String> previousPackageUids = splitUids(previousPackageValue);
            InstalledPackage onlyNewPackage = null;
            for (int i = 0; i + 2 < packages.length; i += 3) {
                if (previousPackageUids.contains(packages[i])) {
                    continue;
                }
                InstalledPackage candidate = new InstalledPackage(parseSymbianUid(packages[i]),
                        Integer.parseInt(packages[i + 1]));
                if (gameMatchesTitle(game, packages[i + 2])
                        || gameMatchesTitle(gameTitle, packages[i + 2])) {
                    return candidate;
                }
                // A single new package is unambiguous even when its display
                // name is unrelated to the SIS file name.
                if (onlyNewPackage != null) {
                    onlyNewPackage = null;
                    break;
                }
                onlyNewPackage = candidate;
            }
            if (onlyNewPackage != null) {
                return onlyNewPackage;
            }
        }
        return null;
    }

    /**
     * Delegates SIS/SISX parsing to the same native loader used for installation,
     * so the package UID remains usable even when no application entry exists.
     */
    private static Long readSisPackageUid(String game) {
        try {
            if (game.startsWith("content://") || game.startsWith("http://")
                    || game.startsWith("https://")) {
                return null;
            }
            long uid = Emulator.getSisPackageUid(game);
            return uid < 0 ? null : uid;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static InstalledPackage findInstalledPackageByUid(String[] packages, String uid) {
        for (int i = 0; i + 2 < packages.length; i += 3) {
            if (packages[i].equals(uid)) {
                return new InstalledPackage(parseSymbianUid(packages[i]), Integer.parseInt(packages[i + 1]));
            }
        }
        return null;
    }

    private static int parseSymbianUid(String uid) {
        return (int) Long.parseLong(uid);
    }

    private static boolean sameUid(String value, long uid) {
        try {
            return Long.decode(value.trim()) == uid;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static boolean gameMatchesTitle(String game, String title) {
        if (game == null || game.trim().isEmpty()) {
            return false;
        }
        String candidate = game;
        try {
            Uri uri = Uri.parse(game);
            if (uri.getLastPathSegment() != null) {
                candidate = uri.getLastPathSegment();
            }
        } catch (Exception ignored) {
        }
        candidate = new File(candidate).getName();
        int extension = candidate.lastIndexOf('.');
        if (extension > 0) {
            candidate = candidate.substring(0, extension);
        }
        return candidate.equalsIgnoreCase(title);
    }

    private static void saveGameUid(String gameStateKey, long uid) {
        AppDataStore store = AppDataStore.getAndroidStore();
        store.putString(GAME_UID_PREF_PREFIX + hash(gameStateKey), Long.toString(uid));
        store.save();
    }

    private static String materializeGame(Context context, String game, LaunchProgressDialog dialog) throws IOException {
        if (game.startsWith("http://") || game.startsWith("https://")) {
            String name = new File(Uri.parse(game).getPath()).getName();
            if (!isSis(name) && !isNGage2Package(name)) {
                throw new IOException(context.getString(R.string.external_launch_game_url_invalid));
            }
            File target = new File(Emulator.getEmulatorDir(), "downloads/games/" + hash(game) + "-" + name);
            if (!target.exists() || target.length() == 0) {
                dialog.showDownload(context.getString(R.string.external_launch_game_downloading));
                download(context, game, target, dialog);
            }
            return target.getAbsolutePath();
        }
        if (game.startsWith("content://")) {
            String name = Uri.parse(game).getLastPathSegment();
            if (name == null || (!isSis(name) && !isNGage2Package(name))) {
                name = hash(game) + (isNGage2Package(game) ? ".n-gage" : ".sis");
            }
            File target = new File(Emulator.getEmulatorDir(), "downloads/games/" + name);
            target.getParentFile().mkdirs();
            try (InputStream input = context.getContentResolver().openInputStream(Uri.parse(game));
                 FileOutputStream output = new FileOutputStream(target)) {
                if (input == null) {
                    throw new IOException(context.getString(R.string.external_launch_game_uri_unreadable));
                }
                copy(input, output);
            }
            return target.getAbsolutePath();
        }
        File localFile = game.startsWith("file://")
                ? new File(Uri.parse(game).getPath()) : new File(game);
        if (!localFile.isFile()) {
            return null;
        }
        if (isSis(localFile.getName()) || isNGage2Package(localFile.getName())) {
            return localFile.getAbsolutePath();
        }
        return findFolderGameRoot(localFile.getAbsolutePath()) != null
                ? localFile.getAbsolutePath() : null;
    }

    private static boolean isSis(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".sis") || lower.endsWith(".sisx");
    }

    private static boolean isNGage2Package(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".n-gage");
    }

    /**
     * Resolves a folder-format S60 game from any file below system/apps.
     * The native N-Gage-card installer consumes the game root, not the file
     * supplied by the external launcher, and copies the complete directory
     * structure to the emulated drive.
     */
    private static File findFolderGameRoot(String gamePath) throws IOException {
        File gameFile = new File(gamePath).getCanonicalFile();
        if (!gameFile.isFile()) {
            return null;
        }

        File current = gameFile.getParentFile();
        while (current != null) {
            if ("apps".equalsIgnoreCase(current.getName())) {
                File systemFolder = current.getParentFile();
                File gameRoot = systemFolder == null ? null : systemFolder.getParentFile();
                if (systemFolder != null && gameRoot != null
                        && "system".equalsIgnoreCase(systemFolder.getName())) {
                    return gameRoot;
                }
            }
            current = current.getParentFile();
        }
        return null;
    }

    private static void download(Context context, String address, File destination, LaunchProgressDialog dialog)
            throws IOException {
        File parent = destination.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException(context.getString(R.string.external_launch_download_directory_failed));
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(30_000);
        connection.setInstanceFollowRedirects(true);
        connection.connect();
        if (connection.getResponseCode() < 200 || connection.getResponseCode() >= 300) {
            throw new IOException(context.getString(R.string.external_launch_download_failed,
                    connection.getResponseCode()));
        }
        long total = connection.getContentLengthLong();
        dialog.startDownload(total);
        long downloaded = 0;
        try (InputStream input = new BufferedInputStream(connection.getInputStream());
             FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                downloaded += read;
                if (total > 0) {
                    int progress = (int) (downloaded * 100 / total);
                    dialog.setDownloadProgress(progress);
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void unzip(Context context, File archive, File destination) throws IOException {
        if (!destination.exists() && !destination.mkdirs()) {
            throw new IOException(context.getString(R.string.external_launch_firmware_directory_failed));
        }
        String root = destination.getCanonicalPath() + File.separator;
        try (ZipInputStream input = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                File output = new File(destination, entry.getName());
                if (!output.getCanonicalPath().startsWith(root)) {
                    throw new IOException(context.getString(R.string.external_launch_firmware_archive_invalid));
                }
                // The native installer only consumes the ROM and (for newer
                // systems) the RPKG. Avoiding the other files in the archive
                // removes a full, redundant unpack pass before configuration.
                if (entry.isDirectory() || !isFirmwarePayload(entry.getName())) {
                    input.closeEntry();
                    continue;
                }
                File parent = output.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new IOException(context.getString(
                            R.string.external_launch_firmware_extract_file_failed));
                }
                try (FileOutputStream stream = new FileOutputStream(output)) {
                    copy(input, stream);
                }
                input.closeEntry();
            }
        }
    }

    private static boolean isFirmwarePayload(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".rom") || lower.endsWith(".rpkg");
    }

    private static void copy(InputStream input, FileOutputStream output) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
    }

    private static boolean deleteRecursively(File file) {
        if (!file.exists()) {
            return true;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) {
                return false;
            }
            for (File child : children) {
                if (!deleteRecursively(child)) {
                    return false;
                }
            }
        }
        return file.delete();
    }

    private static File findFileWithExtension(File root, String extension) {
        File[] children = root.listFiles();
        if (children == null) {
            return null;
        }
        for (File child : children) {
            // macOS ZIP archives often contain AppleDouble copies such as
            // __MACOSX/._SYM.RPKG.  Those are metadata files, not firmware.
            if (child.getName().equalsIgnoreCase("__MACOSX") || child.getName().startsWith("._")) {
                continue;
            }
            if (child.isDirectory()) {
                File found = findFileWithExtension(child, extension);
                if (found != null) {
                    return found;
                }
            } else if (child.getName().toLowerCase(Locale.ROOT).endsWith(extension)) {
                return child;
            }
        }
        return null;
    }

    private static boolean isValidRom(File rom) {
        return rom != null && rom.isFile() && rom.length() > 1024 * 1024;
    }

    private static boolean isValidRpkg(File rpkg) {
        if (rpkg == null || !rpkg.isFile() || rpkg.length() <= 1024 * 1024) {
            return false;
        }
        // RPKG stores R, P, K and either G (v1) or 2 (v2) as UTF-32LE
        // values.  Older S60v2 firmware archives use the RPK2 variant.
        byte[] expectedPrefix = new byte[] {
                'R', 0, 0, 0, 'P', 0, 0, 0,
                'K', 0, 0, 0
        };
        byte[] header = new byte[16];
        try (FileInputStream input = new FileInputStream(rpkg)) {
            if (input.read(header) != header.length) {
                return false;
            }
            for (int i = 0; i < expectedPrefix.length; i++) {
                if (header[i] != expectedPrefix[i]) {
                    return false;
                }
            }
            return (header[12] == 'G' || header[12] == '2')
                    && header[13] == 0 && header[14] == 0 && header[15] == 0;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static void startGame(MainActivity activity, Game game, int deviceIndex) {
        String[] deviceCodes = Emulator.getDeviceFirmwareCodes();
        if (deviceIndex < 0 || deviceIndex >= deviceCodes.length) {
            showError(activity, activity.getString(R.string.external_launch_device_unavailable));
            return;
        }
        Intent launchIntent = new Intent(activity, EmulatorActivity.class);
        launchIntent.putExtra(KEY_APP_UID, game.uid);
        launchIntent.putExtra(KEY_APP_NAME, game.title);
        launchIntent.putExtra(KEY_DEVICE_CODE, deviceCodes[deviceIndex]);
        launchIntent.putExtra(KEY_APP_IS_SHORTCUT, true);
        activity.startActivity(launchIntent);
    }

    private static void restartForInstalledFirmware(MainActivity activity, Intent request,
                                                    LaunchProgressDialog dialog) {
        dialog.dismiss();
        Intent restartIntent = Intent.makeRestartActivityTask(
                new ComponentName(activity, MainActivity.class));
        restartIntent.setAction(request.getAction());
        restartIntent.putExtra(EXTRA_SYSTEM, request.getStringExtra(EXTRA_SYSTEM));
        restartIntent.putExtra(EXTRA_GAME, request.getStringExtra(EXTRA_GAME));
        restartIntent.putExtra(EXTRA_GAME_TITLE, request.getStringExtra(EXTRA_GAME_TITLE));
        restartIntent.putExtra(EXTRA_RETRO_GAME_ID, request.getStringExtra(EXTRA_RETRO_GAME_ID));
        activity.startActivity(restartIntent);
        Runtime.getRuntime().exit(0);
    }

    private static void returnToRetroAfterDeletingGame(MainActivity activity, Intent request,
                                                        LaunchProgressDialog dialog) {
        dialog.dismiss();
        Intent retroIntent = new Intent(ACTION_RETRO_GAME_DELETED);
        retroIntent.setClassName(RETRO_PACKAGE_NAME, RETRO_MAIN_ACTIVITY_NAME);
        retroIntent.putExtra(EXTRA_RETRO_GAME_ID, request.getStringExtra(EXTRA_RETRO_GAME_ID));
        retroIntent.putExtra(EXTRA_SYSTEM, request.getStringExtra(EXTRA_SYSTEM));
        retroIntent.putExtra(EXTRA_GAME, request.getStringExtra(EXTRA_GAME));
        retroIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        activity.startActivity(retroIntent);
        activity.finishAndRemoveTask();
        Runtime.getRuntime().exit(0);
    }

    private static void restartForInstalledGame(MainActivity activity, Intent request,
                                                LaunchProgressDialog dialog) {
        restartForInstalledFirmware(activity, request, dialog);
    }

    private static void showError(MainActivity activity, String message) {
        new AlertDialog.Builder(activity)
                .setTitle(R.string.error)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes("UTF-8"));
            StringBuilder result = new StringBuilder();
            for (byte b : bytes) {
                result.append(String.format(Locale.ROOT, "%02x", b));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException | java.io.UnsupportedEncodingException e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    /**
     * Recreates the dialog when its visual mode changes. ProgressDialog cannot
     * safely change from horizontal to spinner after it is shown, so keeping a
     * horizontal dialog for configuration used to leave a misleading progress
     * bar on screen.
     */
    private static final class LaunchProgressDialog {
        private final MainActivity activity;
        private ProgressDialog dialog;
        private int style = -1;
        private boolean dismissed;

        LaunchProgressDialog(MainActivity activity) {
            this.activity = activity;
        }

        void showDownload(String message) {
            post(() -> show(message, ProgressDialog.STYLE_HORIZONTAL, true));
        }

        void showLoading(String message) {
            post(() -> show(message, ProgressDialog.STYLE_SPINNER, true));
        }

        void startDownload(long total) {
            post(() -> {
                if (dismissed || style != ProgressDialog.STYLE_HORIZONTAL || dialog == null) {
                    return;
                }
                dialog.setProgress(0);
                dialog.setIndeterminate(total <= 0);
                if (total > 0) {
                    dialog.setMax(100);
                }
            });
        }

        void setDownloadProgress(int progress) {
            post(() -> {
                if (!dismissed && style == ProgressDialog.STYLE_HORIZONTAL && dialog != null) {
                    dialog.setProgress(progress);
                }
            });
        }

        void dismiss() {
            post(() -> {
                dismissed = true;
                if (dialog != null && dialog.isShowing()) {
                    dialog.dismiss();
                }
            });
        }

        private void show(String message, int requestedStyle, boolean indeterminate) {
            if (dismissed || activity.isFinishing()) {
                return;
            }
            if (dialog == null || style != requestedStyle) {
                if (dialog != null && dialog.isShowing()) {
                    dialog.dismiss();
                }
                dialog = new ProgressDialog(activity);
                dialog.setCancelable(false);
                dialog.setProgressStyle(requestedStyle);
                style = requestedStyle;
                dialog.show();
            }
            dialog.setMessage(message);
            dialog.setIndeterminate(indeterminate);
            if (requestedStyle == ProgressDialog.STYLE_HORIZONTAL) {
                dialog.setProgress(0);
            }
        }

        private void post(Runnable action) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                action.run();
            } else {
                MAIN.post(action);
            }
        }
    }

    private static final class Firmware {
        final String system;
        final String deviceName;
        final String url;
        final boolean requiresRpkg;

        Firmware(String system, String deviceName, String url, boolean requiresRpkg) {
            this.system = system;
            this.deviceName = deviceName;
            this.url = url;
            this.requiresRpkg = requiresRpkg;
        }
    }

    private static final class DeviceInstallation {
        final int index;
        final boolean installedNow;

        DeviceInstallation(int index, boolean installedNow) {
            this.index = index;
            this.installedNow = installedNow;
        }
    }

    private static final class Game {
        final long uid;
        final String title;

        Game(long uid, String title) {
            this.uid = uid;
            this.title = title;
        }
    }

    private static final class InstalledPackage {
        final int uid;
        final int index;

        InstalledPackage(int uid, int index) {
            this.uid = uid;
            this.index = index;
        }
    }
}
