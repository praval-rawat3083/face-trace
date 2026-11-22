package com.faceid.core;

import nu.pattern.OpenCV;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Aligns a detected face to standard ArcFace 112x112 coordinates using similarity transform
 * (Calib3d.estimateAffinePartial2D) followed by warpAffine.
 */
public class FaceAligner {

    static {
        try {
            OpenCV.loadLocally();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Standard ArcFace 112x112 template landmark points:
     * 1. Right eye: (38.2946, 51.6963)
     * 2. Left eye: (73.5318, 51.5014)
     * 3. Nose tip: (56.0252, 71.7366)
     * 4. Right mouth corner: (41.5493, 92.3655)
     * 5. Left mouth corner: (70.7299, 92.2041)
     */
    public static final Point[] ARCFACE_112_TEMPLATE = {
            new Point(38.2946, 51.6963),
            new Point(73.5318, 51.5014),
            new Point(56.0252, 71.7366),
            new Point(41.5493, 92.3655),
            new Point(70.7299, 92.2041)
    };

    public static final Size ALIGNED_SIZE = new Size(112, 112);

    /**
     * Aligns a detected face to 112x112 using the detection's landmarks.
     */
    public Mat align(Mat image, FaceDetection detection) {
        if (detection == null) {
            throw new IllegalArgumentException("FaceDetection cannot be null");
        }
        return align(image, detection.landmarks());
    }

    /**
     * Aligns the face in image to 112x112 using 5 landmarks.
     * Enforces that landmark 0 has a smaller x coordinate than landmark 1 (viewer left to right).
     *
     * @param image Original input image
     * @param landmarks 5 detected landmarks (right eye, left eye, nose, right mouth, left mouth)
     * @return 112x112 aligned face Mat
     */
    public Mat align(Mat image, Point[] landmarks) {
        if (image == null || image.empty()) {
            throw new IllegalArgumentException("Input image cannot be null or empty");
        }
        if (landmarks == null || landmarks.length != 5) {
            throw new IllegalArgumentException("Alignment requires exactly 5 landmarks");
        }

        // Copy landmarks to ensure correct anatomical ordering
        Point[] ordered = new Point[5];
        for (int i = 0; i < 5; i++) {
            ordered[i] = new Point(landmarks[i].x, landmarks[i].y);
        }

        // The first landmark (subject right eye, viewer left) must have a smaller x than the second (left eye)
        if (ordered[0].x > ordered[1].x) {
            Point tmpEye = ordered[0];
            ordered[0] = ordered[1];
            ordered[1] = tmpEye;

            Point tmpMouth = ordered[3];
            ordered[3] = ordered[4];
            ordered[4] = tmpMouth;
        }

        MatOfPoint2f srcPoints = new MatOfPoint2f(ordered);
        MatOfPoint2f dstPoints = new MatOfPoint2f(ARCFACE_112_TEMPLATE);

        // Estimate similarity transform (rotation, translation, uniform scale)
        Mat affineMatrix = Calib3d.estimateAffinePartial2D(srcPoints, dstPoints);
        if (affineMatrix.empty() || affineMatrix.rows() != 2 || affineMatrix.cols() != 3) {
            throw new IllegalStateException("Failed to estimate affine transform from landmarks to ArcFace template");
        }

        Mat aligned = new Mat();
        Imgproc.warpAffine(image, aligned, affineMatrix, ALIGNED_SIZE);
        return aligned;
    }
}
