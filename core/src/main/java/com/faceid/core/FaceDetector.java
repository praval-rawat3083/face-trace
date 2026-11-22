package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect2d;
import org.opencv.core.Size;
import org.opencv.objdetect.FaceDetectorYN;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Wraps OpenCV FaceDetectorYN for face detection.
 * On every detection call, setInputSize is updated with the input image's width and height.
 * Returns the highest-scoring face as a box plus 5 landmarks plus score, or empty if none.
 */
public class FaceDetector {

    public static final float DEFAULT_SCORE_THRESHOLD = 0.6f;
    public static final float DEFAULT_NMS_THRESHOLD = 0.3f;
    public static final int DEFAULT_TOP_K = 5000;

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    private final FaceDetectorYN detector;
    private final float scoreThreshold;

    public FaceDetector() {
        this(findDefaultModelPath(), DEFAULT_SCORE_THRESHOLD);
    }

    public FaceDetector(Path modelPath) {
        this(modelPath, DEFAULT_SCORE_THRESHOLD);
    }

    public FaceDetector(Path modelPath, float scoreThreshold) {
        this(modelPath, scoreThreshold, DEFAULT_NMS_THRESHOLD, DEFAULT_TOP_K);
    }

    public FaceDetector(Path modelPath, float scoreThreshold, float nmsThreshold, int topK) {
        this.scoreThreshold = scoreThreshold;
        if (modelPath == null || !Files.exists(modelPath)) {
            throw new IllegalArgumentException("YuNet model file not found: " + modelPath);
        }

        this.detector = FaceDetectorYN.create(
                modelPath.toAbsolutePath().toString(),
                "",
                new Size(320, 320),
                scoreThreshold,
                nmsThreshold,
                topK
        );

        if (this.detector == null) {
            throw new IllegalStateException("OpenCV FaceDetectorYN.create returned null for model: " + modelPath);
        }
    }

    /**
     * Detects the highest-scoring face in the provided image.
     * Calls setInputSize with the image dimensions before detection.
     *
     * @param image OpenCV Mat image (BGR)
     * @return Optional containing the highest-scoring FaceDetection, or empty if none found
     */
    public Optional<FaceDetection> detect(Mat image) {
        if (image == null || image.empty()) {
            return Optional.empty();
        }

        // Must update detector input size with the image's dimensions for every image
        detector.setInputSize(new Size(image.cols(), image.rows()));

        Mat faces = new Mat();
        detector.detect(image, faces);

        if (faces.empty() || faces.rows() == 0) {
            return Optional.empty();
        }

        int bestRow = -1;
        float bestScore = -1.0f;

        int numFaces = faces.rows();
        for (int i = 0; i < numFaces; i++) {
            float score = (float) faces.get(i, 14)[0];
            if (score > bestScore) {
                bestScore = score;
                bestRow = i;
            }
        }

        if (bestRow == -1 || bestScore < scoreThreshold) {
            return Optional.empty();
        }

        // Bounding box [x, y, w, h]
        float x = (float) faces.get(bestRow, 0)[0];
        float y = (float) faces.get(bestRow, 1)[0];
        float w = (float) faces.get(bestRow, 2)[0];
        float h = (float) faces.get(bestRow, 3)[0];
        Rect2d box = new Rect2d(x, y, w, h);

        // 5 Landmarks: right eye, left eye, nose tip, right mouth corner, left mouth corner
        Point[] landmarks = new Point[5];
        for (int i = 0; i < 5; i++) {
            double lx = faces.get(bestRow, 4 + i * 2)[0];
            double ly = faces.get(bestRow, 4 + i * 2 + 1)[0];
            landmarks[i] = new Point(lx, ly);
        }

        return Optional.of(new FaceDetection(box, landmarks, bestScore));
    }

    private static Path findDefaultModelPath() {
        Path[] searchDirs = {
                Paths.get("models"),
                Paths.get("..", "models")
        };
        for (Path dir : searchDirs) {
            if (Files.isDirectory(dir)) {
                try (Stream<Path> stream = Files.list(dir)) {
                    Optional<Path> found = stream
                            .filter(p -> p.getFileName().toString().toLowerCase().contains("yunet")
                                    && p.getFileName().toString().toLowerCase().endsWith(".onnx"))
                            .findFirst();
                    if (found.isPresent()) {
                        return found.get().toAbsolutePath().normalize();
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return Paths.get("models", "face_detection_yunet_2023mar.onnx");
    }
}
