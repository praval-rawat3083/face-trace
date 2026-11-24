package com.faceid.core;

/**
 * Represents a decrypted face template associated with an enrolled person.
 */
public record EnrolledTemplate(
        long id,
        String personName,
        float[] embedding
) {}
