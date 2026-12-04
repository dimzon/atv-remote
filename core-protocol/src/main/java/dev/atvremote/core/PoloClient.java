/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.atvremote.core;

import androidx.annotation.Keep;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Arrays;
import javax.net.ssl.SSLSocket;

/**
 * Клиентская сторона Google Polo (JSON wire) поверх уже установленного TLS-сокета.
 * Для Gson-моделей соблюдается правило AGENTS.md: @Keep + @SerializedName на каждом поле.
 */
public final class PoloClient {
    public interface PinSupplier {
        /** 4 hex-символа, показанные на экране ТВ; null = отмена. */
        String get();
    }

    public static final int TYPE_PAIRING_REQUEST = 10;
    public static final int TYPE_PAIRING_REQUEST_ACK = 11;
    public static final int TYPE_OPTIONS = 20;
    public static final int TYPE_CONFIGURATION = 30;
    public static final int TYPE_CONFIGURATION_ACK = 31;
    public static final int TYPE_SECRET = 40;
    public static final int TYPE_SECRET_ACK = 41;
    private static final int ROLE_INPUT_DEVICE = 1;
    private static final int ENCODING_HEXADECIMAL = 3;
    private static final int SYMBOL_LENGTH = 4;
    private static final int PROTOCOL_VERSION = 1;
    private static final int STATUS_OK = 200;

    @Keep
    static final class Encoding {
        @Keep @SerializedName("type") int type = ENCODING_HEXADECIMAL;
        @Keep @SerializedName("symbol_length") int symbolLength = SYMBOL_LENGTH;
    }

    @Keep
    static final class PairingRequest {
        @Keep @SerializedName("service_name") String serviceName;
        @Keep @SerializedName("client_name") String clientName;
    }

    @Keep
    static final class PairingRequestAck {
        @Keep @SerializedName("server_name") String serverName;
    }

    @Keep
    static final class Options {
        @Keep @SerializedName("input_encodings") Encoding[] inputEncodings;
        @Keep @SerializedName("output_encodings") Encoding[] outputEncodings;
        @Keep @SerializedName("preferred_role") int preferredRole = ROLE_INPUT_DEVICE;
    }

    @Keep
    static final class Configuration {
        @Keep @SerializedName("encoding") Encoding encoding = new Encoding();
        @Keep @SerializedName("client_role") int clientRole = ROLE_INPUT_DEVICE;
    }

    @Keep
    static final class ConfigurationAck {
    }

    @Keep
    static final class Secret {
        @Keep @SerializedName("secret") String secret;
    }

    // disableHtmlEscaping критично: старый Polo-парсер не понимает \u003d вместо '=' в base64
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();
    private final SSLSocket socket;
    private final DataOutputStream out;
    private final DataInputStream in;
    private final X509Certificate clientCert;
    private final X509Certificate serverCert;
    private final String serviceName;
    private final String clientName;
    private final PinSupplier pinSupplier;
    private final ProtocolLog log;

    public PoloClient(SSLSocket socket, String serviceName, String clientName,
                      PinSupplier pinSupplier, ProtocolLog log) throws Exception {
        this.socket = socket;
        this.out = new DataOutputStream(socket.getOutputStream());
        this.in = new DataInputStream(socket.getInputStream());
        this.serviceName = serviceName;
        this.clientName = clientName;
        this.pinSupplier = pinSupplier;
        this.log = log;
        this.clientCert = (X509Certificate) socket.getSession().getLocalCertificates()[0];
        this.serverCert = (X509Certificate) socket.getSession().getPeerCertificates()[0];
    }

    /** Возвращает сертификат ТВ, который нужно запомнить после успешного сопряжения. */
    public X509Certificate pair() throws Exception {
        log.log("Polo: pairing request");
        PairingRequest request = new PairingRequest();
        request.serviceName = serviceName;
        request.clientName = clientName;
        send(TYPE_PAIRING_REQUEST, request);
        expect(TYPE_PAIRING_REQUEST_ACK, PairingRequestAck.class);

        log.log("Polo: options exchange");
        Options options = new Options();
        options.inputEncodings = new Encoding[]{new Encoding()};
        options.outputEncodings = new Encoding[]{new Encoding()};
        send(TYPE_OPTIONS, options);
        Options serverOptions = expect(TYPE_OPTIONS, Options.class);
        boolean compatible = hasHex4(serverOptions.inputEncodings) || hasHex4(serverOptions.outputEncodings);
        if (!compatible) {
            throw new IOException("TV does not offer HEX/4 encoding (got " + gson.toJson(serverOptions) + ")");
        }

        log.log("Polo: configure HEX/4 as input device");
        send(TYPE_CONFIGURATION, new Configuration());
        expect(TYPE_CONFIGURATION_ACK, ConfigurationAck.class);

        log.log("Polo: waiting for PIN from user");
        String pin = pinSupplier.get();
        if (pin == null || pin.trim().isEmpty()) {
            throw new IOException("Pairing cancelled by user");
        }
        byte[] gamma = hexToBytes(pin);
        if (gamma.length % 2 != 0 || gamma.length == 0) {
            throw new IOException("Invalid PIN: " + pin);
        }
        byte[] nonce = Arrays.copyOfRange(gamma, gamma.length / 2, gamma.length);
        byte[] alpha = alpha(nonce);
        byte[] expectedGamma = new byte[nonce.length * 2];
        System.arraycopy(alpha, 0, expectedGamma, 0, nonce.length);
        System.arraycopy(nonce, 0, expectedGamma, nonce.length, nonce.length);
        if (!Arrays.equals(expectedGamma, gamma)) {
            throw new IOException("PIN does not match (bad secret)");
        }
        log.log("Polo: PIN accepted, sending secret");
        Secret secret = new Secret();
        secret.secret = Base64.getEncoder().encodeToString(alpha);
        send(TYPE_SECRET, secret);
        expect(TYPE_SECRET_ACK, Secret.class);
        log.log("Polo: success, TV certificate trusted");
        return serverCert;
    }

