package com.faceid.eval;

import com.faceid.core.TemplateCrypto;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class EncryptionEvalTest {

    @Test
    void testStoredSizeAndRoundTrip() {
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        TemplateCrypto crypto = new TemplateCrypto(keyBytes);

        Random rng = new Random(12345);
        float[] vector = EncryptionEval.generateUnitVector(rng);
        assertEquals(512, vector.length);

        // Verify unit norm
        double sumSq = 0.0;
        for (float f : vector) {
            sumSq += f * f;
        }
        assertEquals(1.0, Math.sqrt(sumSq), 1e-5);

        // Verify stored size is 2076 bytes (12B nonce + 2048B ciphertext + 16B GCM tag)
        byte[] encrypted = crypto.encrypt(vector);
        assertEquals(2076, encrypted.length, "Stored template size must be exactly 2076 bytes");

        float[] decrypted = crypto.decrypt(encrypted);
        assertEquals(512, decrypted.length);
        for (int i = 0; i < 512; i++) {
            assertEquals(vector[i], decrypted[i], 1e-6f);
        }
    }

    @Test
    void testComputeStats() {
        List<Double> samples = List.of(10.0, 20.0, 30.0, 40.0, 50.0);
        EncryptionEval.Stats stats = EncryptionEval.computeStats(samples);
        assertEquals(30.0, stats.mean(), 1e-6);
        assertEquals(30.0, stats.median(), 1e-6);
        assertEquals(10.0, stats.min(), 1e-6);
        assertEquals(50.0, stats.max(), 1e-6);
        assertEquals(50.0, stats.p95(), 1e-6);
    }
}
