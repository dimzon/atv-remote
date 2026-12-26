/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import com.google.gson.JsonObject;
import io.github.dimzon.atvremote.ir.IrEmitterImport;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class IrEmitterArchiveTest {
    private static final String TUYA_JSON = "{\"v\":1,\"ip\":\"192.168.1.209\","
            + "\"port\":6668,\"version\":\"3.5\",\"devId\":\"dev-abc\","
            + "\"localKey\":\"0123456789abcdef\"}";

    @Test
    public void roundTripPreservesNameTypeAndSecrets() throws Exception {
        IrEmitterRecord record = new IrEmitterRecord(7L, "Гостиная", "tuya", TUYA_JSON);
        byte[] archive = IrEmitterArchiveCodec.writeArchive(record);
        IrEmitterArchiveCodec.ParsedEmitter parsed = IrEmitterArchiveCodec.readArchive(
                new ByteArrayInputStream(archive));

        assertEquals("Гостиная", parsed.name);
        assertEquals("tuya", parsed.type);
        JsonObject cfg = parsed.config;
        assertEquals("192.168.1.209", cfg.get("ip").getAsString());
        assertEquals(6668, cfg.get("port").getAsInt());
        assertEquals("3.5", cfg.get("version").getAsString());
        assertEquals("dev-abc", cfg.get("devId").getAsString());
        assertEquals("0123456789abcdef", cfg.get("localKey").getAsString());

        IrEmitterImport.Result result = IrEmitterImport.resolve(parsed.name, parsed.type,
                parsed.configJson(), Collections.<IrEmitterRecord>emptyList());
        assertFalse(result.isDuplicate());
        assertEquals("tuya", result.type);
        assertEquals("Гостиная", result.name);
        assertFalse(result.summary.contains("0123456789abcdef"));
        assertTrue(result.summary.contains("192.168.1.209:6668"));
        assertTrue(result.normalizedJson.contains("\"localKey\":\"0123456789abcdef\""));
    }

    @Test
    public void readsFrozenV1TuyaFixture() throws Exception {
        IrEmitterArchiveCodec.ParsedEmitter parsed =
                readResource("/ir-archive/v1-emitter-tuya.pstr");
        assertEquals("Fixture Tuya", parsed.name);
        assertEquals("tuya", parsed.type);
        assertEquals("192.168.1.209", parsed.config.get("ip").getAsString());
        assertEquals("bf00112233445566778899aabbccddee",
                parsed.config.get("devId").getAsString());
        assertEquals("0123456789abcdef", parsed.config.get("localKey").getAsString());

        IrEmitterImport.Result result = IrEmitterImport.resolve(parsed.name, parsed.type,
                parsed.configJson(), Collections.<IrEmitterRecord>emptyList());
        assertFalse(result.isDuplicate());
        assertEquals("Fixture Tuya", result.name);
    }

    @Test
    public void rejectsFutureSchemaVersion() throws Exception {
        String json = "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":2.0,\"data\":{}}";
        assertReason(IrArchiveException.Reason.NEWER_VERSION, json);
    }

    @Test
    public void rejectsRemoteFormatAsNotOurs() throws Exception {
        String json = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,\"data\":{}}";
        assertReason(IrArchiveException.Reason.NOT_OURS, json);
    }

    @Test
    public void rejectsMissingOrMalformedFields() throws Exception {
        assertReason(IrArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0}");
        assertReason(IrArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0,\"data\":{"
                        + "\"type\":\"tuya\"}}");
        assertReason(IrArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0,\"data\":{"
                        + "\"type\":\"tuya\",\"config\":\"{}\"}}");
        assertReason(IrArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0,\"data\":{"
                        + "\"type\":\"bad type\",\"config\":{}}}");
        assertReason(IrArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0,\"data\":{"
                        + "\"type\":\"\",\"config\":{}}}");
    }

    @Test
    public void rejectsTooLongNameAndHugeConfig() throws Exception {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < IrEmitterArchiveCodec.MAX_NAME_LEN + 1; i++) {
            name.append('x');
        }
        String json = "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0,\"data\":{"
                + "\"name\":\"" + name + "\",\"type\":\"tuya\",\"config\":{}}}";
        assertReason(IrArchiveException.Reason.LIMIT, json);

        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < IrEmitterArchiveCodec.MAX_CONFIG_CHARS + 10; i++) {
            pad.append('a');
        }
        String big = "{\"format\":\"passatizhi-emitter\",\"schemaVersion\":1.0,\"data\":{"
                + "\"name\":\"Big\",\"type\":\"tuya\",\"config\":{\"pad\":\"" + pad + "\"}}}";
        assertReason(IrArchiveException.Reason.LIMIT, big);
    }

    @Test
    public void enforcesArchiveSizeLimit() throws Exception {
        byte[] huge = new byte[(int) IrEmitterArchiveCodec.MAX_ARCHIVE_BYTES + 1];
        try {
            IrEmitterArchiveCodec.readArchive(new ByteArrayInputStream(huge));
            fail("expected TOO_BIG");
        } catch (IrArchiveException e) {
            assertEquals(IrArchiveException.Reason.TOO_BIG, e.reason);
        }
    }

    @Test
    public void unsupportedDriverTypeIsRejected() throws Exception {
        try {
            IrEmitterImport.resolve("Future", "broadlink", "{}",
                    Collections.<IrEmitterRecord>emptyList());
            fail("expected UNSUPPORTED_DRIVER");
        } catch (IrArchiveException e) {
            assertEquals(IrArchiveException.Reason.UNSUPPORTED_DRIVER, e.reason);
        }
    }

    @Test
    public void invalidOrIncompleteTuyaConfigIsRejected() throws Exception {
        try {
            IrEmitterImport.resolve("Bad", "tuya",
                    "{\"v\":1,\"ip\":\"10.0.0.1\",\"port\":6668,\"version\":\"3.5\","
                            + "\"devId\":\"d\",\"localKey\":\"short\"}",
                    Collections.<IrEmitterRecord>emptyList());
            fail("expected INVALID_CONFIG");
        } catch (IrArchiveException e) {
            assertEquals(IrArchiveException.Reason.INVALID_CONFIG, e.reason);
        }
        try {
            IrEmitterImport.resolve("Bad", "tuya", "not json",
                    Collections.<IrEmitterRecord>emptyList());
            fail("expected INVALID_CONFIG");
        } catch (IrArchiveException e) {
            assertEquals(IrArchiveException.Reason.INVALID_CONFIG, e.reason);
        }
    }

    @Test
    public void deduplicatesByDeviceIdentityOrNormalizedJson() throws Exception {
        IrEmitterRecord existing = new IrEmitterRecord(42L, "Гостиная", "tuya",
                "{\"devId\":\"dev-abc\",\"ip\":\"192.168.1.209\",\"localKey\":\"0123456789abcdef\","
                        + "\"port\":6668,\"version\":\"3.5\",\"v\":1,\"unknown\":\"ignored\"}");
        List<IrEmitterRecord> all = Arrays.asList(existing);

        // Different key order, missing defaults, extra unknown field -> same normalized JSON.
        String candidate = "{\"localKey\":\"0123456789abcdef\",\"devId\":\"dev-abc\","
                + "\"ip\":\"192.168.1.209\",\"futureField\":123}";
        IrEmitterImport.Result dup = IrEmitterImport.resolve("Новое имя", "tuya",
                candidate, all);
        assertTrue(dup.isDuplicate());
        assertEquals(42L, dup.duplicateUid);
        assertEquals("Гостиная", dup.duplicateName);

        // Same devId with a different IP is the same physical hub -> duplicate, no overwrite.
        String otherIp = TUYA_JSON.replace("192.168.1.209", "192.168.1.210");
        IrEmitterImport.Result sameDevOtherIp = IrEmitterImport.resolve("Other", "tuya",
                otherIp, all);
        assertTrue(sameDevOtherIp.isDuplicate());
        assertEquals(42L, sameDevOtherIp.duplicateUid);

        // Same devId with a different localKey is still the same device.
        String otherKey = TUYA_JSON.replace("0123456789abcdef", "fedcba9876543210");
        IrEmitterImport.Result sameDevOtherKey = IrEmitterImport.resolve("OtherKey", "tuya",
                otherKey, all);
        assertTrue(sameDevOtherKey.isDuplicate());

        // Different devId is a different emitter even if the rest looks similar.
        String otherDev = TUYA_JSON.replace("dev-abc", "dev-def");
        IrEmitterImport.Result distinctDev = IrEmitterImport.resolve("OtherDev", "tuya",
                otherDev, all);
        assertFalse(distinctDev.isDuplicate());
    }

    private static void assertReason(IrArchiveException.Reason expected, String manifestJson)
            throws Exception {
        try {
            IrEmitterArchiveCodec.parseManifest(manifestJson);
            fail("expected " + expected);
        } catch (IrArchiveException e) {
            assertEquals(expected, e.reason);
        }
    }

    private static IrEmitterArchiveCodec.ParsedEmitter readResource(String path)
            throws IOException, IrArchiveException {
        try (InputStream in = IrEmitterArchiveTest.class.getResourceAsStream(path)) {
            assertNotNull("missing test resource " + path, in);
            return IrEmitterArchiveCodec.readArchive(in);
        }
    }
}
