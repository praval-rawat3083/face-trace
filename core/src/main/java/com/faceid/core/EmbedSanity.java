package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Sanity and robustness diagnostic tool for FaceEmbedder.
 * 1. Layout check on first image: pixel BGR/RGB values and tensor float values + source code.
 * 2. Robustness check: cosine similarity against horizontal mirror and 70% downscale.
 */
public class EmbedSanity {

    public static void main(String[] args) {
        OpenCV.loadLocally();

        Path samplesDir = Paths.get("data", "samples");
        if (!Files.exists(samplesDir)) {
            samplesDir = Paths.get("..", "data", "samples");
        }
        samplesDir = samplesDir.toAbsolutePath().normalize();

        List<Path> imagePaths = listImages(samplesDir);
        if (imagePaths.isEmpty()) {
            System.err.println("No sample images found in " + samplesDir);
            return;
        }

        FaceDetector detector = new FaceDetector();
        FaceAligner aligner = new FaceAligner();

        try (FaceEmbedder embedder = new FaceEmbedder()) {
            System.out.println("==================================================");
            System.out.println("             PART 1: LAYOUT CHECK                 ");
            System.out.println("==================================================");

            Path firstImagePath = imagePaths.get(0);
            System.out.println("First image: " + firstImagePath.getFileName());

            Mat firstImg = Imgcodecs.imread(firstImagePath.toString());
            Optional<FaceDetection> firstDet = detector.detect(firstImg);
            if (firstDet.isEmpty()) {
                System.out.println("No face detected in first image!");
            } else {
                Mat aligned = aligner.align(firstImg, firstDet.get());

                // Aligned face is CV_8UC3 in BGR format
                // In OpenCV, get(r, c) returns double[] {B, G, R}
                double[] bgr00 = aligned.get(0, 0);
                double b00 = bgr00[0];
                double g00 = bgr00[1];
                double r00 = bgr00[2];

                double[] bgr01 = aligned.get(0, 1);
                double b01 = bgr01[0];
                double g01 = bgr01[1];
                double r01 = bgr01[2];

                System.out.printf("Aligned Mat Pixel (row 0, col 0): R=%.1f, G=%.1f, B=%.1f (Raw OpenCV BGR: [%.1f, %.1f, %.1f])%n",
                        r00, g00, b00, bgr00[0], bgr00[1], bgr00[2]);
                System.out.printf("Aligned Mat Pixel (row 0, col 1): R=%.1f, G=%.1f, B=%.1f (Raw OpenCV BGR: [%.1f, %.1f, %.1f])%n",
                        r01, g01, b01, bgr01[0], bgr01[1], bgr01[2]);

                // Preprocessing logic from FaceEmbedder:
                Mat rgb = new Mat();
                Imgproc.cvtColor(aligned, rgb, Imgproc.COLOR_BGR2RGB);
                byte[] rgbData = new byte[112 * 112 * 3];
                rgb.get(0, 0, rgbData);

                FloatBuffer buffer = FloatBuffer.allocate(1 * 3 * 112 * 112);
                for (int r = 0; r < 112; r++) {
                    for (int c = 0; c < 112; c++) {
                        int idx = (r * 112 + c) * 3;
                        float pixel = (rgbData[idx] & 0xFF);
                        buffer.put((pixel - 127.5f) / 127.5f);
                    }
                }
                for (int r = 0; r < 112; r++) {
                    for (int c = 0; c < 112; c++) {
                        int idx = (r * 112 + c) * 3 + 1;
                        float pixel = (rgbData[idx] & 0xFF);
                        buffer.put((pixel - 127.5f) / 127.5f);
                    }
                }
                for (int r = 0; r < 112; r++) {
                    for (int c = 0; c < 112; c++) {
                        int idx = (r * 112 + c) * 3 + 2;
                        float pixel = (rgbData[idx] & 0xFF);
                        buffer.put((pixel - 127.5f) / 127.5f);
                    }
                }
                float[] tensorArray = buffer.array();

                System.out.println("\nTensor values:");
                System.out.printf("  tensor[0]         = %.6f (Calculated from R(0,0)=%.1f: (%.1f - 127.5)/127.5)%n",
                        tensorArray[0], r00, r00);
                System.out.printf("  tensor[1]         = %.6f (Calculated from R(0,1)=%.1f: (%.1f - 127.5)/127.5)%n",
                        tensorArray[1], r01, r01);
                System.out.printf("  tensor[2]         = %.6f%n", tensorArray[2]);
                System.out.printf("  tensor[112*112]   = %.6f (Calculated from G(0,0)=%.1f: (%.1f - 127.5)/127.5)%n",
                        tensorArray[112 * 112], g00, g00);
            }

            // Print the code of the preprocessing method as it exists, line by line
            System.out.println("\n--- Code of preprocessing method in FaceEmbedder.java ---");
            printPreprocessingCode();

            System.out.println("\n==================================================");
            System.out.println("           PART 2: ROBUSTNESS CHECK               ");
            System.out.println("==================================================");

            System.out.printf("%-52s | %-20s | %-20s%n", "Image", "Mirrored Similarity", "Downscaled (70%) Sim");
            System.out.println("-".repeat(100));

            for (Path imgPath : imagePaths) {
                String name = imgPath.getFileName().toString();
                Mat img = Imgcodecs.imread(imgPath.toString());
                if (img.empty()) {
                    System.out.printf("%-52s | %-20s | %-20s%n", name, "ERROR (empty)", "ERROR (empty)");
                    continue;
                }

                // 1. Original pipeline
                Optional<FaceDetection> detOrig = detector.detect(img);
                if (detOrig.isEmpty()) {
                    System.out.printf("%-52s | %-20s | %-20s%n", name, "No face (orig)", "No face (orig)");
                    continue;
                }
                Mat alignedOrig = aligner.align(img, detOrig.get());
                float[] embOrig = embedder.embed(alignedOrig);

                // 2. Horizontally mirrored pipeline (detect -> align -> embed)
                Mat mirrored = new Mat();
                Core.flip(img, mirrored, 1);
                Optional<FaceDetection> detMirror = detector.detect(mirrored);
                String mirrorSimStr;
                if (detMirror.isEmpty()) {
                    mirrorSimStr = "No face found";
                } else {
                    Mat alignedMirror = aligner.align(mirrored, detMirror.get());
                    float[] embMirror = embedder.embed(alignedMirror);
                    float simMirror = Matcher.cosine(embOrig, embMirror);
                    mirrorSimStr = String.format("%.4f", simMirror);
                }

                // 3. Downscaled to 70% pipeline (detect -> align -> embed)
                Mat downscaled = new Mat();
                Size downSize = new Size(Math.round(img.cols() * 0.7), Math.round(img.rows() * 0.7));
                Imgproc.resize(img, downscaled, downSize, 0, 0, Imgproc.INTER_LINEAR);
                Optional<FaceDetection> detDown = detector.detect(downscaled);
                String downSimStr;
                if (detDown.isEmpty()) {
                    downSimStr = "No face found";
                } else {
                    Mat alignedDown = aligner.align(downscaled, detDown.get());
                    float[] embDown = embedder.embed(alignedDown);
                    float simDown = Matcher.cosine(embOrig, embDown);
                    downSimStr = String.format("%.4f", simDown);
                }

                System.out.printf("%-52s | %-20s | %-20s%n", name, mirrorSimStr, downSimStr);
            }
            System.out.println("==================================================");
        }
    }

