/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;

/**
 * Обновлятор: канал обновлений — GitHub Releases этого репозитория (то, что собирает CI
 * по тегу v*). Проверка — тег последнего релиза против установленной версии; скачивание —
 * ассет Passatizhi-<версия>.apk; установка — сразу в сессию {@link PackageInstaller},
 * без временных FileProvider-ов: framework-only, ни одной лишней зависимости.
 * Сеть — на фоне (поток вызывающего), UI решает сам, когда идти в поток.
 */
public final class UpdateChecker {
    public static final String REPOSITORY_URL = "https://github.com/dimzon/atv-remote";

    private static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/dimzon/atv-remote/releases/latest";
    /** Ассет APK, который публикует release.yml: Passatizhi-<версия>.apk. */
    private static final String APK_PREFIX = "Passatizhi-";
    private static final int CHECK_TIMEOUT_MS = 15000;
    private static final int DOWNLOAD_TIMEOUT_MS = 120000;
    private static final Gson GSON = new Gson();

    /** Прогресс скачивания 0..100. */
    public interface ProgressListener {
        void onProgress(int percent);
    }

    /** Доступный обновлятор: новая версия и откуда качать APK. */
    public static final class UpdateInfo {
        public final String versionName;
        public final String apkUrl;
        public final long sizeBytes;

        UpdateInfo(String versionName, String apkUrl, long sizeBytes) {
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.sizeBytes = sizeBytes;
        }
    }

    @Keep
    static final class GitHubRelease {
        @Keep @SerializedName("tag_name") String tagName;
        @Keep @SerializedName("html_url") String releaseUrl;
        @Keep @SerializedName("assets") List<GitHubAsset> assets;
    }

    @Keep
    static final class GitHubAsset {
        @Keep @SerializedName("name") String name;
        @Keep @SerializedName("browser_download_url") String downloadUrl;
        @Keep @SerializedName("size") long size;
    }

    private UpdateChecker() {
    }

    /** Возвращает новый релиз или {@code null}, когда версия актуальна. Бросает IOException. */
    @Nullable
    public static UpdateInfo check(String currentVersion) throws IOException {
        HttpURLConnection connection = open(LATEST_RELEASE_API, CHECK_TIMEOUT_MS);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        int code = connection.getResponseCode();
        if (code != 200) {
            connection.disconnect();
            throw new IOException("HTTP " + code);
        }
        try (InputStream in = connection.getInputStream()) {
            GitHubRelease release = GSON.fromJson(new java.io.InputStreamReader(in, "UTF-8"),
                    GitHubRelease.class);
            if (release == null || release.tagName == null || release.assets == null) {
                throw new IOException("invalid release");
            }
            String remote = normalizeVersion(release.tagName);
            if (!isNewerVersion(remote, currentVersion)) {
                return null;
            }
            GitHubAsset apk = findApk(release.assets);
            if (apk == null || apk.downloadUrl == null) {
                throw new IOException("APK asset is missing");
            }
            return new UpdateInfo(remote, apk.downloadUrl, apk.size);
        }
    }

    /** Скачивает APK в приватный кэш (cache/updates) и возвращает готовый файл. */
    public static File download(Context context, UpdateInfo info,
                                @Nullable ProgressListener listener) throws IOException {
        File directory = new File(context.getCacheDir(), "updates");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("cannot create update directory");
        }
        // Старые недокачки и прошлые версии больше не нужны: обновлятор ставит только свежий.
        File[] stale = directory.listFiles();
        if (stale != null) {
            for (File f : stale) {
                f.delete();
            }
        }
        String safeVersion = info.versionName.replaceAll("[^A-Za-z0-9._-]", "_");
        File target = new File(directory, APK_PREFIX + safeVersion + ".apk");
        File temporary = new File(directory, target.getName() + ".part");

        HttpURLConnection connection = open(info.apkUrl, DOWNLOAD_TIMEOUT_MS);
        int code = connection.getResponseCode();
        if (code != 200) {
            connection.disconnect();
            throw new IOException("HTTP " + code);
        }
        try (InputStream in = connection.getInputStream();
             OutputStream out = new FileOutputStream(temporary)) {
            long total = connection.getContentLength();
            byte[] buffer = new byte[16 * 1024];
            long copied = 0;
            int lastPercent = -1;
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                copied += read;
                if (listener != null && total > 0) {
                    int percent = (int) Math.min(100, copied * 100 / total);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        listener.onProgress(percent);
                    }
                }
            }
            out.flush();
        }

        if (temporary.length() == 0) {
            temporary.delete();
            throw new IOException("downloaded APK is empty");
        }
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IOException("cannot finalize update file");
        }
        return target;
    }

    /**
     * Ставит скачанный APK в сессию PackageInstaller и запускает системный подтверждающий
     * диалог. Статус сессии придет в {@code statusAction} broadcast (см. RemoteActivity).
     * Право REQUEST_INSTALL_PACKAGES проверяет система своим диалогом «неизвестные источники».
     */
    public static void install(Activity activity, File apk, String statusAction)
            throws IOException {
        // MUTABLE обязателен: система дописывает в интент EXTRA_STATUS/EXTRA_INTENT.
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        Intent status = new Intent(statusAction).setPackage(activity.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(activity, 0, status, piFlags);
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite(apk.getName(), 0, apk.length())) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                session.fsync(out);
            }
            session.commit(pi.getIntentSender());
        }
        apk.delete(); // содержимое уже перелито в сессию
    }

    /** Имя broadcast-действия для статуса установки: строится из пакета приложения. */
    public static String statusAction(Context context) {
        return context.getPackageName() + ".INSTALL_STATUS";
    }

    private static HttpURLConnection open(String url, int timeoutMs) throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(timeoutMs);
        connection.setReadTimeout(timeoutMs);
        connection.setRequestProperty("User-Agent", "Passatizhi");
        return connection;
    }

    @Nullable
    private static GitHubAsset findApk(List<GitHubAsset> assets) {
        for (GitHubAsset asset : assets) {
            if (asset != null && asset.name != null && asset.name.startsWith(APK_PREFIX)
                    && asset.name.toLowerCase(Locale.US).endsWith(".apk")) {
                return asset;
            }
        }
        return null;
    }

    /** Сравнивает точечно-числовые версии; префикс v и суффиксы prerelease игнорируются. */
    static boolean isNewerVersion(@Nullable String remoteVersion,
                                  @Nullable String currentVersion) {
        String remote = normalizeVersion(remoteVersion);
        String current = normalizeVersion(currentVersion);
        if (remote.isEmpty()) {
            return false;
        }
        if (current.isEmpty()) {
            return true;
        }
        String[] remoteParts = remote.split("[.-]");
        String[] currentParts = current.split("[.-]");
        int count = Math.max(remoteParts.length, currentParts.length);
        for (int index = 0; index < count; index++) {
            long remotePart = index < remoteParts.length ? numericPrefix(remoteParts[index]) : 0;
            long currentPart = index < currentParts.length ? numericPrefix(currentParts[index]) : 0;
            if (remotePart != currentPart) {
                return remotePart > currentPart;
            }
        }
        return false;
    }

    private static String normalizeVersion(@Nullable String version) {
        if (version == null) {
            return "";
        }
        String normalized = version.trim();
        if (normalized.startsWith("v") || normalized.startsWith("V")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private static long numericPrefix(String value) {
        long result = 0;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < '0' || character > '9') {
                break;
            }
            result = result * 10 + (character - '0');
        }
        return result;
    }
}
