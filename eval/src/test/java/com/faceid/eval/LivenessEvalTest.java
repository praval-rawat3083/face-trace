package com.faceid.eval;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

public class LivenessEvalTest {

    @Test
    public void testComputeRocAucPerfectSeparation() {
        List<Float> live = List.of(0.9f, 0.95f, 0.99f);
        List<Float> spoof = List.of(0.1f, 0.2f, 0.3f);
        double auc = LivenessEval.computeRocAuc(live, spoof);
        assertEquals(1.0, auc, 1e-6);
    }

    @Test
    public void testComputeRocAucInverted() {
        List<Float> live = List.of(0.1f, 0.2f);
        List<Float> spoof = List.of(0.8f, 0.9f);
        double auc = LivenessEval.computeRocAuc(live, spoof);
        assertEquals(0.0, auc, 1e-6);
    }

    @Test
    public void testComputeRocAucTied() {
        List<Float> live = List.of(0.5f, 0.5f);
        List<Float> spoof = List.of(0.5f, 0.5f);
        double auc = LivenessEval.computeRocAuc(live, spoof);
        assertEquals(0.5, auc, 1e-6);
    }
}
