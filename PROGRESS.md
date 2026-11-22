# PROGRESS LOG

The agent must append one entry per completed step using the template below, then commit. Never delete old entries.

## Entry template

### Step N: <title> (date/time)
- **Status:** done / partly done / blocked
- **What was built:** 2-4 lines in plain language
- **Files created or changed:** list with one line per file saying what it does
- **How to run it:** exact command
- **Result observed:** exact output or test result (copy real output, do not summarize)
- **Known issues / shortcuts taken:**
- **Decisions made that affect the paper:** e.g. thresholds, preprocessing, model versions
- **Next step:**

---

## Paper data (fill only with real measured numbers)

| Item | Value | Source file |
|---|---|---|
| Models and versions | Detection: YuNet (face_detection_yunet_2023mar.onnx)<br>Embedding: MobileFaceNet (w600k_mbf.onnx, 512-d)<br>Liveness: Silent-Face-Anti-Spoofing (best_model.onnx, 128x128) | models/ |
| LFW accuracy | | results/lfw_roc.csv |
| LFW EER | | results/lfw_roc.csv |
| Latency detect (ms, mean/median/p95) | | results/latency.csv |
| Latency align | | |
| Latency liveness | | |
| Latency embed | | |
| Latency match | | |
| Encrypt + decrypt time | | |
| Spoof test: live accepted / spoof rejected | | |
| Machine (CPU, RAM, OS, Java) | | results/environment.txt |

---

## Log

### Step 1: Maven multi-module skeleton setup (2026-11-22 19:35)
- **Status:** done
- **What was built:** Created the parent Maven POM and four module POMs (`core`, `storage`, `api`, `eval`) adhering to the specifications in SPEC.md. Configured Java 21 compilation (`maven.compiler.release` set to 21) on JDK 22 runtime and added required dependencies and test frameworks without writing any application code. Added `.gitignore` to exclude `target/`, `models/`, `data/`, `results/`, and IDE files.
- **Files created or changed:**
  - `.gitignore`: Ignores build outputs (`target/`), models (`models/`), data (`data/`), benchmark results (`results/`), and IDE configuration files.
  - `pom.xml`: Root multi-module parent POM managing modules, dependencies (ONNX Runtime, OpenCV, Spring Boot BOM, H2, JUnit 5), and compiler release 21.
  - `core/pom.xml`: Core pipeline module POM configured with ONNX Runtime, OpenCV, and JUnit 5 (pure Java, no Spring, no storage).
  - `storage/pom.xml`: Storage module POM configured with `core` dependency, H2 database, and JUnit 5.
  - `api/pom.xml`: REST API module POM configured with `core`, `storage`, Spring Boot starter web, and Spring Boot test.
  - `eval/pom.xml`: CLI evaluation module POM configured with `core`, `storage`, and JUnit 5.
  - `PROGRESS.md`: Recorded completion of Step 1.
- **How to run it:** `mvn -q compile`
- **Result observed:**
```
[INFO] Reactor Summary for face-identification-system 1.0.0-SNAPSHOT:
[INFO] 
[INFO] face-identification-system ......................... SUCCESS [  0.006 s]
[INFO] core ............................................... SUCCESS [  2.235 s]
[INFO] storage ............................................ SUCCESS [  0.213 s]
[INFO] api ................................................ SUCCESS [  0.393 s]
[INFO] eval ............................................... SUCCESS [  0.031 s]
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
```
- **Known issues / shortcuts taken:** None. No application code written yet.
- **Decisions made that affect the paper:** Selected ONNX Runtime 1.17.1, OpenCV 4.9.0-0, Spring Boot 3.2.5, H2 2.2.224, and JUnit 5.10.2 targeting Java 21 release on JDK 22.
- **Next step:** Implement `core` module components according to SPEC.md.


### Step 2: Prompt 1 - ModelCheck diagnostic tool (2026-11-22 19:46)
- **Status:** done
- **What was built:** Implemented the `ModelCheck` main class in module `core`. It initializes OpenCV via `nu.pattern.OpenCV.loadLocally()`, resolves the target models directory (with default fallback to `models/`), lists all `.onnx` files, loads YuNet through `FaceDetectorYN`, and loads the face embedding and liveness models through ONNX Runtime, displaying input/output tensor names and shapes. If model files are absent, it reports which ones are missing and safely continues without crashing.
- **Files created or changed:**
  - `core/src/main/java/com/faceid/core/ModelCheck.java`: Diagnostic tool verifying OpenCV native loading, model discovery, FaceDetectorYN initialization, and ONNX Runtime tensor inspection.
  - `pom.xml`: Added `exec-maven-plugin` configuration to pluginManagement.
  - `core/pom.xml`: Added `exec-maven-plugin` configuration targeting `com.faceid.core.ModelCheck`.
  - `PROGRESS.md`: Recorded completion of Step 2.
