package com.vnimy.zerotier.util;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 脱敏诊断日志记录与导出工具（严禁记录私钥、identity.secret 或访问令牌）。
 * Added for PS Portal edition (2027-01-01).
 */
public final class DiagnosticLogger {

    private static final String TAG = "ZT_PortalDiag";
    private static final int MAX_ENTRIES = 400;

    private static final Deque<String> ENTRIES = new ArrayDeque<>(MAX_ENTRIES);

    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._\\-+/=]+");
    private static final Pattern AUTH_HEADER_PATTERN =
            Pattern.compile("(?i)(authorization\\s*[:=]\\s*)[^\\s,;]+");
    private static final Pattern QUERY_SECRET_PATTERN =
            Pattern.compile("(?i)([?&](?:token|access_token|auth|key|secret|password|sig)=)[^&#\\s]+");
    private static final Pattern KV_SECRET_PATTERN =
            Pattern.compile("(?i)((?:token|secret|password|private_key|identity\\.secret)\\s*[:=]\\s*)[^\\s,;\"']+");
    // ZeroTier identity.secret 格式：<10hex>:<type>:<128hex pub>:<64+hex priv>
    private static final Pattern ZT_SECRET_ID_PATTERN =
            Pattern.compile("(?i)\\b[0-9a-f]{10}:[0-9a-f]+:[0-9a-f]{64,}:[0-9a-f]{32,}\\b");

    private DiagnosticLogger() {
    }

    public static void info(String category, String message) {
        record("I", category, message);
    }

    public static void warn(String category, String message) {
        record("W", category, message);
    }

    public static void error(String category, String message) {
        record("E", category, message);
    }

    private static void record(String level, String category, String message) {
        String safeCategory = sanitize(category == null ? "APP" : category);
        String safeMessage = sanitize(message == null ? "" : message);
        String timestamp = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        String line = timestamp + " [" + level + "/" + safeCategory + "] " + safeMessage;

        synchronized (ENTRIES) {
            if (ENTRIES.size() >= MAX_ENTRIES) {
                ENTRIES.removeFirst();
            }
            ENTRIES.addLast(line);
        }

        if ("E".equals(level)) {
            Log.e(TAG, "[" + safeCategory + "] " + safeMessage);
        } else if ("W".equals(level)) {
            Log.w(TAG, "[" + safeCategory + "] " + safeMessage);
        } else {
            Log.i(TAG, "[" + safeCategory + "] " + safeMessage);
        }
    }

    /**
     * 对任意文本进行脱敏处理，移除令牌、Authorization、URL 查询凭证与 ZeroTier 私钥片段。
     */
    public static String sanitize(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = input;
        out = BEARER_PATTERN.matcher(out).replaceAll("$1[REDACTED]");
        out = AUTH_HEADER_PATTERN.matcher(out).replaceAll("$1[REDACTED]");
        out = QUERY_SECRET_PATTERN.matcher(out).replaceAll("$1[REDACTED]");
        out = KV_SECRET_PATTERN.matcher(out).replaceAll("$1[REDACTED]");
        out = ZT_SECRET_ID_PATTERN.matcher(out).replaceAll("[REDACTED_ZT_SECRET]");
        return out;
    }

    /**
     * 对 URL 脱敏：隐藏 userInfo 与 query 参数值，避免泄露 token。
     */
    public static String sanitizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String out = trimmed.replaceAll("://[^/@\\s]+@", "://[REDACTED]@");
        int q = out.indexOf('?');
        if (q >= 0) {
            out = out.substring(0, q) + "?[QUERY_REDACTED]";
        }
        return sanitize(out);
    }

    public static List<String> getEntries() {
        synchronized (ENTRIES) {
            return new ArrayList<>(ENTRIES);
        }
    }

    public static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }

    /**
     * 将脱敏诊断报告导出到应用外部专属目录（无需 DocumentsUI / 存储权限，便于 adb pull）。
     */
    public static File exportReport(Context context, String summarySection) throws IOException {
        File baseDir = context.getExternalFilesDir("diagnostics");
        if (baseDir == null) {
            baseDir = new File(context.getFilesDir(), "diagnostics");
        }
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw new IOException("无法创建诊断导出目录: " + baseDir.getAbsolutePath());
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File outFile = new File(baseDir, "zerotier-portal-diag-" + stamp + ".txt");

        StringBuilder sb = new StringBuilder();
        sb.append("=== ZeroTier PS Portal 诊断报告（已脱敏）===\n");
        sb.append("Export Time: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date())).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(", Android ").append(Build.VERSION.RELEASE).append(")\n");
        sb.append("ABIs: ").append(String.join(", ", Build.SUPPORTED_ABIS)).append('\n');
        sb.append('\n');
        if (summarySection != null && !summarySection.isEmpty()) {
            sb.append(sanitize(summarySection)).append("\n\n");
        }
        sb.append("--- Runtime Diagnostic Events ---\n");
        for (String entry : getEntries()) {
            sb.append(sanitize(entry)).append('\n');
        }

        try (OutputStreamWriter writer = new OutputStreamWriter(
                new FileOutputStream(outFile), StandardCharsets.UTF_8)) {
            writer.write(sb.toString());
            writer.flush();
        }
        info("DIAG", "Exported sanitized diagnostic report: " + outFile.getName());
        return outFile;
    }
}
