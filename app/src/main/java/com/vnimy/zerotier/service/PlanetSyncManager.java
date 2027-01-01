package com.vnimy.zerotier.service;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.vnimy.zerotier.util.Constants;
import com.vnimy.zerotier.util.DiagnosticLogger;
import com.vnimy.zerotier.util.PlanetSyncer;

import java.io.File;

/**
 * 行星服务器（Planet 服务器）管理与同步。
 *
 * <p>落盘路径完全复用上游机制：{@link DataStore} 在 {@code planet_use_custom} 为 true
 * 且 {@code planet.custom} 有效时，将 ZeroTierOne core 的 {@code planet} 读取重定向到
 * {@code getFilesDir()/planet.custom}。</p>
 *
 * Modified for PS Portal edition (2027-01-01).
 */
public final class PlanetSyncManager {

    private static final String TAG = "PlanetSyncManager";

    private PlanetSyncManager() {
    }

    public static File customPlanetFile(Context context) {
        return new File(context.getFilesDir(), Constants.FILE_CUSTOM_PLANET);
    }

    public static File customPlanetBackupFile(Context context) {
        return new File(context.getFilesDir(), Constants.FILE_PLANET_BACKUP);
    }

    public static boolean isUsingCustomPlanet(Context context) {
        return preferences(context).getBoolean(Constants.PREF_PLANET_USE_CUSTOM, false)
                && hasValidCustomPlanet(context);
    }

    public static boolean hasValidCustomPlanet(Context context) {
        return PlanetSyncer.validatePlanetFile(customPlanetFile(context)) == null;
    }

    public static PlanetSyncer.PlanetInfo inspectCustomPlanet(Context context) {
        return PlanetSyncer.inspectPlanetFile(customPlanetFile(context));
    }

    public static boolean isEnabled(Context context) {
        return !PlanetSyncer.normalizeUrl(configuredUrl(context)).isEmpty();
    }

    public static String configuredUrl(Context context) {
        return preferences(context).getString(Constants.PREF_PLANET_SERVER_URL, "");
    }

    public static String appliedUrl(Context context) {
        return preferences(context).getString(Constants.PREF_PLANET_APPLIED_URL, "");
    }

    public static boolean isAutoUpdateEnabled(Context context) {
        return preferences(context).getBoolean(Constants.PREF_PLANET_SERVER_AUTO_UPDATE, false);
    }

    public static long lastSyncTimestamp(Context context) {
        return preferences(context).getLong(Constants.PREF_PLANET_SERVER_LAST_SYNC, 0L);
    }

    public static String lastResultMessage(Context context) {
        return preferences(context).getString(Constants.PREF_PLANET_LAST_RESULT, "");
    }

    public static boolean lastResultSuccess(Context context) {
        return preferences(context).getBoolean(Constants.PREF_PLANET_LAST_SUCCESS, true);
    }

    /**
     * 判断本次启动是否需要下载
     */
    public static boolean needsSync(Context context) {
        if (!isEnabled(context)) {
            return false;
        }
        if (isAutoUpdateEnabled(context)) {
            return true;
        }
        // 仅当启用自定义 Planet 且本地缺失有效文件时才尝试拉取
        return preferences(context).getBoolean(Constants.PREF_PLANET_USE_CUSTOM, false)
                && !hasValidCustomPlanet(context);
    }

    /**
     * 启动 core 之前在后台线程调用。失败时保留上一份有效自定义 Planet，否则安全回退到内置 Planet。
     */
    public static PlanetSyncer.Result syncBeforeStart(Context context) {
        if (!isEnabled(context) || !preferences(context).getBoolean(Constants.PREF_PLANET_USE_CUSTOM, false)) {
            return null;
        }
        PlanetSyncer.Result result = null;
        if (needsSync(context)) {
            result = syncNow(context);
        }
        boolean usable = hasValidCustomPlanet(context);
        boolean current = preferences(context).getBoolean(Constants.PREF_PLANET_USE_CUSTOM, false);
        if (current && !usable) {
            preferences(context).edit().putBoolean(Constants.PREF_PLANET_USE_CUSTOM, false).apply();
            DiagnosticLogger.warn("PLANET", "自定义 Planet 不可用，自动回退至官方默认 Planet");
        }
        Log.i(TAG, "Planet before start: usable=" + usable
                + ", result=" + (result == null ? "not needed" : result.toString()));
        return result;
    }

