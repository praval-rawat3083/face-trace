package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * CLI utility to embed all images in a folder and print a full N x N cosine similarity matrix
 * with file names as row and column labels.
 */
public class CompareAll {

    public static void main(String[] args) {
        OpenCV.loadLocally();

        Path folder = resolveFolder(args);
        if (!Files.exists(folder) || !Files.isDirectory(folder)) {
            System.err.println("Directory does not exist: " + folder);
            return;
        }

        List<Path> imagePaths = listImages(folder);
        if (imagePaths.isEmpty()) {
            System.out.println("No images found in: " + folder);
            return;
        }

        System.out.println("==================================================");
        System.out.println("      CompareAll: N x N Cosine Similarity Matrix  ");
        System.out.println("==================================================");
        System.out.println("Folder: " + folder.toAbsolutePath());
        System.out.println("Total images found: " + imagePaths.size() + "\n");

        FaceDetector detector = new FaceDetector();
        FaceAligner aligner = new FaceAligner();

        List<String> validNames = new ArrayList<>();
        List<float[]> embeddings = new ArrayList<>();

        try (FaceEmbedder embedder = new FaceEmbedder()) {
            for (Path path : imagePaths) {
                String fileName = path.getFileName().toString();
                Mat img = Imgcodecs.imread(path.toAbsolutePath().toString());
                if (img.empty()) {
                    System.out.println("Skipping unreadable image: " + fileName);
                    continue;
                }

                Optional<FaceDetection> det = detector.detect(img);
                if (det.isEmpty()) {
                    System.out.println("No face found in: " + fileName);
                    continue;
                }

                Mat aligned = aligner.align(img, det.get());
                float[] emb = embedder.embed(aligned);

                validNames.add(fileName);
                embeddings.add(emb);
            }
        }

        int n = validNames.size();
        if (n == 0) {
            System.out.println("No valid face embeddings could be extracted.");
            return;
        }

        // Compute full N x N similarity matrix
        float[][] matrix = new float[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                matrix[i][j] = Matcher.cosine(embeddings.get(i), embeddings.get(j));
            }
        }

        // Print Index Reference
        System.out.println("Images Indexed (" + n + "):");
        for (int i = 0; i < n; i++) {
            System.out.printf("  [%d] %s%n", i, validNames.get(i));
        }
        System.out.println();

        // Print formatted N x N matrix
        // Column header with labels
        int rowLabelWidth = 50;
        for (String name : validNames) {
            if (name.length() + 5 > rowLabelWidth) {
                rowLabelWidth = Math.min(name.length() + 5, 55);
            }
        }

        StringBuilder header = new StringBuilder(String.format("%-" + rowLabelWidth + "s", "Image File"));
        for (int j = 0; j < n; j++) {
            header.append(String.format("   [%d]   ", j));
        }
        System.out.println(header);

        StringBuilder separator = new StringBuilder("-".repeat(rowLabelWidth));
        for (int j = 0; j < n; j++) {
            separator.append("---------");
        }
        System.out.println(separator);

        // Matrix rows
        for (int i = 0; i < n; i++) {
            String label = String.format("[%d] %s", i, truncate(validNames.get(i), rowLabelWidth - 6));
            StringBuilder row = new StringBuilder(String.format("%-" + rowLabelWidth + "s", label));
            for (int j = 0; j < n; j++) {
                row.append(String.format("  %7.4f", matrix[i][j]));
            }
            System.out.println(row);
        }

        System.out.println("==================================================");
    }

    private static String truncate(String s, int maxLen) {
        if (s.length() <= maxLen) return s;
        return s.substring(0, maxLen - 3) + "...";
    }

    private static Path resolveFolder(String[] args) {
        if (args != null && args.length > 0 && args[0] != null && !args[0].isBlank()) {
            return Paths.get(args[0]).toAbsolutePath().normalize();
        }
        Path defaultDir = Paths.get("data", "samples");
        if (!Files.exists(defaultDir)) {
            defaultDir = Paths.get("..", "data", "samples");
        }
        return defaultDir.toAbsolutePath().normalize();
    }

    private static List<Path> listImages(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase();
                        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".bmp");
                    })
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            System.err.println("Error listing folder " + dir + ": " + e.getMessage());
            return new ArrayList<>();
        }
    }
}
