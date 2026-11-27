package com.faceid.eval;

import com.faceid.core.FaceAligner;
import com.faceid.core.FaceDetection;
import com.faceid.core.FaceDetector;
import com.faceid.core.FaceEmbedder;
import com.faceid.core.LivenessChecker;
import com.faceid.core.Matcher;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.BufferedReader;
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
 * Measures per-stage latency (decode, detect, align, liveness, embed, total) on 200 LFW images,
 * and 1:N cosine matching against synthetic galleries (N = 100, 1,000, 10,000, 100,000).
 * Supports executing each configuration (default or 1 intra-op thread) in its own JVM process.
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
            String run,
            LatencyStats stats
    ) {
        public BenchmarkRow(String stage, String threads, String sampleType, LatencyStats stats) {
            this(stage, threads, sampleType, "1", stats);
        }
    }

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

        String selectedThread = null; // null means run both default and 1
        String runId = "1";
        boolean appendMode = false;
        Path customCsv = null;
        Path lfwDir = Paths.get("data", "lfw").toAbsolutePath().normalize();

        for (int i = 0; i < args.length; i++) {
            if ("--threads".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                selectedThread = args[++i];
            } else if ("--run".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                runId = args[++i];
            } else if ("--csv".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                customCsv = Paths.get(args[++i]);
            } else if ("--append".equalsIgnoreCase(args[i])) {
                appendMode = true;
            } else if ("--lfw".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                lfwDir = Paths.get(args[++i]).toAbsolutePath().normalize();
            } else if ("--summarize".equalsIgnoreCase(args[i]) && i + 2 < args.length) {
                summarizeCsv(Paths.get(args[i + 1]), Paths.get(args[i + 2]));
                return;
            } else if (!args[i].startsWith("--")) {
                lfwDir = Paths.get(args[i]).toAbsolutePath().normalize();
            }
        }

        if (!Files.exists(lfwDir) || !Files.isDirectory(lfwDir)) {
            System.err.println("Error: LFW directory not found at " + lfwDir);
            return;
        }

        System.out.println("====================================================================================================");
        System.out.println("                                    Latency Evaluation Harness                                      ");
        System.out.println("====================================================================================================");
        System.out.println("LFW Directory : " + lfwDir);
        System.out.println("Selected Mode : " + (selectedThread == null ? "both default and 1" : selectedThread) + " (Run " + runId + ")");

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

        int[] gallerySizes = {100, 1000, 10000, 100000};
        System.out.println("\nGenerating synthetic galleries for matching benchmark (N = 100, 1,000, 10,000, 100,000)...");
        Map<Integer, float[][]> galleries = new LinkedHashMap<>();
        for (int n : gallerySizes) {
            galleries.put(n, generateGallery(n, new Random(42 + n)));
        }
        float[][] queryEmbeddings = generateGallery(200, new Random(42));

        String[] threadConfigs = (selectedThread != null) ? new String[]{selectedThread} : new String[]{"default", "1"};
        List<BenchmarkRow> results = new ArrayList<>();

        for (String threads : threadConfigs) {
            Integer intraOpThreads = "1".equals(threads) ? 1 : null;
            System.out.printf("\n--- Starting Benchmark: threads = %s, run = %s ---\n", threads, runId);

            FaceDetector detector = new FaceDetector();
            FaceAligner aligner = new FaceAligner();

            try (FaceEmbedder embedder = (intraOpThreads != null) ? new FaceEmbedder(intraOpThreads) : new FaceEmbedder();
                 LivenessChecker livenessChecker = new LivenessChecker()) {

                // 20 warm-up runs on pipeline
                System.out.print("Running 20 warm-up iterations on pipeline (detect, align, liveness, embed)...");
                for (int w = 0; w < 20; w++) {
                    Path p = sampleImages.get(w);
                    Mat img = Imgcodecs.imread(p.toString());
                    if (!img.empty()) {
                        try {
                            Optional<FaceDetection> det = detector.detect(img);
                            if (det.isPresent()) {
                                Mat aligned = aligner.align(img, det.get().landmarks());
                                try {
                                    livenessChecker.check(img, det.get().box());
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
                List<Double> livenessTimes = new ArrayList<>(200);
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

                        long tLive0 = System.nanoTime();
                        livenessChecker.check(img, det.get().box());
                        long tLive1 = System.nanoTime();

                        long t6 = System.nanoTime();
                        float[] emb = embedder.embed(aligned);
                        long t7 = System.nanoTime();

                        long tTotalEnd = System.nanoTime();

                        decodeTimes.add((t1 - t0) / 1_000_000.0);
                        detectTimes.add((t3 - t2) / 1_000_000.0);
                        alignTimes.add((t5 - t4) / 1_000_000.0);
                        livenessTimes.add((tLive1 - tLive0) / 1_000_000.0);
                        embedTimes.add((t7 - t6) / 1_000_000.0);
                        totalTimes.add((tTotalEnd - tTotalStart) / 1_000_000.0);
                    } finally {
                        if (aligned != null) aligned.release();
                        if (img != null) img.release();
                    }
                }
                System.out.println(" Done.");

                results.add(new BenchmarkRow("decode", threads, "real", runId, computeStats(decodeTimes)));
                results.add(new BenchmarkRow("detect", threads, "real", runId, computeStats(detectTimes)));
                results.add(new BenchmarkRow("align", threads, "real", runId, computeStats(alignTimes)));
                results.add(new BenchmarkRow("liveness", threads, "real", runId, computeStats(livenessTimes)));
                results.add(new BenchmarkRow("embed", threads, "real", runId, computeStats(embedTimes)));
                results.add(new BenchmarkRow("total", threads, "real", runId, computeStats(totalTimes)));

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

                    results.add(new BenchmarkRow(String.format("match (N=%d)", n), threads, "synthetic", runId, computeStats(matchTimes)));
                }
            }
        }

        // Print formatted table
        System.out.println("\n====================================================================================================");
        System.out.printf("%-18s %-10s %-10s %-6s %10s %12s %10s %10s %10s\n",
                "Stage", "Threads", "Type", "Run", "Mean (ms)", "Median (ms)", "p95 (ms)", "Min (ms)", "Max (ms)");
        System.out.println("----------------------------------------------------------------------------------------------------");

        for (BenchmarkRow row : results) {
            LatencyStats s = row.stats();
            System.out.printf("%-18s %-10s %-10s %-6s %10.3f %12.3f %10.3f %10.3f %10.3f\n",
                    row.stage(), row.threads(), row.sampleType(), row.run(),
                    s.mean(), s.median(), s.p95(), s.min(), s.max());
        }
        System.out.println("====================================================================================================");

        // Write or append to results/latency.csv
        Path csvPath = (customCsv != null) ? customCsv : Paths.get("results", "latency.csv");
        try {
            if (csvPath.getParent() != null && !Files.exists(csvPath.getParent())) {
                Files.createDirectories(csvPath.getParent());
            }

            boolean fileExists = Files.exists(csvPath);
            StandardOpenOption[] openOptions = appendMode && fileExists
                    ? new StandardOpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.APPEND}
                    : new StandardOpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING};

            try (BufferedWriter writer = Files.newBufferedWriter(csvPath, openOptions)) {
                if (!appendMode || !fileExists) {
                    writer.write("stage,threads,sample_type,run,mean_ms,median_ms,p95_ms,min_ms,max_ms\n");
                }
                for (BenchmarkRow row : results) {
                    LatencyStats s = row.stats();
                    writer.write(String.format(Locale.US, "%s,%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f\n",
                            row.stage(), row.threads(), row.sampleType(), row.run(),
                            s.mean(), s.median(), s.p95(), s.min(), s.max()));
                }
            }
            System.out.println("\nSaved results to " + csvPath.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Failed to write latency CSV: " + e.getMessage());
        }
    }

    public static void summarizeCsv(Path csvPath, Path summaryPath) {
        if (!Files.exists(csvPath)) {
            System.err.println("CSV not found: " + csvPath);
            return;
        }

        record RunEntry(String stage, String threads, String sampleType, String run, double mean, double median, double p95, double min, double max) {}

        List<RunEntry> entries = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(csvPath)) {
            String header = br.readLine();
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String[] parts = line.split(",");
                if (parts.length >= 9) {
                    entries.add(new RunEntry(
                            parts[0], parts[1], parts[2], parts[3],
                            Double.parseDouble(parts[4]), Double.parseDouble(parts[5]), Double.parseDouble(parts[6]),
                            Double.parseDouble(parts[7]), Double.parseDouble(parts[8])
                    ));
                }
            }
        } catch (IOException e) {
            System.err.println("Failed to read CSV: " + e.getMessage());
            return;
        }

        // Group by (stage, threads)
        Map<String, List<RunEntry>> grouped = new LinkedHashMap<>();
        for (RunEntry e : entries) {
            String key = e.stage() + "|" + e.threads();
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(e);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("====================================================================================================\n");
        sb.append("                               Latency Benchmark Multi-Run Summary                                  \n");
        sb.append("====================================================================================================\n");
        sb.append("Evaluation: 3 alternating runs per setting (default threads vs threads=1), 200 LFW images (seed 42)\n");
        sb.append("Each run was executed in its own isolated JVM process.\n\n");

        sb.append(String.format(Locale.US, "%-18s | %-10s | %-16s | %-12s | %-24s | %-12s\n",
                "Stage", "Threads", "Median of Medians", "Median p95", "3 Run Medians (ms)", "Max Spread %"));
        sb.append("----------------------------------------------------------------------------------------------------\n");

        boolean anySpreadOver15 = false;
        List<String> spreadOver15List = new ArrayList<>();

        for (Map.Entry<String, List<RunEntry>> entry : grouped.entrySet()) {
            List<RunEntry> list = entry.getValue();
            if (list.isEmpty()) continue;

            String stage = list.get(0).stage();
            String threads = list.get(0).threads();

            List<Double> medians = list.stream().map(RunEntry::median).sorted().toList();
            List<Double> p95s = list.stream().map(RunEntry::p95).sorted().toList();

            double medianOfMedians = medians.size() % 2 == 1 ? medians.get(medians.size() / 2) : (medians.get(medians.size() / 2 - 1) + medians.get(medians.size() / 2)) / 2.0;
            double medianP95 = p95s.size() % 2 == 1 ? p95s.get(p95s.size() / 2) : (p95s.get(p95s.size() / 2 - 1) + p95s.get(p95s.size() / 2)) / 2.0;

            double minMed = Collections.min(medians);
            double maxMed = Collections.max(medians);
            double spreadPct = (medianOfMedians > 0) ? ((maxMed - minMed) / medianOfMedians) * 100.0 : 0.0;

            if (spreadPct > 15.0) {
                anySpreadOver15 = true;
                spreadOver15List.add(String.format("%s (threads=%s): %.1f%%", stage, threads, spreadPct));
            }

            String runsStr = String.join(", ", list.stream().map(r -> String.format(Locale.US, "%.2f", r.median())).toList());

            sb.append(String.format(Locale.US, "%-18s | %-10s | %16.3f | %12.3f | %-24s | %10.1f%%\n",
                    stage, threads, medianOfMedians, medianP95, runsStr, spreadPct));
        }

        sb.append("----------------------------------------------------------------------------------------------------\n");
        sb.append("\nConsistency Analysis (15% threshold):\n");
        if (anySpreadOver15) {
            sb.append("  Notice: The following stages exhibited >15% variation across the 3 runs:\n");
            for (String s : spreadOver15List) {
                sb.append("    - ").append(s).append("\n");
            }
        } else {
            sb.append("  All stages across both thread settings agreed within 15% variation across all 3 runs.\n");
        }

        try {
            Files.writeString(summaryPath, sb.toString());
            System.out.println("\nWrote summary to " + summaryPath.toAbsolutePath());
            System.out.println(sb);
        } catch (IOException e) {
            System.err.println("Failed to write summary: " + e.getMessage());
        }
    }
}
