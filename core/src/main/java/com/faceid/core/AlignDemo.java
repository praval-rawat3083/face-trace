package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect2d;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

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
 * Alignment Demonstration tool.
 * Takes an image path (or defaults to data/samples/ folder),
 * detects faces, aligns to 112x112, and writes out/aligned.png plus out/landmarks.png.
 */
public class AlignDemo {

    public static void main(String[] args) {
        OpenCV.loadLocally();

        FaceDetector detector = new FaceDetector();
        FaceAligner aligner = new FaceAligner();

        Path outDir = Paths.get("out");
        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            System.err.println("Could not create output directory out/: " + e.getMessage());
        }

        List<Path> imagePaths = resolveImagePaths(args);

        if (imagePaths.isEmpty()) {
            System.out.println("No images found to process.");
            return;
        }

        System.out.println("==================================================");
        System.out.println("              AlignDemo Face Alignment            ");
        System.out.println("==================================================");
        System.out.println("Processing " + imagePaths.size() + " image(s)...\n");

        for (Path imgPath : imagePaths) {
            processImage(imgPath, detector, aligner, outDir);
            System.out.println();
        }

        System.out.println("==================================================");
        System.out.println("                AlignDemo Finished                ");
        System.out.println("==================================================");
    }

    private static void processImage(Path imgPath, FaceDetector detector, FaceAligner aligner, Path outDir) {
        System.out.println("Processing: " + imgPath.getFileName());

        if (!Files.exists(imgPath)) {
            System.out.println("File does not exist: " + imgPath);
            return;
        }

        Mat image = Imgcodecs.imread(imgPath.toAbsolutePath().toString());
        if (image.empty()) {
            System.out.println("Failed to read image (empty or unsupported format): " + imgPath.getFileName());
            return;
        }

        Optional<FaceDetection> detectionOpt = detector.detect(image);
        if (detectionOpt.isEmpty()) {
            System.out.println("no face found");
            return;
        }

        FaceDetection face = detectionOpt.get();
        Rect2d box = face.box();
        Point[] landmarks = face.landmarks();

        System.out.printf("  Face detected with score: %.4f%n", face.score());
        System.out.printf("  Bounding box: [x=%.1f, y=%.1f, width=%.1f, height=%.1f]%n",
                box.x, box.y, box.width, box.height);

        // Verification of landmark ordering
        System.out.println("  Landmarks (x, y):");
        String[] lmNames = {
                "1: Right Eye (subject)",
                "2: Left Eye (subject)",
                "3: Nose Tip",
                "4: Right Mouth Corner",
                "5: Left Mouth Corner"
        };
        for (int i = 0; i < 5; i++) {
            System.out.printf("    %s: (%.2f, %.2f)%n", lmNames[i], landmarks[i].x, landmarks[i].y);
        }
        boolean orderValid = landmarks[0].x < landmarks[1].x;
        System.out.printf("  Landmark x-ordering check (lm1.x < lm2.x): %b (lm1.x=%.2f, lm2.x=%.2f)%n",
                orderValid, landmarks[0].x, landmarks[1].x);

        String rawName = imgPath.getFileName().toString();
        String baseName = rawName.contains(".") ? rawName.substring(0, rawName.lastIndexOf('.')) : rawName;

        // 1. Align face
        Mat aligned = aligner.align(image, face);
        Path alignedPath = outDir.resolve(baseName + "_aligned.png");
        Imgcodecs.imwrite(alignedPath.toAbsolutePath().toString(), aligned);
        System.out.println("  Saved aligned face to: " + alignedPath.toAbsolutePath() + " (size: 112x112)");

        // 2. Draw bounding box and numbered landmarks on copy of original
        Mat landmarksMat = image.clone();

        // Draw bounding box (green)
        Point pt1 = new Point(box.x, box.y);
        Point pt2 = new Point(box.x + box.width, box.y + box.height);
        Imgproc.rectangle(landmarksMat, pt1, pt2, new Scalar(0, 255, 0), 3);

        // Draw detection score
        String scoreText = String.format("Face (score: %.3f)", face.score());
        Imgproc.putText(landmarksMat, scoreText, new Point(box.x, Math.max(30, box.y - 12)),
                Imgproc.FONT_HERSHEY_SIMPLEX, 0.9, new Scalar(0, 255, 0), 2);

        // Draw 5 landmarks and numbers 1 to 5
        for (int i = 0; i < 5; i++) {
            Point lm = landmarks[i];
            // Solid red circle
            Imgproc.circle(landmarksMat, lm, 6, new Scalar(0, 0, 255), -1);
            // White border
            Imgproc.circle(landmarksMat, lm, 8, new Scalar(255, 255, 255), 2);
            // Label numbered 1 to 5 (yellow)
            String numStr = String.valueOf(i + 1);
            Imgproc.putText(landmarksMat, numStr, new Point(lm.x + 10, lm.y - 6),
                    Imgproc.FONT_HERSHEY_SIMPLEX, 0.9, new Scalar(0, 255, 255), 2);
        }

        Path landmarksPath = outDir.resolve(baseName + "_landmarks.png");
        Imgcodecs.imwrite(landmarksPath.toAbsolutePath().toString(), landmarksMat);
        System.out.println("  Saved annotated image to: " + landmarksPath.toAbsolutePath());
    }

    private static List<Path> resolveImagePaths(String[] args) {
        List<Path> paths = new ArrayList<>();

        if (args != null && args.length > 0 && args[0] != null && !args[0].isBlank()) {
            Path inputPath = Paths.get(args[0]).toAbsolutePath().normalize();
            if (Files.isRegularFile(inputPath)) {
                paths.add(inputPath);
                return paths;
            } else if (Files.isDirectory(inputPath)) {
                return collectImagesFromDir(inputPath);
            }
        }

        // Default to data/samples/ in project root
        Path defaultDir = Paths.get("data", "samples");
        if (!Files.exists(defaultDir)) {
            defaultDir = Paths.get("..", "data", "samples");
        }
        if (Files.exists(defaultDir) && Files.isDirectory(defaultDir)) {
            return collectImagesFromDir(defaultDir);
        }

        return paths;
    }

    private static List<Path> collectImagesFromDir(Path dir) {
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
            System.err.println("Error reading image directory " + dir + ": " + e.getMessage());
            return new ArrayList<>();
        }
    }
}
