/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote.core;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLSocket;

/**
 * Живая проверка протокола на настоящем ТВ без Android (не JUnit-тест, сеть не в CI):
 * сопряжение на порту+1, затем канал управления (CONFIGURE_SUCCESS + PING/PONG).
 *
 * <pre>
 * gradlew :core-protocol:livePair --args="--host &lt;ip&gt; [--port 6466] [--identity f]
 *     [--pin-file f] [--pin-timeout 120] [--name n] [--no-pair] [--key keyCode]
 *     [--swipe dx,dy] [--interactive] [--hold seconds]"
 * </pre>
 *
 * Код с экрана ТВ вводится с консоли или появляется в {@code --pin-file} (например, от OCR
 * скриншота), пока диалог сопряжения на ТВ остаётся на переднем плане: сервис ТВ отменяет
 * сессию (generic 400), как только диалог с кодом уходит с экрана.
 */
public final class LivePair {
    private static final String USAGE =
            "Usage: livePair --host <ip> [--port 6466] [--identity file] [--pin-file file]\n"
            + "                [--pin-timeout 120] [--name name] [--no-pair] [--key keyCode]\n"
            + "                [--swipe dx,dy] [--interactive] [--hold seconds]";

    private LivePair() {
    }

    public static void main(String[] rawArgs) throws Exception {
        Map<String, String> args = parse(rawArgs);
        String host = args.get("--host");
        if (host == null) {
            System.err.println(USAGE);
            System.exit(2);
        }
        int port = Integer.parseInt(args.getOrDefault("--port", "6466"));
        Path identityFile = Paths.get(args.getOrDefault("--identity", "build/live/identity.bin"));
        String name = args.getOrDefault("--name", "ATV Remote (JVM)");
        String deviceKey = host + ":" + port;
        ProtocolLog log = System.out::println;

        IdentityStore identity = loadOrCreate(identityFile, name);
        InetAddress address = InetAddress.getByName(host);

        if (!args.containsKey("--no-pair")) {
            SSLSocket socket = LegacyTls.connect(address, port + 1, identity, true, deviceKey,
                    15000, log);
            try {
                PoloClient polo = new PoloClient(socket, name, name, pinSupplier(args), log);
                identity.rememberServer(deviceKey, polo.pair());
                save(identityFile, identity);
                System.out.println("PAIRED: " + host + " (TV certificate trusted)");
            } finally {
                socket.close();
            }
        }
        System.exit(controlChannel(address, port, deviceKey, identity, name, log,
                args.get("--key"), swipe(args.get("--swipe")), args.containsKey("--interactive"),
                Integer.parseInt(args.getOrDefault("--hold", "0"))));
    }

    /** {@code --swipe dx,dy} — синтетический свайп по трекпаду (пиксели). */
    private static int[] swipe(String arg) {
        if (arg == null) {
            return null;
        }
        String[] parts = arg.split(",");
        return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
    }

    /** Флаги без значения (--no-pair, --interactive); остальные опции — «--ключ значение». */
    private static final Set<String> FLAGS = Set.of("--no-pair", "--interactive");

    private static Map<String, String> parse(String[] rawArgs) {
        Map<String, String> args = new HashMap<>();
        for (int i = 0; i < rawArgs.length; i++) {
            String option = rawArgs[i].trim();
            if (FLAGS.contains(option)) {
                args.put(option, "true");
            } else if (i + 1 < rawArgs.length) {
                args.put(option, rawArgs[++i].trim());
            }
        }
        return args;
    }

    private static IdentityStore loadOrCreate(Path file, String name) throws Exception {
        if (Files.exists(file)) {
            System.out.println("Identity: " + file);
            return IdentityStore.restore(Files.readAllBytes(file));
        }
        IdentityStore identity = IdentityStore.generate(name);
        save(file, identity);
        System.out.println("Identity generated: " + file);
        return identity;
    }

