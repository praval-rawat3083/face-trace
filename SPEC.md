# SPEC: Liveness-Aware Face Identification Pipeline on the JVM

Read this file fully before doing anything. Follow it exactly. If something is not in this file, it is OUT OF SCOPE. Ask before adding it.

## 1. Goal

A small, clean Java system that identifies a person from a face image:

image -> detect face -> align -> liveness check -> embedding -> match against enrolled faces -> accept/reject

It must also include an evaluation harness that produces numbers for a research paper (accuracy, EER, per-stage latency, encryption overhead).

Deadline is 2 days. Simplicity beats features. No clever abstractions.

## 2. Stack (fixed, do not substitute)

- Java 21, Maven (single parent POM, multi-module)
- ONNX Runtime Java API (`com.microsoft.onnxruntime:onnxruntime`) for the embedding and liveness models
- OpenCV Java (`org.openpnp:opencv`) for image I/O, resize, warp, and YuNet face detection (`FaceDetectorYN`)
- Spring Boot 3 for the REST layer only (module `api`)
- H2 (file mode) or SQLite for storage. No PostgreSQL, no Docker.
- JUnit 5 for tests
- AES-256-GCM (`javax.crypto`) for template encryption

## 3. Models (all ONNX, stored in `models/`, downloaded manually by the user)

| Stage | Model | Notes |
|---|---|---|
| Detection | YuNet (OpenCV Zoo, `face_detection_yunet_*.onnx`) | Returns box + 5 landmarks. Fallback only if needed: SCRFD det_500m |
| Embedding | MobileFaceNet / ArcFace, e.g. `w600k_mbf.onnx` from InsightFace buffalo_sc | Input 112x112 aligned RGB, output 512-d |
| Liveness | MiniFASNet (Silent-Face-Anti-Spoofing) exported to ONNX | If no ONNX is available, STOP and report. Do not invent a model. |

Do not download models yourself and do not guess file names. Check that the files exist in `models/`, and print each model's input and output names and shapes at startup.

## 4. Modules

- `core`: pure Java, NO Spring. Classes: `FaceDetector`, `FaceAligner`, `LivenessChecker`, `FaceEmbedder`, `Matcher`, `Pipeline`, `TemplateCrypto`
- `storage`: enrolled users and encrypted embeddings (H2/SQLite)
- `api`: Spring Boot endpoints `POST /enroll`, `POST /identify`, `POST /verify`
- `eval`: command-line harness (main class), writes CSV files to `results/`

`core` must never depend on Spring or on `storage`. This keeps latency measurements clean.

## 5. Algorithms (exact)

- Alignment: estimate a similarity transform from the 5 detected landmarks to the standard ArcFace 112x112 template, then `warpAffine` to 112x112.
- Embedding preprocessing: RGB, `(pixel - 127.5) / 127.5`, NCHW float32. Verify against the model's expected input.
- Embeddings are L2-normalized. Similarity = cosine similarity = dot product of normalized vectors.
- Identification = brute-force 1:N over all enrolled templates in memory. Return best match if score >= threshold, else "unknown".
- Liveness runs BEFORE embedding and matching. If it fails, return "spoof" and do not match.
- Storage: embeddings stored as AES-256-GCM encrypted bytes with a random 12-byte nonce per template. The key comes from an environment variable, never hard-coded.

## 6. Evaluation (needed for the paper)

1. Face verification on LFW using the standard `pairs.txt` (6000 pairs). Report accuracy at the best threshold, EER, and write the ROC points to `results/lfw_roc.csv`.
2. Latency per stage (detect, align, liveness, embed, match): 20 warm-up runs, then 200 timed runs. Report mean, median, p95 in `results/latency.csv`.
3. Encryption overhead: time to encrypt and decrypt one template, and end-to-end identify time with and without encryption.
4. Small spoof test: a folder of live images and a folder of spoof images (printed photo or phone-screen replay of the user's own face). Report the liveness accept/reject counts.

Every number must come from a real run. Never hard-code or invent results. Log the machine (CPU, RAM, OS, Java version) in `results/environment.txt`.

## 7. Out of scope (do NOT build)

Attendance features, fingerprint, multimodal fusion, JS frameworks and build tools are out of scope; a hand-written HTML/CSS/vanilla-JS page is in scope, Docker, user roles, model training, cloud deployment, PostgreSQL/pgvector.

## 8. Working rules for the agent

1. Work on ONE step at a time from `PROMPTS.md`. Stop after each step.
2. Each step must end with something runnable and a printed or tested result.
3. Never rewrite working code to "improve" it. Never refactor unless asked.
4. If a step fails twice, stop and report the exact error. Do not try a third workaround in a loop.
5. No placeholder or fake implementations that return hard-coded values.
6. After each step, update `PROGRESS.md` using its template and make a git commit.
7. Keep classes small and commented where the logic is not obvious (alignment math, preprocessing).
