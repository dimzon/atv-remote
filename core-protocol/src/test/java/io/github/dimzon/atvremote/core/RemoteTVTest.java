/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Test;

/**
 * Общая для протоколов логика {@link RemoteTV} на подделке канала: автомат состояний,
 * переподключение, сопряжение и голосовая сессия — без сети и Android.
 */
public class RemoteTVTest {
    /** Протокол-подделка: команды записывает, события канала выдаёт сам тест. */
    private static final class FakeTv extends RemoteTV {
        final Events events;
        final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger opened = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        volatile String pairedWith;
        volatile String pairingFailure;

        FakeTv(Events events, long voiceTimeoutMs) {
            super(ProtocolLog.NOOP, events, voiceTimeoutMs);
            this.events = events;
        }

        int count(String command) {
            int count = 0;
            synchronized (commands) {
                for (String sent : commands) {
                    if (sent.equals(command)) {
                        count++;
                    }
                }
            }
            return count;
        }

        @Override
        protected void openLink() {
            opened.incrementAndGet();
        }

        @Override
        protected void closeLink() {
            closed.incrementAndGet();
        }

        @Override
        protected void runPairing(PinSupplier code) throws Exception {
            if (pairingFailure != null) {
                throw new Exception(pairingFailure);
            }
            pairedWith = code.get();
        }

        @Override
        protected void sendKey(int action, int keyCode) {
            commands.add("key " + action + " " + keyCode);
        }

        @Override
        protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
            commands.add("motion " + action + " " + touches.length);
        }

        @Override
        protected void sendCommitText(String text, int newCursorPosition) {
            commands.add("commit " + text);
        }

        @Override
        protected void sendSetComposingText(String text, int newCursorPosition) {
            commands.add("composing " + text);
        }

        @Override
        protected void sendEditorAction(int action) {
            commands.add("editor " + action);
        }

