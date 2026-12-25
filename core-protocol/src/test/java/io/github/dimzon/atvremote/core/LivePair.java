/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Живая проверка протокола на настоящем ТВ без Android (не JUnit-тест, сеть не в CI):
 * тот же {@link RemoteTV}, что создаёт приложение, — сопряжение, канал управления и голос.
 *
 * <pre>
 * gradlew :core-protocol:livePair --args="--host &lt;ip&gt; [--port 6466] [--identity f]
 *     [--pin-file f] [--pin-timeout 120] [--name n] [--no-pair] [--key keyCode]
 *     [--swipe dx,dy] [--interactive] [--hold seconds] [--voice [--voice-wav f.wav]]
 *     [--compose text]"
 * </pre>
 *
 * Код с экрана ТВ вводится с консоли или появляется в {@code --pin-file} (например, от OCR
 * скриншота), пока диалог сопряжения на ТВ остаётся на переднем плане: сервис ТВ отменяет
 * сессию (generic 400), как только диалог с кодом уходит с экрана.
 *
 * <p>Код выхода: 0 — ТВ подтвердил конфигурацию (состояние CONNECTED).
 */
public final class LivePair {
    private static final String USAGE =
            "Usage: livePair --host <ip> [--port 6466] [--identity file] [--pin-file file]\n"
            + "                [--pin-timeout 120] [--name name] [--no-pair] [--key keyCode]\n"
            + "                [--keys csv] [--key-delay ms]\n"
            + "                [--swipe dx,dy] [--mouse dx,dy] [--moves dx,dy;dx,dy...] [--click] [--wheel n]\n"
            + "                [--interactive] [--hold seconds]\n"
            + "                [--voice [--voice-wav file.wav]] [--compose text] [--protocol v1|v2|ugoos|cetus|zank|adb|droidmote]";

    /** Флаги без значения; остальные опции — «--ключ значение». */
    private static final Set<String> FLAGS = Set.of("--no-pair", "--interactive", "--voice", "--click");

    private LivePair() {
    }

    public static void main(String[] rawArgs) throws Exception {
        Map<String, String> args = parse(rawArgs);
        String host = args.get("--host");
        if (host == null) {
            System.err.println(USAGE);
            System.exit(2);
        }
        String protocolArg = args.getOrDefault("--protocol", RemoteTV.LEGACY);
        boolean adb = RemoteTV.ADB.equals(protocolArg);
        String defaultPort = adb ? "5555"
                : RemoteTV.DROIDMOTE.equals(protocolArg) ? "2302" : "6466";
        int port = Integer.parseInt(args.getOrDefault("--port", defaultPort));
        Path identityFile = Paths.get(args.getOrDefault("--identity", "build/live/identity.bin"));
        String name = args.getOrDefault("--name", "ATV Remote (JVM)");
        String protocol = args.getOrDefault("--protocol", RemoteTV.LEGACY);
        String voiceWav = args.get("--voice-wav");
        boolean voice = args.containsKey("--voice") || voiceWav != null;

        IdentityStore identity = loadOrCreate(identityFile, name);
        Session session = new Session(identityFile, identity);
        session.voiceWav = voiceWav;
        RemoteTV tv = RemoteTV.create(protocol, host, port, name, identity,
                System.out::println, session);
        session.tv = tv;

        if (args.containsKey("--interactive")) {
            tv.setActive(true); // как экран пульта на переднем плане
        }
        int staySeconds = Integer.parseInt(args.getOrDefault("--stay", "0"));
        if (args.containsKey("--no-pair")) {
            tv.connect();
        } else {
            tv.startPairing(pinSupplier(args));
        }
        if (!session.connected.await(130, TimeUnit.SECONDS)) {
            System.out.println("RESULT: not connected — " + tv.state() + " " + tv.detail()
                    + " after " + msSince(session.started) + " ms");
            tv.close();
            System.exit(1);
        }

        List<Integer> keyCodes = new ArrayList<>();
        String key = args.get("--key");
        if (key != null) {
            keyCodes.add(Integer.parseInt(key.trim()));
        }
        String keysCsv = args.get("--keys");
        if (keysCsv != null) {
            for (String part : keysCsv.split(",")) {
                if (!part.trim().isEmpty()) {
                    keyCodes.add(Integer.parseInt(part.trim()));
                }
            }
        }
        long keyDelayMs = Long.parseLong(args.getOrDefault("--key-delay", "300"));
        for (int keyCode : keyCodes) {
            RemoteKey remoteKey = RemoteKey.fromAndroidCode(keyCode);
            if (remoteKey != null) {
                tv.pressKey(remoteKey);
                tv.releaseKey(remoteKey);
            } else {
                tv.sendKeyEvent(RemoteTV.ACTION_DOWN, keyCode);
                tv.sendKeyEvent(RemoteTV.ACTION_UP, keyCode);
            }
            System.out.println("KEY sent: " + keyCode);
            if (keyDelayMs > 0) {
                Thread.sleep(keyDelayMs);
            }
        }
        int[] swipe = swipe(args.get("--swipe"));
        if (swipe != null) {
            swipe(tv, swipe[0], swipe[1]);
            System.out.println("SWIPE sent: " + swipe[0] + "," + swipe[1]);
        }
        String mouse = args.get("--mouse");
        if (mouse != null) {
            String[] parts = mouse.split(",");
            float dx = Float.parseFloat(parts[0].trim());
            float dy = Float.parseFloat(parts[1].trim());
            tv.mouseMove(dx, dy);
            System.out.println("MOUSE moved: " + dx + "," + dy);
        }
        String moves = args.get("--moves");
        if (moves != null) {
            // Несколько mouseMove подряд: RemoteTV.mouseMove схлопывает их в один
            // пакет, пока executor не забрал предыдущий (проверка батчинга живьём).
            for (String part : moves.split(";")) {
                if (part.trim().isEmpty()) {
                    continue;
                }
                String[] pair = part.split(",");
                float dx = Float.parseFloat(pair[0].trim());
                float dy = Float.parseFloat(pair[1].trim());
                tv.mouseMove(dx, dy);
            }
            System.out.println("MOUSE batch queued: " + moves);
        }
        if (args.containsKey("--click")) {
            tv.mouseClick();
            System.out.println("MOUSE click sent");
        }
        String wheel = args.get("--wheel");
        if (wheel != null) {
            tv.mouseWheel(Integer.parseInt(wheel.trim()));
            System.out.println("MOUSE wheel sent: " + wheel.trim());
        }
        if (voice) {
            Thread.sleep(2000); // дать ТВ применить set_active, как при живом нажатии кнопки
            tv.startVoiceSearch();
            System.out.println("VOICE requested after " + msSince(session.started) + " ms");
            if (voiceWav != null) {
                // Ждём START_VOICE от ТВ: без него микрофон ещё закрыт. Поток WAV
                // сам остановит сессию после последнего чанка.
                if (!session.voiceDone.await(30, TimeUnit.SECONDS)) {
                    System.out.println("VOICE_WAV timeout waiting for TV microphone");
                }
            } else {
                Thread.sleep(500);
            }
        }
        String compose = args.get("--compose");
        if (compose != null) {
            // Ждём SHOWIME (ТВ открывает поле ввода сам, когда его IME выбран), зеркалим текст.
            compose(session, tv, compose,
                    Integer.parseInt(args.getOrDefault("--hold", "10")));
        }
        Thread.sleep(500);
        tv.stopVoiceSearch();
        Thread.sleep(500);
        if (staySeconds > 0) {
            // Держать сессию открытой (--stay N): живые эксперименты с uinput-мостом ТВ.
            System.out.println("STAY " + staySeconds + "s");
            Thread.sleep(staySeconds * 1000L);
        }
        System.out.println("RESULT: " + tv.state() + " after " + msSince(session.started) + " ms");
        tv.close();
        System.exit(0);
    }