- **How to run it:** `mvn -q exec:java -pl core`
- **Result observed:**
```
==================================================
               ModelCheck Diagnostic              
==================================================
[OpenCV] Native library loaded successfully via OpenCV.loadLocally().

[Models Directory]
  Path: C:\Users\prati\Desktop\facial-identification-system\models

[ONNX Files Found in Directory (0)]:
  (None found)

--------------------------------------------------
1. Face Detection Model: YuNet
--------------------------------------------------
Status: MISSING
Details: YuNet model file was not found in the models directory.

--------------------------------------------------
2. Face Embedding Model
--------------------------------------------------
Status: MISSING
Details: Face Embedding Model file was not found in the models directory.

--------------------------------------------------
3. Liveness / Anti-Spoofing Model
--------------------------------------------------
Status: MISSING
Details: Liveness Model file was not found in the models directory.

==================================================
               ModelCheck Finished                
==================================================
```
- **Known issues / shortcuts taken:** No models downloaded or fabricated, per SPEC instructions.
- **Decisions made that affect the paper:** Default FaceDetectorYN parameter configuration initialized with input size 320x320, score threshold 0.6, NMS threshold 0.3, and topK 5000.
- **Next step:** Provide model ONNX files into `models/` directory or proceed with Prompt 2.

### Step 3: Download model weights and verify with ModelCheck (2026-11-22 20:02)
- **Status:** done
- **What was built:** Acquired the required ONNX model weights from the specified authoritative sources: YuNet from OpenCV Zoo on Hugging Face, MobileFaceNet `w600k_mbf.onnx` from InsightFace buffalo_sc, and anti-spoofing model `best_model.onnx` from suriAI/face-antispoof-onnx release v1.0.0. Saved in `models/` with original names (excluded from git). Verified native loading and tensor shapes via `ModelCheck`.
- **Files created or changed:**
  - `models/face_detection_yunet_2023mar.onnx`: 232,589 bytes (OpenCV Zoo YuNet face detection)
  - `models/w600k_mbf.onnx`: 13,616,099 bytes (InsightFace buffalo_sc MobileFaceNet 512-d face embedding)
  - `models/best_model.onnx`: 1,912,594 bytes (suriAI face anti-spoofing / liveness)
  - `core/src/main/java/com/faceid/core/ModelCheck.java`: Added `best_model` keyword to liveness model finder.
  - `PROGRESS.md`: Recorded model details and execution output.
- **How to run it:** `mvn -q exec:java -pl core`
- **Result observed:**
```
==================================================
               ModelCheck Diagnostic              
==================================================
[OpenCV] Native library loaded successfully via OpenCV.loadLocally().

[Models Directory]
  Path: C:\Users\prati\Desktop\facial-identification-system\models

[ONNX Files Found in Directory (3)]:
  - best_model.onnx
  - face_detection_yunet_2023mar.onnx
  - w600k_mbf.onnx

--------------------------------------------------
1. Face Detection Model: YuNet
--------------------------------------------------
Model file: C:\Users\prati\Desktop\facial-identification-system\models\face_detection_yunet_2023mar.onnx
Status: CONFIRMED - YuNet model loaded successfully through OpenCV FaceDetectorYN.
Configuration:
  - Input size: 320x320
  - Score threshold: 0.6
  - NMS threshold: 0.3
  - Top K: 5000

--------------------------------------------------
2. Face Embedding Model
--------------------------------------------------
Model file: C:\Users\prati\Desktop\facial-identification-system\models\w600k_mbf.onnx
Status: CONFIRMED - Face Embedding Model loaded successfully with ONNX Runtime.
Inputs (1):
  - Name: "input.1", Type: FLOAT, Shape: [-1, 3, 112, 112]
Outputs (1):
  - Name: "516", Type: FLOAT, Shape: [1, 512]

--------------------------------------------------
3. Liveness / Anti-Spoofing Model
--------------------------------------------------
Model file: C:\Users\prati\Desktop\facial-identification-system\models\best_model.onnx
Status: CONFIRMED - Liveness Model loaded successfully with ONNX Runtime.
Inputs (1):
  - Name: "input", Type: FLOAT, Shape: [-1, 3, 128, 128]
Outputs (1):
  - Name: "output", Type: FLOAT, Shape: [-1, 2]

==================================================
               ModelCheck Finished                
==================================================
```
- **Known issues / shortcuts taken:** Models are stored locally in `models/` and not committed to git per user request and .gitignore.
- **Decisions made that affect the paper:** Verified input tensors: YuNet requires 320x320 dynamic size; MobileFaceNet expects `[-1, 3, 112, 112]` returning 512-d embedding `[1, 512]`; Liveness model expects `[-1, 3, 128, 128]` returning 2-class logits `[-1, 2]`.
- **Next step:** Implement `FaceDetector`, `FaceAligner`, `LivenessChecker`, `FaceEmbedder`, `Matcher`, and `Pipeline` in `core`.
