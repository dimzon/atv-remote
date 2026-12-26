/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.KeyManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Клиентская identity (RSA + самоподписанный сертификат) и хранилище доверенных сертификатов ТВ.
 * Никаких keystore/AndroidKeyStore/BouncyCastle — компактный собственный формат.
 */
public final class IdentityStore {
    private static final int MAGIC = 0x41545652; // "ATVR"
    private static final int VERSION = 1;
    private static final String ALIAS = "atvremote-remote";

    private PrivateKey privateKey;
    private X509Certificate certificate;
    private final Map<String, List<X509Certificate>> trusted = new LinkedHashMap<>();
    /** Общие ключи протоколов без сертификатов (Ugoos authKey по serial сервера). */
    private final Map<String, String> authKeys = new LinkedHashMap<>();

    private IdentityStore() {
    }

    public static IdentityStore generate(String deviceName) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048, new SecureRandom());
        KeyPair pair = generator.generateKeyPair();
        IdentityStore store = new IdentityStore();
        store.privateKey = pair.getPrivate();
        store.certificate = SelfSignedCert.generate(
                pair, deviceName, new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE));
        return store;
    }

    /** Собрать IdentityStore из готовой ключевой пары и сертификата (без trusted/keys). */
    public static IdentityStore of(KeyPair pair, X509Certificate certificate) {
        IdentityStore store = new IdentityStore();
        store.privateKey = pair.getPrivate();
        store.certificate = certificate;
        return store;
    }

    public X509Certificate certificate() {
        return certificate;
    }

    /**
     * Тот же RSA-ключ, что в сертификате, но сырой парой — для протоколов, которым нужен
     * ключ без TLS (ADB-авторизация подписывает им токен).
     */
    public KeyPair keyPair() {
        return new KeyPair(certificate.getPublicKey(), privateKey);
    }

    /** Добавить/заменить сертификат ТВ для данного ключа устройства (host:port). */
    public void rememberServer(String deviceKey, X509Certificate cert) {
        List<X509Certificate> list = trusted.computeIfAbsent(deviceKey, k -> new ArrayList<>());
        byte[] encoded = encoded(cert);
        list.removeIf(c -> Arrays.equals(encoded(c), encoded));
        list.add(cert);
    }

    /** Отпечаток последнего сохранённого сертификата ТВ для устройства. */
    public String fingerprintFor(String deviceKey) {
        java.util.List<X509Certificate> list = trusted.get(deviceKey);
        if (list == null || list.isEmpty()) {
            return "";
        }
        return fingerprint(list.get(list.size() - 1));
    }

    public void forgetServer(String deviceKey) {
        trusted.remove(deviceKey);
    }

    /** Сохранить авторизационный ключ устройства (Ugoos): 16 символов, AES-128-CTR. */
    public void rememberAuthKey(String deviceKey, String key) {
        authKeys.put(deviceKey, key);
    }

    /** Авторизационный ключ устройства или null. */
    public String authKeyFor(String deviceKey) {
        return authKeys.get(deviceKey);
    }

    /** Забыть ключ устройства (сервер его отверг): следующее сопряжение — по коду с ТВ. */
    public void forgetAuthKey(String deviceKey) {
        authKeys.remove(deviceKey);
    }

    /** Все когда-либо сохранённые сертификаты ТВ — доверие не привязано к адресу. */
    public java.util.List<X509Certificate> trustedCertificates() {
        java.util.List<X509Certificate> all = new ArrayList<>();
        for (java.util.List<X509Certificate> list : trusted.values()) {
            all.addAll(list);
        }
        return all;
    }

    public boolean isTrusted(X509Certificate cert) {
        byte[] encoded = encoded(cert);
        for (X509Certificate known : trustedCertificates()) {
            if (Arrays.equals(encoded(known), encoded)) {
                return true;
            }
        }
        return false;
    }

    /** Отпечаток сертификата — стабильная идентичность ТВ, не зависящая от IP. */
    public static String fingerprint(X509Certificate cert) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(cert.getEncoded());
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean isTrusted(String deviceKey, X509Certificate cert) {
        List<X509Certificate> list = trusted.get(deviceKey);
        if (list == null) {
            return false;
        }
        byte[] encoded = encoded(cert);
        for (X509Certificate known : list) {
            if (Arrays.equals(encoded(known), encoded)) {
                return true;
            }
        }
        return false;
    }

    public KeyManager[] keyManagers() {
        return new KeyManager[]{new X509KeyManager() {
            @Override
            public String[] getClientAliases(String keyType, java.security.Principal[] issuers) {
                return new String[]{ALIAS};
            }

            @Override
            public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers, Socket socket) {
                return ALIAS;
            }

            @Override
            public String[] getServerAliases(String keyType, java.security.Principal[] issuers) {
                return new String[]{ALIAS};
            }

            @Override
            public String chooseServerAlias(String keyType, java.security.Principal[] issuers, Socket socket) {
                return ALIAS;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return new X509Certificate[]{certificate};
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return privateKey;
            }
        }};
    }

    /** trustAll=true только на время Polo-сопряжения (Tamper: сервер ещё неизвестен). */
    public TrustManager[] trustManagers(boolean trustAll, String deviceKey) {
        return new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (trustAll || chain == null || chain.length == 0) {
                    return;
                }
                X509Certificate leaf = chain[0];
                if (!isTrusted(leaf)) {
                    throw new CertificateException("TV certificate is not paired (device " + deviceKey + ")");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                List<X509Certificate> all = new ArrayList<>();
                for (List<X509Certificate> list : trusted.values()) {
                    all.addAll(list);
                }
                return all.toArray(new X509Certificate[0]);
            }
        }};
    }

    public byte[] serialize() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        byte[] key = privateKey.getEncoded();
        byte[] cert = certificate.getEncoded();
        out.writeInt(key.length);
        out.write(key);
        out.writeInt(cert.length);
        out.write(cert);
        out.writeInt(trusted.size());
        for (Map.Entry<String, List<X509Certificate>> entry : trusted.entrySet()) {
            out.writeUTF(entry.getKey());
            out.writeInt(entry.getValue().size());
            for (X509Certificate c : entry.getValue()) {
                byte[] encoded = c.getEncoded();
                out.writeInt(encoded.length);
                out.write(encoded);
            }
        }
        // Секция появилась позже: старые файлы на ней заканчиваются.
        out.writeInt(authKeys.size());
        for (Map.Entry<String, String> entry : authKeys.entrySet()) {
            out.writeUTF(entry.getKey());
            out.writeUTF(entry.getValue());
        }
        out.flush();
        return bytes.toByteArray();
    }

    public static IdentityStore restore(byte[] data) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        if (in.readInt() != MAGIC || in.readInt() != VERSION) {
            throw new IOException("Unknown identity format");
        }
        byte[] keyBytes = new byte[in.readInt()];
        in.readFully(keyBytes);
        byte[] certBytes = new byte[in.readInt()];
        in.readFully(certBytes);
        IdentityStore store = new IdentityStore();
        store.privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
        store.certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certBytes));
        int devices = in.readInt();
        for (int i = 0; i < devices; i++) {
            String key = in.readUTF();
            int count = in.readInt();
            List<X509Certificate> list = new ArrayList<>();
            for (int j = 0; j < count; j++) {
                byte[] encoded = new byte[in.readInt()];
                in.readFully(encoded);
                list.add((X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(encoded)));
            }
            store.trusted.put(key, list);
        }
        if (in.available() > 0) {
            int authCount = in.readInt();
            for (int i = 0; i < authCount; i++) {
                store.authKeys.put(in.readUTF(), in.readUTF());
            }
        }
        return store;
    }

    private static byte[] encoded(X509Certificate cert) {
        try {
            return cert.getEncoded();
        } catch (java.security.cert.CertificateEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
