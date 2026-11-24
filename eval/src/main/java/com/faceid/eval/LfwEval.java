package com.faceid.eval;

import com.faceid.core.FaceAligner;
import com.faceid.core.FaceDetection;
import com.faceid.core.FaceDetector;
import com.faceid.core.FaceEmbedder;
import com.faceid.core.Matcher;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * LFW Evaluation Harness.
 * Implements 10-fold cross-validation on LFW pairs according to the standard evaluation protocol.
 */
public class LfwEval {

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Usage: LfwEval <lfw_folder> [--perFold K]");
            return;
        }

        OpenCV.loadLocally();

        Path lfwDir = Paths.get(args[0]).toAbsolutePath().normalize();
        Integer perFold = null;

        for (int i = 1; i < args.length; i++) {
            if ("--perFold".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                perFold = Integer.parseInt(args[i + 1]);
                i++;
            }
        }

        if (!Files.exists(lfwDir) || !Files.isDirectory(lfwDir)) {
            System.err.println("Error: LFW directory does not exist: " + lfwDir);
            return;
        }

        Path pairsFile = lfwDir.resolve("pairs.txt");
        if (!Files.exists(pairsFile)) {
            System.err.println("Error: pairs.txt not found in " + lfwDir);
            return;
        }

        System.out.println("==================================================");
        System.out.println("            LFW Evaluation Harness                ");
        System.out.println("==================================================");
        System.out.println("LFW Directory : " + lfwDir);
        System.out.println("Pairs file    : " + pairsFile);
        System.out.println("Per-fold cap  : " + (perFold != null ? perFold + " matched + " + perFold + " mismatched" : "Full (300/300)"));

        // 1. Parse pairs.txt
        List<LfwPair> pairs;
        try {
            pairs = LfwParser.parse(pairsFile, perFold);
        } catch (IOException e) {
            System.err.println("Failed to parse pairs.txt: " + e.getMessage());
            return;
        }

        int totalPairs = pairs.size();
        System.out.println("Total pairs to evaluate: " + totalPairs + "\n");

        // 2. Initialize single detector, aligner, embedder
        FaceDetector detector = new FaceDetector();
        FaceAligner aligner = new FaceAligner();

        Map<String, Optional<float[]>> embeddingCache = new ConcurrentHashMap<>();
        int[] imagesProcessed = {0};
        long startTime = System.currentTimeMillis();

        int detectionFailedCount = 0;

        try (FaceEmbedder embedder = new FaceEmbedder()) {
            for (LfwPair pair : pairs) {
                Optional<float[]> emb1 = getOrComputeEmbedding(lfwDir, pair.getImage1(), detector, aligner, embedder, embeddingCache, imagesProcessed, startTime);
                Optional<float[]> emb2 = getOrComputeEmbedding(lfwDir, pair.getImage2(), detector, aligner, embedder, embeddingCache, imagesProcessed, startTime);

                if (emb1.isEmpty() || emb2.isEmpty()) {
                    pair.setStatus(LfwPair.Status.DETECTION_FAILED);
                    pair.setScore(-1.0f);
                    detectionFailedCount++;
                } else {
                    float sim = Matcher.cosine(emb1.get(), emb2.get());
                    pair.setStatus(LfwPair.Status.OK);
                    pair.setScore(sim);
                }
            }
        }

        long totalElapsedMs = System.currentTimeMillis() - startTime;
        System.out.println("\nEvaluation completed in " + String.format("%.2f", totalElapsedMs / 1000.0) + " s.");
        System.out.println("Unique images processed : " + embeddingCache.size());
        System.out.println("Pairs with failed detect : " + detectionFailedCount + " / " + totalPairs);

        // 3. Compute Metrics
        // (a) Failed pairs excluded
        List<LfwPair> validPairs = pairs.stream()
                .filter(p -> p.getStatus() == LfwPair.Status.OK)
                .collect(Collectors.toList());

        MetricsCalculator.CvResult cvExcluded = MetricsCalculator.crossValidate(validPairs, 10);
        MetricsCalculator.EerResult eerExcluded = MetricsCalculator.computeEer(validPairs);
        double bestThreshExcluded = MetricsCalculator.findBestThreshold(validPairs);
        double bestAccExcluded = MetricsCalculator.computeAccuracy(validPairs, bestThreshExcluded);

        // (b) Failed pairs counted as errors (score -1)
        MetricsCalculator.CvResult cvAll = MetricsCalculator.crossValidate(pairs, 10);
        MetricsCalculator.EerResult eerAll = MetricsCalculator.computeEer(pairs);
        double bestThreshAll = MetricsCalculator.findBestThreshold(pairs);
        double bestAccAll = MetricsCalculator.computeAccuracy(pairs, bestThreshAll);

        // Print Results to console
        printConsoleReport(totalPairs, detectionFailedCount, validPairs.size(),
                cvExcluded, eerExcluded, bestThreshExcluded, bestAccExcluded,
                cvAll, eerAll, bestThreshAll, bestAccAll);

        // 4. Write artifacts to results/
        Path resultsDir = Paths.get("results");
        try {
            Files.createDirectories(resultsDir);
            writeScoresCsv(resultsDir.resolve("lfw_scores.csv"), pairs);
            writeRocCsv(resultsDir.resolve("lfw_roc.csv"), pairs);
            writeSummaryTxt(resultsDir.resolve("lfw_summary.txt"), totalPairs, detectionFailedCount, validPairs.size(),
                    cvExcluded, eerExcluded, bestThreshExcluded, bestAccExcluded,
                    cvAll, eerAll, bestThreshAll, bestAccAll, totalElapsedMs);
            writeEnvironmentTxt(resultsDir.resolve("environment.txt"));
            System.out.println("\nResults successfully written to results/ directory:");
            System.out.println("  - results/lfw_scores.csv");
            System.out.println("  - results/lfw_roc.csv");
            System.out.println("  - results/lfw_summary.txt");
            System.out.println("  - results/environment.txt");
        } catch (IOException e) {
            System.err.println("Error writing results files: " + e.getMessage());
        }

        System.out.println("==================================================");
    }

    private static Optional<float[]> getOrComputeEmbedding(
            Path baseDir,
            String relativeImagePath,
            FaceDetector detector,
            FaceAligner aligner,
            FaceEmbedder embedder,
            Map<String, Optional<float[]>> cache,
            int[] progressCounter,
            long startTime
    ) {
        return cache.computeIfAbsent(relativeImagePath, relPath -> {
            Path fullPath = baseDir.resolve(relPath);
            if (!Files.exists(fullPath)) {
                return Optional.empty();
            }

            Mat img = Imgcodecs.imread(fullPath.toString());
            if (img.empty()) {
                img.release();
                return Optional.empty();
            }

            Optional<FaceDetection> det = detector.detect(img);
            if (det.isEmpty()) {
                img.release();
                return Optional.empty();
            }

            Mat aligned = aligner.align(img, det.get());
            img.release(); // Free original image memory immediately

            float[] embedding = embedder.embed(aligned);
            aligned.release(); // Free aligned face memory immediately

            // Progress reporting every 200 unique images
            int count = ++progressCounter[0];
            if (count % 200 == 0) {
                long elapsed = System.currentTimeMillis() - startTime;
                double secs = elapsed / 1000.0;
                double speed = secs > 0 ? count / secs : 0;
                System.out.printf("[Progress] Processed %d images in %.2f s (%.1f img/s)%n", count, secs, speed);
            }

            return Optional.of(embedding);
        });
    }

    private static void printConsoleReport(
            int totalPairs, int failedCount, int validCount,
            MetricsCalculator.CvResult cvExcluded, MetricsCalculator.EerResult eerExcluded, double bestThreshEx, double bestAccEx,
            MetricsCalculator.CvResult cvAll, MetricsCalculator.EerResult eerAll, double bestThreshAll, double bestAccAll
    ) {
        System.out.println("\n==================================================");
        System.out.println("               LFW EVALUATION RESULTS             ");
        System.out.println("==================================================");

        System.out.println("\n--- Option (a): Failed Pairs Excluded ---");
        System.out.printf("  Valid pairs evaluated    : %d (excluded %d failed pairs)%n", validCount, failedCount);
        System.out.printf("  10-Fold CV Accuracy      : %.4f ± %.4f (%.2f%% ± %.2f%%)%n",
                cvExcluded.meanAccuracy(), cvExcluded.stdAccuracy(),
                cvExcluded.meanAccuracy() * 100, cvExcluded.stdAccuracy() * 100);
        System.out.printf("  Best Single-Thresh Acc   : %.4f (threshold = %.4f)%n", bestAccEx, bestThreshEx);
        System.out.printf("  Equal Error Rate (EER)   : %.4f (threshold = %.4f)%n", eerExcluded.eer(), eerExcluded.thresholdAtEer());

        System.out.println("\n--- Option (b): Failed Pairs Counted as Errors (score -1) ---");
        System.out.printf("  Total pairs evaluated    : %d%n", totalPairs);
        System.out.printf("  10-Fold CV Accuracy      : %.4f ± %.4f (%.2f%% ± %.2f%%)%n",
                cvAll.meanAccuracy(), cvAll.stdAccuracy(),
                cvAll.meanAccuracy() * 100, cvAll.stdAccuracy() * 100);
        System.out.printf("  Best Single-Thresh Acc   : %.4f (threshold = %.4f)%n", bestAccAll, bestThreshAll);
        System.out.printf("  Equal Error Rate (EER)   : %.4f (threshold = %.4f)%n", eerAll.eer(), eerAll.thresholdAtEer());
    }

    private static void writeScoresCsv(Path path, List<LfwPair> pairs) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("pair_id,fold,image1,image2,label,score,status\n");
            for (LfwPair p : pairs) {
                writer.write(String.format("%d,%d,%s,%s,%d,%.6f,%s\n",
                        p.getPairId(), p.getFold(), p.getImage1(), p.getImage2(),
                        p.getLabel(), p.getScore(), p.getStatus().name()));
            }
        }
    }

    private static void writeRocCsv(Path path, List<LfwPair> pairs) throws IOException {
        List<MetricsCalculator.RocPoint> rocPoints = MetricsCalculator.computeRocCurve(pairs, -1.0, 1.0, 0.005);
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("threshold,FAR,FRR\n");
            for (MetricsCalculator.RocPoint pt : rocPoints) {
                writer.write(String.format("%.4f,%.6f,%.6f\n", pt.threshold(), pt.far(), pt.frr()));
            }
        }
    }

    private static void writeSummaryTxt(
            Path path, int totalPairs, int failedCount, int validCount,
            MetricsCalculator.CvResult cvEx, MetricsCalculator.EerResult eerEx, double bestThreshEx, double bestAccEx,
            MetricsCalculator.CvResult cvAll, MetricsCalculator.EerResult eerAll, double bestThreshAll, double bestAccAll,
            long elapsedMs
    ) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("LFW Verification Evaluation Summary\n");
            writer.write("=====================================\n\n");
            writer.write("Total Pairs Evaluated   : " + totalPairs + "\n");
            writer.write("Detection Failed Pairs  : " + failedCount + "\n");
            writer.write("Elapsed Time            : " + String.format("%.2f s", elapsedMs / 1000.0) + "\n\n");

            writer.write("1. Protocol (a): Detection Failed Pairs Excluded\n");
            writer.write("------------------------------------------------\n");
            writer.write("Pairs Evaluated         : " + validCount + "\n");
            writer.write(String.format("10-Fold CV Accuracy     : %.4f ± %.4f\n", cvEx.meanAccuracy(), cvEx.stdAccuracy()));
            for (int f = 0; f < cvEx.foldAccuracies().length; f++) {
                writer.write(String.format("  Fold %2d: Acc = %.4f (threshold = %.4f)\n", f + 1, cvEx.foldAccuracies()[f], cvEx.foldThresholds()[f]));
            }
            writer.write(String.format("Best Single-Thresh Acc  : %.4f (threshold = %.4f)\n", bestAccEx, bestThreshEx));
            writer.write(String.format("Equal Error Rate (EER)  : %.4f (threshold = %.4f, FAR=%.4f, FRR=%.4f)\n\n",
                    eerEx.eer(), eerEx.thresholdAtEer(), eerEx.farAtEer(), eerEx.frrAtEer()));

            writer.write("2. Protocol (b): Detection Failed Pairs Counted as Errors (score = -1)\n");
            writer.write("----------------------------------------------------------------------\n");
            writer.write("Pairs Evaluated         : " + totalPairs + "\n");
            writer.write(String.format("10-Fold CV Accuracy     : %.4f ± %.4f\n", cvAll.meanAccuracy(), cvAll.stdAccuracy()));
            for (int f = 0; f < cvAll.foldAccuracies().length; f++) {
                writer.write(String.format("  Fold %2d: Acc = %.4f (threshold = %.4f)\n", f + 1, cvAll.foldAccuracies()[f], cvAll.foldThresholds()[f]));
            }
            writer.write(String.format("Best Single-Thresh Acc  : %.4f (threshold = %.4f)\n", bestAccAll, bestThreshAll));
            writer.write(String.format("Equal Error Rate (EER)  : %.4f (threshold = %.4f, FAR=%.4f, FRR=%.4f)\n",
                    eerAll.eer(), eerAll.thresholdAtEer(), eerAll.farAtEer(), eerAll.frrAtEer()));
        }
    }

    private static void writeEnvironmentTxt(Path path) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("Execution Environment Details\n");
            writer.write("==============================\n\n");
            writer.write("OS Name               : " + System.getProperty("os.name") + "\n");
            writer.write("OS Version            : " + System.getProperty("os.version") + "\n");
            writer.write("OS Architecture       : " + System.getProperty("os.arch") + "\n");
            writer.write("Java Version          : " + System.getProperty("java.version") + "\n");
            writer.write("Java Vendor           : " + System.getProperty("java.vendor") + "\n");
            writer.write("Java Home             : " + System.getProperty("java.home") + "\n");
            writer.write("Available Processors  : " + Runtime.getRuntime().availableProcessors() + "\n");
            long maxMem = Runtime.getRuntime().maxMemory() / (1024 * 1024);
            long totalMem = Runtime.getRuntime().totalMemory() / (1024 * 1024);
            long freeMem = Runtime.getRuntime().freeMemory() / (1024 * 1024);
            writer.write(String.format("JVM Memory (MB)       : Max=%d, Total=%d, Free=%d\n\n", maxMem, totalMem, freeMem));

            writer.write("Model Files in models/:\n");
            writer.write("-----------------------\n");
            Path modelsDir = Paths.get("models");
            if (Files.exists(modelsDir) && Files.isDirectory(modelsDir)) {
                try (Stream<Path> stream = Files.list(modelsDir)) {
                    List<Path> models = stream.filter(Files::isRegularFile).sorted().collect(Collectors.toList());
                    for (Path m : models) {
                        writer.write(String.format("  - %-36s : %d bytes (%.2f MB)\n",
                                m.getFileName().toString(), Files.size(m), Files.size(m) / (1024.0 * 1024.0)));
                    }
                }
            }
        }
    }
}