    private static void save(Path file, IdentityStore identity) throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, identity.serialize());
    }

    private static PoloClient.PinSupplier pinSupplier(Map<String, String> args) {
        String pinFile = args.get("--pin-file");
        int timeout = Integer.parseInt(args.getOrDefault("--pin-timeout", "120"));
        return () -> {
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
                if (pinFile != null) {
                    System.out.println("PIN REQUIRED: waiting for the code in " + pinFile);
                    Path path = Paths.get(pinFile);
                    while (System.nanoTime() < deadline) {
                        if (Files.exists(path)) {
                            String pin = new String(Files.readAllBytes(path), StandardCharsets.UTF_8).trim();
                            if (!pin.isEmpty()) {
                                return pin;
                            }
                        }
                        Thread.sleep(200);
                    }
                    return null;
                }
                System.out.println("PIN REQUIRED: enter the code shown on the TV");
                FutureTask<String> line = new FutureTask<>(() -> new BufferedReader(
                        new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine());
                new Thread(line, "atv-live-pin").start();
                try {
                    return line.get(timeout, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    return null;
                }
            } catch (Exception e) {
                return null;
            }
        };
    }

    /**
     * @param holdSeconds сколько оставаться на связи после CONFIGURE_SUCCESS: за это время видно
     *                    keepalive (PING ТВ → наш PONG), не трогая ничего на экране.
     * @return код выхода процесса: 0 — CONFIGURE_SUCCESS получен.
     */
    private static int controlChannel(InetAddress address, int port, String deviceKey,
                                      IdentityStore identity, String name, ProtocolLog log,
                                      String key, int[] swipe, boolean interactive, int holdSeconds)
            throws Exception {
        CountDownLatch finished = new CountDownLatch(1);
        long started = System.nanoTime();
        RemoteClient[] holder = new RemoteClient[1];
        String[] result = {"timeout"};
        int[] serverPings = {0};
        PacketCodec codec = new PacketCodec();
        RemoteClient client = new RemoteClient(address, port, deviceKey, identity, log,
                new RemoteClient.Listener() {
                    @Override
                    public void onConnected() {
                        holder[0].send(codec.configureVirtualRemote(name));
                    }

                    @Override
                    public void onPacket(PacketCodec.Packet packet) {
                        if (packet.type == PacketCodec.MT_PING) {
                            serverPings[0]++; // RemoteClient уже ответил PONG
                            return;
                        }
                        try {
                            if (packet.type == PacketCodec.MT_CONFIGURE_SUCCESS) {
                                System.out.println("CONFIGURE_SUCCESS " + describe(packet.payload));
                                result[0] = "ok";
                                finished.countDown();
                            } else if (packet.type == PacketCodec.MT_CONFIGURE_FAILURE) {
                                result[0] = "CONFIGURE_FAILURE reason=" + new DataInputStream(
                                        new ByteArrayInputStream(packet.payload)).readInt();
                                finished.countDown();
                            }
                        } catch (IOException e) {
                            result[0] = e.toString();
                            finished.countDown();
                        }
                    }

                    @Override
                    public void onPairingNeeded() {
                        result[0] = "not paired";
                        finished.countDown();
                    }

                    @Override
                    public void onError(String message) {
                        result[0] = "error: " + message;
                        finished.countDown();
                    }

                    @Override
                    public void onDisconnected(String reason) {
                        result[0] = "disconnected: " + reason;
                        finished.countDown();
                    }
                });
        holder[0] = client;
        if (interactive) {
            client.setInteractive(true);
        }
        client.connectAsync();
        boolean ok = finished.await(20, TimeUnit.SECONDS) && "ok".equals(result[0]);
        if (ok) {
            System.out.println("CONFIGURED in " + msSince(started) + " ms");
            if (key != null) {
                holder[0].pressKey(Integer.parseInt(key.trim()));
                System.out.println("KEYEVENT sent (DOWN+UP): " + key.trim());
            }
            if (swipe != null) {
                swipe(holder[0], swipe[0], swipe[1]);
                System.out.println("SWIPE sent: " + swipe[0] + "," + swipe[1]);
            }
            Thread.sleep(holdSeconds * 1000L);
        }
        System.out.println("CONTROL " + result[0] + " in " + msSince(started)
                + " ms; server PINGs answered: " + serverPings[0]);
        client.close();
        return ok && "ok".equals(result[0]) ? 0 : 1;
    }

    // android.view.MotionEvent: ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2.
    private static final int ACTION_DOWN = 0;
    private static final int ACTION_UP = 1;
    private static final int ACTION_MOVE = 2;

    /**
     * Свайп как с трекпада: DOWN, MOVE на (dx, dy), UP; время записей в мс, координаты в пикселях
     * (density 1.0). В режиме INPUT_MODE_VIRTUAL_REMOTE ТВ превращает его в нажатие D-pad
     * (порог 10 единиц); тап без движения — это DPAD_CENTER, поэтому для проверки годится только свайп.
     */
    private static void swipe(RemoteClient client, int dx, int dy) {
        PacketCodec codec = new PacketCodec();
        long t = System.currentTimeMillis();
        int[] id = {0};
        client.send(codec.motionEvent(ACTION_DOWN, id, new PacketCodec.Touch[]{touch(t, 500f, 500f)}));
        client.send(codec.motionEvent(ACTION_MOVE, id,
                new PacketCodec.Touch[]{touch(t + 16, 500f + dx, 500f + dy)}));
        client.send(codec.motionEvent(ACTION_UP, id,
                new PacketCodec.Touch[]{touch(t + 32, 500f + dx, 500f + dy)}));
    }

    private static PacketCodec.Touch touch(long time, float x, float y) {
        return new PacketCodec.Touch(time, new float[]{x}, new float[]{y});
    }

    /** [controllerNumber:int][name][fingerprint][id][manufacturer][model][sdk:int]. */
    private static String describe(byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        StringBuilder text = new StringBuilder("controller=").append(in.readInt());
        for (String label : new String[]{"name", "fingerprint", "id", "manufacturer", "model"}) {
            text.append(' ').append(label).append('=').append(readCharSequence(in));
        }
        return text.append(" sdk=").append(in.readInt()).toString();
    }

    private static String readCharSequence(DataInputStream in) throws IOException {
        if (in.readUnsignedByte() == 1) {
            return "null";
        }
        byte[] bytes = new byte[in.readInt()];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static long msSince(long startedNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }
}
