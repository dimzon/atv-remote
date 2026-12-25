/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class IrRemoteArchiveTest {

    @Test
    public void roundTripPreservesRemoteLayoutAndPool() throws Exception {
        Map<String, IrSignal> buttons = new LinkedHashMap<>();
        buttons.put("power", new IrSignal(38000, 0, new byte[]{2, 0, 3, 0, 4, 0, 5, 0}));
        buttons.put("ok", new IrSignal(40000, 1, new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
        buttons.put("vol_up", new IrSignal(36000, 0, new byte[]{0x0a, 0, 0x0b, 0}));
        IrRemote remote = new IrRemote("some-uid", "Мой пульт", "Acme", "X1", "TV",
                buttons, "TV-01", 777);

        IrLayout layout = new IrLayout();
        IrLayout.Row row = new IrLayout.Row();
        row.cells.add(new IrLayout.Cell("power", 6));
        row.cells.add(new IrLayout.Cell(null, 6));
        layout.rows().add(row);
        row = new IrLayout.Row();
        row.cells.add(new IrLayout.Cell("ok", 4));
        row.cells.add(new IrLayout.Cell("vol_up", 8));
        layout.rows().add(row);

        List<IrPoolSignal> pool = new ArrayList<>();
        pool.add(new IrPoolSignal(new IrSignal(36000, 0,
                new byte[]{0x11, 0, 0x22, 0}), "ch_up,ch_down"));
        pool.add(new IrPoolSignal(new IrSignal(40000, 1,
                new byte[]{9, 8, 7, 6}), null));

        byte[] archive = IrRemoteArchiveCodec.writeArchive(remote, layout, pool);
        IrRemoteArchiveCodec.ParsedArchive parsed = IrRemoteArchiveCodec.readArchive(
                new ByteArrayInputStream(archive));

        assertEquals("Мой пульт", parsed.name);
        assertEquals("Acme", parsed.brand);
        assertEquals("X1", parsed.model);
        assertEquals("TV", parsed.deviceType);
        assertEquals("TV-01", parsed.templateId);
        assertEquals(777, parsed.catalogRemoteId);
        assertEquals(3, parsed.buttons.size());
        assertArrayEquals(new byte[]{2, 0, 3, 0, 4, 0, 5, 0},
                parsed.buttons.get("power").rawPattern());
        assertEquals(40000, parsed.buttons.get("ok").freq);
        assertEquals(1, parsed.buttons.get("ok").wide);

        assertNotNull(parsed.layout);
        assertEquals(2, parsed.layout.rows().size());
        assertEquals("power", parsed.layout.rows().get(0).cells.get(0).key);
        assertEquals(6, parsed.layout.rows().get(0).cells.get(0).span);
        assertNull(parsed.layout.rows().get(0).cells.get(1).key);
        assertEquals(6, parsed.layout.rows().get(0).cells.get(1).span);
        assertEquals("ok", parsed.layout.rows().get(1).cells.get(0).key);
        assertEquals(4, parsed.layout.rows().get(1).cells.get(0).span);

        assertEquals(2, parsed.pool.size());
        assertEquals("ch_up,ch_down", parsed.pool.get(0).hint);
        assertArrayEquals(new byte[]{0x11, 0, 0x22, 0},
                parsed.pool.get(0).signal.rawPattern());
        assertNull(parsed.pool.get(1).hint);
        assertArrayEquals(new byte[]{9, 8, 7, 6},
                parsed.pool.get(1).signal.rawPattern());
    }

    @Test
    public void roundTripWithoutLayoutOrPoolUsesNulls() throws Exception {
        Map<String, IrSignal> buttons = new LinkedHashMap<>();
        buttons.put("power", new IrSignal(38000, 0, new byte[]{1, 0, 2, 0}));
        IrRemote remote = new IrRemote("uid", "Fresh", "Brand", "Model", "TV",
                buttons, null, 0);
        byte[] archive = IrRemoteArchiveCodec.writeArchive(remote, null, null);
        IrRemoteArchiveCodec.ParsedArchive parsed = IrRemoteArchiveCodec.readArchive(
                new ByteArrayInputStream(archive));
        assertNull(parsed.layout);
        assertTrue(parsed.pool.isEmpty());
        assertNull(parsed.templateId);
        assertEquals(1, parsed.buttons.size());
    }

    @Test
    public void readsFrozenV1SimpleFixture() throws Exception {
        IrRemoteArchiveCodec.ParsedArchive parsed = readResource("/ir-archive/v1-simple.pstr");
        assertEquals("Fixture Simple", parsed.name);
        assertEquals("Acme", parsed.brand);
        assertEquals("A1", parsed.model);
        assertEquals("TV", parsed.deviceType);
        assertEquals("TV-01", parsed.templateId);
        assertEquals(123, parsed.catalogRemoteId);
        assertEquals(2, parsed.buttons.size());
        assertArrayEquals(new byte[]{2, 0, 3, 0, 4, 0, 5, 0},
                parsed.buttons.get("power").rawPattern());
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8},
                parsed.buttons.get("ok").rawPattern());
        assertNull(parsed.layout);
        assertTrue(parsed.pool.isEmpty());
    }

    @Test
    public void readsFrozenV1EditedFixture() throws Exception {
        IrRemoteArchiveCodec.ParsedArchive parsed = readResource("/ir-archive/v1-edited.pstr");
        assertEquals("Fixture Edited", parsed.name);
        assertEquals("TV-03", parsed.templateId);
        assertEquals(456, parsed.catalogRemoteId);
        assertEquals(5, parsed.buttons.size());
        assertEquals(2, parsed.layout.rows().size());
        assertEquals("power", parsed.layout.rows().get(0).cells.get(0).key);
        assertEquals(4, parsed.layout.rows().get(0).cells.get(0).span);
        assertNull(parsed.layout.rows().get(0).cells.get(1).key);
        assertEquals(4, parsed.layout.rows().get(0).cells.get(1).span);
        assertEquals("mute", parsed.layout.rows().get(0).cells.get(2).key);
        assertEquals("ok", parsed.layout.rows().get(1).cells.get(1).key);
        assertEquals(1, parsed.pool.size());
        assertEquals("ch_up,ch_down", parsed.pool.get(0).hint);
        assertArrayEquals(new byte[]{0x0a, 0, 0x0b, 0, 0x0c, 0, 0x0d, 0},
                parsed.pool.get(0).signal.rawPattern());
    }

    @Test
    public void rejectsFutureSchemaVersion() throws Exception {
        String json = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":2.0,\"data\":{}}";
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.NEWER_VERSION, json);
    }

    @Test
    public void rejectsWrongFormat() throws Exception {
        String json = "{\"format\":\"other-app\",\"schemaVersion\":1.0,\"data\":{}}";
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.NOT_OURS, json);
    }

    @Test
    public void rejectsNonIntegerOrOldVersion() throws Exception {
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.5,\"data\":{}}");
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-remote\",\"schemaVersion\":0,\"data\":{}}");
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-remote\",\"data\":{}}");
    }

    @Test
    public void rejectsCorruptJson() throws Exception {
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT, "{not json");
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0}");
    }

    @Test
    public void zipWithoutManifestIsNotOurs() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.putNextEntry(new ZipEntry("other.txt"));
            zos.write("hello".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        try {
            IrRemoteArchiveCodec.readArchive(new ByteArrayInputStream(out.toByteArray()));
            fail("expected NOT_OURS");
        } catch (IrRemoteArchiveCodec.ArchiveException e) {
            assertEquals(IrRemoteArchiveCodec.ArchiveException.Reason.NOT_OURS, e.reason);
        }
    }

    @Test
    public void ignoresUnknownFieldsForForwardCompatibility() throws Exception {
        String json = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,"
                + "\"futureEnvelope\":123,\"data\":{\"name\":\"N\",\"patternEncoding\":\"hex-le\","
                + "\"futureField\":\"x\",\"buttons\":{\"power\":{\"f\":38000,\"w\":0,"
                + "\"p\":\"01000200\",\"extra\":true}}}}";
        IrRemoteArchiveCodec.ParsedArchive parsed =
                IrRemoteArchiveCodec.parseManifest(json);
        assertEquals("N", parsed.name);
        assertEquals("TV", parsed.deviceType);
        assertEquals(1, parsed.buttons.size());
    }

    @Test
    public void rejectsEmptyButtons() throws Exception {
        String json = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,"
                + "\"data\":{\"patternEncoding\":\"hex-le\",\"buttons\":{}}}";
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.EMPTY, json);
    }

    @Test
    public void rejectsInvalidSignalsAndEncoding() throws Exception {
        // bad hex
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                manifestWithOneButton(38000, 0, "zz"));
        // pattern length not divisible by 2 bytes for wide=0
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                manifestWithOneButton(38000, 0, "010203"));
        // wide=1 requires 4-byte units
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                manifestWithOneButton(38000, 1, "010203040506"));
        // bad wide flag
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                manifestWithOneButton(38000, 2, "01000200"));
        // zero/negative/out-of-range carrier
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                manifestWithOneButton(0, 0, "01000200"));
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT,
                manifestWithOneButton(9_000_000, 0, "01000200"));
        // wrong pattern encoding tag
        String wrongEncoding = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,"
                + "\"data\":{\"patternEncoding\":\"base64\",\"buttons\":{"
                + "\"power\":{\"f\":38000,\"w\":0,\"p\":\"01000200\"}}}}";
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.CORRUPT, wrongEncoding);
    }

    @Test
    public void enforcesButtonLimit() throws Exception {
        StringBuilder buttons = new StringBuilder();
        for (int i = 0; i < IrRemoteArchiveCodec.MAX_BUTTONS + 1; i++) {
            if (i > 0) {
                buttons.append(',');
            }
            buttons.append("\"k").append(i).append("\":{\"f\":38000,\"w\":0,\"p\":\"01000200\"}");
        }
        String json = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,"
                + "\"data\":{\"patternEncoding\":\"hex-le\",\"buttons\":{"
                + buttons + "}}}";
        assertReason(IrRemoteArchiveCodec.ArchiveException.Reason.LIMIT, json);
    }

    @Test
    public void enforcesArchiveSizeLimit() throws Exception {
        byte[] huge = new byte[(int) IrRemoteArchiveCodec.MAX_ARCHIVE_BYTES + 1];
        try {
            IrRemoteArchiveCodec.readArchive(new ByteArrayInputStream(huge));
            fail("expected TOO_BIG");
        } catch (IrRemoteArchiveCodec.ArchiveException e) {
            assertEquals(IrRemoteArchiveCodec.ArchiveException.Reason.TOO_BIG, e.reason);
        }
    }

    @Test
    public void dropsLayoutKeysUnknownToButtons() throws Exception {
        String json = "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,"
                + "\"data\":{\"patternEncoding\":\"hex-le\",\"buttons\":{"
                + "\"power\":{\"f\":38000,\"w\":0,\"p\":\"01000200\"}},"
                + "\"layout\":{\"rows\":[[{\"key\":\"ghost\",\"span\":6},"
                + "{\"key\":\"power\",\"span\":6}]]}}}";
        IrRemoteArchiveCodec.ParsedArchive parsed =
                IrRemoteArchiveCodec.parseManifest(json);
        assertNotNull(parsed.layout);
        assertNull(parsed.layout.rows().get(0).cells.get(0).key);
        assertEquals("power", parsed.layout.rows().get(0).cells.get(1).key);
    }

    private static String manifestWithOneButton(int freq, int wide, String pattern) {
        return "{\"format\":\"passatizhi-remote\",\"schemaVersion\":1.0,"
                + "\"data\":{\"patternEncoding\":\"hex-le\",\"buttons\":{"
                + "\"power\":{\"f\":" + freq + ",\"w\":" + wide
                + ",\"p\":\"" + pattern + "\"}}}}";
    }

    private static void assertReason(IrRemoteArchiveCodec.ArchiveException.Reason expected,
                                     String manifestJson) throws Exception {
        try {
            IrRemoteArchiveCodec.parseManifest(manifestJson);
            fail("expected " + expected);
        } catch (IrRemoteArchiveCodec.ArchiveException e) {
            assertEquals(expected, e.reason);
        }
    }

    private static IrRemoteArchiveCodec.ParsedArchive readResource(String path)
            throws IOException, IrRemoteArchiveCodec.ArchiveException {
        try (InputStream in = IrRemoteArchiveTest.class.getResourceAsStream(path)) {
            assertNotNull("missing test resource " + path, in);
            return IrRemoteArchiveCodec.readArchive(in);
        }
    }
}
