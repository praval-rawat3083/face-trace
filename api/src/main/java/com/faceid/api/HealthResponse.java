package com.faceid.api;

public record HealthResponse(
        String status,
        boolean modelsLoaded,
        boolean warmedUp,
        int peopleCount,
        float threshold,
        float livenessThreshold
) {
    public HealthResponse(String status, boolean modelsLoaded, boolean warmedUp, int peopleCount, float threshold) {
        this(status, modelsLoaded, warmedUp, peopleCount, threshold, 0.5f);
    }
}
