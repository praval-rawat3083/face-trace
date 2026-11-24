package com.faceid.core;

/**
 * Result object returned by Pipeline enroll and identify operations.
 */
public record PipelineResult(
        Decision decision,
        String bestName,
        float bestScore,
        float threshold,
        StageTiming timing
) {
    public enum Decision {
        MATCH,
        UNKNOWN,
        NO_FACE
    }

    public record StageTiming(
            double detectMs,
            double alignMs,
            double embedMs,
            double matchMs,
            double totalMs
    ) {}
}