    /**
     * 使用给定参数下载、校验并应用自定义 Planet。
     * 下载或校验失败时保留原有有效配置和文件，绝不覆盖有效 planet.custom，也不修改节点身份。
     */
    public static PlanetSyncer.Result downloadAndApply(Context context, String url,
                                                       String token, String expectSha256,
                                                       boolean autoUpdate) {
        String safeUrl = DiagnosticLogger.sanitizeUrl(PlanetSyncer.normalizeUrl(url));
        DiagnosticLogger.info("PLANET", "开始下载自定义 Planet: " + safeUrl);

        File filesDir = context.getFilesDir();
        PlanetSyncer.Result result = PlanetSyncer.downloadAndInstall(
                new File(filesDir, Constants.FILE_CUSTOM_PLANET),
                new File(filesDir, Constants.FILE_PLANET_TEMP),
                new File(filesDir, Constants.FILE_PLANET_BACKUP),
                url, token, expectSha256);

        SharedPreferences prefs = preferences(context);
        if (result.success) {
            String normalizedUrl = PlanetSyncer.normalizeUrl(url);
            String summary = "已应用自定义 Planet（" + result.size + " B"
                    + (result.info != null ? ", 根节点: " + result.info.rootCount : "")
                    + ", SHA256: " + shortHash(result.sha256) + "）";
            prefs.edit()
                    .putString(Constants.PREF_PLANET_SERVER_URL, normalizedUrl)
                    .putString(Constants.PREF_PLANET_APPLIED_URL, DiagnosticLogger.sanitizeUrl(normalizedUrl))
                    .putString(Constants.PREF_PLANET_SERVER_TOKEN, token == null ? "" : token.trim())
                    .putString(Constants.PREF_PLANET_SERVER_SHA256, expectSha256 == null ? "" : expectSha256.trim())
                    .putBoolean(Constants.PREF_PLANET_SERVER_AUTO_UPDATE, autoUpdate)
                    .putBoolean(Constants.PREF_PLANET_USE_CUSTOM, true)
                    .putLong(Constants.PREF_PLANET_SERVER_LAST_SYNC, System.currentTimeMillis())
                    .putBoolean(Constants.PREF_PLANET_LAST_SUCCESS, true)
                    .putString(Constants.PREF_PLANET_LAST_RESULT, summary)
                    .apply();
            DiagnosticLogger.info("PLANET", summary + " 来源=" + safeUrl);
        } else {
            String failMsg = "导入失败（保留原配置）: " + result.message;
            prefs.edit()
                    .putBoolean(Constants.PREF_PLANET_LAST_SUCCESS, false)
                    .putString(Constants.PREF_PLANET_LAST_RESULT, failMsg)
                    .apply();
            DiagnosticLogger.warn("PLANET", failMsg + " 来源=" + safeUrl);
        }
        return result;
    }

    /**
     * 使用当前保存的参数立即同步一次。
     */
    public static PlanetSyncer.Result syncNow(Context context) {
        SharedPreferences prefs = preferences(context);
        return downloadAndApply(
                context,
                prefs.getString(Constants.PREF_PLANET_SERVER_URL, ""),
                prefs.getString(Constants.PREF_PLANET_SERVER_TOKEN, ""),
                prefs.getString(Constants.PREF_PLANET_SERVER_SHA256, ""),
                prefs.getBoolean(Constants.PREF_PLANET_SERVER_AUTO_UPDATE, false)
        );
    }

    /**
     * 切换使用本地已保存的有效自定义 Planet（不重新下载）。
     */
    public static boolean switchToExistingCustom(Context context) {
        if (!hasValidCustomPlanet(context)) {
            return false;
        }
        preferences(context).edit()
                .putBoolean(Constants.PREF_PLANET_USE_CUSTOM, true)
                .putBoolean(Constants.PREF_PLANET_LAST_SUCCESS, true)
                .putString(Constants.PREF_PLANET_LAST_RESULT, "已切换为本地已保存的自定义 Planet")
                .apply();
        DiagnosticLogger.info("PLANET", "切换为本地已保存的自定义 Planet");
        return true;
    }

    /**
     * 恢复为 ZeroTier 官方默认 Planet。
     * 仅调整 Planet 配置与自定义文件，绝不删除 identity.public / identity.secret 或网络列表。
     */
    public static void resetToOfficial(Context context, boolean deleteCustomFile) {
        if (deleteCustomFile) {
            File custom = customPlanetFile(context);
            if (custom.exists()) {
                //noinspection ResultOfMethodCallIgnored
                custom.delete();
            }
            File backup = customPlanetBackupFile(context);
            if (backup.exists()) {
                //noinspection ResultOfMethodCallIgnored
                backup.delete();
            }
            // 删除 core 缓存的官方 planet 副本，确保干净重建内置官方 planet
            File cached = new File(context.getFilesDir(), Constants.FILE_PLANET);
            if (cached.exists()) {
                //noinspection ResultOfMethodCallIgnored
                cached.delete();
            }
        }
        SharedPreferences.Editor editor = preferences(context).edit()
                .putBoolean(Constants.PREF_PLANET_USE_CUSTOM, false)
                .putBoolean(Constants.PREF_PLANET_SERVER_AUTO_UPDATE, false)
                .putBoolean(Constants.PREF_PLANET_LAST_SUCCESS, true)
                .putString(Constants.PREF_PLANET_LAST_RESULT,
                        deleteCustomFile ? "已恢复官方默认 Planet 并清理自定义文件" : "已切换回官方默认 Planet");
        if (deleteCustomFile) {
            editor.remove(Constants.PREF_PLANET_SERVER_URL)
                    .remove(Constants.PREF_PLANET_APPLIED_URL)
                    .remove(Constants.PREF_PLANET_SERVER_TOKEN)
                    .remove(Constants.PREF_PLANET_SERVER_SHA256)
                    .remove(Constants.PREF_PLANET_SERVER_LAST_SYNC);
        }
        editor.apply();
        DiagnosticLogger.info("PLANET", "恢复官方默认 Planet (deleteCustomFile=" + deleteCustomFile + ")");
    }

    public static String fallbackDescription(Context context) {
        if (hasValidCustomPlanet(context)) {
            return "上一份已校验的自定义 Planet";
        }
        return "ZeroTier 官方默认 Planet";
    }

    public static String shortHash(String sha256) {
        if (sha256 == null || sha256.length() < 12) {
            return sha256 == null ? "" : sha256;
        }
        return sha256.substring(0, 12) + "…";
    }

    private static SharedPreferences preferences(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }
}
