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
import java.util.Optional;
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
     * Executes enrollment of multiple frames for a person with non-blocking concurrency control.
     * Returns Optional.empty() immediately if pipeline is busy (HTTP 429).
     */
    public Optional<EnrollResponse> enroll(String name, List<byte[]> frames) {
        if (!isReady()) {
            throw new IllegalStateException("Pipeline is warming up");
        }

        if (!pipelineLock.tryLock()) {
            return Optional.empty();
        }

        try {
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
                    PipelineResult res = pipeline.enroll(name, img);
                    if (res.decision() == PipelineResult.Decision.NO_FACE) {
                        skippedCount++;
                    } else {
                        enrolledCount++;
                    }
                } finally {
                    img.release();
                }
            }

            String msg = String.format("Enrolled %d frame(s) for '%s' (skipped %d frames)", enrolledCount, name, skippedCount);
            return Optional.of(new EnrollResponse(name, enrolledCount, skippedCount, msg));
        } finally {
            pipelineLock.unlock();
        }
    }

    public List<Person> getPeople() {
        return store.listPeople();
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
