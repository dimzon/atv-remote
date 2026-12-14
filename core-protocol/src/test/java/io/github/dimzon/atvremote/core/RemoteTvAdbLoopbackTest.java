/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * Сквозной тест протокола ADB: {@link RemoteTV#create} → {@link RemoteTvAdb} → CONNECTED
 * против фальшивого adbd, и {@code pressKey} превращается ровно в одну shell-команду
 * {@code input keyevent N} (INPUT keyevent уже полное нажатие — UP игнорируем).
 */
public class RemoteTvAdbLoopbackTest {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257;
    private static final int A_CLSE = 0x45534c43;

    @Test
    public void withoutInjectorNoConnectAndNoShellFallback() throws Exception {
        IdentityStore identity = IdentityStore.generate("Phone");
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> fakeAdbd(server, commands));

        final CountDownLatch reconnecting = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean connectedSeen =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        ProtocolLog log = message -> System.out.println("[test] " + message);
        RemoteTV tv = RemoteTV.create(RemoteTV.ADB,
                InetAddress.getLoopbackAddress().getHostAddress(), server.getLocalPort(),
                "Test phone", identity, log, new RemoteTV.Listener() {
                    @Override public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.CONNECTED) {
                            connectedSeen.set(true);
                        }
                        if (state == RemoteTV.State.RECONNECTING
                                || state == RemoteTV.State.DISCONNECTED
                                || state == RemoteTV.State.CONNECTION_LOST) {
                            reconnecting.countDown();
                        }
                    }
                    @Override public void onIdentityChanged() { }
                    @Override public void onVoiceStarted() { }
                    @Override public void onVoiceStopped() { }
                    @Override public void onVoiceFailed(String reason) { }
                });
        try {
            assertFalse(tv.supportsVoice());
            assertFalse("трекпад гонится клавишами", tv.supportsTouchpad());
            assertFalse("мышь только с инжектором", tv.supportsMouse());
            assertFalse("голос только с инжектором", tv.supportsVoiceSearch());
            tv.connect();
            assertTrue("без инжектора — linkLost (переподключение), а не CONNECTED на фолбэке",
                    reconnecting.await(15, TimeUnit.SECONDS));
            assertFalse("CONNECTED быть не должно", connectedSeen.get());

            tv.pressKey(RemoteKey.DPAD_RIGHT);
            tv.commitText("hi", 1);
            Thread.sleep(300);
            assertFalse("shell-фолбэка нет: " + commands,
                    commands.stream().anyMatch(c -> c.startsWith("input ")));
        } finally {
            tv.close();
            pool.shutdownNow();
            server.close();
        }
    }

    /**
     * Инжекторный путь: dex ставится heredoc-сессией, клавиши уходят строками
     * в stdin app_process вместо shell_once на каждое нажатие.
     */
    @Test
    public void injectorPathSendsLinesWithoutShellSpawn() throws Exception {
        IdentityStore identity = IdentityStore.generate("Phone");
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        final List<String> shellCommands = Collections.synchronizedList(new ArrayList<>());
        final List<String> dexLines = Collections.synchronizedList(new ArrayList<>());
        final List<String> injected = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> fakeAdbdWithSessions(server, shellCommands, dexLines, injected));

        final CountDownLatch connected = new CountDownLatch(1);
        RemoteTV tv = RemoteTV.create(RemoteTV.ADB,
                InetAddress.getLoopbackAddress().getHostAddress(), server.getLocalPort(),
                "Test phone", identity, message -> System.out.println("[inj] " + message),
                new RemoteTV.Listener() {
                    @Override public void onState(RemoteTV.State state, String detail) {
                        if (state == RemoteTV.State.CONNECTED) {
                            connected.countDown();
                        }
                    }
                    @Override public void onIdentityChanged() { }
                    @Override public void onVoiceStarted() { }
                    @Override public void onVoiceStopped() { }
                    @Override public void onVoiceFailed(String reason) { }
                });
        try {
            tv.connect();
            assertTrue("CONNECTED (injector)", connected.await(10, TimeUnit.SECONDS));

            assertTrue("mouse supported with injector", tv.supportsMouse());
            assertTrue("voice search supported with injector", tv.supportsVoiceSearch());
            tv.pressKey(RemoteKey.DPAD_RIGHT);
            tv.releaseKey(RemoteKey.DPAD_RIGHT);
            tv.commitText("hi", 1);
            tv.mouseMove(0.25f, -0.5f);
            tv.mouseClick();
            tv.mouseWheel(2);
            tv.launchAssistant();
            // K219U идёт последним: дождавшись его, знаем, что пришли все строки выше.
            long deadline = System.currentTimeMillis() + 5000;
            while (!injected.contains("K219U") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue("key down line: " + injected, injected.contains("K22D"));
            assertTrue("key up line: " + injected, injected.contains("K22U"));
            assertTrue("text line: " + injected, injected.contains("PaGk="));
            assertTrue("mouse move line: " + injected, injected.contains("M0.25,-0.5"));
            assertTrue("mouse click line: " + injected, injected.contains("B"));
            assertTrue("mouse wheel line: " + injected, injected.contains("W2"));
            assertTrue("assist lines: " + injected,
                    injected.contains("K219D") && injected.contains("K219U"));
            assertFalse("no input shell spawn on injector path: " + shellCommands,
                    shellCommands.contains("input keyevent 22"));
            assertTrue("dex delivered via printf|base64 shell command",
                    shellCommands.stream().anyMatch(c -> c.startsWith("printf %s '")
                            && c.contains("base64 -d > /data/local/tmp/atv-inject.dex")));
        } finally {
            tv.close();
            pool.shutdownNow();
            server.close();
        }
    }

    /** adbd с сессиями: разовые shell-команды как обычно, "shell:" и app_process — постоянные. */
    private static void fakeAdbdWithSessions(ServerSocket server, List<String> shellCommands,
                                             List<String> dexLines, List<String> injected) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            read(in);
            byte[] token = new byte[20];
            for (int i = 0; i < token.length; i++) {
                token[i] = (byte) (i + 3);
            }
            send(out, A_AUTH, 1, 0, token);
            read(in);
            send(out, A_CNXN, 0x01000001, 256 * 1024,
                    "device::\0".getBytes(StandardCharsets.ISO_8859_1));
            int nextDeviceLocal = 10;
            boolean[] dexWritten = {false};
            while (true) {
                Packet packet = read(in);
                if (packet.command == A_OPEN) {
                    String service = new String(packet.payload, StandardCharsets.UTF_8)
                            .replace("\0", "");
                    int hostLocal = packet.arg0;
                    int deviceLocal = nextDeviceLocal++;
                    send(out, A_OKAY, deviceLocal, hostLocal, new byte[0]);
                    if (service.equals("shell:")) {
                        // запись dex heredoc-ом: строки копим до CLSE от клиента
                        while (true) {
                            Packet p = read(in);
                            if (p.command == A_WRTE) {
                                for (String line : new String(p.payload,
                                        StandardCharsets.UTF_8).split("\n")) {
                                    if (!line.isEmpty()) {
                                        dexLines.add(line);
                                        if (line.equals("ATV_EOF")) {
                                            dexWritten[0] = true;
                                        }
                                        if (line.contains("inj.port")) {
                                            send(out, A_WRTE, deviceLocal, packet.arg0,
                                                    "37123\nATV_DONE\n".getBytes(StandardCharsets.UTF_8));
                                        } else if (line.contains("ATV_READY")) {
                                            send(out, A_WRTE, deviceLocal, packet.arg0,
                                                    "ATV_READY\n".getBytes(StandardCharsets.UTF_8));
                                        }
                                    }
                                }
                            } else if (p.command == A_CLSE) {
                                send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                                break;
                            }
                        }
                    } else if (service.startsWith("tcp:")) {
                        System.out.println("[fake] tcp branch, sending greeting");
                        send(out, A_WRTE, deviceLocal, packet.arg0,
                                "R\n".getBytes(StandardCharsets.UTF_8));
                        // инжектор: строки команд до CLSE/разрыва
                        while (true) {
                            Packet p = read(in);
                            if (p.command == A_WRTE) {
                                for (String line : new String(p.payload,
                                        StandardCharsets.UTF_8).split("\n")) {
                                    if (!line.isEmpty()) {
                                        injected.add(line);
                                        send(out, A_WRTE, deviceLocal, packet.arg0,
                                                "A\n".getBytes(StandardCharsets.UTF_8));
                                    }
                                }
                            } else if (p.command == A_CLSE) {
                                send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                                break;
                            }
                        }
                    } else if (service.contains("app_process")) {
                        System.out.println("[fake] app_process branch, sending PORT");
                        send(out, A_WRTE, deviceLocal, packet.arg0,
                                "PORT 37123\n".getBytes(StandardCharsets.UTF_8));
                        // holder остаётся открытой: встречные пакеты съедает внешний цикл
                    } else {
                        String command = service.startsWith("shell:")
                                ? service.substring("shell:".length()) : service;
                        if (command.startsWith("printf %s '")) {
                            dexWritten[0] = true;
                        }
                        shellCommands.add(command);
                        byte[] reply = command.startsWith("cat /data/local/tmp/inj.port")
                                ? "37123\n".getBytes(StandardCharsets.UTF_8)
                                : command.startsWith("test -s") && dexWritten[0]
                                ? "ok\n".getBytes(StandardCharsets.UTF_8) : new byte[0];
                        send(out, A_WRTE, deviceLocal, hostLocal, reply);
                        send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                    }
                }
            }
        } catch (Exception ignored) {
            // тест закрыл соединение
        }
    }

    /** adbd: CNXN → AUTH(token) → принимаем подпись → CNXN; дальше обслуживаем shell-сервисы. */
    private static void fakeAdbd(ServerSocket server, List<String> commands) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            read(in); // CNXN клиента
            byte[] token = new byte[20];
            for (int i = 0; i < token.length; i++) {
                token[i] = (byte) (i + 3);
            }
            send(out, A_AUTH, 1, 0, token);
            read(in); // AUTH signature
            send(out, A_CNXN, 0x01000001, 256 * 1024,
                    "device::\0".getBytes(StandardCharsets.ISO_8859_1));
            while (true) {
                Packet packet;
                try {
                    packet = read(in);
                } catch (Exception closed) {
                    return;
                }
                if (packet.command == A_OPEN) {
                    String service = new String(packet.payload, StandardCharsets.UTF_8)
                            .replace("\0", "");
                    if (service.startsWith("shell:")) {
                        commands.add(service.substring("shell:".length()));
                    }
                    int hostLocal = packet.arg0;
                    int deviceLocal = 9;
                    send(out, A_OKAY, deviceLocal, hostLocal, new byte[0]);
                    send(out, A_WRTE, deviceLocal, hostLocal, new byte[0]);
                    send(out, A_CLSE, deviceLocal, hostLocal, new byte[0]);
                } else if (packet.command == A_CLSE) {
                    // подтверждение закрытия от клиента — просто игнорируем
                }
            }
        } catch (Exception ignored) {
            // тест закрыл соединение
        }
    }

    private static final class Packet {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        Packet(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }

    private static Packet read(DataInputStream in) throws Exception {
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
        return new Packet(command, arg0, arg1, payload);
    }

    private static void send(DataOutputStream out, int command, int arg0, int arg1,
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
}
