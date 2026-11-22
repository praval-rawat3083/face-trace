package com.faceid.core;

import org.opencv.core.Point;
import org.opencv.core.Rect2d;

import java.util.Arrays;

/**
 * Encapsulates a detected face with bounding box, 5 landmarks, and detection confidence score.
 * Landmarks order from YuNet:
 * 0: right eye
 * 1: left eye
 * 2: nose tip
 * 3: right mouth corner
 * 4: left mouth corner
 */
public record FaceDetection(
        Rect2d box,
        Point[] landmarks,
        float score
) {
    public FaceDetection {
        if (landmarks == null || landmarks.length != 5) {
            throw new IllegalArgumentException("FaceDetection requires exactly 5 landmarks");
        }
    }

    @Override
    public String toString() {
        return String.format("FaceDetection[score=%.4f, box=[x=%.1f, y=%.1f, w=%.1f, h=%.1f], landmarks=%s]",
                score, box.x, box.y, box.width, box.height, Arrays.toString(landmarks));
    }
}