        @Override
        protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
            commands.add("delete " + beforeLength + " " + afterLength);
        }

        @Override
        protected void sendFinishComposingText() {
            commands.add("finish");
        }

        @Override
        protected void requestVoice() {
            commands.add("voice-request");
        }

        @Override
        protected void sendVoiceOnLink(byte[] pcm) {
            commands.add("voice " + pcm.length);
        }

        @Override
        protected void endVoice() {
            commands.add("voice-end");
        }

        @Override
        protected void linkActive(boolean active) {
            commands.add("active " + active);
        }
    }

    /** Подписчик; поля — атомарные, потому что колбэки идут с потока объекта. */
    private static final class Events implements RemoteTV.Listener {
        final AtomicInteger voiceStarted = new AtomicInteger();
        final AtomicInteger voiceStopped = new AtomicInteger();
        final List<String> voiceFailures = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger identityChanged = new AtomicInteger();
        final AtomicReference<ImeInfo> imeShown = new AtomicReference<>();
        final AtomicInteger imeHidden = new AtomicInteger();

        @Override
        public void onState(RemoteTV.State state, String detail) {
        }

        @Override
        public void onIdentityChanged() {
            identityChanged.incrementAndGet();
        }

        @Override
        public void onVoiceStarted() {
            voiceStarted.incrementAndGet();
        }

        @Override
        public void onVoiceStopped() {
            voiceStopped.incrementAndGet();
        }

        @Override
        public void onVoiceFailed(String reason) {
            voiceFailures.add(reason);
        }

        @Override
        public void onShowIme(ImeInfo info) {
            imeShown.set(info);
        }

        @Override
        public void onHideIme() {
            imeHidden.incrementAndGet();
        }
    }

    @Test
    public void inputIsIgnoredUntilConnected() throws Exception {
        FakeTv tv = new FakeTv(new Events(), 5000);
        tv.pressKey(RemoteKey.DPAD_RIGHT);
        tv.motion(RemoteTV.ACTION_MOVE, new int[]{0}, new Touch(1, new float[]{1}, new float[]{2}));
        tv.commitText("hi", 1);
        tv.startVoiceSearch();
        tv.sendVoice(new byte[1600]);
        settled(tv);
        assertTrue(tv.commands.isEmpty());
        assertFalse(tv.isVoiceActive());
        assertEquals(RemoteTV.State.DISCONNECTED, tv.state());
    }

    @Test
    public void commandsReachConnectedTvInOrder() throws Exception {
        FakeTv tv = connected();
        tv.pressKey(RemoteKey.DPAD_RIGHT); // DOWN
        tv.releaseKey(RemoteKey.DPAD_RIGHT); // UP
        tv.sendKeyEvent(RemoteTV.ACTION_DOWN, 24);
        tv.motion(RemoteTV.ACTION_MOVE, new int[]{0}, new Touch(5, new float[]{1}, new float[]{2}));
        tv.commitText("hi", 1);
        tv.setComposingText("h", 1);
        tv.performEditorAction(6);
        await("all commands", () -> tv.commands.size() == 7);
        assertEquals(Arrays.asList("key 0 22", "key 1 22", "key 0 24", "motion 2 1", "commit hi",
                "composing h", "editor 6"), tv.commands);
    }

    @Test
    public void activeRemoteReconnectsWithBackoff() throws Exception {
        FakeTv tv = connected();
        tv.setActive(true);
        await("INTERACTIVE", () -> tv.count("active true") == 1);
        tv.linkLost("connection reset");
        await("RECONNECTING", () -> tv.state() == RemoteTV.State.RECONNECTING);
        assertEquals(1, tv.reconnectInSeconds());
        assertEquals("connection reset", tv.detail());
        await("second attempt", () -> tv.opened.get() == 2); // через ~1 с
        assertEquals(RemoteTV.State.CONNECTING, tv.state());
        tv.ready();
        await("CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);
        assertEquals(0, tv.reconnectInSeconds());
    }

    @Test
    public void inactiveRemoteWaitsForScreenToReturn() throws Exception {
        FakeTv tv = connected();
        tv.linkLost("connection lost");
        await("CONNECTION_LOST", () -> tv.state() == RemoteTV.State.CONNECTION_LOST);
        settled(tv);
        assertEquals(1, tv.opened.get()); // в кармане сеть не будим
        tv.setActive(true);
        await("reconnect on return", () -> tv.opened.get() == 2);
    }

    @Test
    public void rejectedConfigurationIsNotRetried() throws Exception {
        FakeTv tv = connected();
        tv.setActive(true);
        tv.rejected("TV refused configuration (reason 4)");
        await("FAILED", () -> tv.state() == RemoteTV.State.FAILED);
        assertEquals("TV refused configuration (reason 4)", tv.detail());
        tv.linkLost("closed"); // закрытый канал больше ни на что не влияет
        settled(tv);
        assertEquals(RemoteTV.State.FAILED, tv.state());
        assertEquals(1, tv.opened.get());
        assertEquals(1, tv.closed.get());
    }

    @Test
    public void disconnectClosesLinkAndStaysDown() throws Exception {
        FakeTv tv = connected();
        tv.setActive(true);
        await("INTERACTIVE", () -> tv.count("active true") == 1);
        tv.disconnect();
        await("DISCONNECTED", () -> tv.state() == RemoteTV.State.DISCONNECTED);
        tv.linkLost("connection lost");
        settled(tv);
        assertEquals(RemoteTV.State.DISCONNECTED, tv.state());
        assertEquals(1, tv.opened.get());
        assertEquals(1, tv.closed.get());
    }

    @Test
    public void pairingNeededPausesUntilPaired() throws Exception {
        FakeTv tv = new FakeTv(new Events(), 5000);
        tv.connect();
        tv.pairingNeeded();
        await("PAIRING_REQUIRED", () -> tv.state() == RemoteTV.State.PAIRING_REQUIRED);
        tv.startPairing(() -> "A1B2");
        await("connecting after pairing", () -> tv.opened.get() == 2); // вторая попытка — после сопряжения
        assertEquals("A1B2", tv.pairedWith);
        assertEquals(1, tv.events.identityChanged.get());
        assertEquals(RemoteTV.State.CONNECTING, tv.state());
    }

    @Test
    public void failedPairingReturnsToPairingRequired() throws Exception {
        FakeTv tv = new FakeTv(new Events(), 5000);
        tv.pairingFailure = "status 400";
        tv.startPairing(() -> null); // пользователь не ввёл код
        await("PAIRING_REQUIRED", () -> tv.state() == RemoteTV.State.PAIRING_REQUIRED);
        assertEquals("status 400", tv.detail());
        assertEquals(0, tv.opened.get());
        assertEquals(0, tv.events.identityChanged.get());
    }

    @Test
    public void voiceSessionFollowsTv() throws Exception {
        FakeTv tv = connected();
        tv.startVoiceSearch();
        await("voice request", () -> tv.count("voice-request") == 1);
        assertTrue(tv.isVoiceActive());
        tv.sendVoice(new byte[1600]); // ТВ ещё не открыл микрофон — звук не шлём
        tv.voiceOpened();
        await("voice started", () -> tv.events.voiceStarted.get() == 1);
        tv.sendVoice(new byte[1600]);
        await("voice packet", () -> tv.count("voice 1600") == 1);
        tv.voiceClosed(); // ТВ распознал конец фразы
        await("voice stopped", () -> tv.events.voiceStopped.get() == 1);
        assertFalse(tv.isVoiceActive());
        tv.sendVoice(new byte[1600]);
        settled(tv);
        assertEquals(1, tv.count("voice 1600"));
        assertEquals(0, tv.count("voice-end")); // ТВ закрыл микрофон сам — отвечать нечем
    }

    @Test
    public void voiceStoppedByUserTellsTv() throws Exception {
        FakeTv tv = listening();
        tv.stopVoiceSearch();
        await("voice stopped", () -> tv.events.voiceStopped.get() == 1);
        settled(tv);
        assertEquals(1, tv.count("voice-end"));
        assertFalse(tv.isVoiceActive());
    }

    @Test
    public void voiceCancelledBeforeTvOpensMicIsClosedAtOnce() throws Exception {
        FakeTv tv = connected();
        tv.startVoiceSearch();
        await("voice request", () -> tv.count("voice-request") == 1);
        tv.stopVoiceSearch();
        tv.voiceOpened(); // опоздавший ответ ТВ
        await("voice stopped", () -> tv.events.voiceStopped.get() == 1);
        settled(tv);
        assertEquals(0, tv.events.voiceStarted.get());
        assertEquals(1, tv.count("voice-end"));
        assertEquals(RemoteTV.State.CONNECTED, tv.state());
    }

    @Test
    public void voiceTimesOutWhenTvIgnoresRequest() throws Exception {
        FakeTv tv = new FakeTv(new Events(), 50);
        tv.connect();
        tv.ready();
        tv.startVoiceSearch();
        await("voice failure", () -> tv.events.voiceFailures.size() == 1);
        assertEquals("TV did not open the microphone", tv.events.voiceFailures.get(0));
        await("voice withdrawn", () -> tv.count("voice-end") == 1);
        assertFalse(tv.isVoiceActive());
    }

    @Test
    public void leavingScreenStopsVoice() throws Exception {
        FakeTv tv = listening();
        tv.setActive(true); // как экран пульта на переднем плане
        tv.setActive(false); // ...и уход с него
        await("voice stopped", () -> tv.events.voiceStopped.get() == 1);
        await("voice ended", () -> tv.count("voice-end") == 1);
    }

    @Test
    public void linkLossEndsVoice() throws Exception {
        FakeTv tv = listening();
        tv.linkLost("connection lost");
        await("voice stopped", () -> tv.events.voiceStopped.get() == 1);
        assertFalse(tv.isVoiceActive());
    }

    @Test
    public void activitySetBeforeConnectingIsNotForgotten() throws Exception {
        FakeTv tv = new FakeTv(new Events(), 5000);
        tv.setActive(true);
        tv.connect();
        tv.ready();
        await("CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);
        tv.setActive(false);
        await("activity withdrawn", () -> tv.count("active false") == 1);
        assertEquals(0, tv.count("active true")); // сам флаг протокол берёт из isActive() при открытии канала
    }

    @Test
    public void voiceFormatMatchesOriginalRecorder() {
        assertEquals(8000, new FakeTv(new Events(), 5000).voiceFormat().sampleRate);
        assertEquals(1600, RemoteTV.VoiceFormat.PCM_8000_MONO_16.bytesPer(100));
    }

    @Test
    public void imeCommandsAreGatedAndEventsDelivered() throws Exception {
        FakeTv tv = new FakeTv(new Events(), 5000);
        ImeInfo info = new ImeInfo(1, 2, 3, 0, 0, 0, 7, true, null, null, "hint", "label",
                "pkg", "field");
        tv.deleteSurroundingText(2, 0);
        tv.finishComposingText();
        settled(tv);
        assertTrue(tv.commands.isEmpty()); // не подключён — команды ввода не идут
        // События IME не гейтятся: они возможны только по живому каналу.
        tv.imeShown(info);
        tv.imeHidden();
        await("ime events before connect", () -> tv.events.imeHidden.get() == 1);
        assertSame(info, tv.events.imeShown.get());
        tv.connect();
        tv.ready();
        await("CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);
        tv.deleteSurroundingText(2, 0);
        tv.finishComposingText();
        await("delete+finish", () -> tv.count("delete 2 0") == 1 && tv.count("finish") == 1);
        assertEquals(Arrays.asList("delete 2 0", "finish"), tv.commands);
    }

    private static FakeTv connected() throws InterruptedException {
        FakeTv tv = new FakeTv(new Events(), 5000);
        tv.connect();
        tv.ready();
        await("CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);
        return tv;
    }

    private static FakeTv listening() throws InterruptedException {
        FakeTv tv = connected();
        tv.startVoiceSearch();
        tv.voiceOpened();
        await("voice started", () -> tv.events.voiceStarted.get() == 1);
        return tv;
    }

    /** Дождаться, пока объект обработает всё, что ему отправили. */
    private static void settled(FakeTv tv) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        tv.onThread(done::countDown);
        assertTrue("remote thread stuck", done.await(5, TimeUnit.SECONDS));
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting for " + what);
            }
            Thread.sleep(5);
        }
    }
}
