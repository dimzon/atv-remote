/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.protobuf.ByteString;
import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.WireFormat;
import java.io.ByteArrayOutputStream;
import org.junit.Test;

/**
 * Наш мини-кодек сверяется с эталонной protobuf-библиотекой (testImplementation) —
 * обе реализации должны прочитать и записать один и тот же wire format.
 */
public class ProtoTest {
    @Test
    public void ourVarintsAreReadableByProtobufLibrary() throws Exception {
        Proto.Writer w = new Proto.Writer()
                .varint(1, 22)          // key_code
                .varint(2, 3);          // direction SHORT
        CodedInputStream in = CodedInputStream.newInstance(w.toByteArray());
        assertEquals(((1 << 3) | WireFormat.WIRETYPE_VARINT), in.readTag());
        assertEquals(22, in.readInt64());
        assertEquals(((2 << 3) | WireFormat.WIRETYPE_VARINT), in.readTag());
        assertEquals(3, in.readInt64());
        assertEquals(0, in.readTag());
    }

    @Test
    public void ourReaderParsesLibraryOutput() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CodedOutputStream out = CodedOutputStream.newInstance(bytes);
        out.writeInt64(1, 126);
        out.writeBytes(2, ByteString.copyFromUtf8("ATV Remote"));
        out.flush();
        Proto.Reader in = new Proto.Reader(bytes.toByteArray());
        assertEquals(1, in.nextField());
        assertEquals(126, in.readVarint());
        assertEquals(2, in.nextField());
        assertEquals("ATV Remote", in.readText());
        assertTrue(!in.hasNext());
    }

    @Test
    public void keyMessageMatchesCanonicalEncoding() throws Exception {
        // RemoteMessage.field 10 = key message {key_code f1, direction f2}.
        Proto.Writer ours = new Proto.Writer().message(10,
                new Proto.Writer().varint(1, 22).varint(2, 3));
        ByteArrayOutputStream canonical = new ByteArrayOutputStream();
        CodedOutputStream out = CodedOutputStream.newInstance(canonical);
        out.writeBytes(10, ByteString.copyFrom(new Proto.Writer()
                .varint(1, 22).varint(2, 3).toByteArray()));
        out.flush();
        assertArrayEquals(canonical.toByteArray(), ours.toByteArray());
    }
}
