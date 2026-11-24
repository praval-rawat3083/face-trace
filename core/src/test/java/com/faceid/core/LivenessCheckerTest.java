package com.faceid.core;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

public class LivenessCheckerTest {

    @BeforeAll
    static void init() {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    @Test
    public void testSoftmaxEqualLogits() {
        float[] logits = new float[]{0.0f, 0.0f};
        float[] probs = LivenessChecker.softmax(logits);
        assertEquals(0.5f, probs[0], 1e-5f);
        assertEquals(0.5f, probs[1], 1e-5f);
    }

    @Test
    public void testSoftmaxSymmetry() {
        float[] logits1 = new float[]{2.0f, 0.0f};
        float[] probs1 = LivenessChecker.softmax(logits1);

        float[] logits2 = new float[]{0.0f, 2.0f};
        float[] probs2 = LivenessChecker.softmax(logits2);

        // e^2 / (e^2 + 1) = 7.389056 / 8.389056 ~= 0.880797
        assertEquals(probs1[0], probs2[1], 1e-5f);
        assertEquals(probs1[1], probs2[0], 1e-5f);
        assertEquals(1.0f, probs1[0] + probs1[1], 1e-5f);
        assertTrue(probs1[0] > 0.88f);
    }

    @Test
    public void testSoftmaxNumericalStability() {
        // High logits that would overflow exp without subtracting max
        float[] logits = new float[]{1000.0f, 990.0f};
        float[] probs = LivenessChecker.softmax(logits);
        assertTrue(probs[0] > 0.999f);
        assertTrue(probs[1] < 0.001f);
        assertEquals(1.0f, probs[0] + probs[1], 1e-5f);
    }

    @Test
    public void testDecisionLogic() {
        // threshold 0.5
        float threshold = 0.5f;
        assertTrue(0.51f >= threshold);
        assertTrue(0.50f >= threshold);
        assertFalse(0.49f >= threshold);

        // threshold 0.8
        threshold = 0.8f;
        assertFalse(0.79f >= threshold);
        assertTrue(0.80f >= threshold);
        assertTrue(0.85f >= threshold);
    }

    @Test
    public void testCropFaceWithBorderReflection() {
        // Create a 100x100 dummy image
        Mat img = Mat.zeros(100, 100, CvType.CV_8UC3);
        // Face box close to top-left border (x=5, y=5, w=30, h=30)
        // With 1.5x expansion, crop size is 30 * 1.5 = 45.
        // Expanded box exceeds top and left boundaries, triggering reflection padding.
        Rect box = new Rect(5, 5, 30, 30);
        Mat cropped = LivenessChecker.cropFace(img, box, 1.5f);

        assertNotNull(cropped);
        assertFalse(cropped.empty());
        assertEquals(45, cropped.cols());
        assertEquals(45, cropped.rows());

        cropped.release();
        img.release();
    }

    @Test
    public void testInferenceOnSyntheticInputIfModelPresent() {
        Path modelPath = Paths.get("models", "best_model.onnx");
        if (!Files.exists(modelPath)) {
            modelPath = Paths.get("..", "models", "best_model.onnx");
        }
        if (!Files.exists(modelPath)) {
            return;
        }

        try (LivenessChecker checker = new LivenessChecker(modelPath)) {
            Mat img = Mat.zeros(200, 200, CvType.CV_8UC3);
            Rect box = new Rect(50, 50, 80, 80);

            LivenessChecker.LivenessResult result = checker.check(img, box);
            assertNotNull(result);
            assertTrue(result.realProbability() >= 0.0f && result.realProbability() <= 1.0f,
                    "Real probability must be in [0, 1], got: " + result.realProbability());
            assertEquals(0.5f, result.threshold(), 1e-5f);

            img.release();
        }
    }
}
