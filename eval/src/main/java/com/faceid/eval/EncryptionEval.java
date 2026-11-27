package com.faceid.eval;

import com.faceid.core.TemplateCrypto;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.*;

/**
 * Benchmark measuring the performance of AES-256-GCM template encryption and decryption.
 * Measures single-template latency (warm-up + 1000 iterations) and multi-template gallery
 * load-and-decrypt across N = 100, 1,000, 10,000, and 100,000 templates.
 */
public class EncryptionEval {

    public record Stats(
            double mean,
            double median,
            double p95,
            double min,
            double max
    ) {}

    public record GalleryResult(
            int n,
            double medianMs,
            List<Double> repeatRunsMs
    ) {}

    public static Stats computeStats(List<Double> samples) {
        if (samples == null || samples.isEmpty()) {
            return new Stats(0, 0, 0, 0, 0);
        }
        List<Double> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        double sum = 0.0;
        for (double d : sorted) {
            sum += d;
        }
        double mean = sum / sorted.size();
        double min = sorted.get(0);
        double max = sorted.get(sorted.size() - 1);
        int n = sorted.size();
        double median = (n % 2 == 1) ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
        int p95Idx = (int) Math.ceil(0.95 * n) - 1;
        p95Idx = Math.max(0, Math.min(p95Idx, n - 1));
        double p95 = sorted.get(p95Idx);
        return new Stats(mean, median, p95, min, max);
    }

    public static float[] generateUnitVector(Random rng) {
        float[] v = new float[512];
        double normSq = 0.0;
        for (int i = 0; i < 512; i++) {
            v[i] = (float) rng.nextGaussian();
            normSq += v[i] * v[i];
        }
        float norm = (float) Math.sqrt(normSq);
        if (norm > 0) {
            for (int i = 0; i < 512; i++) {
                v[i] /= norm;
            }
        }
        return v;
    }

