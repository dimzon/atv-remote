/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.BtProfile;
import io.github.dimzon.atvremote.core.bt.HidReportMap;
import io.github.dimzon.atvremote.core.bt.HidUsages;
import io.github.dimzon.atvremote.core.bt.RfcommVoice;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.Test;

/** JVM-тесты Bluetooth-протокола на фейковом HID-транспорте. */
public class RemoteTvBtHidTest {

    private static final class Report {
        final int id;
        final byte[] data;

        Report(int id, byte[] data) {
            this.id = id;
            this.data = data.clone();
        }
    }

    private static final class FakeTransport implements BtHidTransport {
        final List<Report> reports = Collections.synchronizedList(new ArrayList<>());
        final List<String> addresses = Collections.synchronizedList(new ArrayList<>());
        volatile Callback callback;
        volatile boolean connectResult = true;
        volatile boolean throwOnConnect;
        volatile int disconnects;
        volatile boolean sendResult = true;
        boolean voiceSupported;
        RfcommVoice.Socket socket;
        @Override public RfcommVoice.Socket voiceSocket() { return socket; }
        boolean requestVoiceResult = true;
        VoiceCallback voiceCallback;
        final List<byte[]> voicePcm = new ArrayList<>();
        volatile int voiceRequests;
        volatile int finishVoiceCalls;

        @Override
        public boolean supportsVoice() {
            return voiceSupported;
        }

        @Override
        public void setVoiceCallback(VoiceCallback callback) {
            voiceCallback = callback;
        }

        @Override
        public boolean requestVoice() {
            voiceRequests++;
            return requestVoiceResult;
        }

        @Override
        public boolean sendVoicePcm(byte[] pcm) {
            voicePcm.add(pcm.clone());
            return true;
        }

        @Override
        public void finishVoice() {
            finishVoiceCalls++;
        }

        @Override
        public boolean connect(String address, Callback callback) {
            addresses.add(address);
            if (throwOnConnect) {
                throw new IllegalStateException("boom");
            }
            this.callback = callback;
            return connectResult;
        }

        @Override
        public void disconnect() {
            disconnects++;
        }

        @Override
        public boolean sendReport(int reportId, byte[] data) {
            if (!sendResult) {
                return false;
            }
            reports.add(new Report(reportId, data));
            return true;
        }

        List<Report> snapshot() {
            synchronized (reports) {
                return new ArrayList<>(reports);
            }
        }
    }

    private static final class VoicePipe implements RfcommVoice.Socket {
        final PipedInputStream input = new PipedInputStream();
        final PipedOutputStream host;
        final LinkedBlockingQueue<byte[]> sent = new LinkedBlockingQueue<>();
        volatile boolean closed;

        VoicePipe() throws IOException { host = new PipedOutputStream(input); }
        @Override public void connect() { }
        @Override public PipedInputStream input() { return input; }
        @Override public OutputStream output() {
            return new OutputStream() {
                @Override public void write(int value) { throw new AssertionError(); }
                @Override public void write(byte[] data) { sent.add(data); }
            };
        }
        @Override public void close() throws IOException { closed = true; host.close(); }

        byte[] expect(int type) throws Exception {
            byte[] bytes = sent.poll(2, TimeUnit.SECONDS);
            assertNotNull("packet " + type, bytes);
            PacketCodec.Packet packet = PacketCodec.decode(bytes);
            assertEquals(type, packet.type);
            return packet.payload;
        }
    }

    private static final class States implements RemoteTV.Listener {
        final List<RemoteTV.State> states = new CopyOnWriteArrayList<>();
        final List<String> details = new CopyOnWriteArrayList<>();
        volatile int voiceStarted;
        volatile int voiceStopped;
        final List<String> voiceFailures = new CopyOnWriteArrayList<>();

        @Override
        public void onState(RemoteTV.State state, String detail) {
            states.add(state);
            details.add(detail == null ? "" : detail);
        }

        @Override public void onIdentityChanged() { }
        @Override public void onVoiceStarted() { voiceStarted++; }
        @Override public void onVoiceStopped() { voiceStopped++; }
        @Override public void onVoiceFailed(String reason) { voiceFailures.add(reason); }
    }

    private static void await(String what, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        fail("timeout waiting for " + what);
    }

