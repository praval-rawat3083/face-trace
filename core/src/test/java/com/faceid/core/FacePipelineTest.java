package com.faceid.core;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class FacePipelineTest {

    @BeforeAll
    static void init() {
        OpenCV.loadLocally();
    }

    @Test
    void testBlankImageReturnsNoFace() {
        FaceDetector detector = new FaceDetector();
        Mat blank = Mat.zeros(200, 200, CvType.CV_8UC3);
        Optional<FaceDetection> result = detector.detect(blank);
        assertTrue(result.isEmpty(), "Blank image should yield no face detection");
    }

    @Test
    void testSampleImageDetectionAndAlignment() {
        Path sample = Paths.get("data", "samples", "WhatsApp Image 2026-09-24 at 14.11.24 (1).jpeg");
        if (!Files.exists(sample)) {
            sample = Paths.get("..", "data", "samples", "WhatsApp Image 2026-09-24 at 14.11.24 (1).jpeg");
        }
        if (!Files.exists(sample)) {
            return; // Skip if samples directory is not present
        }

        Mat img = Imgcodecs.imread(sample.toAbsolutePath().toString());
        assertFalse(img.empty(), "Sample image should load");

        FaceDetector detector = new FaceDetector();
        Optional<FaceDetection> detectionOpt = detector.detect(img);
        assertTrue(detectionOpt.isPresent(), "Face should be detected in sample image");

        FaceDetection face = detectionOpt.get();
        assertTrue(face.score() > 0.8f, "Detection score should be high for sample image");
        assertEquals(5, face.landmarks().length, "Should have 5 landmarks");

        // Landmark x-ordering: landmark 0 (subject right eye, viewer left) < landmark 1 (left eye)
        Point[] lm = face.landmarks();
        assertTrue(lm[0].x < lm[1].x, "Landmark 0 x must be smaller than landmark 1 x on frontal face");

        // Test alignment
        FaceAligner aligner = new FaceAligner();
        Mat aligned = aligner.align(img, face);
        assertNotNull(aligned);
        assertEquals(112, aligned.cols(), "Aligned width must be 112");
        assertEquals(112, aligned.rows(), "Aligned height must be 112");
    }

    @Test
    void testEmbeddingL2NormAndSelfSimilarity() {
        Path samplesDir = Paths.get("data", "samples");
        if (!Files.exists(samplesDir)) {
            samplesDir = Paths.get("..", "data", "samples");
        }
        if (!Files.exists(samplesDir) || !Files.isDirectory(samplesDir)) {
            return;
        }

        FaceDetector detector = new FaceDetector();
        FaceAligner aligner = new FaceAligner();

        try (FaceEmbedder embedder = new FaceEmbedder();
             java.util.stream.Stream<Path> stream = Files.list(samplesDir)) {

            java.util.List<Path> images = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jpeg")
                            || p.getFileName().toString().toLowerCase().endsWith(".jpg")
                            || p.getFileName().toString().toLowerCase().endsWith(".png"))
                    .toList();

            assertFalse(images.isEmpty(), "Samples directory should contain images");

            for (Path imgPath : images) {
                Mat img = Imgcodecs.imread(imgPath.toAbsolutePath().toString());
                assertFalse(img.empty(), "Image should not be empty: " + imgPath);

                Optional<FaceDetection> det = detector.detect(img);
                if (det.isEmpty()) {
                    continue;
                }

                Mat aligned = aligner.align(img, det.get());
                float[] emb = embedder.embed(aligned);

                // Dimension must be 512
                assertEquals(512, emb.length, "Embedding vector length must be 512");

                // L2 norm within 1e-5 of 1.0
                double normSq = 0.0;
                for (float v : emb) {
                    normSq += (double) v * (double) v;
                }
                double l2Norm = Math.sqrt(normSq);
                assertEquals(1.0, l2Norm, 1e-5, "Every embedding must have L2 norm within 1e-5 of 1.0");

                // Image compared with itself gives similarity > 0.999
                float selfSim = Matcher.cosine(emb, emb);
                assertTrue(selfSim > 0.999f, "An image compared with itself must give similarity > 0.999, got: " + selfSim);
            }
        } catch (java.io.IOException e) {
            fail("Failed reading sample images: " + e.getMessage());
        }
    }
}
