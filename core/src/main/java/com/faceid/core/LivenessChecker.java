package com.faceid.core;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import nu.pattern.OpenCV;
import org.opencv.core.*;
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
 * Liveness and anti-spoofing checker wrapping the MiniFASNetV2-SE ONNX model (best_model.onnx).
 * Performs face cropping with 1.5x expansion and BORDER_REFLECT_101 padding on the original image,
 * resizes to 128x128 with Lanczos4 (upscaling) or Area (downscaling), normalizes to [0, 1] RGB,
 * and outputs the real-face probability via softmax on raw logits.
 */
public class LivenessChecker implements AutoCloseable {

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    public static final float DEFAULT_THRESHOLD = 0.5f;
    public static final float DEFAULT_EXPANSION_FACTOR = 1.5f;
    public static final int INPUT_SIZE = 128;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String inputName;
    private final String outputName;
    private float defaultThreshold;

    public record LivenessResult(
            boolean isLive,
            float realProbability,
            float threshold,
            boolean enabled,
            float z0,
            float z1
    ) {
        public LivenessResult(boolean isLive, float realProbability, float threshold, boolean enabled) {
            this(isLive, realProbability, threshold, enabled, 0.0f, 0.0f);
        }

        public float logitDiff() {
            return z0 - z1;
        }
    }

    public LivenessChecker() {
        this(findDefaultModelPath(), DEFAULT_THRESHOLD);
    }

    public LivenessChecker(Path modelPath) {
        this(modelPath, DEFAULT_THRESHOLD);
    }

