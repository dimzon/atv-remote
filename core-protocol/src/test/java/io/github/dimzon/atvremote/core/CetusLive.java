/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Живая проверка локального протокола CetusPlay без Android:
 * {@code gradlew :core-protocol:cetusLive --args="--host <ip> [--key 22] [--tap]"}
 */
public final class CetusLive {
    private CetusLive() {
    }

    public static void main(String[] args) throws Exception {
        String host = null;
        int key = 22; // DPAD_RIGHT
        int action = 0; // 0 — полное нажатие, 1/2 — вниз/вверх
        boolean tap = false;
        boolean discover = false;
        for (int i = 0; i < args.length; i++) {
            if ("--host".equals(args[i]) && i + 1 < args.length) {
                host = args[++i];
            } else if ("--key".equals(args[i]) && i + 1 < args.length) {
                key = Integer.parseInt(args[++i]);
            } else if ("--action".equals(args[i]) && i + 1 < args.length) {
                action = Integer.parseInt(args[++i]);
            } else if ("--tap".equals(args[i])) {
                tap = true;
            } else if ("--discover".equals(args[i])) {
                discover = true;
            }
        }
        if (host == null) {
            System.err.println("usage: --host <ip> [--key keyCode] [--action 0|1|2] [--tap] [--discover]");
            System.exit(2);
            return;
        }
        CetusClient client = new CetusClient(host);
        try {
            if (discover) {
                System.out.println("discovered CetusPlay TV: " + client.discover(3000));
                return;
            }
            String name = client.connect("Пассатижи (JVM)", 3000);
            System.out.println("connected to CetusPlay server: " + name);
            if (tap) {
                client.tap();
                System.out.println("tap sent");
            } else if (action == 0) {
                client.key(key);
                System.out.println("key " + key + " sent");
            } else {
                client.key(key, action);
                System.out.println("key " + key + " action " + action + " sent");
            }
        } finally {
            client.close();
        }
    }
}