    private static RemoteTvBtHid connect(FakeTransport transport, BtProfile profile,
                                         States states) throws Exception {
        RemoteTvBtHid tv = new RemoteTvBtHid("AA:BB:CC:DD:EE:FF", profile,
                transport, ProtocolLog.NOOP, states, 0L, 1000f);
        tv.setActive(true);
        tv.connect();
        await("transport.connect", () -> transport.callback != null);
        assertEquals(RemoteTV.State.CONNECTING, tv.state());
        transport.callback.onConnected();
        await("CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);
        return tv;
    }

    @Test
    public void createViaFactoryRequiresTransportForBt() {
        States states = new States();
        try {
            RemoteTV.create(RemoteTV.BT, "AA:BB:CC:DD:EE:FF", 0, "test", null,
                    ProtocolLog.NOOP, states);
            fail("expected IllegalArgumentException without transport");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("transport"));
        }

        FakeTransport transport = new FakeTransport();
        RemoteTV tv = RemoteTV.create(RemoteTV.BT, "AA:BB:CC:DD:EE:FF", 0, "test", null,
                ProtocolLog.NOOP, states, transport, BtProfile.UNIVERSAL);
        assertTrue(tv instanceof RemoteTvBtHid);
        assertEquals(BtProfile.UNIVERSAL, ((RemoteTvBtHid) tv).profile());
        tv.close();
    }

