package com.faceid.core;

/**
 * Matching operations for face embeddings.
 */
public class Matcher {

    /**
     * Computes the cosine similarity between two L2-normalized embedding vectors.
     * For normalized vectors: cosine(a, b) = dot(a, b).
     *
     * @param a Normalized embedding vector
     * @param b Normalized embedding vector
     * @return Cosine similarity score (typically between -1.0 and 1.0)
     */
    public static float cosine(float[] a, float[] b) {
        if (a == null || b == null) {
            throw new IllegalArgumentException("Embedding vectors cannot be null");
        }
        if (a.length != b.length) {
            throw new IllegalArgumentException(String.format("Vector dimension mismatch: %d vs %d", a.length, b.length));
        }

        float dot = 0f;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
        }
        return dot;
    }
}
