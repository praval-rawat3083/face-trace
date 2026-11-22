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
}
