package com.faceid.api;

public record ConfigRequest(
        Float threshold,
        Float livenessThreshold
) {}