    public static void main(String[] args) throws IOException {
        System.out.println("==================================================");
        System.out.println("      Template Encryption Evaluation Benchmark    ");
        System.out.println("==================================================");

        // 1. Initialize TemplateCrypto with random 32-byte key
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        TemplateCrypto crypto = new TemplateCrypto(keyBytes);

        Random rng = new Random(42);
        float[] sampleVector = generateUnitVector(rng);
        byte[] sampleEncrypted = crypto.encrypt(sampleVector);
        int storedSize = sampleEncrypted.length;
        System.out.println("Plaintext size : " + (sampleVector.length * Float.BYTES) + " bytes (512 floats)");
        System.out.println("Encrypted size : " + storedSize + " bytes (12B nonce + 2048B ciphertext + 16B GCM tag)");

        // 2. Measure single template Encrypt and Decrypt: 20 warm-up, 1000 timed iterations
        int warmUpCount = 20;
        int timedCount = 1000;

        System.out.println("\nRunning " + warmUpCount + " warm-up iterations...");
        for (int i = 0; i < warmUpCount; i++) {
            float[] vec = generateUnitVector(rng);
            byte[] enc = crypto.encrypt(vec);
            float[] dec = crypto.decrypt(enc);
        }

        System.out.println("Running " + timedCount + " timed single-template encrypt iterations...");
        List<Double> encryptMicros = new ArrayList<>(timedCount);
        List<byte[]> preEncrypted = new ArrayList<>(timedCount);
        for (int i = 0; i < timedCount; i++) {
            float[] vec = generateUnitVector(rng);
            long t0 = System.nanoTime();
            byte[] enc = crypto.encrypt(vec);
            long t1 = System.nanoTime();
            encryptMicros.add((t1 - t0) / 1000.0);
            preEncrypted.add(enc);
        }

        System.out.println("Running " + timedCount + " timed single-template decrypt iterations...");
        List<Double> decryptMicros = new ArrayList<>(timedCount);
        for (int i = 0; i < timedCount; i++) {
            byte[] enc = preEncrypted.get(i);
            long t0 = System.nanoTime();
            float[] dec = crypto.decrypt(enc);
            long t1 = System.nanoTime();
            decryptMicros.add((t1 - t0) / 1000.0);
        }

        Stats encryptStats = computeStats(encryptMicros);
        Stats decryptStats = computeStats(decryptMicros);

        System.out.printf("\nSingle Template Encrypt (µs): mean=%.2f, median=%.2f, p95=%.2f, min=%.2f, max=%.2f\n",
                encryptStats.mean, encryptStats.median, encryptStats.p95, encryptStats.min, encryptStats.max);
        System.out.printf("Single Template Decrypt (µs): mean=%.2f, median=%.2f, p95=%.2f, min=%.2f, max=%.2f\n",
                decryptStats.mean, decryptStats.median, decryptStats.p95, decryptStats.min, decryptStats.max);

        // 3. Measure load-and-decrypt of whole gallery: N = 100, 1000, 10000, 100000 (5 repeats each)
        int[] gallerySizes = {100, 1000, 10000, 100000};
        List<GalleryResult> galleryResults = new ArrayList<>();

        System.out.println("\nBenchmarking gallery decryption across gallery sizes...");
        for (int n : gallerySizes) {
            System.out.printf("Building in-memory gallery of N = %,d templates...\n", n);
            List<byte[]> gallery = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                float[] vec = generateUnitVector(rng);
                gallery.add(crypto.encrypt(vec));
            }

            // Warm up gallery decryption
            for (int i = 0; i < Math.min(n, 20); i++) {
                crypto.decrypt(gallery.get(i));
            }

            System.out.printf("Executing 5 repeats of decrypting %,d templates...\n", n);
            List<Double> repeatsMs = new ArrayList<>();
            for (int r = 0; r < 5; r++) {
                long t0 = System.nanoTime();
                for (int i = 0; i < n; i++) {
                    float[] dec = crypto.decrypt(gallery.get(i));
                }
                long t1 = System.nanoTime();
                double ms = (t1 - t0) / 1_000_000.0;
                repeatsMs.add(ms);
            }

            List<Double> sortedRepeats = new ArrayList<>(repeatsMs);
            Collections.sort(sortedRepeats);
            double medianMs = sortedRepeats.get(2);
            galleryResults.add(new GalleryResult(n, medianMs, repeatsMs));
            System.out.printf("  N = %,7d : median = %.2f ms (repeats: %s)\n",
                    n, medianMs, repeatsMs.stream().map(v -> String.format(Locale.US, "%.2f ms", v)).toList());
        }

        // 4. Output results to results/encryption.csv and results/encryption_summary.txt
        Path resultsDir = Paths.get("results");
        if (!Files.exists(resultsDir)) {
            Files.createDirectories(resultsDir);
        }

        Path csvPath = resultsDir.resolve("encryption.csv");
        Path summaryPath = resultsDir.resolve("encryption_summary.txt");

        writeCsv(csvPath, storedSize, encryptStats, decryptStats, galleryResults);
        writeSummary(summaryPath, storedSize, encryptStats, decryptStats, galleryResults);

