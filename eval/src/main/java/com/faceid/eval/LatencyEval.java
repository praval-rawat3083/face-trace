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
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.stream.Stream;

/**
 * Latency Evaluation Harness.
 * Measures per-stage latency (decode, detect, align, embed, total) on 200 LFW images,
 * and 1:N cosine matching against synthetic galleries (N = 100, 1,000, 10,000, 100,000).
 * Runs twice: with default ONNX Runtime thread count and with intra-op threads = 1.
 */
public class LatencyEval {

    public record LatencyStats(
            double mean,
            double median,
            double p95,
            double min,
            double max
    ) {}

    public record BenchmarkRow(
            String stage,
            String threads,
            String sampleType,
            LatencyStats stats
    ) {}

    public static LatencyStats computeStats(List<Double> latencies) {
        if (latencies == null || latencies.isEmpty()) {
            return new LatencyStats(0.0, 0.0, 0.0, 0.0, 0.0);
        }
        List<Double> sorted = new ArrayList<>(latencies);
        Collections.sort(sorted);
        double sum = 0.0;
        for (double v : sorted) {
            sum += v;
        }
        double mean = sum / sorted.size();
        double min = sorted.get(0);
        double max = sorted.get(sorted.size() - 1);

        double median;
        int n = sorted.size();
        if (n % 2 == 1) {
            median = sorted.get(n / 2);
        } else {
            median = (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
        }

        int p95Index = (int) Math.ceil(0.95 * n) - 1;
        p95Index = Math.max(0, Math.min(p95Index, n - 1));
        double p95 = sorted.get(p95Index);

        return new LatencyStats(mean, median, p95, min, max);
    }

    public static float[][] generateGallery(int n, Random rng) {
        float[][] gallery = new float[n][512];
        for (int i = 0; i < n; i++) {
            float sumSq = 0f;
            for (int d = 0; d < 512; d++) {
                gallery[i][d] = (float) rng.nextGaussian();
                sumSq += gallery[i][d] * gallery[i][d];
            }
            float norm = (float) Math.sqrt(sumSq);
            if (norm > 0) {
                for (int d = 0; d < 512; d++) {
                    gallery[i][d] /= norm;
                }
            }
        }
        return gallery;
    }

    public static void main(String[] args) {
        OpenCV.loadLocally();

        Path lfwDir;
        if (args.length >= 1) {
            lfwDir = Paths.get(args[0]).toAbsolutePath().normalize();
        } else {
            lfwDir = Paths.get("data", "lfw").toAbsolutePath().normalize();
        }

        if (!Files.exists(lfwDir) || !Files.isDirectory(lfwDir)) {
            System.err.println("Error: LFW directory not found at " + lfwDir);
            return;
        }

        System.out.println("====================================================================================================");
        System.out.println("                                    Latency Evaluation Harness                                      ");
        System.out.println("====================================================================================================");
        System.out.println("LFW Directory : " + lfwDir);

        // 1. Select fixed random sample of 200 LFW images (seed 42) in which a face is detected
        System.out.println("\nSampling 200 images with detected faces (seed 42)...");
        List<Path> candidateImages = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(lfwDir)) {
            walk.filter(Files::isRegularFile)
                .filter(p -> {
                    String name = p.getFileName().toString().toLowerCase();
                    return name.endsWith(".jpg") || name.endsWith(".jpeg");
                })
                .forEach(candidateImages::add);
        } catch (IOException e) {
            System.err.println("Failed to scan LFW directory: " + e.getMessage());
            return;
        }

        // Sort relative paths lexicographically for OS-independent determinism
        candidateImages.sort(Comparator.comparing(Path::toString));
        Collections.shuffle(candidateImages, new Random(42));

        List<Path> sampleImages = new ArrayList<>(200);
        FaceDetector sampleDetector = new FaceDetector();
        int testedCount = 0;

        for (Path p : candidateImages) {
            testedCount++;
            Mat img = Imgcodecs.imread(p.toString());
            if (!img.empty()) {
                try {
                    Optional<FaceDetection> det = sampleDetector.detect(img);
                    if (det.isPresent()) {
                        sampleImages.add(p);
                        if (sampleImages.size() == 200) {
                            break;
                        }
                    }
                } finally {
                    img.release();
                }
            }
        }

        System.out.printf("Successfully sampled 200 valid images with detected faces (checked %d candidates).\n", testedCount);

        // Prepare synthetic galleries for matching: N = 100, 1000, 10000, 100000
        int[] gallerySizes = {100, 1000, 10000, 100000};
        System.out.println("\nGenerating synthetic galleries for matching benchmark (N = 100, 1,000, 10,000, 100,000)...");
        Map<Integer, float[][]> galleries = new LinkedHashMap<>();
        for (int n : gallerySizes) {
            galleries.put(n, generateGallery(n, new Random(42 + n)));
        }
        float[][] queryEmbeddings = generateGallery(200, new Random(42));

        // Benchmark configurations: Run 1 = default, Run 2 = intra-op threads = 1
        String[] threadConfigs = {"default", "1"};
        List<BenchmarkRow> results = new ArrayList<>();

        for (String threads : threadConfigs) {
            Integer intraOpThreads = "1".equals(threads) ? 1 : null;
            System.out.printf("\n--- Starting Benchmark: threads = %s ---\n", threads);

            FaceDetector detector = new FaceDetector();
            FaceAligner aligner = new FaceAligner();

            try (FaceEmbedder embedder = (intraOpThreads != null) ? new FaceEmbedder(intraOpThreads) : new FaceEmbedder()) {
                // 20 warm-up runs on pipeline
                System.out.print("Running 20 warm-up iterations on pipeline...");
                for (int w = 0; w < 20; w++) {
                    Path p = sampleImages.get(w);
                    Mat img = Imgcodecs.imread(p.toString());
                    if (!img.empty()) {
                        try {
                            Optional<FaceDetection> det = detector.detect(img);
                            if (det.isPresent()) {
                                Mat aligned = aligner.align(img, det.get().landmarks());
                                try {
                                    embedder.embed(aligned);
                                } finally {
                                    aligned.release();
                                }
                            }
                        } finally {
                            img.release();
                        }
                    }
                }
                System.out.println(" Done.");

                // 200 timed runs on pipeline
                System.out.print("Timing 200 images across pipeline stages...");
                List<Double> decodeTimes = new ArrayList<>(200);
                List<Double> detectTimes = new ArrayList<>(200);
                List<Double> alignTimes = new ArrayList<>(200);
                List<Double> embedTimes = new ArrayList<>(200);
                List<Double> totalTimes = new ArrayList<>(200);

                for (Path p : sampleImages) {
                    long tTotalStart = System.nanoTime();

                    long t0 = System.nanoTime();
                    Mat img = Imgcodecs.imread(p.toString());
                    long t1 = System.nanoTime();

                    Mat aligned = null;
                    try {
                        long t2 = System.nanoTime();
                        Optional<FaceDetection> det = detector.detect(img);
                        long t3 = System.nanoTime();

                        if (det.isEmpty()) {
                            continue;
                        }

                        long t4 = System.nanoTime();
                        aligned = aligner.align(img, det.get().landmarks());
                        long t5 = System.nanoTime();

                        long t6 = System.nanoTime();
                        float[] emb = embedder.embed(aligned);
                        long t7 = System.nanoTime();

                        long tTotalEnd = System.nanoTime();

                        decodeTimes.add((t1 - t0) / 1_000_000.0);
                        detectTimes.add((t3 - t2) / 1_000_000.0);
                        alignTimes.add((t5 - t4) / 1_000_000.0);
                        embedTimes.add((t7 - t6) / 1_000_000.0);
                        totalTimes.add((tTotalEnd - tTotalStart) / 1_000_000.0);
                    } finally {
                        if (aligned != null) aligned.release();
                        if (img != null) img.release();
                    }
                }
                System.out.println(" Done.");

                results.add(new BenchmarkRow("decode", threads, "real", computeStats(decodeTimes)));
                results.add(new BenchmarkRow("detect", threads, "real", computeStats(detectTimes)));
                results.add(new BenchmarkRow("align", threads, "real", computeStats(alignTimes)));
                results.add(new BenchmarkRow("embed", threads, "real", computeStats(embedTimes)));
                results.add(new BenchmarkRow("total", threads, "real", computeStats(totalTimes)));

                // Benchmark 1:N matching for each gallery size
                for (int n : gallerySizes) {
                    float[][] gallery = galleries.get(n);

                    // 20 warm-up matching searches
                    for (int w = 0; w < 20; w++) {
                        float[] q = queryEmbeddings[w];
                        float best = -1f;
                        for (int i = 0; i < n; i++) {
                            float s = Matcher.cosine(q, gallery[i]);
                            if (s > best) best = s;
                        }
                    }

                    // 200 timed matching searches
                    List<Double> matchTimes = new ArrayList<>(200);
                    for (int t = 0; t < 200; t++) {
                        float[] q = queryEmbeddings[t];
                        long t0 = System.nanoTime();
                        float best = -1f;
                        for (int i = 0; i < n; i++) {
                            float s = Matcher.cosine(q, gallery[i]);
                            if (s > best) best = s;
                        }
                        long t1 = System.nanoTime();
                        matchTimes.add((t1 - t0) / 1_000_000.0);
                    }

                    results.add(new BenchmarkRow(String.format("match (N=%d)", n), threads, "synthetic", computeStats(matchTimes)));
                }
            }
        }

        // Print formatted table
        System.out.println("\n====================================================================================================");
        System.out.printf("%-20s %-10s %-12s %10s %12s %10s %10s %10s\n",
                "Stage", "Threads", "Type", "Mean (ms)", "Median (ms)", "p95 (ms)", "Min (ms)", "Max (ms)");
        System.out.println("----------------------------------------------------------------------------------------------------");

        String prevThreads = "";
        for (BenchmarkRow row : results) {
            if (!prevThreads.isEmpty() && !prevThreads.equals(row.threads())) {
                System.out.println("----------------------------------------------------------------------------------------------------");
            }
            prevThreads = row.threads();
            LatencyStats s = row.stats();
            System.out.printf("%-20s %-10s %-12s %10.3f %12.3f %10.3f %10.3f %10.3f\n",
                    row.stage(), row.threads(), row.sampleType(),
                    s.mean(), s.median(), s.p95(), s.min(), s.max());
        }
        System.out.println("====================================================================================================");

        // Write results/latency.csv
        Path resultsDir = Paths.get("results");
        try {
            Files.createDirectories(resultsDir);
            Path csvPath = resultsDir.resolve("latency.csv");
            try (BufferedWriter writer = Files.newBufferedWriter(csvPath)) {
                writer.write("stage,threads,sample_type,mean_ms,median_ms,p95_ms,min_ms,max_ms\n");
                for (BenchmarkRow row : results) {
                    LatencyStats s = row.stats();
                    writer.write(String.format(Locale.US, "%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f\n",
                            row.stage(), row.threads(), row.sampleType(),
                            s.mean(), s.median(), s.p95(), s.min(), s.max()));
                }
            }
            System.out.println("\nSaved results to " + csvPath.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Failed to write results/latency.csv: " + e.getMessage());
        }

        // Append machine and thread settings to results/environment.txt
        Path envPath = resultsDir.resolve("environment.txt");
        try {
            String appendContent = String.format(Locale.US, """
                    
                    Latency Benchmark Configuration
                    ===============================
                    Sampled Real Images    : 200 LFW images (random seed 42)
                    Warm-up Iterations     : 20 iterations prior to timing
                    Timing Method          : System.nanoTime()
                    Thread Settings Tested :
                      - Run 1: default (ONNX Runtime default thread pool on %d cores)
                      - Run 2: threads = 1 (intra-op thread count = 1)
                    Synthetic Match Tests  : 1:N cosine search on L2-normalized 512-d galleries (N = 100, 1,000, 10,000, 100,000)
                    """, Runtime.getRuntime().availableProcessors());

            Files.writeString(envPath, appendContent, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            System.out.println("Appended benchmark configuration to " + envPath.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Failed to append to results/environment.txt: " + e.getMessage());
        }
    }
}
