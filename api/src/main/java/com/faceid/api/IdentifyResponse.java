package com.faceid.api;

import com.faceid.core.PipelineResult;

public record IdentifyResponse(
        String decision,
        String name,
        float score,
        float threshold,
        PipelineResult.NormalizedBox box,
        PipelineResult.StageTiming timing,
        LivenessInfo liveness
) {
    public record LivenessInfo(
            boolean checked
    ) {}
}
