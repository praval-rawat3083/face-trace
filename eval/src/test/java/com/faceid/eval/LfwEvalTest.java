package com.faceid.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class LfwEvalTest {

    @Test
    void testPairsParserWithFullAndPerFold(@TempDir Path tempDir) throws IOException {
        Path pairsFile = tempDir.resolve("pairs.txt");
        String content = """
                2 2
                Alice 1 2
                Bob 1 3
                Alice 1 Bob 2
                Charlie 1 David 2
                Eve 1 2
                Frank 1 3
                Eve 1 Frank 2
                Grace 1 Heidi 2
                """;
        Files.writeString(pairsFile, content);

        // 1. Full parse (2 folds * (2 matched + 2 mismatched) = 8 pairs)
        List<LfwPair> fullPairs = LfwParser.parse(pairsFile, null);
        assertEquals(8, fullPairs.size());

        LfwPair p1 = fullPairs.get(0);
        assertEquals(1, p1.getPairId());
        assertEquals(1, p1.getFold());
        assertEquals(1, p1.getLabel());
        assertEquals("Alice/Alice_0001.jpg", p1.getImage1());
        assertEquals("Alice/Alice_0002.jpg", p1.getImage2());

        LfwPair p2 = fullPairs.get(1);
        assertEquals(2, p2.getPairId());
        assertEquals(1, p2.getFold());
        assertEquals(1, p2.getLabel());
        assertEquals("Bob/Bob_0001.jpg", p2.getImage1());
        assertEquals("Bob/Bob_0003.jpg", p2.getImage2());

        LfwPair p3 = fullPairs.get(2);
        assertEquals(3, p3.getPairId());
        assertEquals(1, p3.getFold());
        assertEquals(0, p3.getLabel());
        assertEquals("Alice/Alice_0001.jpg", p3.getImage1());
        assertEquals("Bob/Bob_0002.jpg", p3.getImage2());

        LfwPair p5 = fullPairs.get(4);
        assertEquals(5, p5.getPairId());
        assertEquals(2, p5.getFold());
        assertEquals(1, p5.getLabel());
        assertEquals("Eve/Eve_0001.jpg", p5.getImage1());
        assertEquals("Eve/Eve_0002.jpg", p5.getImage2());

        // 2. Per-fold parsing: perFold = 1 -> 1 matched + 1 mismatched per fold = 4 pairs
        List<LfwPair> filteredPairs = LfwParser.parse(pairsFile, 1);
        assertEquals(4, filteredPairs.size());
        assertEquals(1, filteredPairs.get(0).getFold());
        assertEquals(1, filteredPairs.get(0).getLabel());
        assertEquals("Alice/Alice_0001.jpg", filteredPairs.get(0).getImage1());

        assertEquals(1, filteredPairs.get(1).getFold());
        assertEquals(0, filteredPairs.get(1).getLabel());
        assertEquals("Alice/Alice_0001.jpg", filteredPairs.get(1).getImage1());

        assertEquals(2, filteredPairs.get(2).getFold());
        assertEquals(1, filteredPairs.get(2).getLabel());
        assertEquals("Eve/Eve_0001.jpg", filteredPairs.get(2).getImage1());

        assertEquals(2, filteredPairs.get(3).getFold());
        assertEquals(0, filteredPairs.get(3).getLabel());
        assertEquals("Eve/Eve_0001.jpg", filteredPairs.get(3).getImage1());
    }

    @Test
    void testAccuracyCalculation() {
        List<LfwPair> pairs = new ArrayList<>();
        // 2 positive pairs
        LfwPair p1 = new LfwPair(1, 1, "a", "b", 1);
        p1.setScore(0.8f);
        pairs.add(p1);

        LfwPair p2 = new LfwPair(2, 1, "a", "c", 1);
        p2.setScore(0.6f);
        pairs.add(p2);

        // 2 negative pairs
        LfwPair p3 = new LfwPair(3, 1, "a", "d", 0);
        p3.setScore(0.4f);
        pairs.add(p3);

        LfwPair p4 = new LfwPair(4, 1, "a", "e", 0);
        p4.setScore(0.2f);
        pairs.add(p4);

        // At threshold = 0.5:
        // p1 (0.8 >= 0.5, label 1) -> correct
        // p2 (0.6 >= 0.5, label 1) -> correct
        // p3 (0.4 < 0.5, label 0) -> correct
        // p4 (0.2 < 0.5, label 0) -> correct
        // Accuracy = 4/4 = 1.0
        assertEquals(1.0, MetricsCalculator.computeAccuracy(pairs, 0.5), 1e-6);

        // At threshold = 0.7:
        // p1 (0.8 >= 0.7) correct
        // p2 (0.6 < 0.7) wrong
        // p3 (0.4 < 0.7) correct
        // p4 (0.2 < 0.7) correct
        // Accuracy = 3/4 = 0.75
        assertEquals(0.75, MetricsCalculator.computeAccuracy(pairs, 0.7), 1e-6);

        // At threshold = 0.3:
        // p1 (0.8 >= 0.3) correct
        // p2 (0.6 >= 0.3) correct
        // p3 (0.4 >= 0.3) wrong
        // p4 (0.2 < 0.3) correct
        // Accuracy = 3/4 = 0.75
        assertEquals(0.75, MetricsCalculator.computeAccuracy(pairs, 0.3), 1e-6);

        // Best threshold should yield 1.0 accuracy
        double bestThreshold = MetricsCalculator.findBestThreshold(pairs);
        assertTrue(bestThreshold >= 0.4 && bestThreshold <= 0.6);
        assertEquals(1.0, MetricsCalculator.computeAccuracy(pairs, bestThreshold), 1e-6);
    }

    @Test
    void testEerCalculation() {
        // Construct a symmetric distribution around 0.5:
        // Positives: 0.3, 0.7
        // Negatives: 0.3, 0.7
        // At threshold = 0.5:
        // Positives: 0.3 is false negative -> FRR = 1/2 = 0.5
        // Negatives: 0.7 is false positive -> FAR = 1/2 = 0.5
        // FAR == FRR == 0.5 -> EER = 0.5
        List<LfwPair> pairs = new ArrayList<>();
        LfwPair p1 = new LfwPair(1, 1, "a", "b", 1);
        p1.setScore(0.3f);
        pairs.add(p1);

        LfwPair p2 = new LfwPair(2, 1, "a", "c", 1);
        p2.setScore(0.7f);
        pairs.add(p2);

        LfwPair p3 = new LfwPair(3, 1, "a", "d", 0);
        p3.setScore(0.3f);
        pairs.add(p3);

        LfwPair p4 = new LfwPair(4, 1, "a", "e", 0);
        p4.setScore(0.7f);
        pairs.add(p4);

        MetricsCalculator.EerResult eerResult = MetricsCalculator.computeEer(pairs);
        assertEquals(0.5, eerResult.eer(), 0.01);
        assertEquals(0.5, eerResult.farAtEer(), 0.01);
        assertEquals(0.5, eerResult.frrAtEer(), 0.01);
    }

    @Test
    void testCrossValidation() {
        // Fold 1: 1 positive (0.8), 1 negative (0.2)
        // Fold 2: 1 positive (0.8), 1 negative (0.2)
        List<LfwPair> pairs = new ArrayList<>();

        LfwPair p1 = new LfwPair(1, 1, "a", "b", 1);
        p1.setScore(0.8f);
        pairs.add(p1);

        LfwPair p2 = new LfwPair(2, 1, "a", "c", 0);
        p2.setScore(0.2f);
        pairs.add(p2);

        LfwPair p3 = new LfwPair(3, 2, "d", "e", 1);
        p3.setScore(0.8f);
        pairs.add(p3);

        LfwPair p4 = new LfwPair(4, 2, "d", "f", 0);
        p4.setScore(0.2f);
        pairs.add(p4);

        MetricsCalculator.CvResult cv = MetricsCalculator.crossValidate(pairs, 2);
        assertEquals(1.0, cv.meanAccuracy(), 1e-6);
        assertEquals(0.0, cv.stdAccuracy(), 1e-6);
        assertEquals(2, cv.foldAccuracies().length);
        assertEquals(1.0, cv.foldAccuracies()[0], 1e-6);
        assertEquals(1.0, cv.foldAccuracies()[1], 1e-6);
    }
}
