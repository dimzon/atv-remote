/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Кадры pairing-протокола поверх TLS: [version=1][type:u8][payload:u32 BE] + payload.
 * type 0 = SPAKE2_MSG, 1 = PEER_INFO. Payload ограничен 2*8192 байтами, как в AOSP.
 */
final class PairingFrames {
    static final int TYPE_SPAKE2_MSG = 0;
    static final int TYPE_PEER_INFO = 1;
    static final int PEER_INFO_SIZE = 8192;
    static final int MAX_PAYLOAD = PEER_INFO_SIZE * 2;

    private PairingFrames() {
    }

    static void writeFrame(OutputStream out, int type, byte[] payload) throws IOException {
        byte[] header = new byte[6];
        header[0] = 1;
        header[1] = (byte) type;
        int len = payload.length;
        header[2] = (byte) (len >>> 24);
        header[3] = (byte) (len >>> 16);
        header[4] = (byte) (len >>> 8);
        header[5] = (byte) len;
        out.write(header);
        out.write(payload);
        out.flush();
    }

    static Frame readFrame(DataInputStream in) throws IOException {
        byte[] header = new byte[6];
        readFully(in, header);
        if (header[0] != 1) {
            throw new IOException("pairing frame: bad version " + (header[0] & 0xFF));
        }
        int type = header[1] & 0xFF;
        int len = ((header[2] & 0xFF) << 24) | ((header[3] & 0xFF) << 16)
                | ((header[4] & 0xFF) << 8) | (header[5] & 0xFF);
        if (len <= 0 || len > MAX_PAYLOAD) {
            throw new IOException("pairing frame: bad payload " + len);
        }
        byte[] payload = new byte[len];
        readFully(in, payload);
        return new Frame(type, payload);
    }

    private static void readFully(DataInputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int r = in.read(buf, off, buf.length - off);
            if (r < 0) {
                throw new IOException("pairing frame: EOF");
            }
            off += r;
        }
    }

    static final class Frame {
        final int type;
        final byte[] payload;

        Frame(int type, byte[] payload) {
            this.type = type;
            this.payload = payload;
        }
    }
}
