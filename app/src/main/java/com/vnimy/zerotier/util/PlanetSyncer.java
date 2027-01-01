package com.vnimy.zerotier.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Planet 文件下载、结构校验与原子落盘。
 *
 * <p>严格对照 ZeroTierOne {@code node/World.hpp} 序列化格式进行校验，
 * 下载或校验失败时绝不覆盖已有有效 {@code planet.custom}。</p>
 *
 * Modified for PS Portal edition (2027-01-01).
 */
public final class PlanetSyncer {

    /** 下载连接超时 */
    public static final int CONNECT_TIMEOUT_MS = 6000;

    /** 下载读取超时 */
    public static final int READ_TIMEOUT_MS = 10000;

    /** 单次同步的最大尝试次数（含首次） */
    public static final int MAX_ATTEMPTS = 2;

    /** 总时间预算（后台线程执行，不阻塞主线程） */
    public static final int TOTAL_BUDGET_MS = 15000;

    /**
     * World 序列化固定头长度（World.hpp serialize）：
     * 1 byte type + 8 bytes id + 8 bytes timestamp + 64 bytes public key
     * + 96 bytes signature + 1 byte root count = 178 bytes
     */
    public static final int MIN_PLANET_SIZE = 178;

    /** planet 文件长度上限，防止异常源写满存储 */
    public static final int MAX_PLANET_SIZE = 64 * 1024;

    /** World 类型：0x01 = TYPE_PLANET */
    public static final int PLANET_TYPE = 0x01;

    /** World.hpp: ZT_WORLD_MAX_ROOTS = 4 */
    public static final int MAX_ROOTS = 4;

    /** World.hpp: ZT_WORLD_MAX_STABLE_ENDPOINTS_PER_ROOT = 32 */
    public static final int MAX_ENDPOINTS_PER_ROOT = 32;

    private static final int MAX_REDIRECTS = 3;

    private PlanetSyncer() {
    }

    /**
     * 解析后的 Planet 元数据摘要
     */
    public static final class PlanetInfo {
        public final long worldId;
        public final long timestamp;
        public final int rootCount;
        public final int endpointCount;
        public final long fileSize;
        public final String sha256;

        public PlanetInfo(long worldId, long timestamp, int rootCount,
                          int endpointCount, long fileSize, String sha256) {
            this.worldId = worldId;
            this.timestamp = timestamp;
            this.rootCount = rootCount;
            this.endpointCount = endpointCount;
            this.fileSize = fileSize;
            this.sha256 = sha256;
        }
    }

    /**
     * 同步结果
     */
    public static final class Result {

        public final boolean success;
        public final boolean updated;
        public final String message;
        public final String sha256;
        public final long size;
        public final PlanetInfo info;

        private Result(boolean success, boolean updated, String message,
                       String sha256, long size, PlanetInfo info) {
            this.success = success;
            this.updated = updated;
            this.message = message;
            this.sha256 = sha256;
            this.size = size;
            this.info = info;
        }

        static Result ok(boolean updated, String sha256, long size, PlanetInfo info) {
            return new Result(true, updated, "ok", sha256, size, info);
        }

        static Result fail(String message) {
            return new Result(false, false, message, null, 0, null);
        }

        @Override
        public String toString() {
            return "Result{success=" + this.success + ", updated=" + this.updated
                    + ", message=" + this.message + ", size=" + this.size + "}";
        }
    }

