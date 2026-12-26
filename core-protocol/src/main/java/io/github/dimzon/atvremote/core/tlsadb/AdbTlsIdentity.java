/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import io.github.dimzon.atvremote.core.IdentityStore;
import io.github.dimzon.atvremote.core.SelfSignedCert;
import java.math.BigInteger;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import javax.net.ssl.KeyManager;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Клиентская identity для TLS-ADB (wireless debugging): RSA-2048 + самоподписанный
 * X.509, который одновременно идёт в TLS-хендшейк и в pairing PeerInfo как ADB public key.
 * Ничего не сохраняет на диск — ключ живёт в IdentityStore приложения и передаётся сюда.
 */
public final class AdbTlsIdentity {
    private static final String ALIAS = "atv-tlsadb";

    private final PrivateKey privateKey;
    private final X509Certificate certificate;

    private AdbTlsIdentity(KeyPair pair, X509Certificate certificate) {
        this.privateKey = pair.getPrivate();
        this.certificate = certificate;
    }

    /** Новая случайная identity (RSA-2048 + самоподписанный сертификат CN=adb). */
    public static AdbTlsIdentity generate(String deviceName) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048, new SecureRandom());
        KeyPair pair = generator.generateKeyPair();
        X509Certificate cert = SelfSignedCert.generate(
                pair, deviceName == null || deviceName.isEmpty() ? "adb" : deviceName,
                new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE));
        return new AdbTlsIdentity(pair, cert);
    }

    /** Identity из существующего IdentityStore (тот же ключ, что у classic ADB). */
    public static AdbTlsIdentity from(IdentityStore store) {
        return new AdbTlsIdentity(store.keyPair(), store.certificate());
    }

    public PrivateKey privateKey() {
        return privateKey;
    }

    public X509Certificate certificate() {
        return certificate;
    }

    public KeyPair keyPair() {
        return new KeyPair(certificate.getPublicKey(), privateKey);
    }

    /** Сохранение identity между запусками (приватный ключ + сертификат, DER). */
    public byte[] toBytes() throws java.io.IOException {
        byte[] key = privateKey.getEncoded();
        byte[] cert;
        try {
            cert = certificate.getEncoded();
        } catch (java.security.cert.CertificateEncodingException e) {
            throw new java.io.IOException("certificate encoding failed", e);
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream data = new java.io.DataOutputStream(out);
        data.writeInt(0x544c5341); // "TLSA"
        data.writeInt(1);
        data.writeInt(key.length);
        data.write(key);
        data.writeInt(cert.length);
        data.write(cert);
        data.flush();
        return out.toByteArray();
    }

    /** Восстановление identity из {@link #toBytes()}. */
    public static AdbTlsIdentity fromBytes(byte[] bytes) throws Exception {
        java.io.DataInputStream in = new java.io.DataInputStream(
                new java.io.ByteArrayInputStream(bytes));
        if (in.readInt() != 0x544c5341 || in.readInt() != 1) {
            throw new java.io.IOException("Bad AdbTlsIdentity format");
        }
        int keyLen = in.readInt();
        if (keyLen <= 0 || keyLen > 16384) {
            throw new java.io.IOException("Bad key length " + keyLen);
        }
        byte[] keyBytes = new byte[keyLen];
        in.readFully(keyBytes);
        int certLen = in.readInt();
        if (certLen <= 0 || certLen > 65536) {
            throw new java.io.IOException("Bad cert length " + certLen);
        }
        byte[] certBytes = new byte[certLen];
        in.readFully(certBytes);
        PrivateKey key = java.security.KeyFactory.getInstance("RSA")
                .generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(keyBytes));
        X509Certificate cert = (X509Certificate) java.security.cert.CertificateFactory
                .getInstance("X.509").generateCertificate(
                        new java.io.ByteArrayInputStream(certBytes));
        return new AdbTlsIdentity(new KeyPair(cert.getPublicKey(), key), cert);
    }

    public KeyManager[] keyManagers() {
        return new KeyManager[]{new X509KeyManager() {
            @Override
            public String[] getClientAliases(String keyType, java.security.Principal[] issuers) {
                return new String[]{ALIAS};
            }

            @Override
            public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers,
                                            Socket socket) {
                return ALIAS;
            }

            @Override
            public String[] getServerAliases(String keyType, java.security.Principal[] issuers) {
                return new String[]{ALIAS};
            }

            @Override
            public String chooseServerAlias(String keyType, java.security.Principal[] issuers,
                                            Socket socket) {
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

    /** Верификация сертификата устройства отключена: доверие устанавливается pairing-ом. */
    public TrustManager[] trustAllManagers() {
        return new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
    }
}
