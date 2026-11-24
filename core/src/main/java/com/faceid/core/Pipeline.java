package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;

import java.util.*;

/**
 * End-to-end face recognition pipeline orchestrating detection, alignment,
 * (future) liveness verification, embedding extraction, and 1:N matching.
 *
 * Uses single instances of FaceDetector, FaceAligner, and FaceEmbedder.
 * Intra-op thread count is configured via system property "faceid.embedder.threads",
 * defaulting to 1.
 */
public class Pipeline implements AutoCloseable {

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    public static final float DEFAULT_THRESHOLD = 0.15f;

    private final FaceDetector detector;
    private final FaceAligner aligner;
    private final FaceEmbedder embedder;
    private final TemplateStore store;
    private float threshold;

    public Pipeline(TemplateStore store) {
        this(store, DEFAULT_THRESHOLD);
    }

    public Pipeline(TemplateStore store, float threshold) {
        this.store = store;
        this.threshold = threshold;
        this.detector = new FaceDetector();
        this.aligner = new FaceAligner();

        int threads = 1;
        String prop = System.getProperty("faceid.embedder.threads", "1");
        try {
            threads = Integer.parseInt(prop);
        } catch (NumberFormatException ignored) {
        }
        this.embedder = new FaceEmbedder(threads);
    }

    public float getThreshold() {
        return threshold;
    }

    public void setThreshold(float threshold) {
        this.threshold = threshold;
    }

    /**
     * Enrolls a person's face into the store.
     *
     * @param name Person's name
     * @param image Input image containing a face
     * @return PipelineResult with decision MATCH (or NO_FACE if no face detected)
     */
    public PipelineResult enroll(String name, Mat image) {
        long tTotalStart = System.nanoTime();

        // Stage 1: Face Detection
        long t0 = System.nanoTime();
        Optional<FaceDetection> detection = detector.detect(image);
        long t1 = System.nanoTime();
        double detectMs = (t1 - t0) / 1_000_000.0;

        if (detection.isEmpty()) {
            double totalMs = (System.nanoTime() - tTotalStart) / 1_000_000.0;
            return new PipelineResult(
                    PipelineResult.Decision.NO_FACE,
                    null,
                    -1.0f,
                    threshold,
                    null,
                    new PipelineResult.StageTiming(detectMs, 0, 0, 0, totalMs)
            );
        }

        FaceDetection det = detection.get();
        double imgW = image.cols();
        double imgH = image.rows();
        PipelineResult.NormalizedBox box = new PipelineResult.NormalizedBox(
                det.box().x / imgW,
                det.box().y / imgH,
                det.box().width / imgW,
                det.box().height / imgH
        );

        // Stage 2: Face Alignment
        long t2 = System.nanoTime();
        Mat aligned = aligner.align(image, det.landmarks());
        long t3 = System.nanoTime();
        double alignMs = (t3 - t2) / 1_000_000.0;

        float[] embedding;
        double embedMs;
        try {
            // =================================================================
            // [FUTURE EXTENSION] Stage 2.5: Liveness / Anti-Spoofing Check
            // NOTE: Liveness checking will be inserted here between alignment
            // and embedding once implemented.
            // Example insertion point:
            // boolean isLive = livenessChecker.isReal(aligned);
            // if (!isLive) {
            //     return new PipelineResult(PipelineResult.Decision.UNKNOWN, ...);
            // }
            // =================================================================

            // Stage 3: Face Embedding
            long t4 = System.nanoTime();
            embedding = embedder.embed(aligned);
            long t5 = System.nanoTime();
            embedMs = (t5 - t4) / 1_000_000.0;
        } finally {
            aligned.release();
        }

        // Save template into persistent store
        if (store != null) {
            store.enroll(name, embedding);
        }

        double totalMs = (System.nanoTime() - tTotalStart) / 1_000_000.0;
        return new PipelineResult(
                PipelineResult.Decision.MATCH,
                name,
                1.0f,
                threshold,
                box,
                new PipelineResult.StageTiming(detectMs, alignMs, embedMs, 0, totalMs)
        );
    }

