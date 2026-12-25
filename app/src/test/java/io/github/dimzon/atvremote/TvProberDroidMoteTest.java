/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

import io.github.dimzon.atvremote.core.DroidMoteClient;
import io.github.dimzon.atvremote.core.IdentityStore;

public class TvProberDroidMoteTest {
    /**
     * DroidMote Server отвечает то «afr password ok157», то обфусцированным
     * «43'u%4&&":'1u:>157» (чередуется на .21). Проба должна принимать оба
     * варианта и слать пароль строго с LF (не CRLF).
     */
    @Test
    public void acceptsObfuscatedPasswordOkAndUsesLf() throws Exception {
        final AtomicReference<String> request = new AtomicReference<>();
        final ServerSocket server = new ServerSocket(DroidMoteClient.PORT, 5,
                InetAddress.getLoopbackAddress());
        Thread responder = new Thread(() -> {
            try (Socket s = server.accept()) {
                InputStream in = s.getInputStream();
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                int c;
                while ((c = in.read()) >= 0) {
                    buf.write(c);
                    if (c == '\n') {
                        break;
                    }
                }
                request.set(buf.toString(StandardCharsets.US_ASCII.name()));
                s.getOutputStream().write(
                        "43'u%4&&\":'1u:>157\n".getBytes(StandardCharsets.US_ASCII));
                s.getOutputStream().flush();
            } catch (Exception ignored) {
                // тест упадёт по пустому request/результату
            }
        }, "droidmote-probe-mock");
        responder.setDaemon(true);
        responder.start();
        try {
            List<TvProber.Result> results = TvProber.probeAll("127.0.0.1",
                    DroidMoteClient.PORT, IdentityStore.generate("Test"), "Test", message -> { });
            assertEquals("должна найтись ровно одна строка DroidMote: " + results.size(),
                    1, results.size());
            assertEquals("droidmote", results.get(0).protocol);
            assertTrue("обфусцированный password ok = paired", results.get(0).paired);
            assertEquals("passwg:password\n", request.get());
        } finally {
            server.close();
            responder.join(2000);
        }
    }
}
