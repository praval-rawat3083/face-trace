package com.faceid.eval;

import com.faceid.core.FaceDetection;
import com.faceid.core.FaceDetector;
import com.faceid.core.LivenessChecker;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.core.Rect2d;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;

/**
 * Diagnostic tool for investigating liveness classification on live and spoof datasets.
 */
public class LivenessDiagnose {

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    public record ImageStats(
            String file,
            String label,
            boolean detected,
            Rect2d box,
            float pReal,
            float z0,
            float z1,
            float zDiff
    ) {}

    public static void main(String[] args) {
        Path liveDir = Paths.get("data", "liveness", "live");
        Path spoofDir = Paths.get("data", "liveness", "spoof");
        Path outDir = Paths.get("out", "liveness_crops");

        try {
            if (!Files.exists(outDir)) {
                Files.createDirectories(outDir);
            }

            FaceDetector detector = new FaceDetector();
            try (LivenessChecker checker = new LivenessChecker()) {
                List<ImageStats> liveStats = processDirectory(liveDir, "live", detector, checker, outDir, true);
                List<ImageStats> spoofStats = processDirectory(spoofDir, "spoof", detector, checker, outDir, false);

                // Task 2: Print mean, min, max of P(real) and (z0 - z1) separately
                System.out.println("\n=========================================================================================");
                System.out.println("                         LIVENESS DIAGNOSTIC SUMMARY STATISTICS                          ");
                System.out.println("=========================================================================================");
                printAggregateStats("LIVE (Bona Fide)", liveStats);
                printAggregateStats("SPOOF (Attacks)", spoofStats);
                System.out.println("=========================================================================================\n");
            }
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static List<ImageStats> processDirectory(
            Path dir,
            String label,
            FaceDetector detector,
            LivenessChecker checker,
            Path outDir,
            boolean isLive
    ) throws IOException {
        System.out.println("\n-----------------------------------------------------------------------------------------");
        System.out.printf("Processing %s images from: %s\n", label.toUpperCase(), dir.toAbsolutePath());
        System.out.println("-----------------------------------------------------------------------------------------");
        System.out.printf("%-45s | %-5s | %-24s | %-8s | %-8s | %-8s | %-8s\n",
                "File", "Label", "Face Box (x,y,w,h)", "P(real)", "Logit z0", "Logit z1", "z0 - z1");
        System.out.println("-----------------------------------------------------------------------------------------");

        List<ImageStats> results = new ArrayList<>();
        List<Path> files = listImageFiles(dir);

        boolean printedTensorLayout = false;

        for (Path file : files) {
            String fileName = file.getFileName().toString();
            Mat img = Imgcodecs.imread(file.toAbsolutePath().toString());
            if (img.empty()) {
                System.err.println("Could not load image: " + file);
                continue;
            }

            try {
                Optional<FaceDetection> det = detector.detect(img);
                if (det.isEmpty()) {
                    System.out.printf("%-45s | %-5s | %-24s | %-8s | %-8s | %-8s | %-8s\n",
                            fileName, label, "NO_FACE", "N/A", "N/A", "N/A", "N/A");
                    results.add(new ImageStats(fileName, label, false, null, -1f, 0f, 0f, 0f));
                    continue;
                }

                FaceDetection face = det.get();
                Rect2d box = face.box();
                String boxStr = String.format(Locale.US, "[%.0f,%.0f,%.0f,%.0f]", box.x, box.y, box.width, box.height);

                // Extract exact 128x128 crop fed to model
                Mat padded = LivenessChecker.cropFace(img, box, LivenessChecker.DEFAULT_EXPANSION_FACTOR);
                Mat rgb = LivenessChecker.preprocessCrop(padded, LivenessChecker.INPUT_SIZE);
                padded.release();

                // Task 3: Print first 3 values of channel 0 and channel 1 at row 0 (for the first detected image)
                if (!printedTensorLayout && isLive) {
                    printTensorLayoutVerification(fileName, rgb);
                    printedTensorLayout = true;
                }

                // Save exact crop converted to BGR
                String baseName = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;
                Path cropOut = outDir.resolve(label + "_" + baseName + ".png");
                Mat bgr = new Mat();
                Imgproc.cvtColor(rgb, bgr, Imgproc.COLOR_RGB2BGR);
                Imgcodecs.imwrite(cropOut.toAbsolutePath().toString(), bgr);
                bgr.release();
                rgb.release();

                // Run inference
                LivenessChecker.LivenessResult res = checker.check(img, box);
                float pReal = res.realProbability();
                float z0 = res.z0();
                float z1 = res.z1();
                float zDiff = res.logitDiff();

                System.out.printf(Locale.US, "%-45s | %-5s | %-24s | %8.5f | %8.4f | %8.4f | %+8.4f\n",
                        fileName, label, boxStr, pReal, z0, z1, zDiff);

                results.add(new ImageStats(fileName, label, true, box, pReal, z0, z1, zDiff));

            } finally {
                img.release();
            }
        }

        return results;
    }

    private static void printTensorLayoutVerification(String fileName, Mat rgb) {
        FloatBuffer buffer = LivenessChecker.createTensorBuffer(rgb);
        int planeSize = 128 * 128;

        float c0_0 = buffer.get(0);
        float c0_1 = buffer.get(1);
        float c0_2 = buffer.get(2);

        float c1_0 = buffer.get(planeSize);
        float c1_1 = buffer.get(planeSize + 1);
        float c1_2 = buffer.get(planeSize + 2);

        float c2_0 = buffer.get(planeSize * 2);
        float c2_1 = buffer.get(planeSize * 2 + 1);
        float c2_2 = buffer.get(planeSize * 2 + 2);

        byte[] pixel0 = new byte[3];
        byte[] pixel1 = new byte[3];
        byte[] pixel2 = new byte[3];
        rgb.get(0, 0, pixel0);
        rgb.get(0, 1, pixel1);
        rgb.get(0, 2, pixel2);

        System.out.println("\n>>> [Task 3: Planar NCHW Tensor Layout Verification on " + fileName + "]");
        System.out.println("  128x128 RGB Mat Pixel 0 (row 0, col 0) raw bytes [R,G,B]: [" + (pixel0[0] & 0xFF) + ", " + (pixel0[1] & 0xFF) + ", " + (pixel0[2] & 0xFF) + "]");
        System.out.println("  128x128 RGB Mat Pixel 1 (row 0, col 1) raw bytes [R,G,B]: [" + (pixel1[0] & 0xFF) + ", " + (pixel1[1] & 0xFF) + ", " + (pixel1[2] & 0xFF) + "]");
        System.out.println("  128x128 RGB Mat Pixel 2 (row 0, col 2) raw bytes [R,G,B]: [" + (pixel2[0] & 0xFF) + ", " + (pixel2[1] & 0xFF) + ", " + (pixel2[2] & 0xFF) + "]");
        System.out.printf(Locale.US, "  Input Tensor Channel 0 (Red,   indices 0..2)               : [%.5f, %.5f, %.5f] (expected: [%.5f, %.5f, %.5f])\n",
                c0_0, c0_1, c0_2, (pixel0[0] & 0xFF)/255.0f, (pixel1[0] & 0xFF)/255.0f, (pixel2[0] & 0xFF)/255.0f);
        System.out.printf(Locale.US, "  Input Tensor Channel 1 (Green, indices %d..%d)       : [%.5f, %.5f, %.5f] (expected: [%.5f, %.5f, %.5f])\n",
                planeSize, planeSize + 2, c1_0, c1_1, c1_2, (pixel0[1] & 0xFF)/255.0f, (pixel1[1] & 0xFF)/255.0f, (pixel2[1] & 0xFF)/255.0f);
        System.out.printf(Locale.US, "  Input Tensor Channel 2 (Blue,  indices %d..%d)       : [%.5f, %.5f, %.5f] (expected: [%.5f, %.5f, %.5f])\n",
                planeSize * 2, planeSize * 2 + 2, c2_0, c2_1, c2_2, (pixel0[2] & 0xFF)/255.0f, (pixel1[2] & 0xFF)/255.0f, (pixel2[2] & 0xFF)/255.0f);
        System.out.println("-----------------------------------------------------------------------------------------\n");
    }

    private static void printAggregateStats(String title, List<ImageStats> stats) {
        List<ImageStats> detected = stats.stream().filter(ImageStats::detected).toList();
        int total = stats.size();
        int noFace = total - detected.size();

        if (detected.isEmpty()) {
            System.out.printf("%s: Total = %d, Detected = 0, No Face = %d\n", title, total, noFace);
            return;
        }

        double sumP = 0;
        float minP = Float.MAX_VALUE;
        float maxP = -Float.MAX_VALUE;

        double sumDiff = 0;
        float minDiff = Float.MAX_VALUE;
        float maxDiff = -Float.MAX_VALUE;

        for (ImageStats s : detected) {
            sumP += s.pReal();
            if (s.pReal() < minP) minP = s.pReal();
            if (s.pReal() > maxP) maxP = s.pReal();

            sumDiff += s.zDiff();
            if (s.zDiff() < minDiff) minDiff = s.zDiff();
            if (s.zDiff() > maxDiff) maxDiff = s.zDiff();
        }

        double meanP = sumP / detected.size();
        double meanDiff = sumDiff / detected.size();

        System.out.printf("%s:\n", title);
        System.out.printf("  Total Images:    %d\n", total);
        System.out.printf("  Faces Detected:  %d (No Face: %d)\n", detected.size(), noFace);
        System.out.printf(Locale.US, "  P(real)  -> Mean: %8.5f, Min: %8.5f, Max: %8.5f\n", meanP, minP, maxP);
        System.out.printf(Locale.US, "  (z0 - z1)-> Mean: %+8.4f, Min: %+8.4f, Max: %+8.4f\n", meanDiff, minDiff, maxDiff);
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
}