    public LivenessChecker(Path modelPath, float threshold) {
        if (modelPath == null || !Files.exists(modelPath)) {
            throw new IllegalArgumentException("Liveness model file not found: " + modelPath);
        }
        this.defaultThreshold = threshold;

        try {
            this.env = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(1);
                this.session = env.createSession(modelPath.toAbsolutePath().toString(), options);
            }
            this.inputName = session.getInputNames().iterator().next();
            this.outputName = session.getOutputNames().iterator().next();
        } catch (OrtException e) {
            throw new IllegalStateException("Failed to initialize ONNX Runtime session for liveness model: " + e.getMessage(), e);
        }
    }

    public float getDefaultThreshold() {
        return defaultThreshold;
    }

    public void setDefaultThreshold(float defaultThreshold) {
        this.defaultThreshold = defaultThreshold;
    }

    /**
     * Extracts an expanded square face crop centered around the bounding box,
     * padding out-of-boundary regions using reflection (BORDER_REFLECT_101).
     */
    public static Mat cropFace(Mat image, Rect2d box, float expansionFactor) {
        int originalHeight = image.rows();
        int originalWidth = image.cols();

        double x = box.x;
        double y = box.y;
        double w = box.width;
        double h = box.height;

        double maxDim = Math.max(w, h);
        double centerX = x + w / 2.0;
        double centerY = y + h / 2.0;

        int cropSize = (int) Math.round(maxDim * expansionFactor);
        int cropX = (int) Math.round(centerX - cropSize / 2.0);
        int cropY = (int) Math.round(centerY - cropSize / 2.0);

        int cropX1 = Math.max(0, cropX);
        int cropY1 = Math.max(0, cropY);
        int cropX2 = Math.min(originalWidth, cropX + cropSize);
        int cropY2 = Math.min(originalHeight, cropY + cropSize);

        int topPad = Math.max(0, -cropY);
        int leftPad = Math.max(0, -cropX);
        int bottomPad = Math.max(0, (cropY + cropSize) - originalHeight);
        int rightPad = Math.max(0, (cropX + cropSize) - originalWidth);

        Mat croppedRegion;
        if (cropX2 > cropX1 && cropY2 > cropY1) {
            Rect validRect = new Rect(cropX1, cropY1, cropX2 - cropX1, cropY2 - cropY1);
            croppedRegion = new Mat(image, validRect);
        } else {
            croppedRegion = new Mat(0, 0, image.type());
        }

        Mat padded = new Mat();
        Core.copyMakeBorder(croppedRegion, padded, topPad, bottomPad, leftPad, rightPad, Core.BORDER_REFLECT_101);
        croppedRegion.release();

        return padded;
    }

    public static Mat cropFace(Mat image, Rect box, float expansionFactor) {
        return cropFace(image, new Rect2d(box.x, box.y, box.width, box.height), expansionFactor);
    }

    /**
     * Resizes the square crop to 128x128 using Lanczos4 (upscaling) or Area (downscaling),
     * and converts color space from BGR to RGB.
     */
    public static Mat preprocessCrop(Mat paddedCrop, int targetSize) {
        int oldSize = Math.max(paddedCrop.rows(), paddedCrop.cols());
        int interpolation = (oldSize < targetSize) ? Imgproc.INTER_LANCZOS4 : Imgproc.INTER_AREA;

        Mat resized = new Mat();
        Imgproc.resize(paddedCrop, resized, new Size(targetSize, targetSize), 0, 0, interpolation);

        Mat rgb = new Mat();
        Imgproc.cvtColor(resized, rgb, Imgproc.COLOR_BGR2RGB);
        resized.release();
        return rgb;
    }

    /**
     * Converts a 128x128 RGB image into an NCHW float32 tensor buffer normalized to [0, 1].
     */
    public static FloatBuffer createTensorBuffer(Mat rgb) {
        int w = rgb.cols();
        int h = rgb.rows();
        byte[] bytes = new byte[w * h * 3];
        rgb.get(0, 0, bytes);

        FloatBuffer buffer = FloatBuffer.allocate(1 * 3 * h * w);
        int planeSize = h * w;
        for (int c = 0; c < 3; c++) {
            for (int p = 0; p < planeSize; p++) {
                int byteVal = bytes[p * 3 + c] & 0xFF;
                buffer.put((float) byteVal / 255.0f);
            }
        }
        buffer.flip();
        return buffer;
    }

    /**
     * Computes numerically stable 2-class softmax probabilities from raw logits.
     * Index 0 = Real, Index 1 = Spoof.
     */
    public static float[] softmax(float[] logits) {
        if (logits == null || logits.length != 2) {
            throw new IllegalArgumentException("Expected 2 logits, got " + (logits == null ? "null" : logits.length));
        }
        float max = Math.max(logits[0], logits[1]);
        float exp0 = (float) Math.exp(logits[0] - max);
        float exp1 = (float) Math.exp(logits[1] - max);
        float sum = exp0 + exp1;
        return new float[]{exp0 / sum, exp1 / sum};
    }

    /**
     * Evaluates liveness of the detected face in originalImage.
     *
     * @param originalImage Uncropped original BGR image
     * @param faceBox Detected face bounding box
     * @return LivenessResult with realProbability and isLive decision
     */
    public LivenessResult check(Mat originalImage, Rect faceBox) {
        return check(originalImage, new Rect2d(faceBox.x, faceBox.y, faceBox.width, faceBox.height));
    }

    public LivenessResult check(Mat originalImage, Rect2d faceBox) {
        boolean enabled = Boolean.parseBoolean(System.getProperty("faceid.liveness.enabled", "true"));
        float threshold = Float.parseFloat(System.getProperty("faceid.liveness.threshold", Float.toString(this.defaultThreshold)));

        if (!enabled) {
            return new LivenessResult(true, 1.0f, threshold, false);
        }

        Mat padded = cropFace(originalImage, faceBox, DEFAULT_EXPANSION_FACTOR);
        Mat rgb = null;
        try {
            rgb = preprocessCrop(padded, INPUT_SIZE);
            FloatBuffer buffer = createTensorBuffer(rgb);

            long[] shape = new long[]{1, 3, INPUT_SIZE, INPUT_SIZE};
            try (OnnxTensor inputTensor = OnnxTensor.createTensor(env, buffer, shape);
                 OrtSession.Result result = session.run(Collections.singletonMap(inputName, inputTensor))) {

                float[][] rawLogits = (float[][]) result.get(outputName).orElseThrow().getValue();
                float z0 = rawLogits[0][0];
                float z1 = rawLogits[0][1];
                float[] probs = softmax(rawLogits[0]);
                float realProb = probs[0]; // Output index 0 is Real
                boolean isLive = realProb >= threshold;
                return new LivenessResult(isLive, realProb, threshold, true, z0, z1);
            }
        } catch (OrtException e) {
            throw new RuntimeException("Liveness ONNX inference failed: " + e.getMessage(), e);
        } finally {
            if (padded != null) padded.release();
            if (rgb != null) rgb.release();
        }
    }

    /**
     * Warms up the liveness model ONNX session using a synthetic input tensor.
     */
    public void warmUp(int iterations) {
        FloatBuffer buffer = FloatBuffer.allocate(1 * 3 * INPUT_SIZE * INPUT_SIZE);
        for (int j = 0; j < 3 * INPUT_SIZE * INPUT_SIZE; j++) {
            buffer.put(0.5f);
        }
        buffer.flip();
        long[] shape = new long[]{1, 3, INPUT_SIZE, INPUT_SIZE};

        for (int i = 0; i < iterations; i++) {
            buffer.rewind();
            try (OnnxTensor inputTensor = OnnxTensor.createTensor(env, buffer, shape);
                 OrtSession.Result result = session.run(Collections.singletonMap(inputName, inputTensor))) {
                result.get(outputName).orElseThrow().getValue();
            } catch (OrtException ignored) {
            }
        }
    }

    private static Path findDefaultModelPath() {
        Path direct = Paths.get("models", "best_model.onnx");
        if (Files.exists(direct)) {
            return direct;
        }
        Path modelsDir = Paths.get("models");
        if (Files.exists(modelsDir)) {
            try (Stream<Path> stream = Files.list(modelsDir)) {
                Optional<Path> found = stream
                        .filter(p -> {
                            String name = p.getFileName().toString().toLowerCase();
                            return name.endsWith(".onnx") && (name.contains("best_model") || name.contains("antispoof") || name.contains("liveness"));
                        })
                        .findFirst();
                if (found.isPresent()) {
                    return found.get();
                }
            } catch (IOException ignored) {
            }
        }
        throw new IllegalStateException("Liveness model not found in models/");
    }

    @Override
    public void close() {
        try {
            if (session != null) {
                session.close();
            }
        } catch (OrtException ignored) {
        }
    }
}