    private static boolean hasHex4(Encoding[] encodings) {
        if (encodings == null) {
            return false;
        }
        for (Encoding e : encodings) {
            if (e != null && e.type == ENCODING_HEXADECIMAL && e.symbolLength == SYMBOL_LENGTH) {
                return true;
            }
        }
        return false;
    }

    private void send(int type, Object payload) throws IOException {
        JsonObject outer = new JsonObject();
        outer.addProperty("protocol_version", PROTOCOL_VERSION);
        outer.addProperty("status", STATUS_OK);
        outer.addProperty("type", type);
        outer.add("payload", gson.toJsonTree(payload));
        byte[] bytes = outer.toString().getBytes(StandardCharsets.UTF_8);
        log.log("Polo TX type=" + type + " bytes=" + bytes.length
                + (type == TYPE_SECRET ? " payload=" + gson.toJson(payload) : ""));
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    private <T> T expect(int expectedType, Class<T> type) throws IOException {
        int length = in.readInt();
        if (length <= 0 || length > 1024 * 1024) {
            throw new IOException("Bad Polo frame length: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        JsonObject outer = gson.fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
        if (outer == null) {
            throw new IOException("Empty Polo frame");
        }
        int status = outer.has("status") ? outer.get("status").getAsInt() : -1;
        int receivedType = outer.has("type") ? outer.get("type").getAsInt() : -1;
        log.log("Polo RX type=" + receivedType + " status=" + status
                + (status != STATUS_OK ? " raw=" + new String(bytes, StandardCharsets.UTF_8) : ""));
        if (status != STATUS_OK) {
            throw new IOException("Polo protocol error: status=" + status);
        }
        if (receivedType != expectedType) {
            throw new IOException("Unexpected Polo message: expected " + expectedType + ", got " + receivedType);
        }
        return gson.fromJson(outer.getAsJsonObject("payload"), type);
    }

    /** alpha = SHA-256(clientMod|clientExp|serverMod|serverExp|nonce). */
    private byte[] alpha(byte[] nonce) throws Exception {
        PublicKey clientKey = clientCert.getPublicKey();
        PublicKey serverKey = serverCert.getPublicKey();
        if (!(clientKey instanceof RSAPublicKey) || !(serverKey instanceof RSAPublicKey)) {
            throw new IOException("Polo supports only RSA certificates");
        }
        RSAPublicKey a = (RSAPublicKey) clientKey;
        RSAPublicKey b = (RSAPublicKey) serverKey;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(minimal(a.getModulus()));
        digest.update(minimal(a.getPublicExponent()));
        digest.update(minimal(b.getModulus()));
        digest.update(minimal(b.getPublicExponent()));
        digest.update(nonce);
        return digest.digest();
    }

    private static byte[] minimal(BigInteger value) {
        byte[] raw = value.abs().toByteArray();
        int skip = 0;
        while (skip < raw.length - 1 && raw[skip] == 0) {
            skip++;
        }
        return Arrays.copyOfRange(raw, skip, raw.length);
    }

    private static byte[] hexToBytes(String pin) throws IOException {
        String clean = pin.trim().replaceAll("\\s+", "");
        if ((clean.length() & 1) != 0) {
            throw new IOException("PIN must have an even number of hex characters");
        }
        byte[] result = new byte[clean.length() / 2];
        for (int i = 0; i < result.length; i++) {
            int hi = Character.digit(clean.charAt(i * 2), 16);
            int lo = Character.digit(clean.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IOException("PIN is not hexadecimal: " + pin);
            }
            result[i] = (byte) ((hi << 4) | lo);
        }
        return result;
    }

    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
