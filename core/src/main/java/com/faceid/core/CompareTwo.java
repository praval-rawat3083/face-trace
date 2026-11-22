package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

/**
 * CLI utility to compare two face images and print their cosine similarity.
 * Detects, aligns, and embeds both images.
 * If no face is found in either image, prints which one and exits cleanly.
 */
public class CompareTwo {

    public static void main(String[] args) {
        if (args.length < 2) {
            System.err.println("Usage: CompareTwo <image_path_1> <image_path_2>");
            return;
        }

        OpenCV.loadLocally();

        Path path1 = Paths.get(args[0]).toAbsolutePath().normalize();
        Path path2 = Paths.get(args[1]).toAbsolutePath().normalize();

        if (!Files.exists(path1)) {
            System.out.println("File does not exist: " + path1);
            return;
        }
        if (!Files.exists(path2)) {
            System.out.println("File does not exist: " + path2);
            return;
        }

        Mat img1 = Imgcodecs.imread(path1.toString());
        if (img1.empty()) {
            System.out.println("Cannot read image: " + path1);
            return;
        }

        Mat img2 = Imgcodecs.imread(path2.toString());
        if (img2.empty()) {
            System.out.println("Cannot read image: " + path2);
            return;
        }

        FaceDetector detector = new FaceDetector();
        FaceAligner aligner = new FaceAligner();

        // Detect face in image 1
        Optional<FaceDetection> det1 = detector.detect(img1);
        if (det1.isEmpty()) {
            System.out.println("No face found in image: " + path1.getFileName());
            return;
        }

        // Detect face in image 2
        Optional<FaceDetection> det2 = detector.detect(img2);
        if (det2.isEmpty()) {
            System.out.println("No face found in image: " + path2.getFileName());
            return;
        }

        // Align both faces
        Mat aligned1 = aligner.align(img1, det1.get());
        Mat aligned2 = aligner.align(img2, det2.get());

        // Embed and compare
        try (FaceEmbedder embedder = new FaceEmbedder()) {
            float[] emb1 = embedder.embed(aligned1);
            float[] emb2 = embedder.embed(aligned2);

            float similarity = Matcher.cosine(emb1, emb2);

            System.out.println("==================================================");
            System.out.println("               CompareTwo Similarity              ");
            System.out.println("==================================================");
            System.out.println("Image 1: " + path1.getFileName() + " (detection score: " + String.format("%.4f", det1.get().score()) + ")");
            System.out.println("Image 2: " + path2.getFileName() + " (detection score: " + String.format("%.4f", det2.get().score()) + ")");
            System.out.println("Cosine similarity: " + String.format("%.4f", similarity));
            System.out.println("==================================================");
        }
    }
}
