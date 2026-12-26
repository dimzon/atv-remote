/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.tlsadb;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * BoringSSL-совместимый SPAKE2 (Edwards25519) для ADB wireless pairing.
 * Алгоритм перенесён с AOSP external/boringssl crypto/curve25519/spake25519.c
 * и проверен тестовыми векторами 2*B и парой Alice/Bob.
 */
final class Spake2 {
    static final int ROLE_ALICE = 0; // клиент
    static final int ROLE_BOB = 1;   // сервер

    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger TWO_D = D.shiftLeft(1).mod(P);
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger SQRT_M1 = BigInteger.valueOf(2).modPow(
            P.subtract(BigInteger.ONE).shiftRight(2), P);

    // M / N маски из kSpakeMSmallPrecomp / kSpakeNSmallPrecomp (BoringSSL, little-endian)
    private static final BigInteger MX = leHex("c8a663c597f1ee40ab6242ee256f326c752ca7d3bd323b1e119cbd04a9786f45");
    private static final BigInteger MY = leHex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e");
    private static final BigInteger NX = leHex("201bc5b343177110441e73b3ae3fbf9ff544c8138fd101c28a1a6dea4d005d6e");
    private static final BigInteger NY = leHex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778");

    private final int role;
    private final byte[] myName;
    private final byte[] theirName;
    private BigInteger privateKey;
    private BigInteger passwordScalar;
    private byte[] passwordHash;
    private byte[] myMsg;
    private int state; // 0=init, 1=msg generated

    private Spake2(int role, byte[] myName, byte[] theirName) {
        this.role = role;
        this.myName = myName;
        this.theirName = theirName;
    }

    static Spake2 newClient() {
        return new Spake2(ROLE_ALICE, b("adb pair client\0"), b("adb pair server\0"));
    }

    static Spake2 newServer() {
        return new Spake2(ROLE_BOB, b("adb pair server\0"), b("adb pair client\0"));
    }

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    byte[] generateMsg(byte[] password) {
        byte[] rnd = new byte[64];
        new SecureRandom().nextBytes(rnd);
        return generateMsgWithRandom(password, rnd);
    }

    byte[] generateMsgWithRandom(byte[] password, byte[] rnd64) {
        if (state != 0) {
            throw new IllegalStateException("spake2 msg already generated");
        }
        privateKey = scReduce(rnd64).shiftLeft(3);
        byte[] pwdHash = sha512(password);
        passwordHash = pwdHash;
        BigInteger scalar = scReduce(pwdHash);
        // password_scalar hack: добиваем кратность 8 добавлением кратных l
        if (scalar.testBit(0)) {
            scalar = scalar.add(L);
        }
        if (scalar.testBit(1)) {
            scalar = scalar.add(L.shiftLeft(1));
        }
        if (scalar.testBit(2)) {
            scalar = scalar.add(L.shiftLeft(2));
        }
        if (!scalar.and(BigInteger.valueOf(7)).equals(BigInteger.ZERO)) {
            throw new IllegalStateException("password scalar hack failed");
        }
        passwordScalar = scalar;
        BigInteger[] p = scalarmultBase(privateKey);
        BigInteger[] mask = scalarmult(scalar,
                role == ROLE_ALICE ? new BigInteger[]{MX, MY} : new BigInteger[]{NX, NY});
        myMsg = encode(add(p, mask));
        state = 1;
        return myMsg;
    }

