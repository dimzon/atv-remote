/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Test;

/**
 * Generic smoke-контроль: произвольный УЖЕ СОПРЯЖЁННЫЙ {@link RemoteTV} (CONNECTED)
 * прогоняется по семантическому API пульта — каждая клавиша {@link RemoteKey}
 * через press/release, удержание с автоповтором, текст, трекпад, мышь, голос.
 * Тест не знает провода протоколов: эффекты считает сторона фейк-сервера.
 *
 * <p>Диспетч-семантика базового класса (гейты CONNECTED, пары DOWN/UP, голос по
 * supportsVoice, репит удержания и его остановка по release, молчание после
 * disconnect) проверяется на записывающем фейке во всех capability-комбинациях.
 * Реальные клиенты ADB/DroidMote/Cetus/Zank — на loopback-подделках серверов.
 * v1/v2/Ugoos здесь не гоняются (их фейки — TLS/Kryonet, покрыты своими E2E).
 */
public class RemoteTvGenericSmokeTest {

    // ------------------------------------------------------------------ фейк-диспетч

    private static final class Events implements RemoteTV.Listener {
        final AtomicInteger voiceStarted = new AtomicInteger();
        final AtomicInteger voiceStopped = new AtomicInteger();
        final List<String> voiceFailures = Collections.synchronizedList(new ArrayList<>());

        @Override public void onState(RemoteTV.State state, String detail) { }
        @Override public void onIdentityChanged() { }
        @Override public void onVoiceStarted() { voiceStarted.incrementAndGet(); }
        @Override public void onVoiceStopped() { voiceStopped.incrementAndGet(); }
        @Override public void onVoiceFailed(String reason) { voiceFailures.add(reason); }
        @Override public void onShowIme(ImeInfo info) { }
        @Override public void onHideIme() { }
    }

    /** Записывающий протокол-подделка с настраиваемыми capability; репит ускорен для теста. */
    private static final class RecordingTv extends RemoteTV {
        final List<String> sent = Collections.synchronizedList(new ArrayList<>());
        private final boolean voice;
        private final boolean touchpad;
        private final boolean mouse;

        RecordingTv(RemoteTV.Listener listener, boolean voice, boolean touchpad, boolean mouse) {
            super(ProtocolLog.NOOP, listener, 60_000);
            this.voice = voice;
            this.touchpad = touchpad;
            this.mouse = mouse;
        }

        List<String> snapshot() {
            synchronized (sent) {
                return new ArrayList<>(sent);
            }
        }

        void simulateMicOpened() {
            voiceOpened();
        }

