/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import org.junit.Test;

/** Регрессия: реальные кадры X3 (configure/ready/IME/батч) разбираются без исключений. */
public class RemoteTvV2CaptureTest {
    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    public void realFramesParse() throws Exception {
        RemoteTvV2 tv = new RemoteTvV2("127.0.0.1", 6466, "test",
                IdentityStore.generate("test-client"), message -> { }, new RemoteTV.Listener() {
                    @Override
                    public void onState(RemoteTV.State state, String detail) {
                    }

                    @Override
                    public void onIdentityChanged() {
                    }

                    @Override
                    public void onVoiceStarted() {
                    }

                    @Override
                    public void onVoiceStopped() {
                    }

                    @Override
                    public void onVoiceFailed(String reason) {
                    }
                });
        try {
            tv.handle(new Proto.Reader(hex(
                    "0a5008ff0412490a084d6f64656c2d58331202583318012201392a24636f6d2e676f6f676c652e616e64726f69642e74762e72656d6f74652e73657276696365320e372e30302e3939393233353439351801")));
            tv.handle(new Proto.Reader(hex("1200")));
            tv.handle(new Proto.Reader(hex(
                    "a201a3010a5f080110011806380040005234d181d18ed0b4d0b020d0bfd180d0b8d0bbd0b5d182d0b8d18220d182d0b5d0bad181d18220d18120d0bfd183d0bbd18cd182d0b062176465762e61747672656d6f74652e746573746669656c6468808084f8071240081b12001800200028013234d181d18ed0b4d0b020d0bfd180d0b8d0bbd0b5d182d0b8d18220d182d0b5d0bad181d18220d18120d0bfd183d0bbd18cd182d0b0")));
            tv.handle(new Proto.Reader(hex("aa010408011000")));
        } finally {
            tv.close();
        }
    }
}
