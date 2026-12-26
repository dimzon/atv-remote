/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.adbir;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.dimzon.atvremote.core.AdbLink;
import io.github.dimzon.atvremote.core.AdbStream;
import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.ProtocolLog;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/** Протокол сессии IR-телефона по ADB на фейковом AdbLink (без устройств). */
public class AdbIrPhoneSessionTest {
    private static final byte[] DEX = {1, 2, 3, 4, 5};

    private static final class FakeStream implements AdbStream {
        final StringBuilder out = new StringBuilder();
        final AtomicInteger ack = new AtomicInteger(0);
        final AtomicReference<String> lastLine = new AtomicReference<>();
        boolean closed;
        boolean respond = true;

        FakeStream(String greeting) {
            if (greeting != null) {
                append(greeting + "\n");
            }
        }

        void append(String s) {
            out.append(s);
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) == '\n') {
                    ack.incrementAndGet();
                }
            }
        }

        @Override
        public synchronized void writeLine(String line) {
            if (closed) {
                throw new RuntimeException("closed");
            }
            lastLine.set(line);
            if (!respond) {
                return;
            }
            if (line.startsWith("T")) {
                append("A\n");
            } else if (line.equals("P") || line.isEmpty()) {
                append("A\n");
            }
        }

        @Override public long ackCount() {
            return ack.get();
        }

        @Override public boolean awaitAck(long since, long timeoutMs) {
            return ack.get() > since;
        }

        @Override public synchronized String capturedOutput() {
            return out.toString();
        }

        @Override public boolean isClosed() {
            return closed;
        }

        @Override public void close() {
            closed = true;
        }
    }

    private static final class FakeLink implements AdbLink {
        final AtomicReference<FakeStream> streamRef = new AtomicReference<>();
        final AtomicInteger shellCalls = new AtomicInteger();
        final AtomicInteger openShellCalls = new AtomicInteger();
        boolean hasDex;
        String greeting = "R ir=1 api=33 model=Test";
        String helperPortOut = "45123\n";

        @Override public String shell(String command) {
            shellCalls.incrementAndGet();
            if (command.startsWith("wc -c <")) {
                return hasDex ? DEX.length + "\n" : "0\n";
            }
            if (command.startsWith("printf %s") && command.contains("base64 -d >")) {
                hasDex = true;
                return "";
            }
            if (command.startsWith("rm -f")) {
                return "";
            }
            if (command.startsWith("cat ") && command.contains("irphone.port")) {
                return helperPortOut;
            }
            return "";
        }

        @Override public AdbStream openShell(String service) {
            openShellCalls.incrementAndGet();
            this.service = service;
            return new FakeStream(null);
        }

        String service;

        @Override public AdbStream openStream(String service) {
            this.streamService = service;
            FakeStream s = new FakeStream(greeting);
            streamRef.set(s);
            return s;
        }

        String streamService;

        @Override public void close() {
        }
    }

    @Test
    public void probeDeploysHelperStartsItAndOpensLoopbackStream() throws Exception {
        FakeLink link = new FakeLink();
        AdbIrPhoneSession session = new AdbIrPhoneSession(
                "192.168.1.50", 5555, identity(), ProtocolLog.NOOP,
                DEX, (h, p, i, l) -> link);
        try {
            String err = session.probe();
            assertNull("probe must succeed: " + err, err);
            assertTrue("dex must be written", link.hasDex);
            assertEquals("tcp:45123", link.streamService);
            assertTrue("shell service must run helper",
                    link.service.startsWith("shell:CLASSPATH=/data/local/tmp/atv-irphone-1.dex"));
            assertTrue(link.service.contains("io.github.dimzon.atvremote.irphone.Main"));
        } finally {
            session.close();
        }
    }

    @Test
    public void transmitEncodesFreqAndPatternAndWaitsAck() throws Exception {
        FakeLink link = new FakeLink();
        AdbIrPhoneSession session = new AdbIrPhoneSession(
                "192.168.1.50", 5555, identity(), ProtocolLog.NOOP,
                DEX, (h, p, i, l) -> link);
        try {
            assertTrue(session.transmitBlocking(38000, new int[]{9000, 4500, 560, 560}));
            String line = link.streamRef.get().lastLine.get();
            assertNotNull(line);
            assertTrue(line.startsWith("T"));
            byte[] raw = decodeBase64(line.substring(1));
            ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
            assertEquals(38000, b.getInt());
            assertEquals(4, b.getInt());
            int[] expected = {9000, 4500, 560, 560};
            int[] actual = new int[4];
            for (int i = 0; i < 4; i++) {
                actual[i] = b.getInt();
            }
            assertArrayEquals(expected, actual);
        } finally {
            session.close();
        }
    }

    @Test
    public void sendAsyncReportsResult() throws Exception {
        FakeLink link = new FakeLink();
        AdbIrPhoneSession session = new AdbIrPhoneSession(
                "192.168.1.50", 5555, identity(), ProtocolLog.NOOP,
                DEX, (h, p, i, l) -> link);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        try {
            session.send(36000, new int[]{100, 200}, (ok, detail) -> {
                result.set(ok + ":" + detail);
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals("true:null", result.get());
        } finally {
            session.close();
        }
    }

    @Test
    public void helperWithoutIrEmitterFailsProbe() throws Exception {
        FakeLink link = new FakeLink();
        link.greeting = "R ir=0 api=33 model=NoIrPhone";
        AdbIrPhoneSession session = new AdbIrPhoneSession(
                "192.168.1.50", 5555, identity(), ProtocolLog.NOOP,
                DEX, (h, p, i, l) -> link);
        try {
            String err = session.probe();
            assertNotNull(err);
            assertTrue("mentions IR: " + err, err.contains("IR") || err.contains("ir=0"));
            assertFalse("no transmit after failed probe", link.streamRef.get().lastLine.get() != null
                    && link.streamRef.get().lastLine.get().startsWith("T"));
        } finally {
            session.close();
        }
    }

    @Test
    public void reconnectsAfterStreamClosed() throws Exception {
        FakeLink link = new FakeLink();
        AtomicInteger connects = new AtomicInteger();
        AdbIrPhoneSession session = new AdbIrPhoneSession(
                "192.168.1.50", 5555, identity(), ProtocolLog.NOOP,
                DEX, (h, p, i, l) -> {
                    connects.incrementAndGet();
                    return link;
                });
        try {
            assertNull(session.probe());
            assertEquals(1, connects.get());
            link.streamRef.get().closed = true;
            assertTrue(session.transmitBlocking(38000, new int[]{100, 100}));
            assertEquals("must reconnect once after closed stream", 2, connects.get());
        } finally {
            session.close();
        }
    }

    private static IdentityStore identity() throws Exception {
        return IdentityStore.generate("test");
    }

    private static byte[] decodeBase64(String s) {
        java.util.Base64.Decoder d = java.util.Base64.getDecoder();
        return d.decode(s);
    }
}