    byte[] processMsg(byte[] theirMsg) {
        if (state != 1) {
            throw new IllegalStateException("spake2 msg not generated");
        }
        if (theirMsg == null || theirMsg.length != 32) {
            throw new IllegalArgumentException("bad spake2 msg len");
        }
        BigInteger[] qstar = decode(theirMsg);
        BigInteger[] peersMask = scalarmult(passwordScalar,
                role == ROLE_ALICE ? new BigInteger[]{NX, NY} : new BigInteger[]{MX, MY});
        BigInteger[] q = sub(fromAffine(qstar), peersMask);
        BigInteger[] dh = scalarmult(privateKey, q);
        byte[] dhEnc = encode(dh);
        MessageDigest md = sha512Digest();
        if (role == ROLE_ALICE) {
            updateLenPref(md, myName);
            updateLenPref(md, theirName);
            updateLenPref(md, myMsg);
            updateLenPref(md, theirMsg);
        } else {
            updateLenPref(md, theirName);
            updateLenPref(md, myName);
            updateLenPref(md, theirMsg);
            updateLenPref(md, myMsg);
        }
        updateLenPref(md, dhEnc);
        updateLenPref(md, passwordHash);
        return md.digest();
    }

    // ---- Edwards25519 group ops (projective X:Y:Z:T) ----

    private static BigInteger[] identity() {
        return new BigInteger[]{BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO};
    }

    private static BigInteger[] fromAffine(BigInteger[] aff) {
        BigInteger x = aff[0].mod(P);
        BigInteger y = aff[1].mod(P);
        return new BigInteger[]{x, y, BigInteger.ONE, x.multiply(y).mod(P)};
    }

    private static BigInteger[] dbl(BigInteger[] q) {
        BigInteger x1 = q[0];
        BigInteger y1 = q[1];
        BigInteger z1 = q[2];
        BigInteger a = x1.multiply(x1).mod(P);
        BigInteger b = y1.multiply(y1).mod(P);
        BigInteger c = z1.multiply(z1).mod(P).shiftLeft(1).mod(P);
        BigInteger d = P.subtract(a);
        BigInteger e = x1.add(y1).mod(P).pow(2).subtract(a).subtract(b).mod(P);
        BigInteger g = d.add(b).mod(P);
        BigInteger f = g.subtract(c).mod(P);
        BigInteger h = d.subtract(b).mod(P);
        return new BigInteger[]{
                e.multiply(f).mod(P),
                g.multiply(h).mod(P),
                f.multiply(g).mod(P),
                e.multiply(h).mod(P)};
    }

    private static BigInteger[] add(BigInteger[] p, BigInteger[] q) {
        BigInteger x1 = p[0];
        BigInteger y1 = p[1];
        BigInteger z1 = p[2];
        BigInteger t1 = p[3];
        BigInteger x2 = q[0];
        BigInteger y2 = q[1];
        BigInteger z2 = q[2];
        BigInteger t2 = q[3];
        BigInteger a = y1.subtract(x1).multiply(y2.subtract(x2)).mod(P);
        BigInteger b = y1.add(x1).multiply(y2.add(x2)).mod(P);
        BigInteger c = t1.multiply(TWO_D).multiply(t2).mod(P);
        BigInteger d = z1.shiftLeft(1).multiply(z2).mod(P);
        BigInteger e = b.subtract(a).mod(P);
        BigInteger f = d.subtract(c).mod(P);
        BigInteger g = d.add(c).mod(P);
        BigInteger h = b.add(a).mod(P);
        return new BigInteger[]{
                e.multiply(f).mod(P),
                g.multiply(h).mod(P),
                f.multiply(g).mod(P),
                e.multiply(h).mod(P)};
    }

    private static BigInteger[] sub(BigInteger[] p, BigInteger[] q) {
        BigInteger x2 = q[0].negate().mod(P);
        BigInteger y2 = q[1];
        BigInteger z2 = q[2];
        BigInteger t2 = q[3].negate().mod(P);
        BigInteger x1 = p[0];
        BigInteger y1 = p[1];
        BigInteger z1 = p[2];
        BigInteger t1 = p[3];
        BigInteger a = y1.subtract(x1).multiply(y2.subtract(x2)).mod(P);
        BigInteger b = y1.add(x1).multiply(y2.add(x2)).mod(P);
        BigInteger c = t1.multiply(TWO_D).multiply(t2).mod(P);
        BigInteger d = z1.shiftLeft(1).multiply(z2).mod(P);
        BigInteger e = b.subtract(a).mod(P);
        BigInteger f = d.subtract(c).mod(P);
        BigInteger g = d.add(c).mod(P);
        BigInteger h = b.add(a).mod(P);
        return new BigInteger[]{
                e.multiply(f).mod(P),
                g.multiply(h).mod(P),
                f.multiply(g).mod(P),
                e.multiply(h).mod(P)};
    }

