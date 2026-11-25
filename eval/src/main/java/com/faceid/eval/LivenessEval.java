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
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Liveness and Anti-Spoofing Evaluation Harness.
 * Evaluates live images in data/liveness/live and spoof images in data/liveness/spoof.
 * Computes real probabilities, threshold-free ROC AUC, writes results/liveness_scores.csv,
 * results/liveness_roc.csv, and generates results/liveness_summary.txt reporting APCER, BPCER,
 * extended threshold sweep (up to 0.999), and subset analysis excluding LFW reference images.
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
            int liveDetected,
            int liveNoFace,
            int spoofTotal,
            int spoofDetected,
            int spoofRejectedByModel,
            int spoofBlockedNoFace,
            int spoofTotalBlocked,
            double apcerDetected,
            double apcerTotal,
            double bpcer
    ) {}

    public record RocPoint(
            float threshold,
            double fpr,
            double tpr,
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

            // 1. Extended Threshold Sweep: 0.30, 0.45, 0.50, 0.60, 0.75, 0.90, 0.95, 0.99, 0.995, 0.999
            float[] thresholds = new float[]{0.30f, 0.45f, 0.50f, 0.60f, 0.75f, 0.90f, 0.95f, 0.99f, 0.995f, 0.999f};
            List<ThresholdMetrics> sweepFull = new ArrayList<>();
            for (float t : thresholds) {
                sweepFull.add(computeMetrics(samples, t));
            }

            // 2. Threshold-free ROC AUC calculation (over spoof images where face was detected)
            List<Float> liveDetectedScores = samples.stream()
                    .filter(s -> "LIVE".equals(s.label()) && s.faceDetected())
                    .map(EvalSample::realProb)
                    .toList();

            List<Float> spoofDetectedScores = samples.stream()
                    .filter(s -> "SPOOF".equals(s.label()) && s.faceDetected())
                    .map(EvalSample::realProb)
                    .toList();

            double rocAucFull = computeRocAuc(liveDetectedScores, spoofDetectedScores);

            // Generate ROC Points and write results/liveness_roc.csv
            List<RocPoint> rocPoints = computeRocPoints(liveDetectedScores, spoofDetectedScores);
            Path rocPath = resultsDir.resolve("liveness_roc.csv");
            writeRocCsv(rocPath, rocPoints);
            System.out.println("Wrote ROC points to: " + rocPath.toAbsolutePath());

            // 3. Subset analysis: Live images excluding bush_test.jpg and unenrolled_blair.jpg
            List<EvalSample> samplesSubset = samples.stream()
                    .filter(s -> {
                        if ("LIVE".equals(s.label())) {
                            String fn = s.path().getFileName().toString();
                            return !fn.equalsIgnoreCase("bush_test.jpg") && !fn.equalsIgnoreCase("unenrolled_blair.jpg");
                        }
                        return true;
                    })
                    .toList();

            List<ThresholdMetrics> sweepSubset = new ArrayList<>();
            for (float t : thresholds) {
                sweepSubset.add(computeMetrics(samplesSubset, t));
            }

            List<Float> liveSubsetScores = samplesSubset.stream()
                    .filter(s -> "LIVE".equals(s.label()) && s.faceDetected())
                    .map(EvalSample::realProb)
                    .toList();

            double rocAucSubset = computeRocAuc(liveSubsetScores, spoofDetectedScores);

            // Write Summary Text
            Path summaryPath = resultsDir.resolve("liveness_summary.txt");
            writeSummaryText(summaryPath, samples, sweepFull, rocAucFull, sweepSubset, rocAucSubset, noFaceFiles);
            System.out.println("Wrote summary to: " + summaryPath.toAbsolutePath());

            // Print summary to console
            printSummaryToConsole(samples, sweepFull, rocAucFull, sweepSubset, rocAucSubset, noFaceFiles);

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

    public static double computeRocAuc(List<Float> liveScores, List<Float> spoofScores) {
        if (liveScores.isEmpty() || spoofScores.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (float l : liveScores) {
            for (float s : spoofScores) {
                if (l > s) {
                    sum += 1.0;
                } else if (Math.abs(l - s) < 1e-6f) {
                    sum += 0.5;
                }
            }
        }
        return sum / (liveScores.size() * spoofScores.size());
    }

    private static List<RocPoint> computeRocPoints(List<Float> liveScores, List<Float> spoofScores) {
        SortedSet<Float> uniqueScores = new TreeSet<>(Comparator.reverseOrder());
        uniqueScores.add(0.0f);
        uniqueScores.add(1.0f);
        uniqueScores.addAll(liveScores);
        uniqueScores.addAll(spoofScores);

        List<RocPoint> points = new ArrayList<>();
        int totalLive = liveScores.size();
        int totalSpoof = spoofScores.size();

        for (float t : uniqueScores) {
            long liveAbove = liveScores.stream().filter(s -> s >= t).count();
            long spoofAbove = spoofScores.stream().filter(s -> s >= t).count();

            double tpr = totalLive > 0 ? (double) liveAbove / totalLive : 0.0;
            double fpr = totalSpoof > 0 ? (double) spoofAbove / totalSpoof : 0.0;
            double apcer = fpr;
            double bpcer = 1.0 - tpr;

            points.add(new RocPoint(t, fpr, tpr, apcer, bpcer));
        }
        return points;
    }

    private static ThresholdMetrics computeMetrics(List<EvalSample> samples, float threshold) {
        int liveTotal = 0;
        int liveDetected = 0;
        int liveAccepted = 0;

        int spoofTotal = 0;
        int spoofDetected = 0;
        int spoofRejectedByModel = 0;
        int spoofBlockedNoFace = 0;

        for (EvalSample s : samples) {
            if ("LIVE".equals(s.label())) {
                liveTotal++;
                if (s.faceDetected()) {
                    liveDetected++;
                    if (s.realProb() >= threshold) {
                        liveAccepted++;
                    }
                }
            } else if ("SPOOF".equals(s.label())) {
                spoofTotal++;
                if (!s.faceDetected()) {
                    spoofBlockedNoFace++;
                } else {
                    spoofDetected++;
                    if (s.realProb() < threshold) {
                        spoofRejectedByModel++;
                    }
                }
            }
        }

        int liveNoFace = liveTotal - liveDetected;
        int spoofTotalBlocked = spoofRejectedByModel + spoofBlockedNoFace;
        int spoofAcceptedAsLive = spoofDetected - spoofRejectedByModel;

        // APCER computed over spoof images where a face was detected
        double apcerDetected = spoofDetected > 0 ? (double) spoofAcceptedAsLive / spoofDetected : 0.0;
        // Overall APCER (treating no-face as blocked/rejected)
        double apcerTotal = spoofTotal > 0 ? (double) spoofAcceptedAsLive / spoofTotal : 0.0;

        // BPCER: Bona Fide error (live rejected or no face)
        int liveRejected = liveTotal - liveAccepted;
        double bpcer = liveTotal > 0 ? (double) liveRejected / liveTotal : 0.0;

        return new ThresholdMetrics(
                threshold,
                liveAccepted,
                liveTotal,
                liveDetected,
                liveNoFace,
                spoofTotal,
                spoofDetected,
                spoofRejectedByModel,
                spoofBlockedNoFace,
                spoofTotalBlocked,
                apcerDetected,
                apcerTotal,
                bpcer
        );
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

    private static void writeRocCsv(Path path, List<RocPoint> points) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("threshold,fpr,tpr,apcer,bpcer\n");
            for (RocPoint p : points) {
                writer.write(String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f,%.6f\n",
                        p.threshold(), p.fpr(), p.tpr(), p.apcer(), p.bpcer()));
            }
        }
    }

    private static void writeSummaryText(
            Path path,
            List<EvalSample> samples,
            List<ThresholdMetrics> sweepFull,
            double rocAucFull,
            List<ThresholdMetrics> sweepSubset,
            double rocAucSubset,
            List<Path> noFaceFiles
    ) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            ThresholdMetrics def = sweepFull.stream().filter(m -> Math.abs(m.threshold() - 0.50f) < 1e-4).findFirst().orElse(sweepFull.get(0));

            writer.write("======================================================================\n");
            writer.write("           Liveness & Anti-Spoofing Evaluation Summary               \n");
            writer.write("======================================================================\n\n");

            writer.write("NOTE: No threshold was tuned on this set; all reported thresholds are fixed reference sweeps.\n\n");

            writer.write(String.format(Locale.US, "Default Decision Threshold:               %.2f\n", def.threshold()));
            writer.write(String.format(Locale.US, "Live Accepted:                           %d / %d (%.2f%%)\n",
                    def.liveAccepted(), def.liveTotal(), (100.0 * def.liveAccepted() / Math.max(1, def.liveTotal()))));
            writer.write(String.format(Locale.US, "Spoof Total:                             %d\n", def.spoofTotal()));
            writer.write(String.format(Locale.US, "  - Spoof rejected by the liveness model: %d / %d (%.2f%% of detected)\n",
                    def.spoofRejectedByModel(), def.spoofDetected(), (100.0 * def.spoofRejectedByModel() / Math.max(1, def.spoofDetected()))));
            writer.write(String.format(Locale.US, "  - Spoof blocked only because no face was detected: %d / %d\n",
                    def.spoofBlockedNoFace(), def.spoofTotal()));
            writer.write(String.format(Locale.US, "  - Spoof total blocked (model + no face): %d / %d (%.2f%%)\n",
                    def.spoofTotalBlocked(), def.spoofTotal(), (100.0 * def.spoofTotalBlocked() / Math.max(1, def.spoofTotal()))));
            writer.write(String.format(Locale.US, "APCER (over detected faces):             %.4f (%.2f%%)\n",
                    def.apcerDetected(), def.apcerDetected() * 100.0));
            writer.write(String.format(Locale.US, "APCER (over all spoof attempts):         %.4f (%.2f%%)\n",
                    def.apcerTotal(), def.apcerTotal() * 100.0));
            writer.write(String.format(Locale.US, "BPCER (Bona Fide Error):                 %.4f (%.2f%%)\n",
                    def.bpcer(), def.bpcer() * 100.0));
            writer.write(String.format(Locale.US, "Threshold-free ROC AUC (Live vs Spoof):   %.4f (over detected spoofs)\n\n",
                    rocAucFull));

            writer.write("No-Face Detected Count: " + noFaceFiles.size() + "\n");
            if (noFaceFiles.isEmpty()) {
                writer.write("  None (all images had faces detected)\n\n");
            } else {
                for (Path p : noFaceFiles) {
                    writer.write("  - " + p.getFileName().toString() + "\n");
                }
                writer.write("\n");
            }

            writer.write("------------------------------------------------------------------------------------------------------------------------\n");
            writer.write("                       Extended Threshold Sweep (All Live Images, N = 9)                                        \n");
            writer.write("------------------------------------------------------------------------------------------------------------------------\n");
            writer.write(String.format("%-10s | %-13s | %-20s | %-18s | %-16s | %-16s | %-10s\n",
                    "Threshold", "Live Accepted", "Spoof Model Rejected", "Spoof No Face Blk", "APCER (detected)", "APCER (all)", "BPCER"));
            writer.write("------------------------------------------------------------------------------------------------------------------------\n");
            for (ThresholdMetrics m : sweepFull) {
                writer.write(String.format(Locale.US, "%-10.3f | %4d / %-6d | %4d / %-13d | %4d / %-11d | %16.4f | %16.4f | %10.4f\n",
                        m.threshold(), m.liveAccepted(), m.liveTotal(),
                        m.spoofRejectedByModel(), m.spoofDetected(),
                        m.spoofBlockedNoFace(), m.spoofTotal(),
                        m.apcerDetected(), m.apcerTotal(), m.bpcer()));
            }
            writer.write("------------------------------------------------------------------------------------------------------------------------\n\n");

            writer.write("========================================================================================================================\n");
            writer.write("          Subset Live Analysis (Excluding bush_test.jpg and unenrolled_blair.jpg, N = 7)                                \n");
            writer.write("========================================================================================================================\n");
            writer.write(String.format(Locale.US, "Threshold-free ROC AUC (Subset Live vs Spoof): %.4f (over detected spoofs)\n\n", rocAucSubset));
            writer.write(String.format("%-10s | %-13s | %-20s | %-18s | %-16s | %-16s | %-10s\n",
                    "Threshold", "Live Accepted", "Spoof Model Rejected", "Spoof No Face Blk", "APCER (detected)", "APCER (all)", "BPCER"));
            writer.write("------------------------------------------------------------------------------------------------------------------------\n");
            for (ThresholdMetrics m : sweepSubset) {
                writer.write(String.format(Locale.US, "%-10.3f | %4d / %-6d | %4d / %-13d | %4d / %-11d | %16.4f | %16.4f | %10.4f\n",
                        m.threshold(), m.liveAccepted(), m.liveTotal(),
                        m.spoofRejectedByModel(), m.spoofDetected(),
                        m.spoofBlockedNoFace(), m.spoofTotal(),
                        m.apcerDetected(), m.apcerTotal(), m.bpcer()));
            }
            writer.write("------------------------------------------------------------------------------------------------------------------------\n");
        }
    }

    private static void printSummaryToConsole(
            List<EvalSample> samples,
            List<ThresholdMetrics> sweepFull,
            double rocAucFull,
            List<ThresholdMetrics> sweepSubset,
            double rocAucSubset,
            List<Path> noFaceFiles
    ) {
        ThresholdMetrics def = sweepFull.stream().filter(m -> Math.abs(m.threshold() - 0.50f) < 1e-4).findFirst().orElse(sweepFull.get(0));

        System.out.println("\n--------------------------------------------------");
        System.out.println("Liveness Evaluation Results (Threshold = " + def.threshold() + "):");
        System.out.println("NOTE: No threshold was tuned on this set; all reported thresholds are fixed reference sweeps.");
        System.out.printf(Locale.US, "  Live Accepted:                                  %d / %d (%.1f%%)\n",
                def.liveAccepted(), def.liveTotal(), 100.0 * def.liveAccepted() / Math.max(1, def.liveTotal()));
        System.out.printf(Locale.US, "  Spoof Total:                                    %d\n", def.spoofTotal());
        System.out.printf(Locale.US, "    - Spoof rejected by the liveness model:        %d / %d (%.1f%% of detected)\n",
                def.spoofRejectedByModel(), def.spoofDetected(), 100.0 * def.spoofRejectedByModel() / Math.max(1, def.spoofDetected()));
        System.out.printf(Locale.US, "    - Spoof blocked only because no face detected: %d / %d\n",
                def.spoofBlockedNoFace(), def.spoofTotal());
        System.out.printf(Locale.US, "    - Spoof total blocked (model + no face):       %d / %d (%.1f%%)\n",
                def.spoofTotalBlocked(), def.spoofTotal(), 100.0 * def.spoofTotalBlocked() / Math.max(1, def.spoofTotal()));
        System.out.printf(Locale.US, "  APCER (over detected spoof faces):              %.4f (%.2f%%)\n",
                def.apcerDetected(), def.apcerDetected() * 100.0);
        System.out.printf(Locale.US, "  APCER (over all spoof attempts):                %.4f (%.2f%%)\n",
                def.apcerTotal(), def.apcerTotal() * 100.0);
        System.out.printf(Locale.US, "  BPCER:                                          %.4f (%.2f%%)\n",
                def.bpcer(), def.bpcer() * 100.0);
        System.out.printf(Locale.US, "  ROC AUC (Live vs Spoof, over detected spoofs):  %.4f\n", rocAucFull);
        System.out.println("  No Face Count:                                  " + noFaceFiles.size());
        for (Path p : noFaceFiles) {
            System.out.println("    - " + p.getFileName().toString());
        }

        System.out.println("\nExtended Threshold Sweep (All Live Images, N = 9):");
        System.out.printf("%-10s | %-13s | %-20s | %-18s | %-16s | %-16s | %-10s\n",
                "Threshold", "Live Accepted", "Spoof Model Rejected", "Spoof No Face Blk", "APCER (detected)", "APCER (all)", "BPCER");
        System.out.println("------------------------------------------------------------------------------------------------------------------------");
        for (ThresholdMetrics m : sweepFull) {
            System.out.printf(Locale.US, "%-10.3f | %4d / %-6d | %4d / %-13d | %4d / %-11d | %16.4f | %16.4f | %10.4f\n",
                    m.threshold(), m.liveAccepted(), m.liveTotal(),
                    m.spoofRejectedByModel(), m.spoofDetected(),
                    m.spoofBlockedNoFace(), m.spoofTotal(),
                    m.apcerDetected(), m.apcerTotal(), m.bpcer());
        }
        System.out.println("------------------------------------------------------------------------------------------------------------------------\n");

        System.out.println("Subset Live Analysis (Excluding bush_test.jpg and unenrolled_blair.jpg, N = 7):");
        System.out.printf(Locale.US, "  ROC AUC (Subset Live vs Spoof, over detected spoofs): %.4f\n", rocAucSubset);
        System.out.printf("%-10s | %-13s | %-20s | %-18s | %-16s | %-16s | %-10s\n",
                "Threshold", "Live Accepted", "Spoof Model Rejected", "Spoof No Face Blk", "APCER (detected)", "APCER (all)", "BPCER");
        System.out.println("------------------------------------------------------------------------------------------------------------------------");
        for (ThresholdMetrics m : sweepSubset) {
            System.out.printf(Locale.US, "%-10.3f | %4d / %-6d | %4d / %-13d | %4d / %-11d | %16.4f | %16.4f | %10.4f\n",
                    m.threshold(), m.liveAccepted(), m.liveTotal(),
                    m.spoofRejectedByModel(), m.spoofDetected(),
                    m.spoofBlockedNoFace(), m.spoofTotal(),
                    m.apcerDetected(), m.apcerTotal(), m.bpcer());
        }
        System.out.println("------------------------------------------------------------------------------------------------------------------------\n");
    }
}
