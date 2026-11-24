package com.faceid.eval;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class LatencyEvalTest {

    @Test
    void testComputeStats() {
        // Hand-verifiable test list: [1.0, 2.0, 3.0, 4.0, 5.0]
        List<Double> data = Arrays.asList(5.0, 1.0, 3.0, 2.0, 4.0);
        LatencyEval.LatencyStats stats = LatencyEval.computeStats(data);

        assertEquals(3.0, stats.mean(), 1e-6);
        assertEquals(3.0, stats.median(), 1e-6);
        assertEquals(1.0, stats.min(), 1e-6);
        assertEquals(5.0, stats.max(), 1e-6);
        // p95 of 5 elements: ceil(0.95 * 5) - 1 = ceil(4.75) - 1 = 5 - 1 = index 4 -> 5.0
        assertEquals(5.0, stats.p95(), 1e-6);

        // Even length test list: [10.0, 20.0, 30.0, 40.0]
        List<Double> evenData = Arrays.asList(40.0, 10.0, 20.0, 30.0);
        LatencyEval.LatencyStats evenStats = LatencyEval.computeStats(evenData);
        assertEquals(25.0, evenStats.mean(), 1e-6);
        assertEquals(25.0, evenStats.median(), 1e-6);
        assertEquals(10.0, evenStats.min(), 1e-6);
        assertEquals(40.0, evenStats.max(), 1e-6);
    }

    @Test
    void testGenerateGalleryNormalization() {
        float[][] gallery = LatencyEval.generateGallery(10, new Random(42));
        assertEquals(10, gallery.length);
        assertEquals(512, gallery[0].length);

        for (int i = 0; i < 10; i++) {
            double sumSq = 0.0;
            for (int d = 0; d < 512; d++) {
                sumSq += gallery[i][d] * gallery[i][d];
            }
            double norm = Math.sqrt(sumSq);
            assertEquals(1.0, norm, 1e-4, "Each vector in synthetic gallery must be L2-normalized");
        }
    }
}