    private static BigInteger[] scalarmult(BigInteger s, BigInteger[] point) {
        BigInteger[] q = point.length == 4 ? point : fromAffine(point);
        BigInteger[] r = identity();
        for (int i = s.bitLength() - 1; i >= 0; i--) {
            r = dbl(r);
            if (s.testBit(i)) {
                r = add(r, q);
            }
        }
        return r;
    }

    private static final byte[] BASE_POINT_ENC = new byte[32];

    static {
        BASE_POINT_ENC[0] = 0x58;
        for (int i = 1; i < 32; i++) {
            BASE_POINT_ENC[i] = 0x66;
        }
    }

    private static BigInteger[] scalarmultBase(BigInteger s) {
        return scalarmult(s, decode(BASE_POINT_ENC));
    }

    private static byte[] encode(BigInteger[] pt) {
        BigInteger[] aff = toAffine(pt);
        byte[] out = new byte[32];
        byte[] yb = aff[1].toByteArray();
        for (int i = 0; i < yb.length && i < 32; i++) {
            out[i] = yb[yb.length - 1 - i];
        }
        if (aff[0].testBit(0)) {
            out[31] |= (byte) 0x80;
        }
        return out;
    }

    private static BigInteger[] toAffine(BigInteger[] pt) {
        BigInteger zInv = pt[2].modInverse(P);
        return new BigInteger[]{pt[0].multiply(zInv).mod(P), pt[1].multiply(zInv).mod(P)};
    }

    private static BigInteger[] decode(byte[] b) {
        BigInteger y = leBytes(b).and(BigInteger.ONE.shiftLeft(255).subtract(BigInteger.ONE));
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
        BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);
        BigInteger vInv = v.modInverse(P);
        BigInteger x = u.multiply(vInv).mod(P).modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
        if (!x.multiply(x).mod(P).multiply(v).mod(P).equals(u)) {
            x = x.multiply(SQRT_M1).mod(P);
            if (!x.multiply(x).mod(P).multiply(v).mod(P).equals(u)) {
                throw new IllegalArgumentException("point not on curve");
            }
        }
        if (!x.testBit(0) == ((b[31] & 0x80) != 0)) {
            x = P.subtract(x);
        }
        BigInteger x2 = x.multiply(x).mod(P);
        if (!y2.subtract(x2).mod(P).equals(BigInteger.ONE.add(D.multiply(x2).multiply(y2)).mod(P))) {
            throw new IllegalArgumentException("point not on curve");
        }
        return new BigInteger[]{x, y};
    }

    // ---- util ----

    private static BigInteger scReduce(byte[] b64) {
        return leBytes(b64).mod(L);
    }

    private static BigInteger leBytes(byte[] b) {
        byte[] rev = new byte[b.length];
        for (int i = 0; i < b.length; i++) {
            rev[i] = b[b.length - 1 - i];
        }
        return new BigInteger(1, rev);
    }

    private static BigInteger leHex(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return leBytes(b);
    }

    private static byte[] sha512(byte[] in) {
        return sha512Digest().digest(in);
    }

    private static MessageDigest sha512Digest() {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void updateLenPref(MessageDigest md, byte[] data) {
        byte[] len = new byte[8];
        long l = data.length;
        for (int i = 0; i < 8; i++) {
            len[i] = (byte) (l & 0xff);
            l >>= 8;
        }
        md.update(len);
        md.update(data);
    }
}
