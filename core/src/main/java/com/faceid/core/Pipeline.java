package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;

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
     * Warms each pipeline stage separately with synthetic inputs for the specified iterations:
     * 1. Detector on a generated image.
     * 2. Aligner with 5 fixed synthetic landmark points on a generated image.
     * 3. Embedder with a generated 112x112 image.
     * 4. Matcher against a small synthetic gallery.
     *
     * @param iterations Number of warm-up iterations per stage (e.g. 10)
     */
    public void warmUp(int iterations) {
        // 1. Detector: 10 iterations on a generated image
        Mat detectImg = new Mat(320, 320, CvType.CV_8UC3, new Scalar(128, 128, 128));
        try {
            for (int i = 0; i < iterations; i++) {
                detector.detect(detectImg);
            }
        } finally {
            detectImg.release();
        }

        // 2. Aligner: 10 iterations with 5 fixed synthetic landmarks on a generated image
        Mat alignImg = new Mat(320, 320, CvType.CV_8UC3, new Scalar(128, 128, 128));
        Point[] syntheticLandmarks = new Point[]{
                new Point(38.0, 51.0),
                new Point(73.0, 51.0),
                new Point(56.0, 71.0),
                new Point(41.0, 92.0),
                new Point(70.0, 92.0)
        };
        try {
            for (int i = 0; i < iterations; i++) {
                Mat aligned = aligner.align(alignImg, syntheticLandmarks);
                if (aligned != null) {
                    aligned.release();
                }
            }
        } finally {
            alignImg.release();
        }

        // 3. Embedder: 10 iterations on a generated 112x112 image
        Mat embedImg = new Mat(112, 112, CvType.CV_8UC3, new Scalar(128, 128, 128));
        try {
            for (int i = 0; i < iterations; i++) {
                embedder.embed(embedImg);
            }
        } finally {
            embedImg.release();
        }

        // 4. Matcher: 10 iterations against a small synthetic gallery
        float[] query = new float[512];
        float[][] gallery = new float[10][512];
        for (int d = 0; d < 512; d++) {
            query[d] = 1.0f / (float) Math.sqrt(512);
            for (int g = 0; g < 10; g++) {
                gallery[g][d] = 1.0f / (float) Math.sqrt(512);
            }
        }
        for (int i = 0; i < iterations; i++) {
            for (int g = 0; g < 10; g++) {
                Matcher.cosine(query, gallery[g]);
            }
        }

        // Also warm store template loading if store is present
        if (store != null) {
            store.loadAllTemplates();
        }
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
