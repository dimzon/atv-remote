/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import java.io.IOException;
import java.lang.reflect.Method;
import javax.net.ssl.SSLSocket;

/**
 * Экспорт keying material TLS-сеанса (RFC 5705/8446, label "adb-label\0", 64 байта).
 * Порядок поиска API:
 *   1. android.net.ssl.SSLSockets.exportKeyingMaterial (Android 12+);
 *   2. com.android.org.conscrypt.Conscrypt.exportKeyingMaterial (старый Android, стабильный private API);
 *   3. JSSE KeyingMaterialExporter (Java 25+, десктопная JVM для тестов).
 */
final class TlsKeyingMaterial {
    private TlsKeyingMaterial() {
    }

    static byte[] export(SSLSocket socket, String label, int length) throws IOException {
        // Android 12+: публичный API в android.net.ssl.SSLSockets
        try {
            Class<?> cls = Class.forName("android.net.ssl.SSLSockets");
            Method m = cls.getMethod("exportKeyingMaterial",
                    SSLSocket.class, String.class, byte[].class, int.class);
            byte[] out = (byte[]) m.invoke(null, socket, label, null, length);
            if (out != null) {
                return out;
            }
        } catch (ClassNotFoundException ignored) {
            // ниже — Conscrypt/JSSE
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // пробуем следующий путь
        }
        // Старые Android (TLS 1.3 с API 29+): Conscrypt private API (стабильный, используется libadb-android).
        try {
            Class<?> cls = Class.forName("com.android.org.conscrypt.Conscrypt");
            Method m = cls.getMethod("exportKeyingMaterial",
                    SSLSocket.class, String.class, byte[].class, int.class);
            byte[] out = (byte[]) m.invoke(null, socket, label, null, length);
            if (out != null) {
                return out;
            }
        } catch (ClassNotFoundException ignored) {
            // не Android: пробуем JSSE
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        // Десктопная JVM (Java 25+): ExtendedSSLSession.exportKeyingMaterialData(label, context, length)
        try {
            Object session = socket.getSession();
            if (session instanceof javax.net.ssl.ExtendedSSLSession) {
                Method exporter = javax.net.ssl.ExtendedSSLSession.class.getMethod(
                        "exportKeyingMaterialData", String.class, byte[].class, int.class);
                byte[] out = (byte[]) exporter.invoke(session, label, null, length);
                if (out != null) {
                    return out;
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        throw new IOException("TLS keying material export not available");
    }
}
