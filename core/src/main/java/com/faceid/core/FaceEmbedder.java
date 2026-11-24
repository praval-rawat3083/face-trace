package com.faceid.core;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Extracts 512-dimensional face embeddings using MobileFaceNet/ArcFace with ONNX Runtime.
 * OrtEnvironment and OrtSession are instantiated once in the constructor and reused.
 * Preprocessing: aligned 112x112 BGR -> RGB -> (pixel - 127.5) / 127.5 -> NCHW float32 -> L2 normalize.
 */
public class FaceEmbedder implements AutoCloseable {

    public static final int EMBEDDING_DIM = 512;
    public static final int INPUT_WIDTH = 112;
    public static final int INPUT_HEIGHT = 112;

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String inputName;
    private final String outputName;

    public FaceEmbedder() {
        this(findDefaultModelPath(), null);
    }

    public FaceEmbedder(Path modelPath) {
        this(modelPath, null);
    }

    public FaceEmbedder(Integer intraOpNumThreads) {
        this(findDefaultModelPath(), intraOpNumThreads);
    }

    public FaceEmbedder(Path modelPath, Integer intraOpNumThreads) {
        if (modelPath == null || !Files.exists(modelPath)) {
            throw new IllegalArgumentException("Embedding model file not found: " + modelPath);
        }

        try {
            this.env = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                if (intraOpNumThreads != null && intraOpNumThreads > 0) {
                    options.setIntraOpNumThreads(intraOpNumThreads);
                }
                this.session = env.createSession(modelPath.toAbsolutePath().toString(), options);
            }

            // Read input and output names dynamically from session (never hard-coded)
            this.inputName = session.getInputNames().iterator().next();
            this.outputName = session.getOutputNames().iterator().next();
        } catch (OrtException e) {
            throw new IllegalStateException("Failed to initialize ONNX Runtime session for embedding model: " + e.getMessage(), e);
        }
    }

    /**
     * Extracts an L2-normalized 512-d embedding from an aligned 112x112 BGR face image.
     *
     * @param alignedFace 112x112 BGR face Mat
     * @return L2-normalized float array of length 512
     */
    public float[] embed(Mat alignedFace) {
        if (alignedFace == null || alignedFace.empty()) {
            throw new IllegalArgumentException("Aligned face Mat cannot be null or empty");
        }
        if (alignedFace.cols() != INPUT_WIDTH || alignedFace.rows() != INPUT_HEIGHT) {
            throw new IllegalArgumentException(String.format("Expected %dx%d image, but got %dx%d",
                    INPUT_WIDTH, INPUT_HEIGHT, alignedFace.cols(), alignedFace.rows()));
        }

        // 1. Convert BGR to RGB
        Mat rgb = new Mat();
        byte[] rgbData;
        try {
            Imgproc.cvtColor(alignedFace, rgb, Imgproc.COLOR_BGR2RGB);
            rgbData = new byte[INPUT_WIDTH * INPUT_HEIGHT * 3];
            rgb.get(0, 0, rgbData);
        } finally {
            rgb.release();
        }

        FloatBuffer buffer = FloatBuffer.allocate(1 * 3 * INPUT_HEIGHT * INPUT_WIDTH);

        // Channel R (plane 0)
        for (int r = 0; r < INPUT_HEIGHT; r++) {
            for (int c = 0; c < INPUT_WIDTH; c++) {
                int idx = (r * INPUT_WIDTH + c) * 3;
                float pixel = (rgbData[idx] & 0xFF);
                buffer.put((pixel - 127.5f) / 127.5f);
            }
        }
        // Channel G (plane 1)
        for (int r = 0; r < INPUT_HEIGHT; r++) {
            for (int c = 0; c < INPUT_WIDTH; c++) {
                int idx = (r * INPUT_WIDTH + c) * 3 + 1;
                float pixel = (rgbData[idx] & 0xFF);
                buffer.put((pixel - 127.5f) / 127.5f);
            }
        }
        // Channel B (plane 2)
        for (int r = 0; r < INPUT_HEIGHT; r++) {
            for (int c = 0; c < INPUT_WIDTH; c++) {
                int idx = (r * INPUT_WIDTH + c) * 3 + 2;
                float pixel = (rgbData[idx] & 0xFF);
                buffer.put((pixel - 127.5f) / 127.5f);
            }
        }
        buffer.flip();

        long[] shape = new long[]{1, 3, INPUT_HEIGHT, INPUT_WIDTH};

        try (OnnxTensor inputTensor = OnnxTensor.createTensor(env, buffer, shape)) {
            try (OrtSession.Result result = session.run(Collections.singletonMap(inputName, inputTensor))) {
                float[][] outputArray = (float[][]) result.get(outputName).orElseThrow().getValue();
                float[] rawEmbedding = outputArray[0];

                // 3. L2-normalize 512-d output vector
                return normalizeL2(rawEmbedding);
            }
        } catch (OrtException e) {
            throw new RuntimeException("Failed to run embedding inference: " + e.getMessage(), e);
        }
    }

    private static float[] normalizeL2(float[] vec) {
        float sumSquares = 0f;
        for (float v : vec) {
            sumSquares += v * v;
        }
        float norm = (float) Math.sqrt(sumSquares);
        float[] normalized = new float[vec.length];
        if (norm > 0f) {
            for (int i = 0; i < vec.length; i++) {
                normalized[i] = vec[i] / norm;
            }
        }
        return normalized;
    }

    public String getInputName() {
        return inputName;
    }

    public String getOutputName() {
        return outputName;
    }

    @Override
    public void close() {
        try {
            if (session != null) {
                session.close();
            }
            if (env != null) {
                env.close();
            }
        } catch (OrtException ignored) {
        }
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
                            .filter(p -> {
                                String name = p.getFileName().toString().toLowerCase();
                                return (name.contains("mbf") || name.contains("w600k") || name.contains("arcface"))
                                        && name.endsWith(".onnx");
                            })
                            .findFirst();
                    if (found.isPresent()) {
                        return found.get().toAbsolutePath().normalize();
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return Paths.get("models", "w600k_mbf.onnx");
    }
}
