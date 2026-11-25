package com.faceid.api;

import com.faceid.storage.Person;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api")
public class FaceIdController {

    private final PipelineService pipelineService;

    public FaceIdController(PipelineService pipelineService) {
        this.pipelineService = pipelineService;
    }

    @GetMapping("/health")
    public ResponseEntity<HealthResponse> getHealth() {
        return ResponseEntity.ok(pipelineService.getHealth());
    }

    @PostMapping(value = "/identify", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.APPLICATION_OCTET_STREAM_VALUE, "*/*"})
    public ResponseEntity<?> identify(@RequestBody byte[] jpegBytes) {
        if (!pipelineService.isReady()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Service is warming up, please retry shortly"));
        }

        if (jpegBytes == null || jpegBytes.length == 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "Empty image payload"));
        }

        Optional<IdentifyResponse> response = pipelineService.identify(jpegBytes);
        if (response.isEmpty()) {
            // Pipeline lock was busy -> return HTTP 429 immediately, never queue
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Pipeline is currently processing another frame"));
        }

        return ResponseEntity.ok(response.get());
    }

    @PostMapping(value = "/enroll", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> enroll(
            @RequestParam("name") String name,
            @RequestParam("frames") List<MultipartFile> frames
    ) {
        if (!pipelineService.isReady()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Service is warming up, please retry shortly"));
        }

        if (name == null || name.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Name cannot be empty"));
        }

        if (frames == null || frames.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "At least one frame is required for enrollment"));
        }

        List<byte[]> frameBytes = new ArrayList<>();
        for (MultipartFile file : frames) {
            try {
                if (!file.isEmpty()) {
                    frameBytes.add(file.getBytes());
                }
            } catch (IOException e) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("error", "Failed to read uploaded frame: " + e.getMessage()));
            }
        }

        Optional<EnrollResponse> response = pipelineService.enroll(name.trim(), frameBytes);
        if (response.isEmpty()) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Pipeline is busy, please retry"));
        }

        return ResponseEntity.ok(response.get());
    }

    @GetMapping("/people")
    public ResponseEntity<List<Person>> getPeople() {
        return ResponseEntity.ok(pipelineService.getPeople());
    }

    @DeleteMapping("/people/{id}")
    public ResponseEntity<?> deletePerson(@PathVariable("id") long id) {
        boolean deleted = pipelineService.deletePerson(id);
        if (deleted) {
            return ResponseEntity.ok(Map.of("deleted", true, "id", id));
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Person not found", "id", id));
        }
    }

    @PostMapping("/config")
    public ResponseEntity<?> setConfig(@RequestBody ConfigRequest config) {
        if (config.threshold() != null) {
            if (config.threshold() < -1.0f || config.threshold() > 1.0f) {
                return ResponseEntity.badRequest().body(Map.of("error", "Threshold must be between -1.0 and 1.0"));
            }
            pipelineService.setThreshold(config.threshold());
        }
        if (config.livenessThreshold() != null) {
            if (config.livenessThreshold() < 0.0f || config.livenessThreshold() > 1.0f) {
                return ResponseEntity.badRequest().body(Map.of("error", "Liveness threshold must be between 0.0 and 1.0"));
            }
            pipelineService.setLivenessThreshold(config.livenessThreshold());
        }
        return ResponseEntity.ok(Map.of(
                "threshold", pipelineService.getThreshold(),
                "livenessThreshold", pipelineService.getLivenessThreshold()
        ));
    }
}
