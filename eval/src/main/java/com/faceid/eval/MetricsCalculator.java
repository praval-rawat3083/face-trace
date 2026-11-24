package com.faceid.eval;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MetricsCalculator {

    public record CvResult(
            double meanAccuracy,
            double stdAccuracy,
            double[] foldAccuracies,
            double[] foldThresholds
    ) {}

    public record EerResult(
            double eer,
            double thresholdAtEer,
            double farAtEer,
            double frrAtEer
    ) {}

    public record RocPoint(
            double threshold,
            double far,
            double frr
    ) {}

    public static double computeAccuracy(List<LfwPair> pairs, double threshold) {
        if (pairs == null || pairs.isEmpty()) {
            return 0.0;
        }
        int correct = 0;
        for (LfwPair p : pairs) {
            boolean predictedSame = p.getScore() >= threshold;
            boolean actualSame = p.getLabel() == 1;
            if (predictedSame == actualSame) {
                correct++;
            }
        }
        return (double) correct / pairs.size();
    }

    public static double findBestThreshold(List<LfwPair> pairs) {
        if (pairs == null || pairs.isEmpty()) {
            return 0.0;
        }

        double bestAcc = -1.0;
        double bestThreshold = 0.0;

        // Search thresholds from -1.0 to 1.0 in steps of 0.002
        for (double t = -1.0; t <= 1.0; t += 0.002) {
            double acc = computeAccuracy(pairs, t);
            if (acc > bestAcc) {
                bestAcc = acc;
                bestThreshold = t;
            }
        }

        return bestThreshold;
    }

    public static CvResult crossValidate(List<LfwPair> pairs, int numFolds) {
        double[] foldAccs = new double[numFolds];
        double[] foldThresholds = new double[numFolds];

        for (int f = 1; f <= numFolds; f++) {
            List<LfwPair> train = new ArrayList<>();
            List<LfwPair> test = new ArrayList<>();

            for (LfwPair p : pairs) {
                if (p.getFold() == f) {
                    test.add(p);
                } else {
                    train.add(p);
                }
            }

            double optThresh = findBestThreshold(train);
            double acc = computeAccuracy(test, optThresh);

            foldThresholds[f - 1] = optThresh;
            foldAccs[f - 1] = acc;
        }

        double sum = 0.0;
        for (double a : foldAccs) {
            sum += a;
        }
        double mean = sum / numFolds;

        double sumSqDiff = 0.0;
        for (double a : foldAccs) {
            sumSqDiff += (a - mean) * (a - mean);
        }
        double std = numFolds > 1 ? Math.sqrt(sumSqDiff / (numFolds - 1)) : 0.0;

        return new CvResult(mean, std, foldAccs, foldThresholds);
    }

    public static EerResult computeEer(List<LfwPair> pairs) {
        List<Float> posScores = new ArrayList<>();
        List<Float> negScores = new ArrayList<>();

        for (LfwPair p : pairs) {
            if (p.getLabel() == 1) {
                posScores.add(p.getScore());
            } else {
                negScores.add(p.getScore());
            }
        }

        if (posScores.isEmpty() || negScores.isEmpty()) {
            return new EerResult(0.0, 0.0, 0.0, 0.0);
        }

        double minDiff = Double.MAX_VALUE;
        double bestEer = 1.0;
        double bestThreshold = 0.0;
        double bestFar = 0.0;
        double bestFrr = 0.0;

        for (double t = -1.0; t <= 1.0; t += 0.001) {
            int fp = 0;
            for (float s : negScores) {
                if (s >= t) fp++;
            }
            int fn = 0;
            for (float s : posScores) {
                if (s < t) fn++;
            }

            double far = (double) fp / negScores.size();
            double frr = (double) fn / posScores.size();
            double diff = Math.abs(far - frr);

            if (diff < minDiff) {
                minDiff = diff;
                bestThreshold = t;
                bestFar = far;
                bestFrr = frr;
                bestEer = (far + frr) / 2.0;
            }
        }

        return new EerResult(bestEer, bestThreshold, bestFar, bestFrr);
    }

    public static List<RocPoint> computeRocCurve(List<LfwPair> pairs, double minT, double maxT, double step) {
        List<Float> posScores = new ArrayList<>();
        List<Float> negScores = new ArrayList<>();

        for (LfwPair p : pairs) {
            if (p.getLabel() == 1) {
                posScores.add(p.getScore());
            } else {
                negScores.add(p.getScore());
            }
        }

        List<RocPoint> points = new ArrayList<>();
        int nPos = posScores.size();
        int nNeg = negScores.size();

        if (nPos == 0 || nNeg == 0) {
            return points;
        }

        for (double t = minT; t <= maxT + 1e-6; t += step) {
            int fp = 0;
            for (float s : negScores) {
                if (s >= t) fp++;
            }
            int fn = 0;
            for (float s : posScores) {
                if (s < t) fn++;
            }

            double far = (double) fp / nNeg;
            double frr = (double) fn / nPos;
            points.add(new RocPoint(t, far, frr));
        }

        return points;
    }
}
