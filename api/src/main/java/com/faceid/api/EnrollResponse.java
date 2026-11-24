package com.faceid.api;

public record EnrollResponse(
        String personName,
        int enrolledCount,
        int skippedCount,
        String message
) {}
