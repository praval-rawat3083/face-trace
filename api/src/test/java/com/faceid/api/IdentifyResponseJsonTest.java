package com.faceid.api;

import com.faceid.core.PipelineResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class IdentifyResponseJsonTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void testLivenessCheckedFalseOmitsNulls() throws Exception {
        IdentifyResponse resp = new IdentifyResponse(
                "UNKNOWN",
                null,
                0.1f,
                0.15f,
                null,
                new PipelineResult.StageTiming(5.0, 1.0, 2.0, 15.0, 0.5, 23.5),
                new IdentifyResponse.LivenessInfo(false)
        );

        String json = mapper.writeValueAsString(resp);
        assertTrue(json.contains("\"liveness\":{\"checked\":false}"));
        assertFalse(json.contains("\"pReal\""));
        assertFalse(json.contains("\"passed\""));
        assertTrue(json.contains("\"livenessMs\":2.0"));
    }

    @Test
    public void testLivenessCheckedTrueIncludesAllFields() throws Exception {
        IdentifyResponse resp = new IdentifyResponse(
                "MATCH",
                "Alice",
                0.85f,
                0.15f,
                new PipelineResult.NormalizedBox(0.1, 0.2, 0.3, 0.4),
                new PipelineResult.StageTiming(5.0, 1.0, 2.5, 15.0, 0.5, 24.0),
                new IdentifyResponse.LivenessInfo(true, 0.985f, 0.5f, true)
        );

        String json = mapper.writeValueAsString(resp);
        assertTrue(json.contains("\"checked\":true"));
        assertTrue(json.contains("\"pReal\":0.985"));
        assertTrue(json.contains("\"threshold\":0.5"));
        assertTrue(json.contains("\"passed\":true"));
        assertTrue(json.contains("\"decision\":\"MATCH\""));
        assertTrue(json.contains("\"name\":\"Alice\""));
    }

    @Test
    public void testSpoofDecisionHasNullName() throws Exception {
        IdentifyResponse resp = new IdentifyResponse(
                "SPOOF",
                null,
                -1.0f,
                0.15f,
                new PipelineResult.NormalizedBox(0.1, 0.2, 0.3, 0.4),
                new PipelineResult.StageTiming(5.0, 1.0, 3.0, 0.0, 0.0, 9.0),
                new IdentifyResponse.LivenessInfo(true, 0.312f, 0.5f, false)
        );

        String json = mapper.writeValueAsString(resp);
        assertTrue(json.contains("\"decision\":\"SPOOF\""));
        assertTrue(json.contains("\"name\":null"));
        assertTrue(json.contains("\"passed\":false"));
    }
}
