package com.faceid.core;

import java.util.List;

/**
 * Storage interface for enrolled templates.
 * Implemented by the storage module to preserve separation of concerns and keep core pure Java.
 */
public interface TemplateStore {

    /**
     * Enrolls a face embedding template for a person.
     *
     * @param personName Name of the person
     * @param embedding 512-dimensional normalized embedding vector
     */
    void enroll(String personName, float[] embedding);

    /**
     * Loads all enrolled templates from storage, decrypted in memory.
     *
     * @return List of all enrolled templates
     */
    List<EnrolledTemplate> loadAllTemplates();
}
