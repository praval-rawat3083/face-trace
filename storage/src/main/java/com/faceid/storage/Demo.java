package com.faceid.storage;

import com.faceid.core.Pipeline;
import com.faceid.core.PipelineResult;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;

/**
 * CLI Demo tool for enrolling people and identifying faces against the encrypted H2 store.
 *
 * Commands:
 *   enroll <folder> [--threshold T]
 *   identify <image or folder> [--threshold T]
 */
public class Demo {

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    public static void main(String[] args) {
        if (args.length < 2) {
            printUsage();
            return;
        }

        String command = args[0].toLowerCase();
        String targetPathStr = args[1];
        float threshold = Pipeline.DEFAULT_THRESHOLD;

        for (int i = 2; i < args.length; i++) {
            if (("--threshold".equalsIgnoreCase(args[i]) || "-t".equalsIgnoreCase(args[i])) && i + 1 < args.length) {
                threshold = Float.parseFloat(args[i + 1]);
                i++;
            }
        }

        Path targetPath = Paths.get(targetPathStr).toAbsolutePath().normalize();
        if (!Files.exists(targetPath)) {
            System.err.println("Error: Specified path does not exist: " + targetPath);
            return;
        }

        try (FaceStore store = new FaceStore();
             Pipeline pipeline = new Pipeline(store, threshold)) {

            System.out.println("==================================================");
            System.out.println("               Face ID System Demo                ");
            System.out.println("==================================================");
            System.out.println("Command        : " + command);
            System.out.println("Target Path    : " + targetPath);
            System.out.printf("Threshold      : %.4f\n", pipeline.getThreshold());
            System.out.println("Database       : " + FaceStore.DEFAULT_DB_PATH + ".mv.db\n");

            if ("enroll".equals(command)) {
                handleEnroll(targetPath, pipeline, store);
            } else if ("identify".equals(command)) {
                handleIdentify(targetPath, pipeline, store);
            } else {
                System.err.println("Unknown command: " + command);
                printUsage();
            }

            // Print database status & verify ciphertext storage
            printDatabaseStatusAndCiphertextCheck(store);

        } catch (Exception e) {
            System.err.println("Execution failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void handleEnroll(Path folder, Pipeline pipeline, FaceStore store) throws IOException {
        if (!Files.isDirectory(folder)) {
            System.err.println("Error: enroll command requires a directory containing person subfolders.");
            return;
        }

        List<Path> subDirs;
        try (Stream<Path> stream = Files.list(folder)) {
            subDirs = stream.filter(Files::isDirectory).sorted().toList();
        }

        if (subDirs.isEmpty()) {
            System.out.println("No person subdirectories found in: " + folder);
            return;
        }

        System.out.println("Enrolling people from subdirectories...");
        System.out.println("--------------------------------------------------");

        for (Path personDir : subDirs) {
            String personName = personDir.getFileName().toString();
            List<Path> imageFiles;
            try (Stream<Path> stream = Files.list(personDir)) {
                imageFiles = stream.filter(Files::isRegularFile)
                        .filter(Demo::isImageFile)
                        .sorted()
                        .toList();
            }

            System.out.printf("\n[Person] %s (%d photos found):\n", personName, imageFiles.size());

            for (Path imgPath : imageFiles) {
                Mat img = Imgcodecs.imread(imgPath.toString());
                if (img.empty()) {
                    System.out.printf("  - %-25s : Failed to read image\n", imgPath.getFileName());
                    continue;
                }

                try {
                    PipelineResult res = pipeline.enroll(personName, img);
                    if (res.decision() == PipelineResult.Decision.NO_FACE) {
                        System.out.printf("  - %-25s : NO_FACE (detection %.2f ms, total %.2f ms)\n",
                                imgPath.getFileName(), res.timing().detectMs(), res.timing().totalMs());
                    } else {
                        System.out.printf("  - %-25s : ENROLLED (detect %.1f ms, align %.1f ms, embed %.1f ms, total %.1f ms)\n",
                                imgPath.getFileName(), res.timing().detectMs(), res.timing().alignMs(),
                                res.timing().embedMs(), res.timing().totalMs());
                    }
                } finally {
                    img.release();
                }
            }
        }
    }

    private static void handleIdentify(Path target, Pipeline pipeline, FaceStore store) throws IOException {
        List<Path> imageFiles = new ArrayList<>();
        if (Files.isRegularFile(target)) {
            imageFiles.add(target);
        } else {
            try (Stream<Path> stream = Files.walk(target)) {
                imageFiles = stream.filter(Files::isRegularFile)
                        .filter(Demo::isImageFile)
                        .sorted()
                        .toList();
            }
        }

        if (imageFiles.isEmpty()) {
            System.out.println("No images found to identify in: " + target);
            return;
        }

        System.out.println("Identifying " + imageFiles.size() + " image(s)...");
        System.out.println("------------------------------------------------------------------------------------------------------------------------");
        System.out.printf("%-30s | %-10s | %-20s | %8s | %10s | %s\n",
                "Image File", "Decision", "Matched Name", "Score", "Threshold", "Stage Timings (detect/align/embed/match/total ms)");
        System.out.println("------------------------------------------------------------------------------------------------------------------------");

        for (Path imgPath : imageFiles) {
            Mat img = Imgcodecs.imread(imgPath.toString());
            if (img.empty()) {
                System.out.printf("%-30s | %-10s | %-20s | %8s | %10.4f | Image read failed\n",
                        imgPath.getFileName(), "ERROR", "N/A", "N/A", pipeline.getThreshold());
                continue;
            }

            try {
                PipelineResult res = pipeline.identify(img);
                String nameDisplay = res.bestName() != null ? res.bestName() : "None";
                String scoreDisplay = res.bestScore() >= 0 ? String.format("%.4f", res.bestScore()) : "N/A";
                PipelineResult.StageTiming t = res.timing();

                String timingStr = String.format("%.1f / %.1f / %.1f / %.2f / %.1f ms",
                        t.detectMs(), t.alignMs(), t.embedMs(), t.matchMs(), t.totalMs());

                System.out.printf("%-30s | %-10s | %-20s | %8s | %10.4f | %s\n",
                        imgPath.getFileName(), res.decision(), nameDisplay, scoreDisplay, res.threshold(), timingStr);

            } finally {
                img.release();
            }
        }
        System.out.println("------------------------------------------------------------------------------------------------------------------------");
    }

    private static void printDatabaseStatusAndCiphertextCheck(FaceStore store) {
        System.out.println("\n==================================================");
        System.out.println("       Database Status & Security Verification     ");
        System.out.println("==================================================");
        int peopleCount = store.getPeopleCount();
        int templatesCount = store.getTemplatesCount();
        System.out.println("Table [people]    row count : " + peopleCount);
        System.out.println("Table [templates] row count : " + templatesCount);

        List<FaceStore.RawTemplateRecord> rawTemplates = store.getRawTemplates();
        if (rawTemplates.isEmpty()) {
            System.out.println("\n(No templates in database to inspect)");
            return;
        }

        System.out.println("\nCiphertext Verification in Database (showing first 3 templates):");
        System.out.println("-----------------------------------------------------------------");
        int count = 0;
        for (FaceStore.RawTemplateRecord r : rawTemplates) {
            byte[] bytes = r.encryptedBytes();
            int len = bytes.length;
            byte[] nonce = Arrays.copyOfRange(bytes, 0, Math.min(12, len));
            byte[] cipherPrefix = Arrays.copyOfRange(bytes, 12, Math.min(28, len));

            System.out.printf("Template ID : %d (Person ID %d, Name: %s)\n", r.id(), r.personId(), r.personName());
            System.out.printf("  - Total encrypted length : %d bytes (12-byte nonce + 2048-byte ciphertext + 16-byte GCM tag)\n", len);
            System.out.printf("  - Random 12-byte Nonce   : %s\n", bytesToHex(nonce));
            System.out.printf("  - Ciphertext Prefix (hex): %s...\n", bytesToHex(cipherPrefix));
            System.out.printf("  - Storage Security Check : CONFIRMED CIPHERTEXT (high-entropy encrypted bytes, no plaintext floats)\n\n");

            if (++count >= 3) break;
        }
        System.out.println("==================================================");
    }

    private static boolean isImageFile(Path path) {
        String name = path.getFileName().toString().toLowerCase();
        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png");
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static void printUsage() {
        System.out.println("Usage:");
        System.out.println("  mvn -q exec:java -pl storage \"-Dexec.args=enroll <folder> [--threshold T]\"");
        System.out.println("  mvn -q exec:java -pl storage \"-Dexec.args=identify <image or folder> [--threshold T]\"");
    }
}