        System.out.println("\nResults written to:");
        System.out.println("  CSV     : " + csvPath.toAbsolutePath());
        System.out.println("  Summary : " + summaryPath.toAbsolutePath());
        System.out.println("==================================================");
    }

    private static void writeCsv(Path path, int storedSize, Stats encStats, Stats decStats, List<GalleryResult> galleryResults) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(path)) {
            w.write("operation,gallery_size,stored_bytes,unit,mean,median,p95,min,max\n");
            w.write(String.format(Locale.US, "encrypt,1,%d,us,%.3f,%.3f,%.3f,%.3f,%.3f\n",
                    storedSize, encStats.mean, encStats.median, encStats.p95, encStats.min, encStats.max));
            w.write(String.format(Locale.US, "decrypt,1,%d,us,%.3f,%.3f,%.3f,%.3f,%.3f\n",
                    storedSize, decStats.mean, decStats.median, decStats.p95, decStats.min, decStats.max));

            for (GalleryResult gr : galleryResults) {
                Stats s = computeStats(gr.repeatRunsMs);
                w.write(String.format(Locale.US, "gallery_decrypt,%d,%d,ms,%.3f,%.3f,%.3f,%.3f,%.3f\n",
                        gr.n, storedSize * gr.n, s.mean, gr.medianMs, s.p95, s.min, s.max));
            }
        }
    }

    private static void writeSummary(Path path, int storedSize, Stats encStats, Stats decStats, List<GalleryResult> galleryResults) throws IOException {
        String os = System.getProperty("os.name") + " (" + System.getProperty("os.version") + ", " + System.getProperty("os.arch") + ")";
        String javaVer = System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")";
        int cores = Runtime.getRuntime().availableProcessors();

        StringBuilder sb = new StringBuilder();
        sb.append("======================================================================\n");
        sb.append("             Template Encryption & Decryption Benchmark               \n");
        sb.append("======================================================================\n\n");
        sb.append("Environment:\n");
        sb.append("  OS                : ").append(os).append("\n");
        sb.append("  CPU Cores         : ").append(cores).append(" logical processors\n");
        sb.append("  Java Version      : ").append(javaVer).append("\n");
        sb.append("  Algorithm         : AES-256-GCM (12-byte random IV/nonce, 128-bit tag)\n");
        sb.append("  Plaintext Size    : 2048 bytes (512 float32 elements)\n");
        sb.append("  Stored Size       : ").append(storedSize).append(" bytes (2048B ciphertext + 12B nonce + 16B auth tag)\n\n");

        sb.append("----------------------------------------------------------------------------------------------------\n");
        sb.append("Single Template Operations (1,000 timed iterations, 20 warm-up):\n");
        sb.append("----------------------------------------------------------------------------------------------------\n");
        sb.append(String.format(Locale.US, "%-15s | %-12s | %-12s | %-12s | %-12s | %-12s\n",
                "Operation", "Mean (µs)", "Median (µs)", "p95 (µs)", "Min (µs)", "Max (µs)"));
        sb.append("----------------------------------------------------------------------------------------------------\n");
        sb.append(String.format(Locale.US, "%-15s | %12.2f | %12.2f | %12.2f | %12.2f | %12.2f\n",
                "Encrypt (1)", encStats.mean, encStats.median, encStats.p95, encStats.min, encStats.max));
        sb.append(String.format(Locale.US, "%-15s | %12.2f | %12.2f | %12.2f | %12.2f | %12.2f\n",
                "Decrypt (1)", decStats.mean, decStats.median, decStats.p95, decStats.min, decStats.max));
        sb.append("----------------------------------------------------------------------------------------------------\n\n");

        sb.append("----------------------------------------------------------------------------------------------------\n");
        sb.append("Gallery Load & Decrypt Benchmark (In-memory gallery, 5 repeats each):\n");
        sb.append("----------------------------------------------------------------------------------------------------\n");
        sb.append(String.format(Locale.US, "%-15s | %-15s | %-15s | %-25s\n",
                "Gallery Size (N)", "Median Time (ms)", "Per-Template (µs)", "5 Runs (ms)"));
        sb.append("----------------------------------------------------------------------------------------------------\n");
        for (GalleryResult gr : galleryResults) {
            double perTemplateUs = (gr.medianMs * 1000.0) / gr.n;
            String runsStr = String.join(", ", gr.repeatRunsMs.stream().map(v -> String.format(Locale.US, "%.1f", v)).toList());
            sb.append(String.format(Locale.US, "N = %-11s | %15.2f | %15.2f | %-25s\n",
                    String.format(Locale.US, "%,d", gr.n), gr.medianMs, perTemplateUs, runsStr));
        }
        sb.append("----------------------------------------------------------------------------------------------------\n");

        Files.writeString(path, sb.toString());
    }
}
