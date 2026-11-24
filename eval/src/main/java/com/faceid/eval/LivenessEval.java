package com.faceid.eval;

import com.faceid.core.FaceDetection;
import com.faceid.core.FaceDetector;
import com.faceid.core.LivenessChecker;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;

/**
 * Liveness and Anti-Spoofing Evaluation Harness.
 * Evaluates live images in data/liveness/live and spoof images in data/liveness/spoof.
 * Computes real probabilities, writes results/liveness_scores.csv,
 * and generates results/liveness_summary.txt reporting APCER, BPCER,
 * threshold sweep from 0.3 to 0.9, and NO_FACE tracking.
 */
public class LivenessEval {

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    public record EvalSample(
            Path path,
            String label, // "LIVE" or "SPOOF"
            boolean faceDetected,
            float realProb,
            boolean isLivePrediction, // at default 0.5
            String status // "CORRECT", "INCORRECT", "NO_FACE"
    ) {}

    public record ThresholdMetrics(
            float threshold,
            int liveAccepted,
            int liveTotal,
            int spoofRejected,
            int spoofTotal,
            double apcer,
            double bpcer
    ) {}

    public static void main(String[] args) {
        Path liveDir = Paths.get("data", "liveness", "live");
        Path spoofDir = Paths.get("data", "liveness", "spoof");
        Path resultsDir = Paths.get("results");

        if (args.length >= 2) {
            liveDir = Paths.get(args[0]);
            spoofDir = Paths.get(args[1]);
        }

        System.out.println("==================================================");
        System.out.println("  Liveness / Anti-Spoofing Evaluation (MiniFAS)  ");
        System.out.println("==================================================");
        System.out.println("Live directory:  " + liveDir.toAbsolutePath());
        System.out.println("Spoof directory: " + spoofDir.toAbsolutePath());

        try {
            if (!Files.exists(resultsDir)) {
                Files.createDirectories(resultsDir);
            }

            List<Path> liveFiles = listImageFiles(liveDir);
            List<Path> spoofFiles = listImageFiles(spoofDir);

            System.out.println("Found " + liveFiles.size() + " live images.");
            System.out.println("Found " + spoofFiles.size() + " spoof images.");

            List<EvalSample> samples = new ArrayList<>();
            List<Path> noFaceFiles = new ArrayList<>();

            FaceDetector detector = new FaceDetector();
            try (LivenessChecker checker = new LivenessChecker()) {

                // Evaluate Live
                for (Path file : liveFiles) {
                    Mat img = Imgcodecs.imread(file.toAbsolutePath().toString());
                    if (img.empty()) {
                        System.err.println("Warning: could not read image " + file);
                        continue;
                    }
                    try {
                        Optional<FaceDetection> det = detector.detect(img);
                        if (det.isEmpty()) {
                            noFaceFiles.add(file);
                            samples.add(new EvalSample(file, "LIVE", false, -1.0f, false, "NO_FACE"));
                        } else {
                            LivenessChecker.LivenessResult res = checker.check(img, det.get().box());
                            boolean correct = res.isLive();
                            samples.add(new EvalSample(file, "LIVE", true, res.realProbability(), res.isLive(),
                                    correct ? "CORRECT" : "INCORRECT"));
                        }
                    } finally {
                        img.release();
                    }
                }

                // Evaluate Spoof
                for (Path file : spoofFiles) {
                    Mat img = Imgcodecs.imread(file.toAbsolutePath().toString());
                    if (img.empty()) {
                        System.err.println("Warning: could not read image " + file);
                        continue;
                    }
                    try {
                        Optional<FaceDetection> det = detector.detect(img);
                        if (det.isEmpty()) {
                            noFaceFiles.add(file);
                            // On spoof, if no face is detected, it is rejected by detection
                            samples.add(new EvalSample(file, "SPOOF", false, -1.0f, false, "NO_FACE"));
                        } else {
                            LivenessChecker.LivenessResult res = checker.check(img, det.get().box());
                            boolean correct = !res.isLive();
                            samples.add(new EvalSample(file, "SPOOF", true, res.realProbability(), res.isLive(),
                                    correct ? "CORRECT" : "INCORRECT"));
                        }
                    } finally {
                        img.release();
                    }
                }
            }

            // Write CSV
            Path csvPath = resultsDir.resolve("liveness_scores.csv");
            writeScoresCsv(csvPath, samples);
            System.out.println("Wrote scores to: " + csvPath.toAbsolutePath());

            // Compute Metrics & Threshold Sweep
            float[] thresholds = new float[]{0.30f, 0.45f, 0.50f, 0.60f, 0.75f, 0.90f};
            List<ThresholdMetrics> sweep = new ArrayList<>();
            for (float t : thresholds) {
                sweep.add(computeMetrics(samples, t));
            }

            // Write Summary
            Path summaryPath = resultsDir.resolve("liveness_summary.txt");
            writeSummaryText(summaryPath, samples, sweep, noFaceFiles);
            System.out.println("Wrote summary to: " + summaryPath.toAbsolutePath());

            // Print summary to console
            printSummaryToConsole(samples, sweep, noFaceFiles);

        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static List<Path> listImageFiles(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return Collections.emptyList();
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                  .filter(p -> {
                      String s = p.getFileName().toString().toLowerCase();
                      return s.endsWith(".jpg") || s.endsWith(".jpeg") || s.endsWith(".png") || s.endsWith(".bmp");
                  })
                  .sorted()
                  .forEach(files::add);
        }
        return files;
    }

    private static ThresholdMetrics computeMetrics(List<EvalSample> samples, float threshold) {
        int liveTotal = 0;
        int liveAccepted = 0;
        int spoofTotal = 0;
        int spoofRejected = 0;

        for (EvalSample s : samples) {
            if ("LIVE".equals(s.label())) {
                liveTotal++;
                // If face detected and realProb >= threshold
                if (s.faceDetected() && s.realProb() >= threshold) {
                    liveAccepted++;
                }
            } else if ("SPOOF".equals(s.label())) {
                spoofTotal++;
                // If face NOT detected or realProb < threshold, it is rejected (safe)
                // If face detected and realProb >= threshold, it's falsely accepted as live
                if (!s.faceDetected() || s.realProb() < threshold) {
                    spoofRejected++;
                }
            }
        }

        // APCER: Attack Presentation Classification Error Rate = False Accept on Spoof = (spoof falsely accepted as live) / spoofTotal
        int spoofAcceptedAsLive = spoofTotal - spoofRejected;
        double apcer = spoofTotal > 0 ? (double) spoofAcceptedAsLive / spoofTotal : 0.0;

        // BPCER: Bona Fide Presentation Classification Error Rate = False Reject on Live = (live rejected) / liveTotal
        int liveRejected = liveTotal - liveAccepted;
        double bpcer = liveTotal > 0 ? (double) liveRejected / liveTotal : 0.0;

        return new ThresholdMetrics(threshold, liveAccepted, liveTotal, spoofRejected, spoofTotal, apcer, bpcer);
    }

    private static void writeScoresCsv(Path path, List<EvalSample> samples) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("file,true_label,face_detected,real_probability,predicted_label,status\n");
            for (EvalSample s : samples) {
                String fileName = s.path().getFileName().toString();
                String probStr = s.faceDetected() ? String.format(Locale.US, "%.5f", s.realProb()) : "N/A";
                String predLabel = !s.faceDetected() ? "NO_FACE" : (s.isLivePrediction() ? "LIVE" : "SPOOF");
                writer.write(String.format(Locale.US, "%s,%s,%b,%s,%s,%s\n",
                        fileName, s.label(), s.faceDetected(), probStr, predLabel, s.status()));
            }
        }
    }

    private static void writeSummaryText(Path path, List<EvalSample> samples, List<ThresholdMetrics> sweep, List<Path> noFaceFiles) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            ThresholdMetrics def = sweep.stream().filter(m -> Math.abs(m.threshold() - 0.50f) < 1e-4).findFirst().orElse(sweep.get(0));

            writer.write("======================================================================\n");
            writer.write("           Liveness & Anti-Spoofing Evaluation Summary               \n");
            writer.write("======================================================================\n\n");

            writer.write(String.format(Locale.US, "Default Decision Threshold: %.2f\n", def.threshold()));
            writer.write(String.format(Locale.US, "Live Accepted:             %d / %d (%.2f%%)\n",
                    def.liveAccepted(), def.liveTotal(), (100.0 * def.liveAccepted() / Math.max(1, def.liveTotal()))));
            writer.write(String.format(Locale.US, "Spoof Rejected:            %d / %d (%.2f%%)\n",
                    def.spoofRejected(), def.spoofTotal(), (100.0 * def.spoofRejected() / Math.max(1, def.spoofTotal()))));
            writer.write(String.format(Locale.US, "APCER (Attack Error Rate): %.4f (%.2f%%)\n", def.apcer(), def.apcer() * 100.0));
            writer.write(String.format(Locale.US, "BPCER (Bona Fide Error):   %.4f (%.2f%%)\n\n", def.bpcer(), def.bpcer() * 100.0));

            writer.write("No-Face Detected Count: " + noFaceFiles.size() + "\n");
            if (noFaceFiles.isEmpty()) {
                writer.write("  None (all images had faces detected)\n\n");
            } else {
                for (Path p : noFaceFiles) {
                    writer.write("  - " + p.getFileName().toString() + "\n");
                }
                writer.write("\n");
            }

            writer.write("----------------------------------------------------------------------\n");
            writer.write("                   Threshold Sweep (5+ Points)                        \n");
            writer.write("----------------------------------------------------------------------\n");
            writer.write(String.format("%-10s | %-15s | %-16s | %-10s | %-10s\n",
                    "Threshold", "Live Accepted", "Spoof Rejected", "APCER", "BPCER"));
            writer.write("----------------------------------------------------------------------\n");
            for (ThresholdMetrics m : sweep) {
                writer.write(String.format(Locale.US, "%-10.2f | %5d / %-7d | %5d / %-8d | %8.4f | %8.4f\n",
                        m.threshold(), m.liveAccepted(), m.liveTotal(), m.spoofRejected(), m.spoofTotal(), m.apcer(), m.bpcer()));
            }
            writer.write("----------------------------------------------------------------------\n");
        }
    }

    private static void printSummaryToConsole(List<EvalSample> samples, List<ThresholdMetrics> sweep, List<Path> noFaceFiles) {
        ThresholdMetrics def = sweep.stream().filter(m -> Math.abs(m.threshold() - 0.50f) < 1e-4).findFirst().orElse(sweep.get(0));

        System.out.println("\n--------------------------------------------------");
        System.out.println("Liveness Evaluation Results (Threshold = " + def.threshold() + "):");
        System.out.printf(Locale.US, "  Live Accepted:  %d / %d (%.1f%%)\n",
                def.liveAccepted(), def.liveTotal(), 100.0 * def.liveAccepted() / Math.max(1, def.liveTotal()));
        System.out.printf(Locale.US, "  Spoof Rejected: %d / %d (%.1f%%)\n",
                def.spoofRejected(), def.spoofTotal(), 100.0 * def.spoofRejected() / Math.max(1, def.spoofTotal()));
        System.out.printf(Locale.US, "  APCER:          %.4f (%.2f%%)\n", def.apcer(), def.apcer() * 100.0);
        System.out.printf(Locale.US, "  BPCER:          %.4f (%.2f%%)\n", def.bpcer(), def.bpcer() * 100.0);
        System.out.println("  No Face Count:  " + noFaceFiles.size());
        for (Path p : noFaceFiles) {
            System.out.println("    - " + p.getFileName().toString());
        }

        System.out.println("\nThreshold Sweep:");
        System.out.printf("%-10s | %-15s | %-16s | %-10s | %-10s\n",
                "Threshold", "Live Accepted", "Spoof Rejected", "APCER", "BPCER");
        System.out.println("----------------------------------------------------------------------");
        for (ThresholdMetrics m : sweep) {
            System.out.printf(Locale.US, "%-10.2f | %5d / %-7d | %5d / %-8d | %8.4f | %8.4f\n",
                    m.threshold(), m.liveAccepted(), m.liveTotal(), m.spoofRejected(), m.spoofTotal(), m.apcer(), m.bpcer());
        }
        System.out.println("----------------------------------------------------------------------\n");
    }
}
