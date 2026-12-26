/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import io.github.dimzon.atvremote.core.ProtocolLog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;

/**
 * Живая проверка TLS-ADB с ПК (не для CI):
 *
 * <pre>
 * 1) Сопряжение по 6-значному коду из окна «Pair device with pairing code»:
 *    ./gradlew :core-protocol:tlsAdbLive --args="--host 192.168.1.162 --pair-port 33301 --code 410921 --key-file tlsadb.key"
 *
 * 2) Подключение по STLS-порту из экрана «Беспроводная отладка» (или STLS на 5555):
 *    ./gradlew :core-protocol:tlsAdbLive --args="--host 192.168.1.162 --connect-port 41593 --key-file tlsadb.key --cmd getprop ro.build.version.release"
 * </pre>
 *
 * Приватный ключ сохраняется в {@code --key-file} — его адbd запоминает при pairing-е,
 * и следующий коннект по STLS должен пройти тем же ключом.
 */
public final class TlsAdbLive {
    public static void main(String[] args) throws Exception {
        String host = null;
        Integer pairPort = null;
        Integer connectPort = null;
        String code = null;
        String keyFile = "tlsadb.key";
        String cmd = "getprop ro.build.version.release";
        // Gradle --args="..." разбивает по пробелам: пересобираем хвост --cmd <команда ...>.
        java.util.List<String> norm = new java.util.ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--cmd")) {
                StringBuilder sb = new StringBuilder();
                for (int j = i + 1; j < args.length; j++) {
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(args[j]);
                }
                norm.add("--cmd");
                norm.add(sb.toString());
                break;
            }
            norm.add(args[i]);
        }
        args = norm.toArray(new String[0]);
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--host": host = args[++i]; break;
                case "--pair-port": pairPort = Integer.parseInt(args[++i]); break;
                case "--connect-port": connectPort = Integer.parseInt(args[++i]); break;
                case "--code": code = args[++i]; break;
                case "--key-file": keyFile = args[++i]; break;
                case "--cmd": cmd = args[++i]; break;
                default: throw new IllegalArgumentException("Unknown arg " + args[i]);
            }
        }
        if (host == null) {
            throw new IllegalArgumentException("--host is required");
        }
        Path keyPath = Paths.get(keyFile);
        AdbTlsIdentity identity;
        if (Files.exists(keyPath)) {
            identity = AdbTlsIdentity.fromBytes(Files.readAllBytes(keyPath));
            System.out.println("Loaded identity from " + keyPath);
        } else {
            identity = AdbTlsIdentity.generate("atv-remote");
            Files.write(keyPath, identity.toBytes(),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            System.out.println("Saved new identity to " + keyPath);
        }

        if (pairPort != null) {
            if (code == null) {
                throw new IllegalArgumentException("--code is required with --pair-port");
            }
            AdbTlsPairing.Result r = AdbTlsPairing.pair(host, pairPort, code, identity,
                    "atv-remote");
            System.out.println("PAIR ok=" + r.ok + " detail=" + r.detail + " guid=" + r.deviceGuid);
            if (!r.ok) {
                System.exit(1);
            }
        }

        if (connectPort != null) {
            ProtocolLog log = message -> System.out.println("[tls-adb] " + message);
            try (AdbTlsConnection connection = AdbTlsConnection.connect(host, connectPort,
                    identity, log)) {
                String out = connection.shell(cmd);
                System.out.println("SHELL cmd=" + cmd + " -> " + out.trim());
            }
        }
    }
}