    @Test
    public void classicVoiceAfterRestartNeedsNoGattSubscription() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        transport.requestVoiceResult = false;
        VoicePipe socket = new VoicePipe();
        transport.socket = socket;
        States states = new States();
        try (RemoteTV tv = connect(transport, BtProfile.ANDROID_TV, states)) {
            tv.startVoiceSearch();
            socket.expect(PacketCodec.MT_CONFIGURE);
            socket.host.write(PacketCodec.ping());
            socket.host.flush();
            socket.expect(PacketCodec.MT_PONG);
            socket.host.write(new byte[]{1, 7, 0, 1, 42});
            socket.host.flush();
            socket.expect(PacketCodec.MT_START_VOICE);
            assertEquals(0, states.voiceStarted);
            socket.host.write(PacketCodec.startVoice());
            socket.host.flush();
            assertArrayEquals(new byte[]{0, 0, 31, 64, 0, 0, 0, 16, 0, 0, 0, 2},
                    socket.expect(PacketCodec.MT_VOICE_CONFIG));
            await("microphone", () -> states.voiceStarted == 1);
            byte[] pcm = new byte[1600];
            pcm[1599] = 63;
            tv.sendVoice(pcm);
            assertArrayEquals(pcm, socket.expect(PacketCodec.MT_VOICE_PACKET));
            tv.stopVoiceSearch();
            socket.expect(PacketCodec.MT_STOP_VOICE);
            assertFalse(socket.closed);
            socket.host.write(PacketCodec.stopVoice());
            socket.host.flush();
            await("closed", () -> socket.closed && states.voiceStopped == 1);
            assertEquals(0, transport.voiceRequests);
            assertEquals(RemoteTV.State.CONNECTED, tv.state());
        }
    }

    @Test
    public void lateStopAfterReleaseDoesNotCancelSecondRfcommRequest() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        VoicePipe first = new VoicePipe();
        transport.socket = first;
        States states = new States();
        try (RemoteTV tv = connect(transport, BtProfile.ANDROID_TV, states)) {
            tv.startVoiceSearch();
            first.expect(PacketCodec.MT_CONFIGURE);
            first.host.write(new byte[]{1, 7, 0, 0});
            first.host.flush();
            first.expect(PacketCodec.MT_START_VOICE);
            tv.stopVoiceSearch();
            first.expect(PacketCodec.MT_STOP_VOICE);
            VoicePipe next = new VoicePipe();
            transport.socket = next;
            tv.startVoiceSearch();
            next.expect(PacketCodec.MT_CONFIGURE);
            first.host.write(PacketCodec.stopVoice());
            first.host.flush();
            await("old channel closed", () -> first.closed);
            next.host.write(new byte[]{1, 7, 0, 0});
            next.host.flush();
            next.expect(PacketCodec.MT_START_VOICE);
            next.host.write(PacketCodec.startVoice());
            next.host.flush();
            await("new microphone", () -> states.voiceStarted == 1);
            next.host.write(PacketCodec.stopVoice());
            next.host.flush();
            await("host stop", () -> states.voiceStopped == 2 && next.closed);
            assertTrue(states.voiceFailures.isEmpty());
            assertEquals(0, transport.voiceRequests);
        }
    }

    @Test
    public void cancelledRfcommCannotStartAtvvOrStopNextVoice() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        VoicePipe first = new VoicePipe();
        transport.socket = first;
        States states = new States();
        try (RemoteTV tv = connect(transport, BtProfile.ANDROID_TV, states)) {
            tv.startVoiceSearch();
            first.expect(PacketCodec.MT_CONFIGURE);
            tv.stopVoiceSearch();
            await("cancel", () -> first.closed);
            VoicePipe second = new VoicePipe();
            transport.socket = second;
            tv.startVoiceSearch();
            second.expect(PacketCodec.MT_CONFIGURE);
            second.host.write(new byte[]{1, 8, 0, 0});
            second.host.flush();
            await("ATVV fallback", () -> transport.voiceRequests == 1 && second.closed);
            transport.voiceCallback.onVoiceOpened();
            await("mic", () -> states.voiceStarted == 1);
            assertTrue(states.voiceFailures.isEmpty());
            assertEquals(1, states.voiceStopped);
        }
    }

    @Test
    public void classicAtvvUsesOneTransportForHidAndMicrophone() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        States states = new States();
        RemoteTV tv = RemoteTV.create(RemoteTV.BT_ATVV, "AA:BB:CC:DD:EE:FF", 0, "test", null,
                ProtocolLog.NOOP, states, transport, BtProfile.ANDROID_TV);
        try {
            tv.connect();
            await("connect", () -> transport.callback != null);
            transport.callback.onConnected();
            await("connected", () -> tv.state() == RemoteTV.State.CONNECTED);
            tv.pressKey(RemoteKey.DPAD_RIGHT);
            tv.releaseKey(RemoteKey.DPAD_RIGHT);
            tv.startVoiceSearch();
            await("HID and ATVV", () -> transport.reports.size() == 2 && transport.voiceRequests == 1);
            transport.voiceCallback.onVoiceOpened();
            await("microphone", () -> states.voiceStarted == 1);
            transport.callback.onDisconnected("link lost");
            await("microphone stopped", () -> states.voiceStopped == 1 && !tv.isVoiceActive());
        } finally {
            tv.close();
        }
    }

    @Test
    public void capabilitiesMatchHidLimits() {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = new RemoteTvBtHid("AA", BtProfile.ANDROID_TV, transport,
                ProtocolLog.NOOP, new States());
        assertFalse(tv.supportsVoice());
        assertFalse(tv.supportsVoiceSearch());
        assertFalse(tv.supportsTouchpad());
        assertTrue(tv.supportsText());
        assertTrue(tv.supportsMouse());
        tv.close();
    }

    @Test
    public void connectAndStateLifecycle() throws Exception {
        FakeTransport transport = new FakeTransport();
        States states = new States();
        RemoteTvBtHid tv = connect(transport, BtProfile.ANDROID_TV, states);
        assertEquals("AA:BB:CC:DD:EE:FF", transport.addresses.get(0));
        assertEquals(RemoteTV.State.CONNECTED, tv.state());

        // disconnect() -> closeLink -> transport.disconnect().
        tv.disconnect();
        await("DISCONNECTED", () -> tv.state() == RemoteTV.State.DISCONNECTED);
        assertTrue(transport.disconnects >= 1);
        assertTrue(states.states.contains(RemoteTV.State.CONNECTING));
        assertTrue(states.states.contains(RemoteTV.State.CONNECTED));
        tv.close();
    }

    @Test
    public void connectFalseAndExceptionBecomeFailed() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.connectResult = false;
        States states = new States();
        RemoteTvBtHid tv = new RemoteTvBtHid("AA", BtProfile.UNIVERSAL, transport,
                ProtocolLog.NOOP, states, 0L, 1000f);
        tv.connect();
        await("FAILED", () -> tv.state() == RemoteTV.State.FAILED);
        assertTrue(states.details.contains("connect failed"));
        assertEquals(1, transport.disconnects); // rejected() -> closeLink()
        tv.close();

        FakeTransport throwing = new FakeTransport();
        throwing.throwOnConnect = true;
        States states2 = new States();
        RemoteTvBtHid tv2 = new RemoteTvBtHid("AA", BtProfile.UNIVERSAL, throwing,
                ProtocolLog.NOOP, states2, 0L, 1000f);
        tv2.connect();
        await("FAILED on exception", () -> tv2.state() == RemoteTV.State.FAILED);
        tv2.close();
    }

    @Test
    public void transportFailureIsTerminal() throws Exception {
        FakeTransport transport = new FakeTransport();
        States states = new States();
        RemoteTvBtHid tv = new RemoteTvBtHid("AA", BtProfile.ANDROID_TV, transport,
                ProtocolLog.NOOP, states, 0L, 1000f);
        tv.setActive(true);
        tv.connect();
        await("connect called", () -> transport.callback != null);
        transport.callback.onFailed("not bonded");
        await("FAILED", () -> tv.state() == RemoteTV.State.FAILED);
        assertEquals("not bonded", tv.detail());
        tv.close();
    }

    @Test
    public void disconnectWhileActiveReconnects() throws Exception {
        FakeTransport transport = new FakeTransport();
        States states = new States();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, states);
        assertEquals(1, transport.addresses.size());

        transport.callback.onDisconnected("link lost");
        await("RECONNECTING", () -> tv.state() == RemoteTV.State.RECONNECTING);
        // Через ~1 с ядро само зовёт openLink() повторно.
        await("second connect", () -> transport.addresses.size() == 2);
        assertEquals("AA:BB:CC:DD:EE:FF", transport.addresses.get(1));
        assertTrue(states.details.contains("link lost"));
        tv.close();
    }

    @Test
    public void disconnectWhileInactiveWaitsUntilActive() throws Exception {
        FakeTransport transport = new FakeTransport();
        States states = new States();
        RemoteTvBtHid tv = new RemoteTvBtHid("AA", BtProfile.UNIVERSAL, transport,
                ProtocolLog.NOOP, states, 0L, 1000f);
        tv.connect();
        await("transport.connect", () -> transport.callback != null);
        transport.callback.onConnected();
        await("CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);

        transport.callback.onDisconnected("gone");
        await("CONNECTION_LOST", () -> tv.state() == RemoteTV.State.CONNECTION_LOST);
        assertEquals(1, transport.addresses.size());

        tv.setActive(true);
        await("reconnect after active", () -> transport.addresses.size() == 2);
        tv.close();
    }

    @Test
    public void commandsBeforeConnectAreIgnored() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = new RemoteTvBtHid("AA", BtProfile.ANDROID_TV, transport,
                ProtocolLog.NOOP, new States(), 0L, 1000f);
        tv.pressKey(RemoteKey.DPAD_UP);
        tv.mouseMove(0.1f, 0f);
        tv.commitText("x", 1);
        tv.startVoiceSearch();
        Thread.sleep(80);
        assertEquals(0, transport.snapshot().size());
        tv.close();
    }

    @Test
    public void keyPressAndReleaseUseProfileMapping() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.ANDROID_TV, new States());

        tv.pressKey(RemoteKey.DPAD_UP);
        tv.releaseKey(RemoteKey.DPAD_UP);
        tv.pressKey(RemoteKey.VOLUME_UP);
        tv.releaseKey(RemoteKey.VOLUME_UP);
        // Кнопка без HID-эквивалента — молчание.
        tv.pressKey(RemoteKey.INFO);
        tv.releaseKey(RemoteKey.INFO);

        await("4 key reports", () -> transport.snapshot().size() == 4);
        List<Report> reports = transport.snapshot();
        assertEquals(4, reports.size());
        assertEquals(HidReportMap.REPORT_ID_CONSUMER, reports.get(0).id);
        assertArrayEquals(new byte[]{0x42, 0x00}, reports.get(0).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(1).data);
        assertEquals(HidReportMap.REPORT_ID_CONSUMER, reports.get(2).id);
        assertArrayEquals(new byte[]{(byte) 0xE9, 0x00}, reports.get(2).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(3).data);
        tv.close();
    }

    @Test
    public void universalProfileSendsKeyboardArrows() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, new States());
        tv.pressKey(RemoteKey.DPAD_RIGHT);
        tv.releaseKey(RemoteKey.DPAD_RIGHT);
        tv.pressKey(RemoteKey.BACK);
        tv.releaseKey(RemoteKey.BACK);

        await("4 arrow reports", () -> transport.snapshot().size() == 4);
        List<Report> reports = transport.snapshot();
        assertEquals(4, reports.size());
        assertEquals(HidReportMap.REPORT_ID_KEYBOARD, reports.get(0).id);
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_RIGHT}, reports.get(0).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(1).data);
        assertEquals(HidReportMap.REPORT_ID_KEYBOARD, reports.get(2).id);
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_ESCAPE}, reports.get(2).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(3).data);
        tv.close();
    }

    @Test
    public void sendKeyEventRawCodeUsesRemoteKeyMapping() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, new States());
        tv.sendKeyEvent(RemoteTV.ACTION_DOWN, RemoteKey.MEDIA_PLAY_PAUSE.androidCode);
        tv.sendKeyEvent(RemoteTV.ACTION_UP, RemoteKey.MEDIA_PLAY_PAUSE.androidCode);
        await("2 media reports", () -> transport.snapshot().size() == 2);
        List<Report> reports = transport.snapshot();
        assertEquals(2, reports.size());
        assertArrayEquals(new byte[]{(byte) 0xCD, 0x00}, reports.get(0).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(1).data);
        tv.close();
    }

    @Test
    public void mouseMoveScalesAndClicksAndWheels() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, new States());

        tv.mouseMove(0.1f, 0f); // gain 1000 -> dx=100
        tv.mouseMove(0.0004f, 0f); // 0.4 -> no report
        tv.mouseClick();
        tv.mouseWheel(-2);
        tv.mouseWheel(0);

        await("4 mouse reports", () -> transport.snapshot().size() == 4);
        List<Report> reports = transport.snapshot();
        assertEquals(4, reports.size());
        assertEquals(HidReportMap.REPORT_ID_MOUSE, reports.get(0).id);
        assertArrayEquals(new byte[]{0x00, 100, 0, 0}, reports.get(0).data);
        assertArrayEquals(new byte[]{0x01, 0, 0, 0}, reports.get(1).data);
        assertArrayEquals(new byte[]{0x00, 0, 0, 0}, reports.get(2).data);
        assertArrayEquals(new byte[]{0x00, 0, 0, -2}, reports.get(3).data);
        tv.close();
    }

    @Test
    public void commitTextTypesWithSleepAndEnter() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, new States());

        tv.commitText("A!", 1);
        tv.performEditorAction(6);
        tv.deleteSurroundingText(1, 1);
        tv.setComposingText("ignored", 1);
        tv.finishComposingText();

        await("10 text reports", () -> transport.snapshot().size() == 10);
        List<Report> reports = transport.snapshot();
        // 'A' down/up, '!' down/up, Enter down/up, Backspace down/up, Delete down/up
        assertEquals(10, reports.size());
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_A}, reports.get(0).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(1).data);
        assertArrayEquals(new byte[]{0x02, HidUsages.KEY_1}, reports.get(2).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(3).data);
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_ENTER}, reports.get(4).data);
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_BACKSPACE}, reports.get(6).data);
        assertArrayEquals(new byte[]{0x00, HidUsages.KEY_DELETE}, reports.get(8).data);
        assertTrue(reports.stream().allMatch(r -> r.id == HidReportMap.REPORT_ID_KEYBOARD));
        tv.close();
    }

    @Test
    public void commitTextStopsOnSendFailure() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, new States());
        transport.sendResult = false;
        tv.commitText("abc", 1);
        Thread.sleep(80);
        assertEquals(0, transport.snapshot().size());
        tv.close();
    }

    @Test
    public void pressAndHoldRepeatsThenReleases() throws Exception {
        FakeTransport transport = new FakeTransport();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, new States());
        tv.pressAndHold(RemoteKey.VOLUME_UP);
        await("hold repeats", () -> transport.snapshot().size() >= 3);
        tv.releaseKey(RemoteKey.VOLUME_UP);
        await("release report", () -> {
            List<Report> snapshot = transport.snapshot();
            if (snapshot.isEmpty()) {
                return false;
            }
            Report last = snapshot.get(snapshot.size() - 1);
            return last.data[0] == 0 && last.data[1] == 0;
        });
        List<Report> reports = transport.snapshot();
        assertTrue(reports.size() >= 4);
        assertEquals(HidReportMap.REPORT_ID_CONSUMER, reports.get(0).id);
        assertArrayEquals(new byte[]{(byte) 0xE9, 0x00}, reports.get(0).data);
        Report last = reports.get(reports.size() - 1);
        assertEquals(HidReportMap.REPORT_ID_CONSUMER, last.id);
        assertArrayEquals(new byte[]{0x00, 0x00}, last.data);
        tv.close();
    }

    @Test
    public void voiceOverBleTransportLifecycle() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        States states = new States();
        RemoteTvBtHid tv = connect(transport, BtProfile.ANDROID_TV, states);
        assertTrue(tv.supportsVoice());
        assertNotNull(transport.voiceCallback);

        tv.startVoiceSearch();
        await("requestVoice", () -> transport.voiceRequests == 1);
        assertTrue(tv.isVoiceActive());

        // Хост прислал MIC_OPEN -> начинается запись и отправка PCM.
        transport.voiceCallback.onVoiceOpened();
        await("voiceStarted", () -> states.voiceStarted == 1 && tv.isVoiceActive());
        byte[] pcm = new byte[]{1, 2, 3, 4};
        tv.sendVoice(pcm);
        await("pcm forwarded", () -> transport.voicePcm.size() == 1);
        assertArrayEquals(pcm, transport.voicePcm.get(0));

        // Хост закрыл микрофон (MIC_CLOSE) -> voiceClosed -> onVoiceStopped.
        transport.voiceCallback.onVoiceClosed();
        await("voiceStopped", () -> states.voiceStopped == 1 && !tv.isVoiceActive());
        tv.close();
    }

    @Test
    public void releaseBeforeMicOpenWithdrawsRequestAndAllowsNextSearch() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        States states = new States();
        try (RemoteTvBtHid tv = connect(transport, BtProfile.ANDROID_TV, states)) {
            tv.startVoiceSearch();
            await("request", () -> transport.voiceRequests == 1);
            tv.stopVoiceSearch();
            await("cancel", () -> transport.finishVoiceCalls == 1);
            assertEquals(0, states.voiceStarted);
            tv.startVoiceSearch();
            await("retry", () -> transport.voiceRequests == 2);
            transport.voiceCallback.onVoiceOpened();
            await("open", () -> states.voiceStarted == 1);
            assertTrue(states.voiceFailures.isEmpty());
        }
    }

    @Test
    public void voiceRequestFailureReportsError() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        transport.requestVoiceResult = false;
        States states = new States();
        RemoteTvBtHid tv = connect(transport, BtProfile.ANDROID_TV, states);
        tv.startVoiceSearch();
        await("voiceFailed", () -> !states.voiceFailures.isEmpty());
        assertEquals("voice request failed", states.voiceFailures.get(0));
        assertFalse(tv.isVoiceActive());
        tv.close();
    }

    @Test
    public void endVoiceCallsTransportFinish() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.voiceSupported = true;
        States states = new States();
        RemoteTvBtHid tv = connect(transport, BtProfile.ANDROID_TV, states);
        tv.startVoiceSearch();
        await("requestVoice", () -> transport.voiceRequests == 1);
        transport.voiceCallback.onVoiceOpened();
        await("voiceStarted", () -> states.voiceStarted == 1);
        tv.stopVoiceSearch();
        await("finishVoice", () -> transport.finishVoiceCalls >= 1);
        assertFalse(tv.isVoiceActive());
        tv.close();
    }

    @Test
    public void voiceRequestIsNoOpForUnsupportedVoice() throws Exception {
        FakeTransport transport = new FakeTransport();
        States states = new States();
        RemoteTvBtHid tv = connect(transport, BtProfile.UNIVERSAL, states);
        tv.startVoiceSearch();
        tv.sendVoice(new byte[]{1, 2, 3});
        tv.stopVoiceSearch();
        tv.launchAssistant();
        await("assist report", () -> transport.snapshot().size() >= 2);
        List<Report> reports = transport.snapshot();
        assertArrayEquals(new byte[]{(byte) 0xCF, 0x00}, reports.get(0).data);
        assertArrayEquals(new byte[]{0x00, 0x00}, reports.get(1).data);
        assertFalse(tv.isVoiceActive());
        tv.close();
    }
}
