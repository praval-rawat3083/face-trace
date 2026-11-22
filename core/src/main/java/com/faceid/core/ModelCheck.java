package com.faceid.core;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import ai.onnxruntime.ValueInfo;
import nu.pattern.OpenCV;
import org.opencv.core.Size;
import org.opencv.objdetect.FaceDetectorYN;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Diagnostic tool to verify OpenCV native loading and validate ONNX model files:
 * - YuNet face detection model (OpenCV FaceDetectorYN)
 * - Face embedding model (ONNX Runtime)
 * - Liveness / anti-spoofing model (ONNX Runtime)
 */
public class ModelCheck {

    public static void main(String[] args) {
        System.out.println("==================================================");
        System.out.println("               ModelCheck Diagnostic              ");
        System.out.println("==================================================");

        // 1. Load OpenCV native library
        loadOpenCv();

        // 2. Resolve models directory
        Path modelsDir = resolveModelsDirectory(args);
        System.out.println("\n[Models Directory]");
        System.out.println("  Path: " + modelsDir.toAbsolutePath());

        List<Path> onnxFiles = listOnnxFiles(modelsDir);
        System.out.println("\n[ONNX Files Found in Directory (" + onnxFiles.size() + ")]:");
        if (onnxFiles.isEmpty()) {
            System.out.println("  (None found)");
        } else {
            for (Path p : onnxFiles) {
                System.out.println("  - " + p.getFileName());
            }
        }

        // 3. Match models from the directory
        Path yunetPath = findModel(onnxFiles, "Detection (YuNet)", new String[]{"yunet", "face_detection"});
        Path embeddingPath = findModel(onnxFiles, "Embedding", new String[]{"w600k", "mbf", "arcface", "mobilefacenet", "embed"});
        Path livenessPath = findModel(onnxFiles, "Liveness", new String[]{"minifasnet", "minifas", "fas", "liveness", "spoof", "anti-spoof", "best_model"});

        // Report uncategorized ONNX files if any
        List<Path> categorized = Arrays.asList(yunetPath, embeddingPath, livenessPath);
        for (Path file : onnxFiles) {
            if (!categorized.contains(file)) {
                System.out.println("  [Notice] Unmatched .onnx file present: " + file.getFileName());
            }
        }

        // 4. Load YuNet model with OpenCV FaceDetectorYN
        System.out.println("\n--------------------------------------------------");
        System.out.println("1. Face Detection Model: YuNet");
        System.out.println("--------------------------------------------------");
        checkYuNet(yunetPath);

        // 5. Load Embedding model with ONNX Runtime
        System.out.println("\n--------------------------------------------------");
        System.out.println("2. Face Embedding Model");
        System.out.println("--------------------------------------------------");
        checkOnnxModel("Face Embedding Model", embeddingPath);

        // 6. Load Liveness model with ONNX Runtime
        System.out.println("\n--------------------------------------------------");
        System.out.println("3. Liveness / Anti-Spoofing Model");
        System.out.println("--------------------------------------------------");
        checkOnnxModel("Liveness Model", livenessPath);

        System.out.println("\n==================================================");
        System.out.println("               ModelCheck Finished                ");
        System.out.println("==================================================");
    }

    private static void loadOpenCv() {
        try {
            OpenCV.loadLocally();
            System.out.println("[OpenCV] Native library loaded successfully via OpenCV.loadLocally().");
        } catch (Throwable t) {
            System.err.println("[OpenCV] ERROR: Failed to load OpenCV native library: " + t.getMessage());
            t.printStackTrace(System.err);
        }
    }

    private static Path resolveModelsDirectory(String[] args) {
        if (args != null && args.length > 0 && args[0] != null && !args[0].isBlank()) {
            return Paths.get(args[0]).toAbsolutePath().normalize();
        }

        Path defaultPath = Paths.get("models").toAbsolutePath().normalize();
        if (!Files.exists(defaultPath)) {
            Path parentModels = Paths.get("..", "models").toAbsolutePath().normalize();
            if (Files.exists(parentModels)) {
                return parentModels;
            }
        }
        return defaultPath;
    }

