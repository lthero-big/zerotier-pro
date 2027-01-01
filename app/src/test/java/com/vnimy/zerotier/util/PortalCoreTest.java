package com.vnimy.zerotier.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Planet 二进制结构校验与脱敏日志单元测试（不含任何个人隐私信息）。
 */
public class PortalCoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private byte[] buildSyntheticValidPlanet() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x01); // TYPE_PLANET
        ByteBuffer hdr = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
        hdr.putLong(149604618L); // World ID
        hdr.putLong(1700000000000L); // Timestamp
        out.write(hdr.array(), 0, 16);
        out.write(new byte[64], 0, 64); // Public key
        out.write(new byte[96], 0, 96); // Signature
        out.write(1); // numRoots = 1
        // Root 1 Identity: 5B addr + 1B type(0) + 64B pub + 1B hasPrivate(0)
        out.write(new byte[]{0x11, 0x22, 0x33, 0x44, 0x55}, 0, 5);
        out.write(0);
        out.write(new byte[64], 0, 64);
        out.write(0);
        // 1 IPv4 endpoint: type=4 + 4B IP + 2B port
        out.write(1);
        out.write(4);
        out.write(new byte[]{(byte) 203, 0, 113, 10}, 0, 4);
        out.write(new byte[]{0x27, 0x09}, 0, 2); // port 9993
        return out.toByteArray();
    }

    @Test
    public void validateUrl_acceptsHttpsAndHttp_rejectsOthers() {
        assertNull(PlanetSyncer.validateUrl("https://ztnet.example.com/api/planet"));
        assertNull(PlanetSyncer.validateUrl("http://192.0.2.10:3000/planet"));
        assertEquals("https://ztnet.example.com/planet", PlanetSyncer.normalizeUrl("ztnet.example.com/planet"));
        assertNotNull(PlanetSyncer.validateUrl(""));
        assertNotNull(PlanetSyncer.validateUrl("file:///etc/passwd"));
        assertNotNull(PlanetSyncer.validateUrl("ftp://example.com/planet"));
    }

    @Test
    public void validatePlanetFile_acceptsValidStructure_rejectsCorruptAndHtml() throws Exception {
        File validFile = tempFolder.newFile("valid.planet");
        try (FileOutputStream fos = new FileOutputStream(validFile)) {
            fos.write(buildSyntheticValidPlanet());
        }
        assertNull(PlanetSyncer.validatePlanetFile(validFile));
        PlanetSyncer.PlanetInfo info = PlanetSyncer.inspectPlanetFile(validFile);
        assertNotNull(info);
        assertEquals(149604618L, info.worldId);
        assertEquals(1, info.rootCount);
        assertEquals(1, info.endpointCount);

        File htmlFile = tempFolder.newFile("error.html");
        try (FileOutputStream fos = new FileOutputStream(htmlFile)) {
            fos.write("<html><body>404 Not Found</body></html>".getBytes());
        }
        assertNotNull(PlanetSyncer.validatePlanetFile(htmlFile));

        File truncated = tempFolder.newFile("trunc.planet");
        byte[] validBytes = buildSyntheticValidPlanet();
        try (FileOutputStream fos = new FileOutputStream(truncated)) {
            fos.write(validBytes, 0, 200); // header ok, root truncated
        }
        assertNotNull(PlanetSyncer.validatePlanetFile(truncated));
    }

    @Test
    public void diagnosticLogger_redactsSecretsTokensAndPrivateIdentities() {
        String raw = "Authorization: Bearer super_secret_token_123 "
                + "url=https://ztnet.example.com/planet?token=abc999&foo=1 "
                + "secret=my_priv_val "
                + "0123456789:0:" + "a".repeat(128) + ":" + "b".repeat(64);
        String sanitized = DiagnosticLogger.sanitize(raw);
        assertFalse(sanitized.contains("super_secret_token_123"));
        assertFalse(sanitized.contains("abc999"));
        assertFalse(sanitized.contains("my_priv_val"));
        assertFalse(sanitized.contains("b".repeat(32)));
        assertTrue(sanitized.contains("[REDACTED]"));
        assertTrue(sanitized.contains("[REDACTED_ZT_SECRET]"));

        String safeUrl = DiagnosticLogger.sanitizeUrl("https://user:pass@ztnet.example.com/api/planet?token=xyz");
        assertFalse(safeUrl.contains("pass"));
        assertFalse(safeUrl.contains("xyz"));
        assertTrue(safeUrl.contains("ztnet.example.com/api/planet"));
    }
}