    private static void printPreprocessingCode() {
        Path[] candidates = {
                Paths.get("core", "src", "main", "java", "com", "faceid", "core", "FaceEmbedder.java"),
                Paths.get("src", "main", "java", "com", "faceid", "core", "FaceEmbedder.java"),
                Paths.get("..", "core", "src", "main", "java", "com", "faceid", "core", "FaceEmbedder.java")
        };

        Path sourceFile = null;
        for (Path c : candidates) {
            if (Files.exists(c)) {
                sourceFile = c;
                break;
            }
        }

        if (sourceFile == null) {
            System.out.println("Could not locate FaceEmbedder.java to print source code.");
            return;
        }

        try {
            List<String> lines = Files.readAllLines(sourceFile);
            boolean inMethod = false;
            int braceCount = 0;
            int lineNumber = 0;

            for (String line : lines) {
                lineNumber++;
                if (!inMethod && line.contains("public float[] embed(Mat alignedFace)")) {
                    inMethod = true;
                }
                if (inMethod) {
                    System.out.printf("%4d: %s%n", lineNumber, line);
                    for (char ch : line.toCharArray()) {
                        if (ch == '{') braceCount++;
                        else if (ch == '}') braceCount--;
                    }
                    if (braceCount == 0 && line.contains("}")) {
                        break;
                    }
                }
            }
        } catch (IOException e) {
            System.out.println("Error reading FaceEmbedder.java: " + e.getMessage());
        }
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
