package com.faceid.api;

import com.faceid.core.Pipeline;
import com.faceid.core.PipelineResult;
import com.faceid.storage.FaceStore;
import com.faceid.storage.Person;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import nu.pattern.OpenCV;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class PipelineService {

    private static final Logger log = LoggerFactory.getLogger(PipelineService.class);

    private final ReentrantLock pipelineLock = new ReentrantLock();
    private FaceStore store;
    private Pipeline pipeline;
    private volatile boolean modelsLoaded = false;
    private volatile boolean warmedUp = false;

    @PostConstruct
    public void init() {
        log.info("Initializing Face Identification Pipeline Service...");
        OpenCV.loadLocally();

        // 1. Configure single embedder thread
        System.setProperty("faceid.embedder.threads", "1");

        // 2. Initialize database store and pipeline
        this.store = new FaceStore();
        this.pipeline = new Pipeline(store, Pipeline.DEFAULT_THRESHOLD);
        this.modelsLoaded = true;

        // 3. Warm each stage separately with synthetic inputs, 10 iterations each:
        // detector, aligner with 5 fixed landmarks, embedder on 112x112, matcher on small gallery
        log.info("Warming each pipeline stage separately with synthetic inputs (10 iterations each)...");
        pipeline.warmUp(10);

        this.warmedUp = true;
        log.info("All pipeline stages warmed up successfully. Pipeline ready. Initial threshold: {}, Enrolled people: {}",
                pipeline.getThreshold(), store.getPeopleCount());
    }

    public boolean isReady() {
        return modelsLoaded && warmedUp;
    }

    public HealthResponse getHealth() {
        int peopleCount = (store != null) ? store.getPeopleCount() : 0;
        float currentThreshold = (pipeline != null) ? pipeline.getThreshold() : Pipeline.DEFAULT_THRESHOLD;
        float currentLivenessThreshold = getLivenessThreshold();
        String status = isReady() ? "UP" : "WARMING_UP";
        return new HealthResponse(status, modelsLoaded, warmedUp, peopleCount, currentThreshold, currentLivenessThreshold);
    }

    public float getThreshold() {
        return pipeline.getThreshold();
    }

    public synchronized void setThreshold(float threshold) {
        if (pipeline != null) {
            pipeline.setThreshold(threshold);
            log.info("Updated identification threshold to: {}", threshold);
        }
    }

    public float getLivenessThreshold() {
        if (pipeline != null && pipeline.getLivenessChecker() != null) {
            return pipeline.getLivenessChecker().getDefaultThreshold();
        }
        return Float.parseFloat(System.getProperty("faceid.liveness.threshold", "0.5"));
    }

    public synchronized void setLivenessThreshold(float threshold) {
        System.setProperty("faceid.liveness.threshold", String.valueOf(threshold));
        if (pipeline != null && pipeline.getLivenessChecker() != null) {
            pipeline.getLivenessChecker().setDefaultThreshold(threshold);
            log.info("Updated liveness threshold to: {}", threshold);
        }
    }

    /**
     * Executes face identification with non-blocking concurrency control.
     * Returns Optional.empty() immediately if pipeline is busy (HTTP 429).
     */
    public Optional<IdentifyResponse> identify(byte[] jpegBytes) {
        if (!isReady()) {
            throw new IllegalStateException("Pipeline is warming up");
        }

        if (!pipelineLock.tryLock()) {
            // Busy -> return empty to immediately trigger HTTP 429 (never queue)
            return Optional.empty();
        }

        try {
            MatOfByte matOfByte = new MatOfByte(jpegBytes);
            Mat img = Imgcodecs.imdecode(matOfByte, Imgcodecs.IMREAD_COLOR);
            matOfByte.release();

            if (img.empty()) {
                throw new IllegalArgumentException("Invalid or unreadable image bytes");
            }

            try {
                PipelineResult res = pipeline.identify(img);
                boolean livenessEnabled = Boolean.parseBoolean(System.getProperty("faceid.liveness.enabled", "true"));
                IdentifyResponse.LivenessInfo livenessInfo;
                if (!livenessEnabled) {
                    livenessInfo = new IdentifyResponse.LivenessInfo(false);
                } else {
                    float pReal = res.livenessScore();
                    float livenessThresh = getLivenessThreshold();
                    boolean passed = res.decision() != PipelineResult.Decision.SPOOF;
                    livenessInfo = new IdentifyResponse.LivenessInfo(true, pReal, livenessThresh, passed);
                }

                IdentifyResponse response = new IdentifyResponse(
                        res.decision().name(),
                        res.decision() == PipelineResult.Decision.MATCH ? res.bestName() : null,
                        res.bestScore(),
                        res.threshold(),
                        res.box(),
                        res.timing(),
                        livenessInfo
                );
                return Optional.of(response);
            } finally {
                img.release();
            }
        } finally {
            pipelineLock.unlock();
        }
    }

    /**
     * Executes enrollment of multiple frames for a person, waiting briefly for any active frame to finish.
     * Returns Optional.empty() if the lock cannot be acquired within 2 seconds (HTTP 429).
     */
    public Optional<EnrollResponse> enroll(String name, List<byte[]> frames) {
        if (!isReady()) {
            throw new IllegalStateException("Pipeline is warming up");
        }

        if (!acquirePipelineLockForWrite()) {
            return Optional.empty();
        }

        try {
            int[] counts = enrollFramesInternal(name, frames);
            String msg = String.format("Enrolled %d frame(s) for '%s' (skipped %d frames)", counts[0], name, counts[1]);
            return Optional.of(new EnrollResponse(name, counts[0], counts[1], msg));
        } finally {
            pipelineLock.unlock();
        }
    }

    /**
     * Adds or replaces enrolled templates for an existing person by ID.
     * When replace is true, previous templates are removed only if at least one new frame succeeds.
     */
    public Optional<EnrollResponse> updatePersonFrames(long personId, List<byte[]> frames, boolean replace) {
        if (!isReady()) {
            throw new IllegalStateException("Pipeline is warming up");
        }

        Person person = store.findPersonById(personId).orElse(null);
        if (person == null) {
            throw new IllegalArgumentException("Person not found: " + personId);
        }

        if (!acquirePipelineLockForWrite()) {
            return Optional.empty();
        }

        try {
            long cutoffTemplateId = replace ? store.getMaxTemplateId(personId) : 0L;
            int[] counts = enrollFramesInternal(person.name(), frames);
            int enrolledCount = counts[0];
            int skippedCount = counts[1];

            int removedOld = 0;
            if (replace && enrolledCount > 0 && cutoffTemplateId > 0) {
                removedOld = store.deleteTemplatesUpTo(personId, cutoffTemplateId);
            }

            String msg;
            if (replace) {
                msg = enrolledCount > 0
                        ? String.format("Updated '%s' with %d new frame(s), replaced %d previous template(s) (skipped %d)",
                        person.name(), enrolledCount, removedOld, skippedCount)
                        : String.format("No valid live face found in %d frame(s); kept existing templates for '%s'",
                        skippedCount, person.name());
            } else {
                msg = String.format("Added %d frame(s) for '%s' (skipped %d frames)", enrolledCount, person.name(), skippedCount);
            }
            return Optional.of(new EnrollResponse(person.name(), enrolledCount, skippedCount, msg));
        } finally {
            pipelineLock.unlock();
        }
    }

    private boolean acquirePipelineLockForWrite() {
        try {
            return pipelineLock.tryLock(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private int[] enrollFramesInternal(String personName, List<byte[]> frames) {
        int enrolledCount = 0;
        int skippedCount = 0;

        for (byte[] frameBytes : frames) {
            MatOfByte matOfByte = new MatOfByte(frameBytes);
            Mat img = Imgcodecs.imdecode(matOfByte, Imgcodecs.IMREAD_COLOR);
            matOfByte.release();

            if (img.empty()) {
                skippedCount++;
                continue;
            }

            try {
                PipelineResult res = pipeline.enroll(personName, img);
                if (res.decision() == PipelineResult.Decision.MATCH) {
                    enrolledCount++;
                } else {
                    skippedCount++;
                }
            } finally {
                img.release();
            }
        }
        return new int[]{enrolledCount, skippedCount};
    }

    public List<PersonSummary> getPeople() {
        List<Person> people = store.listPeople();
        Map<Long, Integer> counts = store.getTemplateCountsByPerson();
        return people.stream()
                .map(p -> new PersonSummary(p.id(), p.name(), counts.getOrDefault(p.id(), 0)))
                .toList();
    }

    public boolean renamePerson(long id, String newName) {
        return store.renamePerson(id, newName);
    }

    public boolean deletePerson(long id) {
        return store.deletePerson(id);
    }

    @PreDestroy
    public void cleanup() {
        log.info("Closing Face Identification Pipeline resources...");
        if (pipeline != null) {
            pipeline.close();
        }
        if (store != null) {
            store.close();
        }
    }
}
