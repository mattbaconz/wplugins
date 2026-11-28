package dev.pluglabs.w.doctor.kb;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Pure-JDK Ed25519 signing and verification for {@link KnowledgeBase} bundles (G10).
 *
 * <p>Uses the JDK's built-in Ed25519 provider (Java 15+) with zero external crypto dependencies.
 * Enforces both signature integrity and monotonic serial progression to prevent downgrade attacks.
 */
public final class KbSigner {
    private static final String ALGORITHM = "Ed25519";

    private KbSigner() {}

    public static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(ALGORITHM);
            return gen.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("JDK Ed25519 unavailable", e);
        }
    }

    public static String encodePublicKey(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    public static String encodePrivateKey(PrivateKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    public static PublicKey decodePublicKey(String base64) {
        try {
            byte[] der = Base64.getDecoder().decode(stripPem(base64));
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(der));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid Ed25519 public key: " + e.getMessage(), e);
        }
    }

    public static PrivateKey decodePrivateKey(String base64) {
        try {
            byte[] der = Base64.getDecoder().decode(stripPem(base64));
            return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid Ed25519 private key: " + e.getMessage(), e);
        }
    }

    /** Signs raw {@code doctor-kb-<serial>.json.gz} bytes and returns a base64 detached signature. */
    public static String sign(byte[] payload, PrivateKey privateKey) {
        try {
            Signature sig = Signature.getInstance(ALGORITHM);
            sig.initSign(privateKey);
            sig.update(payload);
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ed25519 signing failed", e);
        }
    }

    public static boolean verify(byte[] payload, String base64Signature, PublicKey publicKey) {
        try {
            byte[] sigBytes = Base64.getDecoder().decode(base64Signature.trim());
            Signature sig = Signature.getInstance(ALGORITHM);
            sig.initVerify(publicKey);
            sig.update(payload);
            return sig.verify(sigBytes);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Verifies the signature against {@code pinnedKey}, parses the KB, and rejects any bundle whose
     * serial is not strictly greater than {@code minimumExclusiveSerial} (pass {@code -1} on initial load).
     */
    public static KnowledgeBase verifyAndLoad(byte[] gzipPayload, String signatureText, PublicKey pinnedKey,
            long minimumExclusiveSerial) throws IOException {
        if (!verify(gzipPayload, signatureText, pinnedKey)) {
            throw new IOException("KB Ed25519 signature verification failed");
        }
        KnowledgeBase kb = KnowledgeBase.fromGzipBytes(gzipPayload);
        if (kb.serial() <= minimumExclusiveSerial) {
            throw new IOException("KB serial " + kb.serial() + " is not newer than current serial "
                    + minimumExclusiveSerial + " (downgrade refused)");
        }
        return kb;
    }

    public static String toPem(String type, byte[] der) {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + b64 + "\n-----END " + type + "-----\n";
    }

    private static String stripPem(String input) {
        return input.replaceAll("-----BEGIN [A-Z0-9 ]+-----", "")
                .replaceAll("-----END [A-Z0-9 ]+-----", "")
                .replaceAll("\\s+", "");
    }
}
