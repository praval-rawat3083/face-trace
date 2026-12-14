package com.faceid.api;

/**
 * Enrolled person summary returned by GET /api/people.
 */
public record PersonSummary(
        long id,
        String name,
        int templateCount
) {}