    /**
     * {@code --compose text}: ждать SHOWIME до таймаута, ввести текст composing-текстом,
     * подержать поле, затем очистить и завершить composing. Таймаут в секундах.
     */
    private static void compose(Session session, RemoteTV tv, String text, int timeoutSeconds)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (session.imeInfo == null && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        ImeInfo info = session.imeInfo;
        if (info == null) {
            System.out.println("COMPOSE: no SHOWIME within " + timeoutSeconds + " s");
            return;
        }
        System.out.println("SHOWIME after " + msSince(session.started) + " ms: " + info);
        tv.setComposingText(text, 1);
        System.out.println("COMPOSE: setComposingText(\"" + text + "\") sent");
        Thread.sleep(3000); // подержать текст в поле, чтобы снять скриншот
        tv.setComposingText("", 1);
        tv.finishComposingText();
        System.out.println("COMPOSE: cleared and finished after " + msSince(session.started) + " ms");
    }

    /** Печатает события ТВ; моменты рукопожатий видны по отметкам времени. */
    private static final class Session implements RemoteTV.Listener {
        final long started = System.nanoTime();
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch voiceDone = new CountDownLatch(1);
        final Path identityFile;
        final IdentityStore identity;
        volatile RemoteTV tv;
        volatile String voiceWav;
        volatile ImeInfo imeInfo;

        Session(Path identityFile, IdentityStore identity) {
            this.identityFile = identityFile;
            this.identity = identity;
        }

        @Override
        public void onState(RemoteTV.State state, String detail) {
            System.out.println("STATE " + state + (detail.isEmpty() ? "" : " (" + detail + ")")
                    + " after " + msSince(started) + " ms");
            if (state == RemoteTV.State.CONNECTED) {
                connected.countDown();
            }
        }

        @Override
        public void onShowIme(ImeInfo info) {
            imeInfo = info;
            System.out.println("TV asked for input after " + msSince(started) + " ms"
                    + (info == null ? "" : ": " + info));
        }

        @Override
        public void onHideIme() {
            System.out.println("TV closed the input field after " + msSince(started) + " ms");
        }

        @Override
        public void onIdentityChanged() {
            // Сертификат ТВ появился в identity: сохраняем, чтобы следующие запуски
            // подключались без сопряжения (как ConnectionService.saveIdentity).
            System.out.println("PAIRED: TV certificate trusted after " + msSince(started) + " ms");
            try {
                Files.write(identityFile, identity.serialize());
            } catch (Exception e) {
                System.out.println("Identity save failed: " + e);
            }
        }