    private static List<Path> listOnnxFiles(Path dir) {
        List<Path> files = new ArrayList<>();
        if (!Files.exists(dir)) {
            System.out.println("  Warning: Directory does not exist: " + dir);
            return files;
        }
        if (!Files.isDirectory(dir)) {
            System.out.println("  Warning: Path is not a directory: " + dir);
            return files;
        }

        try (Stream<Path> stream = Files.list(dir)) {
            files = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase().endsWith(".onnx"))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            System.err.println("  Error reading directory " + dir + ": " + e.getMessage());
        }
        return files;
    }

    private static Path findModel(List<Path> files, String category, String[] keywords) {
        List<Path> matches = new ArrayList<>();
        for (Path file : files) {
            String fileName = file.getFileName().toString().toLowerCase();
            for (String kw : keywords) {
                if (fileName.contains(kw.toLowerCase())) {
                    matches.add(file);
                    break;
                }
            }
        }

        if (matches.isEmpty()) {
            return null;
        }

        if (matches.size() > 1) {
            System.out.println("  [Warning] Multiple candidate files found for " + category + ": "
                    + matches.stream().map(p -> p.getFileName().toString()).collect(Collectors.joining(", ")));
        }

        return matches.get(0);
    }

    private static void checkYuNet(Path modelPath) {
        if (modelPath == null || !Files.exists(modelPath)) {
            System.out.println("Status: MISSING");
            System.out.println("Details: YuNet model file was not found in the models directory.");
            return;
        }

        System.out.println("Model file: " + modelPath.toAbsolutePath());
        try {
            // FaceDetectorYN requires a default input size (e.g. 320x320)
            FaceDetectorYN detector = FaceDetectorYN.create(
                    modelPath.toAbsolutePath().toString(),
                    "",
                    new Size(320, 320),
                    0.6f,
                    0.3f,
                    5000
            );

            if (detector != null) {
                System.out.println("Status: CONFIRMED - YuNet model loaded successfully through OpenCV FaceDetectorYN.");
                System.out.println("Configuration:");
                System.out.println("  - Input size: " + detector.getInputSize());
                System.out.println("  - Score threshold: " + detector.getScoreThreshold());
                System.out.println("  - NMS threshold: " + detector.getNMSThreshold());
                System.out.println("  - Top K: " + detector.getTopK());
            } else {
                System.err.println("Status: ERROR - FaceDetectorYN.create returned null for " + modelPath.getFileName());
            }
        } catch (Throwable t) {
            System.err.println("Status: ERROR - Failed to load YuNet model: " + t.getMessage());
            t.printStackTrace(System.err);
        }
    }

    private static void checkOnnxModel(String modelTitle, Path modelPath) {
        if (modelPath == null || !Files.exists(modelPath)) {
            System.out.println("Status: MISSING");
            System.out.println("Details: " + modelTitle + " file was not found in the models directory.");
            return;
        }

        System.out.println("Model file: " + modelPath.toAbsolutePath());
        try (OrtEnvironment env = OrtEnvironment.getEnvironment()) {
            try (OrtSession session = env.createSession(modelPath.toAbsolutePath().toString())) {
                System.out.println("Status: CONFIRMED - " + modelTitle + " loaded successfully with ONNX Runtime.");

                System.out.println("Inputs (" + session.getInputInfo().size() + "):");
                for (Map.Entry<String, NodeInfo> entry : session.getInputInfo().entrySet()) {
                    String inputName = entry.getKey();
                    ValueInfo valueInfo = entry.getValue().getInfo();
                    System.out.println("  - Name: \"" + inputName + "\", " + describeValueInfo(valueInfo));
                }

                System.out.println("Outputs (" + session.getOutputInfo().size() + "):");
                for (Map.Entry<String, NodeInfo> entry : session.getOutputInfo().entrySet()) {
                    String outputName = entry.getKey();
                    ValueInfo valueInfo = entry.getValue().getInfo();
                    System.out.println("  - Name: \"" + outputName + "\", " + describeValueInfo(valueInfo));
                }
            }
        } catch (Throwable t) {
            System.err.println("Status: ERROR - Failed to load " + modelTitle + " with ONNX Runtime: " + t.getMessage());
            t.printStackTrace(System.err);
        }
    }

    private static String describeValueInfo(ValueInfo valueInfo) {
        if (valueInfo instanceof TensorInfo tensorInfo) {
            return "Type: " + tensorInfo.type + ", Shape: " + Arrays.toString(tensorInfo.getShape());
        }
        return valueInfo != null ? valueInfo.toString() : "unknown";
    }
}
