package com.faceid.api;

import com.faceid.core.PipelineResult;
import com.fasterxml.jackson.annotation.JsonInclude;

public record IdentifyResponse(
        String decision,
        String name,
        float score,
        float threshold,
        PipelineResult.NormalizedBox box,
        PipelineResult.StageTiming timing,
        LivenessInfo liveness
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LivenessInfo(
            boolean checked,
            Float pReal,
            Float threshold,
            Boolean passed
    ) {
        public LivenessInfo(boolean checked) {
            this(checked, null, null, null);
        }
    }
}
