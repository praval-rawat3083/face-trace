package com.faceid.api;

public record HealthResponse(
        String status,
        boolean modelsLoaded,
        boolean warmedUp,
        int peopleCount,
        float threshold
) {}