    /**
     * 规范化用户输入的 URL：缺少协议头时默认补全 https://（也允许显式 http://）。
     */
    public static String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.indexOf("://") < 0) {
            trimmed = "https://" + trimmed;
        }
        return trimmed;
    }

    /**
     * 校验 URL 格式是否合法（仅允许 http / https 且必须有主机名）。
     */
    public static String validateUrl(String url) {
        String normalized = normalizeUrl(url);
        if (normalized.isEmpty()) {
            return "URL 不能为空";
        }
        try {
            URL parsed = new URL(normalized);
            String protocol = parsed.getProtocol();
            if (!"https".equalsIgnoreCase(protocol) && !"http".equalsIgnoreCase(protocol)) {
                return "仅支持 HTTPS 或 HTTP 地址";
            }
            if (parsed.getHost() == null || parsed.getHost().trim().isEmpty()) {
                return "URL 缺少有效主机名";
            }
            return null;
        } catch (Exception e) {
            return "URL 格式无效: " + e.getMessage();
        }
    }

    /**
     * 下载 planet 到 dest，校验通过后再备份旧文件并原子替换。
     * 任何失败都不会破坏已有 dest 或节点身份文件。
     */
    public static Result downloadAndInstall(File dest, File temp, File backup,
                                            String url, String token, String expectSha256) {
        String urlError = validateUrl(url);
        if (urlError != null) {
            return Result.fail(urlError);
        }
        String normalized = normalizeUrl(url);
        deleteQuietly(temp);

        String lastError = "未知错误";
        long deadline = System.currentTimeMillis() + TOTAL_BUDGET_MS;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining < 1000) {
                lastError = "总时间预算 " + TOTAL_BUDGET_MS + "ms 已用尽";
                break;
            }
            try {
                long size = download(normalized, token, temp, remaining);
                String sha256 = sha256Hex(temp);
                if (!matchesExpectedSha256(sha256, expectSha256)) {
                    deleteQuietly(temp);
                    return Result.fail("SHA-256 校验不匹配（实际: " + sha256 + "）");
                }
                String invalid = validatePlanetFile(temp);
                if (invalid != null) {
                    deleteQuietly(temp);
                    return Result.fail("Planet 文件校验失败: " + invalid);
                }
                PlanetInfo info = inspectPlanetFile(temp);
                // 保留上一份可用 planet
                if (dest.exists()) {
                    deleteQuietly(backup);
                    copyFile(dest, backup);
                }
                if (!moveFile(temp, dest)) {
                    deleteQuietly(temp);
                    return Result.fail("无法写入 planet 文件");
                }
                return Result.ok(true, sha256, size, info);
            } catch (IOException e) {
                lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                deleteQuietly(temp);
            }
        }
        return Result.fail("下载失败（已尝试 " + MAX_ATTEMPTS + " 次）: " + lastError);
    }

    /**
     * 校验 planet 文件，返回 null 表示合法，否则返回具体原因。
     * 按 ZeroTierOne World::deserialize 规则严格检查头字段与根节点结构，防止 HTML/文本/截断文件被接受。
     */
    public static String validatePlanetFile(File file) {
        if (file == null || !file.isFile()) {
            return "planet 文件不存在";
        }
        long length = file.length();
        if (length < MIN_PLANET_SIZE) {
            return "文件过短（" + length + " 字节，至少需要 " + MIN_PLANET_SIZE + " 字节）";
        }
        if (length > MAX_PLANET_SIZE) {
            return "文件过大（" + length + " 字节，上限 " + MAX_PLANET_SIZE + " 字节）";
        }
        byte[] data;
        try {
            data = readAllBytes(file);
        } catch (IOException e) {
            return "无法读取文件: " + e.getMessage();
        }
        ParseOutcome outcome = parsePlanetBytes(data);
        return outcome.error;
    }

    /**
     * 解析合法 Planet 文件的元数据，用于 UI 与诊断展示。
     */
    public static PlanetInfo inspectPlanetFile(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try {
            byte[] data = readAllBytes(file);
            ParseOutcome outcome = parsePlanetBytes(data);
            if (outcome.error != null) {
                return null;
            }
            String sha256 = sha256Hex(file);
            return new PlanetInfo(outcome.worldId, outcome.timestamp,
                    outcome.rootCount, outcome.endpointCount, file.length(), sha256);
        } catch (IOException e) {
            return null;
        }
    }

    private static final class ParseOutcome {
        String error;
        long worldId;
        long timestamp;
        int rootCount;
        int endpointCount;
    }

    /**
     * 按 ZeroTierOne node/World.hpp + Identity.hpp + InetAddress.hpp 的二进制格式解析校验。
     */
    private static ParseOutcome parsePlanetBytes(byte[] data) {
        ParseOutcome out = new ParseOutcome();
        if (data == null || data.length < MIN_PLANET_SIZE) {
            out.error = "文件长度不足";
            return out;
        }
        int p = 0;
        int type = data[p++] & 0xff;
        if (type != PLANET_TYPE) {
            out.error = String.format(Locale.US, "文件头类型不是 Planet (0x%02x，期望 0x01)", type);
            return out;
        }
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        out.worldId = bb.getLong(p);
        p += 8;
        out.timestamp = bb.getLong(p);
        p += 8;
        // 跳过 64 字节公钥 + 96 字节签名
        p += 64 + 96;
        int numRoots = data[p++] & 0xff;
        if (numRoots < 1 || numRoots > MAX_ROOTS) {
            out.error = "根节点数量异常: " + numRoots + "（合法范围 1~" + MAX_ROOTS + "）";
            return out;
        }
        out.rootCount = numRoots;
        int totalEndpoints = 0;

        for (int k = 0; k < numRoots; k++) {
            // Identity::deserialize: 5 bytes address + 1 byte idType (0x00) + 64 bytes public key + 1 byte hasPrivate (must be 0 in World)
            if (p + 5 + 1 + 64 + 1 > data.length) {
                out.error = "第 " + (k + 1) + " 个根节点身份数据被截断";
                return out;
            }
            p += 5; // 40-bit ZT address
            int idType = data[p++] & 0xff;
            if (idType != 0) {
                out.error = "第 " + (k + 1) + " 个根节点身份类型不支持: " + idType;
                return out;
            }
            p += 64; // ECC public key
            int hasPrivate = data[p++] & 0xff;
            if (hasPrivate != 0) {
                out.error = "Planet 根节点不应包含私钥字段";
                return out;
            }
            if (p >= data.length) {
                out.error = "第 " + (k + 1) + " 个根节点缺少端点数量字段";
                return out;
            }
            int numEndpoints = data[p++] & 0xff;
            if (numEndpoints > MAX_ENDPOINTS_PER_ROOT) {
                out.error = "根节点端点数量超限: " + numEndpoints;
                return out;
            }
            for (int e = 0; e < numEndpoints; e++) {
                // InetAddress::deserialize: 1 byte addrType (0=none, 4=IPv4: 4+2, 6=IPv6: 16+2)
                if (p >= data.length) {
                    out.error = "根节点端点数据被截断";
                    return out;
                }
                int addrType = data[p++] & 0xff;
                if (addrType == 4) {
                    if (p + 6 > data.length) {
                        out.error = "IPv4 端点数据被截断";
                        return out;
                    }
                    p += 6;
                } else if (addrType == 6) {
                    if (p + 18 > data.length) {
                        out.error = "IPv6 端点数据被截断";
                        return out;
                    }
                    p += 18;
                } else if (addrType == 0) {
                    // null address
                } else {
                    out.error = "未知端点地址类型: " + addrType;
                    return out;
                }
                totalEndpoints++;
            }
        }
        if (totalEndpoints == 0) {
            out.error = "Planet 未包含任何有效根服务器端点";
            return out;
        }
        out.endpointCount = totalEndpoints;
        return out;
    }

    private static byte[] readAllBytes(File file) throws IOException {
        long len = file.length();
        byte[] buf = new byte[(int) len];
        try (InputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < buf.length) {
                int read = in.read(buf, offset, buf.length - offset);
                if (read < 0) {
                    break;
                }
                offset += read;
            }
            if (offset != buf.length) {
                throw new IOException("读取文件长度不一致");
            }
        }
        return buf;
    }

    /**
     * 计算文件 sha256（小写十六进制）
     */
    public static String sha256Hex(File file) {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) > 0) {
                digest.update(buf, 0, read);
            }
            return toHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static boolean matchesExpectedSha256(String actual, String expect) {
        if (expect == null) {
            return true;
        }
        String normalized = expect.trim().toLowerCase(Locale.US)
                .replace(":", "").replace(" ", "");
        if (normalized.isEmpty()) {
            return true;
        }
        return normalized.equals(actual);
    }

    private static long download(String url, String token, File target, long budgetMs)
            throws IOException {
        int connectTimeout = (int) Math.min(CONNECT_TIMEOUT_MS, Math.max(1000, budgetMs));
        int readTimeout = (int) Math.min(READ_TIMEOUT_MS, Math.max(1000, budgetMs));
        URL current = new URL(url);
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/octet-stream,*/*");
            connection.setRequestProperty("User-Agent", "ZeroTier-Portal/2.1");
            if (token != null && !token.trim().isEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer " + token.trim());
            }
            try {
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isEmpty()) {
                        throw new IOException("重定向缺少 Location 头");
                    }
                    URL nextUrl = new URL(current, location);
                    String nextProto = nextUrl.getProtocol();
                    if (!"https".equalsIgnoreCase(nextProto) && !"http".equalsIgnoreCase(nextProto)) {
                        throw new IOException("拒绝重定向至非 HTTP/HTTPS 协议: " + nextProto);
                    }
                    current = nextUrl;
                    continue;
                }
                if (code != 200) {
                    throw new IOException("HTTP " + code);
                }
                return copyLimited(connection.getInputStream(), target);
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    private static long copyLimited(InputStream in, File target) throws IOException {
        long total = 0;
        byte[] buf = new byte[8192];
        try (OutputStream out = new FileOutputStream(target)) {
            int read;
            while ((read = in.read(buf)) > 0) {
                total += read;
                if (total > MAX_PLANET_SIZE) {
                    throw new IOException("响应超过 " + MAX_PLANET_SIZE + " 字节");
                }
                out.write(buf, 0, read);
            }
            out.flush();
        } finally {
            closeQuietly(in);
        }
        return total;
    }

    private static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    private static boolean copyFile(File from, File to) {
        try (InputStream in = new FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) > 0) {
                out.write(buf, 0, read);
            }
            out.flush();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean moveFile(File from, File to) {
        deleteQuietly(to);
        if (from.renameTo(to)) {
            return true;
        }
        if (!copyFile(from, to)) {
            return false;
        }
        deleteQuietly(from);
        return true;
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
        }
    }
}