        @Override
        public void onVoiceStarted() {
            System.out.println("TV opened our microphone after " + msSince(started) + " ms");
            String wav = voiceWav;
            if (wav != null) {
                new Thread(() -> {
                    try {
                        streamWav(tv, wav);
                    } catch (Exception e) {
                        System.out.println("VOICE_WAV failed: " + e);
                    } finally {
                        voiceDone.countDown();
                    }
                }, "atv-live-voice").start();
            }
        }

        @Override
        public void onVoiceStopped() {
            System.out.println("Voice stopped after " + msSince(started) + " ms");
        }

        @Override
        public void onVoiceFailed(String reason) {
            System.out.println("Voice failed: " + reason + " after " + msSince(started) + " ms");
        }
    }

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

    private static RemoteTV.PinSupplier pinSupplier(Map<String, String> args) {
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

    /** {@code --swipe dx,dy} — синтетический свайп по трекпаду (пиксели). */
    private static int[] swipe(String arg) {
        if (arg == null) {
            return null;
        }
        String[] parts = arg.split(",");
        return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
    }

    // android.view.MotionEvent: ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2.
    private static final int ACTION_DOWN = RemoteTV.ACTION_DOWN;
    private static final int ACTION_UP = RemoteTV.ACTION_UP;
    private static final int ACTION_MOVE = RemoteTV.ACTION_MOVE;

    /**
     * Свайп как с трекпада: DOWN, MOVE на (dx, dy), UP; время записей в мс, координаты в пикселях
     * (density 1.0). В режиме INPUT_MODE_VIRTUAL_REMOTE ТВ превращает его в нажатие D-pad
     * (порог 10 единиц); тап без движения — это DPAD_CENTER, поэтому для проверки годится только свайп.
     */
    private static void swipe(RemoteTV tv, int dx, int dy) {
        long t = System.currentTimeMillis();
        int[] id = {0};
        tv.motion(ACTION_DOWN, id, new Touch[]{touch(t, 500f, 500f)});
        tv.motion(ACTION_MOVE, id, new Touch[]{touch(t + 16, 500f + dx, 500f + dy)});
        tv.motion(ACTION_UP, id, new Touch[]{touch(t + 32, 500f + dx, 500f + dy)});
    }

    private static Touch touch(long time, float x, float y) {
        return new Touch(time, new float[]{x}, new float[]{y});
    }

    /** 100 мс звука: как в приложении (VoiceRecorder). */
    private static final int VOICE_CHUNK_MS = 100;

    /**
     * {@code --voice-wav}: вместо микрофона отправить ТВ этот WAV в реальном темпе и закончить
     * запись. Так с ПК видно, принимает ли распознаватель ТВ звук этого формата.
     */
    private static void streamWav(RemoteTV tv, String file) throws IOException, InterruptedException {
        byte[] wav = Files.readAllBytes(Paths.get(file));
        RemoteTV.VoiceFormat format = tv.voiceFormat();
        ByteBuffer riff = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        int dataOffset = -1;
        int dataLength = 0;
        for (int pos = 12; pos + 8 <= riff.capacity(); ) {
            riff.position(pos);
            byte[] id = new byte[4];
            riff.get(id);
            int length = riff.getInt();
            if (Arrays.equals(id, "fmt ".getBytes(StandardCharsets.US_ASCII))) {
                // PCM=1, каналы, частота, биты на сэмпл — ровно то, что мы объявляем в VOICE_CONFIG.
                if (riff.getShort() != 1 || riff.getShort() != format.channels
                        || riff.getInt() != format.sampleRate
                        || riff.getShort(pos + 8 + 14) != format.bitsPerSample) {
                    throw new IOException(file + ": need " + format.sampleRate + " Hz, "
                            + format.channels + " channel(s), PCM" + format.bitsPerSample);
                }
            } else if (Arrays.equals(id, "data".getBytes(StandardCharsets.US_ASCII))) {
                dataOffset = pos + 8;
                dataLength = Math.min(length, riff.capacity() - dataOffset);
                break;
            }
            pos += 8 + length + (length & 1);
        }
        if (dataOffset < 0) {
            throw new IOException(file + ": no data chunk");
        }
        int chunkBytes = format.bytesPer(VOICE_CHUNK_MS);
        long started = System.nanoTime();
        for (int offset = 0; offset < dataLength; offset += chunkBytes) {
            long due = offset * VOICE_CHUNK_MS / chunkBytes; // реальный темп: 100 мс на чанк
            long wait = due - msSince(started);
            if (wait > 0) {
                Thread.sleep(wait);
            }
            tv.sendVoice(Arrays.copyOfRange(wav, dataOffset + offset,
                    dataOffset + offset + Math.min(chunkBytes, dataLength - offset)));
        }
        tv.stopVoiceSearch();
        System.out.println("VOICE_WAV sent: " + dataLength + " bytes in " + msSince(started) + " ms");
    }

    private static long msSince(long startedNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }
}
