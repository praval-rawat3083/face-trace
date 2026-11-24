package com.faceid.core;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Handles AES-256-GCM encryption and decryption of face embedding vectors.
 * A unique random 12-byte nonce is generated for every encrypted template
 * and prepended to the ciphertext.
 *
 * The master encryption key is read from the TEMPLATE_KEY environment variable.
 */
public class TemplateCrypto {

    public static final String ENV_KEY = "TEMPLATE_KEY";
    public static final int KEY_LENGTH_BYTES = 32;
    public static final int NONCE_LENGTH_BYTES = 12;
    public static final int GCM_TAG_LENGTH_BITS = 128;

    private final SecretKey secretKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public TemplateCrypto() {
        this(loadKeyFromEnv());
    }

    public TemplateCrypto(byte[] keyBytes) {
        if (keyBytes == null) {
            throw new IllegalArgumentException("Template encryption key cannot be null.");
        }
        if (keyBytes.length != KEY_LENGTH_BYTES) {
            throw new IllegalArgumentException("Template encryption key must be exactly 32 bytes (256 bits), got " + keyBytes.length + " bytes.");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    public TemplateCrypto(String base64Key) {
        this(decodeKey(base64Key));
    }

    private static byte[] loadKeyFromEnv() {
        String envKey = System.getenv(ENV_KEY);
        if (envKey == null || envKey.trim().isEmpty()) {
            throw new IllegalStateException(
                    "Environment variable '" + ENV_KEY + "' is missing. " +
                    "Please set '" + ENV_KEY + "' to a valid base64-encoded 32-byte (256-bit) AES key."
            );
        }
        return decodeKey(envKey.trim());
    }

    private static byte[] decodeKey(String base64Key) {
        if (base64Key == null || base64Key.trim().isEmpty()) {
            throw new IllegalArgumentException("Key string cannot be null or empty.");
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid base64 encoding in TEMPLATE_KEY: " + e.getMessage(), e);
        }
        if (keyBytes.length != KEY_LENGTH_BYTES) {
            throw new IllegalArgumentException(
                    "Invalid TEMPLATE_KEY length: expected 32 bytes (256 bits), decoded " + keyBytes.length + " bytes."
            );
        }
        return keyBytes;
    }

    /**
     * Encrypts a 512-dimensional float embedding using AES-256-GCM.
     * Output format: [12 bytes nonce] + [ciphertext + 16 bytes GCM auth tag].
     */
    public byte[] encrypt(float[] embedding) {
        if (embedding == null || embedding.length != 512) {
            throw new IllegalArgumentException("Embedding must be non-null and length 512.");
        }

        ByteBuffer plainBuffer = ByteBuffer.allocate(embedding.length * Float.BYTES);
        for (float f : embedding) {
            plainBuffer.putFloat(f);
        }
        byte[] plaintext = plainBuffer.array();

        byte[] nonce = new byte[NONCE_LENGTH_BYTES];
        secureRandom.nextBytes(nonce);

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, spec);
            byte[] ciphertext = cipher.doFinal(plaintext);

            byte[] combined = new byte[nonce.length + ciphertext.length];
            System.arraycopy(nonce, 0, combined, 0, nonce.length);
            System.arraycopy(ciphertext, 0, combined, nonce.length, ciphertext.length);
            return combined;
        } catch (GeneralSecurityException e) {
            throw new RuntimeException("Encryption failed: " + e.getMessage(), e);
        }
    }

    /**
     * Decrypts an encrypted template [12 bytes nonce] + [ciphertext + tag] into a 512-d float array.
     */
    public float[] decrypt(byte[] combined) {
        if (combined == null || combined.length < NONCE_LENGTH_BYTES + (GCM_TAG_LENGTH_BITS / 8)) {
            throw new IllegalArgumentException("Encrypted template is null or too short.");
        }

        byte[] nonce = new byte[NONCE_LENGTH_BYTES];
        System.arraycopy(combined, 0, nonce, 0, NONCE_LENGTH_BYTES);
        int ciphertextLen = combined.length - NONCE_LENGTH_BYTES;
        byte[] ciphertext = new byte[ciphertextLen];
        System.arraycopy(combined, NONCE_LENGTH_BYTES, ciphertext, 0, ciphertextLen);

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec);
            byte[] plaintext = cipher.doFinal(ciphertext);

            if (plaintext.length != 512 * Float.BYTES) {
                throw new IllegalStateException("Unexpected decrypted plaintext length: " + plaintext.length);
            }

            ByteBuffer plainBuffer = ByteBuffer.wrap(plaintext);
            float[] embedding = new float[512];
            for (int i = 0; i < 512; i++) {
                embedding[i] = plainBuffer.getFloat();
            }
            return embedding;
        } catch (GeneralSecurityException e) {
            throw new RuntimeException("Decryption failed (tampered ciphertext or invalid key): " + e.getMessage(), e);
        }
    }
}
