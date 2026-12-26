/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Date;

/** Генерация самоподписанного X.509 v1 без BouncyCastle (экономия ~1.5 МБ dex). */
public final class SelfSignedCert {
    private SelfSignedCert() {
    }

    public static X509Certificate generate(KeyPair pair, String commonName, BigInteger serial) throws Exception {
        byte[] signatureAlgorithm = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.nullValue());
        byte[] name = Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8(commonName))));
        long now = System.currentTimeMillis();
        byte[] validity = Der.seq(
                Der.utcTime(new Date(now - 86_400_000L)),
                Der.utcTime(new Date(now + 20L * 365 * 86_400_000L)));
        byte[] tbs = Der.seq(
                Der.integer(serial),
                signatureAlgorithm,
                name,
                validity,
                name,
                pair.getPublic().getEncoded());

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(tbs);
        byte[] signature = signer.sign();

        byte[] certificateDer = Der.seq(tbs, signatureAlgorithm, Der.bitString(signature));
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        return (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(certificateDer));
    }
}
