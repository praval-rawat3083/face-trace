package com.faceid.core;

/**
 * Result object returned by Pipeline enroll and identify operations.
 */
public record PipelineResult(
        Decision decision,
        String bestName,
        float bestScore,
        float threshold,
        NormalizedBox box,
        float livenessScore,
        StageTiming timing
) {
    public enum Decision {
        MATCH,
        UNKNOWN,
        NO_FACE,
        SPOOF
    }

    public record NormalizedBox(
            double x,
            double y,
            double width,
            double height
    ) {}

    public record StageTiming(
            double detectMs,
            double alignMs,
            double livenessMs,
            double embedMs,
            double matchMs,
            double totalMs
    ) {
        public StageTiming(double detectMs, double alignMs, double embedMs, double matchMs, double totalMs) {
            this(detectMs, alignMs, 0.0, embedMs, matchMs, totalMs);
        }
    }

    public PipelineResult(Decision decision, String bestName, float bestScore, float threshold, NormalizedBox box, StageTiming timing) {
        this(decision, bestName, bestScore, threshold, box, 0.0f, timing);
    }
}