        @Override public boolean supportsVoice() { return voice; }
        @Override public boolean supportsTouchpad() { return touchpad; }
        @Override public boolean supportsMouse() { return mouse; }
        @Override public int repeatIntervalMs() { return 30; }
        @Override protected void openLink() { ready(); }
        @Override protected void closeLink() { sent.add("close"); }
        @Override protected void runPairing(PinSupplier code) { }
        @Override protected void sendKey(int action, int keyCode) {
            sent.add("key " + action + " " + keyCode);
        }
        @Override protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
            sent.add("motion " + action + " " + touches.length + "x"
                    + (touches.length == 0 ? 0 : touches[0].xs.length));
        }
        @Override protected void sendCommitText(String text, int cursor) {
            sent.add("commit " + text);
        }
        @Override protected void sendSetComposingText(String text, int cursor) {
            sent.add("composing " + text);
        }
        @Override protected void sendEditorAction(int action) {
            sent.add("editor " + action);
        }
        @Override protected void sendDeleteSurroundingText(int before, int after) {
            sent.add("delete " + before + " " + after);
        }
        @Override protected void sendFinishComposingText() {
            sent.add("finish");
        }
        @Override protected void sendMouseMove(float dx, float dy) {
            sent.add(String.format(Locale.US, "mouse-move %.2f %.2f", dx, dy));
        }
        @Override protected void sendMouseClick() {
            sent.add("mouse-click");
        }
        @Override protected void sendMouseWheel(int steps) {
            sent.add("mouse-wheel " + steps);
        }
        @Override protected void requestVoice() {
            sent.add("voice-req");
        }
        @Override protected void sendVoiceOnLink(byte[] pcm) {
            sent.add("voice " + pcm.length);
        }
        @Override protected void endVoice() {
            sent.add("voice-end");
        }
        @Override protected void linkActive(boolean active) {
            sent.add("active " + active);
        }
    }

    private static void awaitTrue(String what, BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        fail("timeout waiting for: " + what);
    }

    private static void awaitCount(RecordingTv tv, int expected) throws Exception {
        awaitTrue("recorded " + expected + " commands (now " + tv.snapshot().size() + ")",
                () -> tv.sent.size() >= expected);
    }

    private static long countMatching(List<String> lines, String exact) {
        long n = 0;
        synchronized (lines) {
            for (String line : lines) {
                if (line.equals(exact)) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Полная семантическая матрица по уже подключённому клиенту-фейку. */
    private static void exerciseAll(RecordingTv tv, Events events, String label) throws Exception {
        List<String> expected = new ArrayList<>();
        tv.connect();
        awaitTrue(label + " CONNECTED", () -> tv.state() == RemoteTV.State.CONNECTED);

        tv.setActive(true);
        expected.add("active true");

        // Каждая enum-клавиша: press = DOWN, release = UP.
        for (RemoteKey key : RemoteKey.values()) {
            tv.pressKey(key);
            expected.add("key " + RemoteTV.ACTION_DOWN + " " + key.androidCode);
            tv.releaseKey(key);
            expected.add("key " + RemoteTV.ACTION_UP + " " + key.androidCode);
        }
        // Сырой примитив sendKeyEvent — пара DOWN+UP по коду вне enum тоже работает.
        tv.sendKeyEvent(RemoteTV.ACTION_DOWN, 22);
        expected.add("key " + RemoteTV.ACTION_DOWN + " 22");
        tv.sendKeyEvent(RemoteTV.ACTION_UP, 22);
        expected.add("key " + RemoteTV.ACTION_UP + " 22");
        tv.sendKeyEvent(RemoteTV.ACTION_DOWN, 23);
        expected.add("key " + RemoteTV.ACTION_DOWN + " 23");

        // Текст: обычный, пустой, кириллица+эмодзи, composing, удаление, редактор, finish.
        tv.commitText("hello", 1);
        expected.add("commit hello");
        tv.commitText("", 1);
        expected.add("commit ");
        tv.commitText("\u041F\u0440\u0438\u0432\u0435\u0442 \u263A", 1);
        expected.add("commit \u041F\u0440\u0438\u0432\u0435\u0442 \u263A");
        tv.setComposingText("ab", 1);
        expected.add("composing ab");
        tv.deleteSurroundingText(2, 1);
        expected.add("delete 2 1");
        for (int action : new int[] {2, 3, 4, 5, 6, 7}) {
            tv.performEditorAction(action);
            expected.add("editor " + action);
        }
        tv.finishComposingText();
        expected.add("finish");

        // Трекпад: DOWN/MOVE/UP одним указателем + DOWN двумя.
        tv.motion(RemoteTV.ACTION_DOWN, new int[] {1},
                new Touch(100, new float[] {10}, new float[] {20}));
        expected.add("motion 0 1x1");
        tv.motion(RemoteTV.ACTION_MOVE, new int[] {1},
                new Touch(110, new float[] {15}, new float[] {18}));
        expected.add("motion 2 1x1");
        tv.motion(RemoteTV.ACTION_UP, new int[] {1},
                new Touch(120, new float[] {15}, new float[] {18}));
        expected.add("motion 1 1x1");
        tv.motion(RemoteTV.ACTION_DOWN, new int[] {1, 2},
                new Touch(200, new float[] {10, 30}, new float[] {20, 40}));
        expected.add("motion 0 1x2");

        // Мышь: движение/клик/колесо в обе стороны.
        tv.mouseMove(0.5f, -0.25f);
        expected.add("mouse-move 0.50 -0.25");
        tv.mouseClick();
        expected.add("mouse-click");
        tv.mouseWheel(3);
        expected.add("mouse-wheel 3");
        tv.mouseWheel(-2);
        expected.add("mouse-wheel -2");

        // Ассистент: базовая реализация — пара ASSIST обычным клавишным путём.
        tv.launchAssistant();
        expected.add("key " + RemoteTV.ACTION_DOWN + " " + RemoteKey.ASSIST.androidCode);
        expected.add("key " + RemoteTV.ACTION_UP + " " + RemoteKey.ASSIST.androidCode);

        awaitCount(tv, expected.size());
        assertEquals(label + ": full dispatch sequence",
                expected, tv.snapshot().subList(0, expected.size()));

        // Голос: только при supportsVoice; у прочих — полная тишина.
        if (tv.supportsVoice()) {
            tv.startVoiceSearch();
            awaitTrue(label + " voice-req", () -> tv.sent.contains("voice-req"));
            tv.simulateMicOpened();
            awaitTrue(label + " voice active", tv::isVoiceActive);
            tv.sendVoice(new byte[320]);
            expected.add("voice 320");
            tv.sendVoice(new byte[0]);
            expected.add("voice 0");
            tv.stopVoiceSearch();
            expected.add("voice-end");
            awaitCount(tv, expected.size());
            assertFalse(label + " voice inactive after stop", tv.isVoiceActive());
            assertTrue(label + " onVoiceStopped fired", events.voiceStopped.get() >= 1);
        } else {
            tv.startVoiceSearch();
            tv.sendVoice(new byte[320]);
            tv.stopVoiceSearch();
            Thread.sleep(300);
            for (String sent : tv.snapshot()) {
                assertFalse(label + ": unexpected voice record " + sent,
                        sent.startsWith("voice"));
            }
            assertFalse(label + " voice never active", tv.isVoiceActive());
        }

        // Удержание: репит идёт, release останавливает сразу (допустим один долетевший).
        String downVolUp = "key " + RemoteTV.ACTION_DOWN + " " + RemoteKey.VOLUME_UP.androidCode;
        tv.pressAndHold(RemoteKey.VOLUME_UP);
        awaitTrue(label + " hold repeats", () -> countMatching(tv.sent, downVolUp) >= 4);
        tv.releaseKey(RemoteKey.VOLUME_UP);
        Thread.sleep(200);
        long afterRelease = countMatching(tv.sent, downVolUp);
        Thread.sleep(300);
        assertTrue(label + ": repeats stopped after release (at " + afterRelease
                        + ", now " + countMatching(tv.sent, downVolUp) + ")",
                countMatching(tv.sent, downVolUp) <= afterRelease + 1);

        // Переключение удерживаемой клавиши: старая отпускается сама.
        tv.pressAndHold(RemoteKey.VOLUME_UP);
        awaitTrue(label + " re-hold", () -> countMatching(tv.sent, downVolUp) >= 6);
        tv.pressAndHold(RemoteKey.VOLUME_DOWN);
        awaitTrue(label + " switch releases old",
                () -> tv.sent.contains("key " + RemoteTV.ACTION_UP + " "
                        + RemoteKey.VOLUME_UP.androidCode));
        tv.releaseKey(RemoteKey.VOLUME_DOWN);

        tv.setActive(false);
        expected.add("active false");
        awaitCount(tv, expected.size());

        // После disconnect всё молчит.
        tv.disconnect();
        awaitTrue(label + " DISCONNECTED", () -> tv.state() == RemoteTV.State.DISCONNECTED);
        Thread.sleep(200);
        int settled = tv.snapshot().size();
        tv.pressKey(RemoteKey.DPAD_RIGHT);
        tv.releaseKey(RemoteKey.DPAD_RIGHT);
        tv.commitText("late", 1);
        tv.motion(RemoteTV.ACTION_DOWN, new int[] {1},
                new Touch(1, new float[] {1}, new float[] {1}));
        tv.mouseClick();
        tv.startVoiceSearch();
        tv.sendVoice(new byte[16]);
        tv.pressAndHold(RemoteKey.VOLUME_UP);
        tv.releaseKey(RemoteKey.VOLUME_UP);
        Thread.sleep(300);
        assertEquals(label + ": no records after disconnect", settled, tv.snapshot().size());
        tv.close();
    }

    @Test
    public void fakeAllCapabilities() throws Exception {
        Events events = new Events();
        exerciseAll(new RecordingTv(events, true, true, true), events, "full");
    }

    @Test
    public void fakeNoCapabilities() throws Exception {
        Events events = new Events();
        exerciseAll(new RecordingTv(events, false, false, false), events, "none");
    }

    @Test
    public void fakeVoiceOnly() throws Exception {
        Events events = new Events();
        exerciseAll(new RecordingTv(events, true, false, false), events, "voiceOnly");
    }

    @Test
    public void fakeTouchpadMouseOnly() throws Exception {
        Events events = new Events();
        exerciseAll(new RecordingTv(events, false, true, true), events, "tpMouse");
    }

    // ------------------------------------------------------------------ общие хелперы
    // ------------------------------------------------------------------ loopback

    private static RemoteTV.Listener recordingListener(CountDownLatch connected) {
        return new RemoteTV.Listener() {
            @Override public void onState(RemoteTV.State state, String detail) {
                if (state == RemoteTV.State.CONNECTED) {
                    connected.countDown();
                }
            }
            @Override public void onIdentityChanged() { }
            @Override public void onVoiceStarted() { }
            @Override public void onVoiceStopped() { }
            @Override public void onVoiceFailed(String reason) { }
        };
    }

    private static long countContaining(List<String> lines, String fragment) {
        long n = 0;
        synchronized (lines) {
            for (String line : lines) {
                if (line.contains(fragment)) {
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ ADB

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;

    private static final class Pkt {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        Pkt(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }

    private static Pkt readPkt(DataInputStream in) throws Exception {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = buffer.getInt();
        int arg0 = buffer.getInt();
        int arg1 = buffer.getInt();
        int length = buffer.getInt();
        buffer.getInt();
        buffer.getInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Pkt(command, arg0, arg1, payload);
    }

    private static void sendPkt(DataOutputStream out, int command, int arg0, int arg1,
                                byte[] payload) throws Exception {
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command);
        header.putInt(arg0);
        header.putInt(arg1);
        header.putInt(payload.length);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(payload);
        header.putInt((int) crc.getValue());
        header.putInt(command ^ 0xFFFFFFFF);
        out.write(header.array());
        out.write(payload);
        out.flush();
    }

    @Test
    public void adbAllKeysReachShell() throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        List<String> commands = Collections.synchronizedList(new ArrayList<>());
        List<String> injected = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> {
            try (Socket socket = server.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                readPkt(in);
                byte[] token = new byte[20];
                for (int i = 0; i < token.length; i++) {
                    token[i] = (byte) (i + 3);
                }
                sendPkt(out, A_AUTH, 1, 0, token);
                readPkt(in);
                sendPkt(out, A_CNXN, 0x01000001, 256 * 1024,
                        "device::\0".getBytes(StandardCharsets.ISO_8859_1));
                int nextDeviceLocal = 10;
                boolean[] dexWritten = {false};
                while (true) {
                    Pkt packet = readPkt(in);
                    if (packet.command != A_OPEN) {
                        continue;
                    }
                    String service = new String(packet.payload, StandardCharsets.UTF_8)
                            .replace("\0", "");
                    int deviceLocal = nextDeviceLocal++;
                    sendPkt(out, A_OKAY, deviceLocal, packet.arg0, new byte[0]);
                    if (service.equals("shell:") || service.startsWith("tcp:")) {
                        List<String> sink = service.equals("shell:") ? commands : injected;
                        if (service.startsWith("tcp:")) {
                            sendPkt(out, A_WRTE, deviceLocal, packet.arg0,
                                    "R\n".getBytes(StandardCharsets.UTF_8));
                        }
                        while (true) {
                            Pkt p = readPkt(in);
                            if (p.command == A_WRTE) {
                                for (String line : new String(p.payload,
                                        StandardCharsets.UTF_8).split("\n")) {
                                    if (!line.isEmpty()) {
                                        sink.add(line);
                                        if (line.equals("ATV_EOF")) {
                                            dexWritten[0] = true;
                                        }
                                        if (line.contains("inj.port")) {
                                            sendPkt(out, A_WRTE, deviceLocal, packet.arg0,
                                                    "37123\nATV_DONE\n".getBytes(StandardCharsets.UTF_8));
                                        } else if (line.contains("ATV_READY")) {
                                            sendPkt(out, A_WRTE, deviceLocal, packet.arg0,
                                                    "ATV_READY\n".getBytes(StandardCharsets.UTF_8));
                                        } else {
                                            sendPkt(out, A_WRTE, deviceLocal, packet.arg0,
                                                    "A\n".getBytes(StandardCharsets.UTF_8));
                                        }
                                    }
                                }
                            } else if (p.command == A_CLSE) {
                                sendPkt(out, A_CLSE, deviceLocal, packet.arg0, new byte[0]);
                                break;
                            }
                        }
                    } else if (service.contains("app_process")) {
                        sendPkt(out, A_WRTE, deviceLocal, packet.arg0,
                                "PORT 37123\n".getBytes(StandardCharsets.UTF_8));
                        // holder остаётся открытой: встречные пакеты съедает внешний цикл
                    } else {
                        String command = service.startsWith("shell:")
                                ? service.substring("shell:".length()) : service;
                        if (command.startsWith("printf %s '")) {
                            dexWritten[0] = true;
                        }
                        commands.add(command);
                        byte[] reply = command.startsWith("cat /data/local/tmp/inj.port")
                                ? "37123\n".getBytes(StandardCharsets.UTF_8)
                                : command.startsWith("test -s") && dexWritten[0]
                                ? "ok\n".getBytes(StandardCharsets.UTF_8) : new byte[0];
                        sendPkt(out, A_WRTE, deviceLocal, packet.arg0, reply);
                        sendPkt(out, A_CLSE, deviceLocal, packet.arg0, new byte[0]);
                    }
                }
            } catch (Exception ignored) {
                // тест закрыл соединение
            }
        });
        CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.ADB, "127.0.0.1", server.getLocalPort(),
                "test", IdentityStore.generate("test-client"), message -> { },
                recordingListener(connected));
        try {
            assertFalse(tv.supportsVoice());
            assertFalse(tv.supportsTouchpad());
            assertFalse("mouse only with injector", tv.supportsMouse());
            assertFalse("voice search only with injector", tv.supportsVoiceSearch());
            tv.connect();
            assertTrue("CONNECTED", connected.await(10, TimeUnit.SECONDS));
            assertTrue("injector up: mouse supported", tv.supportsMouse());
            assertTrue("injector up: voice search supported", tv.supportsVoiceSearch());

            // press+release по enum: у ADB исполняется только DOWN (input = полное нажатие).
            for (RemoteKey key : RemoteKey.values()) {
                tv.pressKey(key);
                tv.releaseKey(key);
            }
            tv.commitText("hi there", 1);
            tv.setComposingText("ignored", 1); // у ADB composing нет — no-op
            tv.deleteSurroundingText(2, 1);
            tv.performEditorAction(6);
            tv.motion(RemoteTV.ACTION_DOWN, new int[] {1},
                    new Touch(1, new float[] {1}, new float[] {1}));
            tv.mouseMove(0.5f, 0.5f);
            tv.mouseClick();
            tv.mouseWheel(-2);
            tv.launchAssistant();
            tv.startVoiceSearch();
            assertFalse(tv.isVoiceActive());

            int keyCount = RemoteKey.values().length;
            // Клавиши, текст, delete и editor ушли инжектору строками; shell_once — только служебные test-s.
            int expectedInjected = 2 * keyCount + 1 + 3 + 1 + 3 + 2; // +текст,+delete×3,+editor,+мышь×3,+ассистент
            awaitTrue("adb injected lines", () -> injected.size() >= expectedInjected);
            synchronized (injected) {
                for (int i = 0; i < keyCount; i++) {
                    int code = RemoteKey.values()[i].androidCode;
                    assertEquals("K" + code + "D", injected.get(2 * i));
                    assertEquals("K" + code + "U", injected.get(2 * i + 1));
                }
                assertTrue("text line: " + injected.get(2 * keyCount),
                        injected.get(2 * keyCount).startsWith("PaGk"));
                assertEquals("K67T", injected.get(2 * keyCount + 1));
                assertEquals("K67T", injected.get(2 * keyCount + 2));
                assertEquals("K67T", injected.get(2 * keyCount + 3));
                assertEquals("K66T", injected.get(2 * keyCount + 4));
                assertEquals("M0.5,0.5", injected.get(2 * keyCount + 5));
                assertEquals("B", injected.get(2 * keyCount + 6));
                assertEquals("W-2", injected.get(2 * keyCount + 7));
                assertEquals("K219D", injected.get(2 * keyCount + 8));
                assertEquals("K219U", injected.get(2 * keyCount + 9));
            }
            synchronized (commands) {
                assertFalse("no input spawns on injector path: " + commands,
                        commands.stream().anyMatch(c -> c.startsWith("input keyevent")));
            }
            Thread.sleep(400);
            assertEquals("adb motion/voice/composing added no commands",
                    expectedInjected, injected.size());

            // Удержание: репит цепочкой, release останавливает без хвоста.
            String volUp = "K" + RemoteKey.VOLUME_UP.androidCode + "D";
            long before = countMatching(injected, volUp);
            tv.pressAndHold(RemoteKey.VOLUME_UP);
            awaitTrue("adb hold repeats",
                    () -> countMatching(injected, volUp) >= before + 3);
            tv.releaseKey(RemoteKey.VOLUME_UP);
            Thread.sleep(400);
            long settled = countMatching(injected, volUp);
            Thread.sleep(600);
            assertTrue("adb hold stopped after release (" + settled + " -> "
                            + countMatching(injected, volUp) + ")",
                    countMatching(injected, volUp) <= settled + 1);

            tv.disconnect();
            awaitTrue("adb DISCONNECTED", () -> tv.state() == RemoteTV.State.DISCONNECTED);
        } finally {
            tv.close();
            pool.shutdownNow();
            server.close();
        }
    }

    // ------------------------------------------------------------------ DroidMote

    @Test
    public void droidmoteAllKeysReachServer() throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> {
            try (Socket socket = server.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));
                PrintWriter out = new PrintWriter(new OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.US_ASCII), true);
                String auth = in.readLine();
                lines.add(auth);
                out.println("droidmote server android 4.1.2 password ok");
                String line;
                while ((line = in.readLine()) != null) {
                    lines.add(line);
                }
            } catch (Exception ignored) {
            }
        });
        CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.DROIDMOTE, "127.0.0.1", server.getLocalPort(),
                "test", IdentityStore.generate("test-client"), message -> { },
                recordingListener(connected));
        try {
            assertFalse(tv.supportsVoice());
            tv.connect();
            assertTrue("CONNECTED", connected.await(10, TimeUnit.SECONDS));

            int mapped = 0;
            for (RemoteKey key : RemoteKey.values()) {
                if (RemoteTvDroidMote.linuxKey(key.androidCode) > 0) {
                    mapped++;
                }
                tv.pressKey(key);
                tv.releaseKey(key);
            }
            tv.mouseMove(0.1f, -0.05f);
            tv.mouseClick();
            tv.commitText("hi", 1);
            tv.mouseWheel(1);
            tv.startVoiceSearch();
            assertTrue("droidmote: голосовой поиск с телефона", tv.supportsVoiceSearch());
            assertFalse(tv.isVoiceActive());

            final int expectedMapped = mapped;
            awaitTrue("droidmote dke/uke pairs", () -> {
                synchronized (lines) {
                    long dke = lines.stream().filter(l -> l.startsWith("dke")).count();
                    long uke = lines.stream().filter(l -> l.startsWith("uke")).count();
                    return dke >= expectedMapped && uke >= expectedMapped;
                }
            });
            assertTrue(lines.contains("dke106")); // DPAD_RIGHT -> linux 106
            assertTrue(lines.contains("uke106"));
            assertTrue(lines.contains("dke28"));  // DPAD_CENTER -> linux 28
            assertTrue(lines.contains("x160y-80")); // mouseMove: относительные единицы
            assertTrue(lines.contains("uke35") && lines.contains("dke35")); // текст "hi" клавишами
            assertTrue(lines.contains("r0"));       // mouseWheel

            // Удержание: повторы uke106 (DOWN у демона) идут, после release встают.
            long before = countMatching(lines, "uke106");
            tv.pressAndHold(RemoteKey.DPAD_RIGHT);
            awaitTrue("droidmote hold repeats",
                    () -> countMatching(lines, "uke106") >= before + 3);
            tv.releaseKey(RemoteKey.DPAD_RIGHT);
            Thread.sleep(300);
            long settled = countMatching(lines, "uke106");
            Thread.sleep(400);
            assertTrue("droidmote hold stopped (" + settled + " -> "
                            + countMatching(lines, "uke106") + ")",
                    countMatching(lines, "uke106") <= settled + 1);

            assertEquals(RemoteTV.State.CONNECTED, tv.state());
        } finally {
            tv.close();
            pool.shutdownNow();
            server.close();
        }
    }

    // ------------------------------------------------------------------ Cetus

    @Test
    public void cetusAllKeysReachServer() throws Exception {
        DatagramSocket server = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        RemoteTvCetus.portForTest = server.getLocalPort();
        List<CetusClient.Incoming> received =
                Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> {
            try {
                while (!server.isClosed()) {
                    byte[] data = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(data, data.length);
                    server.receive(packet);
                    CetusClient.Incoming incoming = CetusClient.parse(packet.getData());
                    if (incoming == null) {
                        continue;
                    }
                    received.add(incoming);
                    if (incoming.cmd == CetusClient.CMD_CONNECT) {
                        byte[] reply = CetusClient.packet(CetusClient.CMD_CONNECTED, 0, 0,
                                "Fake TV".getBytes(StandardCharsets.UTF_8));
                        server.send(new DatagramPacket(reply, reply.length,
                                packet.getAddress(), packet.getPort()));
                    }
                }
            } catch (Exception ignored) {
            }
        });
        CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.CETUS, "127.0.0.1", 6466, "test",
                IdentityStore.generate("test-client"), message -> { },
                recordingListener(connected));
        try {
            assertFalse(tv.supportsVoice());
            tv.connect();
            assertTrue("CONNECTED", connected.await(10, TimeUnit.SECONDS));

            for (RemoteKey key : RemoteKey.values()) {
                tv.pressKey(key);
                tv.releaseKey(key);
            }
            tv.motion(RemoteTV.ACTION_DOWN, new int[] {1},
                    new Touch(1, new float[] {10}, new float[] {10}));
            tv.motion(RemoteTV.ACTION_MOVE, new int[] {1},
                    new Touch(2, new float[] {15}, new float[] {7}));
            tv.motion(RemoteTV.ACTION_UP, new int[] {1},
                    new Touch(3, new float[] {15}, new float[] {7}));
            tv.mouseMove(0.5f, -0.25f);
            tv.mouseClick();
            tv.startVoiceSearch();
            assertFalse(tv.isVoiceActive());

            int keys = RemoteKey.values().length;
            awaitTrue("cetus key packets", () -> {
                synchronized (received) {
                    return received.stream()
                            .filter(p -> p.cmd == CetusClient.CMD_KEY).count() >= 2L * keys;
                }
            });
            synchronized (received) {
                List<CetusClient.Incoming> keyPackets = new ArrayList<>();
                for (CetusClient.Incoming p : received) {
                    if (p.cmd == CetusClient.CMD_KEY) {
                        keyPackets.add(p);
                    }
                }
                for (int i = 0; i < keys; i++) {
                    assertEquals("down " + RemoteKey.values()[i],
                            RemoteKey.values()[i].androidCode, keyPackets.get(2 * i).arg1);
                    assertEquals("up " + RemoteKey.values()[i],
                            RemoteKey.values()[i].androidCode, keyPackets.get(2 * i + 1).arg1);
                }
            }
            assertTrue("cetus swipe/tap seen", received.stream().anyMatch(
                    p -> p.cmd == CetusClient.CMD_SWIPE || p.cmd == CetusClient.CMD_TAP));
            assertTrue("cetus mouse move seen", received.stream().anyMatch(
                    p -> p.cmd == CetusClient.CMD_MOUSE || p.cmd == CetusClient.CMD_CURSOR));
            assertEquals(RemoteTV.State.CONNECTED, tv.state());
        } finally {
            RemoteTvCetus.portForTest = -1;
            tv.close();
            pool.shutdownNow();
            server.close();
        }
    }

    // ------------------------------------------------------------------ Zank

    @Test
    public void zankAllKeysReachServer() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ServerSocket tcpServer = null;
        DatagramSocket udpServer = null;
        int port = -1;
        for (int attempt = 0; attempt < 8 && udpServer == null; attempt++) {
            ServerSocket tcp = new ServerSocket(0, 1, loopback);
            try {
                DatagramSocket udp = new DatagramSocket(tcp.getLocalPort(), loopback);
                tcpServer = tcp;
                udpServer = udp;
                port = tcp.getLocalPort();
            } catch (java.net.BindException taken) {
                tcp.close(); // эфемерный TCP-порт уже занят чужим UDP — берём следующий
            }
        }
        RemoteTvZank.portForTest = port;
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        final ServerSocket tcpFinal = tcpServer;
        final DatagramSocket udpFinal = udpServer;
        pool.submit(() -> {
            try (Socket socket = tcpFinal.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                assertEquals("getName", in.readUTF());
                out.writeUTF(" Model Model-X3");
                out.flush();
            } catch (Exception ignored) {
            }
        });
        pool.submit(() -> {
            try {
                while (!udpFinal.isClosed()) {
                    byte[] data = new byte[512];
                    DatagramPacket packet = new DatagramPacket(data, data.length);
                    udpFinal.receive(packet);
                    received.add(new String(packet.getData(), packet.getOffset(),
                            packet.getLength(), StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        });
        CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.ZANK, "127.0.0.1", 6466, "test",
                IdentityStore.generate("test-client"), message -> { },
                recordingListener(connected));
        try {
            assertFalse(tv.supportsVoice());
            tv.connect();
            assertTrue("CONNECTED", connected.await(10, TimeUnit.SECONDS));

            for (RemoteKey key : RemoteKey.values()) {
                tv.pressKey(key);
                tv.releaseKey(key);
            }
            tv.motion(RemoteTV.ACTION_DOWN, new int[] {1},
                    new Touch(1, new float[] {10}, new float[] {10}));
            tv.motion(RemoteTV.ACTION_MOVE, new int[] {1},
                    new Touch(2, new float[] {15}, new float[] {7}));
            tv.motion(RemoteTV.ACTION_UP, new int[] {1},
                    new Touch(3, new float[] {15}, new float[] {7}));
            tv.startVoiceSearch();
            assertFalse(tv.isVoiceActive());

            awaitTrue("zank dpad packets", () -> received.contains("dpadRight")
                    && received.contains("dpadUp") && received.contains("dpadDown")
                    && received.contains("dpadLeft"));
            assertEquals("zank coalesces press to one command",
                    1, countMatching(received, "dpadRight"));
            awaitTrue("zank click+move packets", () -> received.contains("click")
                    && received.stream().anyMatch(s -> s.startsWith("move ")));

            // Удержание: повторы dpadRight идут, release останавливает.
            tv.pressAndHold(RemoteKey.DPAD_RIGHT);
            awaitTrue("zank hold repeats", () -> countMatching(received, "dpadRight") >= 4);
            tv.releaseKey(RemoteKey.DPAD_RIGHT);
            Thread.sleep(300);
            long settled = countMatching(received, "dpadRight");
            Thread.sleep(400);
            assertTrue("zank hold stopped (" + settled + " -> "
                            + countMatching(received, "dpadRight") + ")",
                    countMatching(received, "dpadRight") <= settled + 1);

            assertEquals(RemoteTV.State.CONNECTED, tv.state());
        } finally {
            RemoteTvZank.portForTest = -1;
            tv.close();
            pool.shutdownNow();
            udpServer.close();
            tcpServer.close();
        }
    }
}
