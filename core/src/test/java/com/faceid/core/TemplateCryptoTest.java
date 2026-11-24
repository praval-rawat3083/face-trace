package com.faceid.core;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

public class TemplateCryptoTest {

    private byte[] generateValidKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private float[] generateRandomEmbedding() {
        float[] emb = new float[512];
        SecureRandom rng = new SecureRandom();
        for (int i = 0; i < 512; i++) {
            emb[i] = rng.nextFloat() * 2.0f - 1.0f;
        }
        return emb;
    }

    @Test
    void testRoundTripEncryptionDecryption() {
        byte[] key = generateValidKey();
        TemplateCrypto crypto = new TemplateCrypto(key);

        float[] original = generateRandomEmbedding();
        byte[] encrypted = crypto.encrypt(original);

        assertNotNull(encrypted);
        // 12 bytes nonce + 2048 bytes plaintext + 16 bytes GCM tag = 2076 bytes
        assertEquals(12 + (512 * 4) + 16, encrypted.length);

        float[] decrypted = crypto.decrypt(encrypted);
        assertNotNull(decrypted);
        assertEquals(512, decrypted.length);

        for (int i = 0; i < 512; i++) {
            assertEquals(original[i], decrypted[i], 1e-6f, "Embedding mismatch at index " + i);
        }
    }

    @Test
    void testDifferentNonceOnEachEncryption() {
        byte[] key = generateValidKey();
        TemplateCrypto crypto = new TemplateCrypto(key);

        float[] original = generateRandomEmbedding();
        byte[] enc1 = crypto.encrypt(original);
        byte[] enc2 = crypto.encrypt(original);

        assertFalse(Arrays.equals(enc1, enc2), "Ciphertexts of identical plaintexts must differ due to random nonce");

        byte[] nonce1 = Arrays.copyOfRange(enc1, 0, 12);
        byte[] nonce2 = Arrays.copyOfRange(enc2, 0, 12);
        assertFalse(Arrays.equals(nonce1, nonce2), "Nonces must be distinct for every encryption");

        // Both decrypt to identical embeddings
        float[] dec1 = crypto.decrypt(enc1);
        float[] dec2 = crypto.decrypt(enc2);
        assertArrayEquals(dec1, dec2, 1e-6f);
    }

    @Test
    void testTamperedCiphertextRejected() {
        byte[] key = generateValidKey();
        TemplateCrypto crypto = new TemplateCrypto(key);

        float[] original = generateRandomEmbedding();
        byte[] encrypted = crypto.encrypt(original);

        // Tamper with a byte in the ciphertext body
        byte[] tamperedBody = encrypted.clone();
        tamperedBody[20] ^= 0x5A;
        assertThrows(RuntimeException.class, () -> crypto.decrypt(tamperedBody),
                "Tampered ciphertext body must trigger decryption failure / tag verification failure");

        // Tamper with a byte in the nonce
        byte[] tamperedNonce = encrypted.clone();
        tamperedNonce[0] ^= 0x01;
        assertThrows(RuntimeException.class, () -> crypto.decrypt(tamperedNonce),
                "Tampered nonce must trigger decryption failure / tag verification failure");

        // Tamper with a byte in the auth tag (last 16 bytes)
        byte[] tamperedTag = encrypted.clone();
        tamperedTag[tamperedTag.length - 1] ^= 0x01;
        assertThrows(RuntimeException.class, () -> crypto.decrypt(tamperedTag),
                "Tampered auth tag must trigger decryption failure");
    }

    @Test
    void testMissingOrInvalidKeyThrowsClearError() {
        // Null key
        assertThrows(IllegalArgumentException.class, () -> new TemplateCrypto((byte[]) null));
        assertThrows(IllegalArgumentException.class, () -> new TemplateCrypto((String) null));

        // Wrong key length (e.g. 16 bytes instead of 32)
        byte[] shortKey = new byte[16];
        assertThrows(IllegalArgumentException.class, () -> new TemplateCrypto(shortKey));

        String shortBase64 = Base64.getEncoder().encodeToString(shortKey);
        assertThrows(IllegalArgumentException.class, () -> new TemplateCrypto(shortBase64));

        // Invalid base64
        assertThrows(IllegalArgumentException.class, () -> new TemplateCrypto("not-valid-base64!!!"));
    }
}