    /**
     * Identifies a face against all enrolled templates in storage.
     *
     * @param image Input image containing a face
     * @return PipelineResult with decision MATCH, UNKNOWN, or NO_FACE
     */
    public PipelineResult identify(Mat image) {
        long tTotalStart = System.nanoTime();

        // Stage 1: Face Detection
        long t0 = System.nanoTime();
        Optional<FaceDetection> detection = detector.detect(image);
        long t1 = System.nanoTime();
        double detectMs = (t1 - t0) / 1_000_000.0;

        if (detection.isEmpty()) {
            double totalMs = (System.nanoTime() - tTotalStart) / 1_000_000.0;
            return new PipelineResult(
                    PipelineResult.Decision.NO_FACE,
                    null,
                    -1.0f,
                    threshold,
                    null,
                    new PipelineResult.StageTiming(detectMs, 0, 0, 0, totalMs)
            );
        }

        FaceDetection det = detection.get();
        double imgW = image.cols();
        double imgH = image.rows();
        PipelineResult.NormalizedBox box = new PipelineResult.NormalizedBox(
                det.box().x / imgW,
                det.box().y / imgH,
                det.box().width / imgW,
                det.box().height / imgH
        );

        // Stage 2: Face Alignment
        long t2 = System.nanoTime();
        Mat aligned = aligner.align(image, det.landmarks());
        long t3 = System.nanoTime();
        double alignMs = (t3 - t2) / 1_000_000.0;

        float[] queryEmbedding;
        double embedMs;
        try {
            // =================================================================
            // [FUTURE EXTENSION] Stage 2.5: Liveness / Anti-Spoofing Check
            // NOTE: Liveness checking will be inserted here between alignment
            // and embedding once implemented.
            // Example insertion point:
            // boolean isLive = livenessChecker.isReal(aligned);
            // if (!isLive) {
            //     return new PipelineResult(PipelineResult.Decision.UNKNOWN, ...);
            // }
            // =================================================================

            // Stage 3: Face Embedding
            long t4 = System.nanoTime();
            queryEmbedding = embedder.embed(aligned);
            long t5 = System.nanoTime();
            embedMs = (t5 - t4) / 1_000_000.0;
        } finally {
            aligned.release();
        }

        // Stage 4: 1:N Cosine Matching against enrolled templates
        long t6 = System.nanoTime();
        List<EnrolledTemplate> templates = (store != null) ? store.loadAllTemplates() : Collections.emptyList();

        Map<String, Float> personBestScores = new HashMap<>();
        for (EnrolledTemplate t : templates) {
            float sim = Matcher.cosine(queryEmbedding, t.embedding());
            personBestScores.merge(t.personName(), sim, Math::max);
        }

        String bestCandidate = null;
        float bestScore = -1.0f;
        for (Map.Entry<String, Float> entry : personBestScores.entrySet()) {
            if (entry.getValue() > bestScore) {
                bestScore = entry.getValue();
                bestCandidate = entry.getKey();
            }
        }
        long t7 = System.nanoTime();
        double matchMs = (t7 - t6) / 1_000_000.0;

        PipelineResult.Decision decision;
        String matchedName;
        if (bestCandidate != null && bestScore >= threshold) {
            decision = PipelineResult.Decision.MATCH;
            matchedName = bestCandidate;
        } else {
            decision = PipelineResult.Decision.UNKNOWN;
            matchedName = null; // Name must be null unless MATCH
        }

        double totalMs = (System.nanoTime() - tTotalStart) / 1_000_000.0;
        return new PipelineResult(
                decision,
                matchedName,
                bestScore,
                threshold,
                box,
                new PipelineResult.StageTiming(detectMs, alignMs, embedMs, matchMs, totalMs)
        );
    }

    @Override
    public void close() {
        if (embedder != null) {
            embedder.close();
        }
    }
}
