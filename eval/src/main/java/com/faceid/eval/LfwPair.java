package com.faceid.eval;

public class LfwPair {

    public enum Status {
        OK,
        DETECTION_FAILED
    }

    private final int pairId;
    private final int fold;
    private final String image1;
    private final String image2;
    private final int label; // 1 = matched (same person), 0 = mismatched (different)
    private float score = -1.0f;
    private Status status = Status.OK;

    public LfwPair(int pairId, int fold, String image1, String image2, int label) {
        this.pairId = pairId;
        this.fold = fold;
        this.image1 = image1;
        this.image2 = image2;
        this.label = label;
    }

    public int getPairId() {
        return pairId;
    }

    public int getFold() {
        return fold;
    }

    public String getImage1() {
        return image1;
    }

    public String getImage2() {
        return image2;
    }

    public int getLabel() {
        return label;
    }

    public float getScore() {
        return score;
    }

    public void setScore(float score) {
        this.score = score;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    @Override
    public String toString() {
        return String.format("LfwPair[id=%d, fold=%d, %s vs %s, label=%d, score=%.4f, status=%s]",
                pairId, fold, image1, image2, label, score, status);
    }
}
