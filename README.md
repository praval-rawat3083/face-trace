# Facial Identification & Verification System

A real-time, privacy-focused face identification and verification system built with Java 21, OpenCV, ONNX Runtime, and Spring Boot. The system performs face detection, 5-point landmark alignment, 512-dimensional facial feature embedding extraction, template encryption with AES-256-GCM, fast 1:N cosine similarity matching, and anti-spoofing liveness verification.

The application includes a self-contained, responsive, dark-themed live web interface (HTML5/CSS3/Vanilla JS) that runs completely offline with no external CDN or framework dependencies.

---

## 1. Requirements

- **Java Development Kit (JDK):** Version 21 or newer (tested on Oracle JDK 22).
- **Apache Maven:** Version 3.8+ or 3.9+ (or Maven 3.10).
- **Webcam / Camera:** For live identification and real-time enrollment in the browser.
- **Operating System:** Windows, Linux, or macOS with 64-bit architecture.

---

## 2. Models Setup (`models/`)

Place the following three pre-trained ONNX models directly into the `models/` directory:

| Model Filename | Purpose | Input / Specs | Source / Origin |
|---|---|---|---|
| `face_detection_yunet_2023mar.onnx` | Face detection & 5-point landmarks | Dynamic / $320 \times 320$, BGR | [OpenCV Zoo YuNet](https://github.com/opencv/opencv_zoo/tree/master/models/face_detection_yunet) |
| `w600k_mbf.onnx` | 512-d face feature embedding | $112 \times 112$, BGR, MobileFaceNet | [InsightFace `buffalo_sc`](https://github.com/deepinsight/insightface/tree/master/python-package) |
| `best_model.onnx` | Anti-spoofing / liveness check | $128 \times 128$, RGB, MiniFAS variant | [`face-antispoof-onnx` repo](https://github.com/facenox/face-antispoof-onnx) (also `suriAI/face-antispoof-onnx`) |

> [!IMPORTANT]
> **Non-Commercial License Notice:** The InsightFace models (`w600k_mbf.onnx`) are released under non-commercial licenses and are intended strictly for academic and non-commercial research use only.

---

## 3. Data Layout (`data/`)

The system expects data structured as follows:

```
data/
├── enroll/                    # Images for enrolling people
│   ├── <PersonName1>/         # 2-3 photos per person (e.g. 1.jpg, 2.jpg)
│   └── <PersonName2>/
├── test/                      # Test photos for verification
│   ├── <person>_test.jpg      # Known enrolled people
│   └── <unenrolled>_test.jpg  # Unenrolled subjects (unknowns)
├── lfw/                       # Labeled Faces in the Wild dataset (for benchmark)
│   ├── pairs.txt              # Standard LFW pairs evaluation file
│   └── lfw/                   # LFW subject folders with face images
│       └── <Subject_Name>/
│           └── <Subject_Name>_0001.jpg
├── liveness/                  # Liveness evaluation dataset
│   ├── live/                  # Bona fide face images
│   └── spoof/                 # Presentation attack / replay images
└── faceid.mv.db               # Embedded H2 database storing encrypted templates (git-ignored)
```

---

## 4. Encryption Key Setup (`TEMPLATE_KEY`)

Face embeddings are never stored in plaintext. They are encrypted using AES-256-GCM with a unique 12-byte random nonce per record. A 256-bit (32-byte) base64 key must be provided via the `TEMPLATE_KEY` environment variable.

### Generate and Save Key in PowerShell:
```powershell
# 1. Generate a random 32-byte base64 key:
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)

# 2. Persist the key to your User environment:
setx TEMPLATE_KEY "<paste-the-generated-key-here>"

# 3. Reload into current session (or reopen your terminal):
$env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')
```

> [!WARNING]
> Never hardcode, commit, or share your `TEMPLATE_KEY`. If `TEMPLATE_KEY` is missing or not a valid 32-byte Base64 string, the application will refuse to start.

---

## 5. Building the Project

Compile the multi-module Maven reactor:

```powershell
$env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')
mvn clean package -DskipTests
```

This compiles all modules (`core`, `storage`, `api`, `eval`) and packages the standalone executable Spring Boot jar at `api/target/api-1.0.0-SNAPSHOT.jar`.

---

## 6. Running the Server & Web Interface

### Using the startup script:
```powershell
.\scripts\start-server.ps1
```

### Or using the Java command directly:
```powershell
$env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')
java -jar api/target/api-1.0.0-SNAPSHOT.jar
```

### Accessing the Web Application:
Open your browser and navigate to:
**[http://localhost:8080](http://localhost:8080)** (or **http://127.0.0.1:8080**)

### Key Web UI Features:
- **Live Identification:** Real-time video processing downscaled to 480px, single request in flight, with non-blocking HTTP 429 backpressure.
- **Liveness Badge:** Visual indicator showing `Live <score>` (green), `Spoof suspected` (red), or `not checked` (grey). Requires 3 consecutive live detections before confirming identity.
- **Latency Strip:** Live millisecond breakdown across detection, alignment, liveness, embedding, matching, and total round-trip time.
- **Runtime Threshold Sliders:** Fine-tune matching threshold ($0.10$–$0.80$) and liveness threshold ($0.300$–$0.999$) via `POST /api/config`.
- **Enrollment & Management:** Enroll faces using webcam snapshots or file uploads; view and delete enrolled individuals.

---

## 7. Running Evaluation Benchmarks

All benchmark suites reside in the `eval` module and output reproducible summaries to `results/`:

### A. LFW Verification Benchmark (`LfwEval`)
Evaluates 10-fold cross-validated accuracy, ROC, and Equal Error Rate (EER) on the LFW dataset:
```powershell
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LfwEval"
```
- **Output files:** [`results/lfw_summary.txt`](file:///c:/Users/prati/Desktop/facial-identification-system/results/lfw_summary.txt), [`results/lfw_pairs_evaluated.csv`](file:///c:/Users/prati/Desktop/facial-identification-system/results/lfw_pairs_evaluated.csv)

### B. Latency Benchmark (`LatencyEval`)
Benchmarks per-stage latency (detect, align, embed, total) over 200 LFW images under default and single-thread ONNX settings, plus synthetic 1:N matching ($N = 100$ to $100,000$):
```powershell
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LatencyEval"
```
- **Output files:** [`results/latency.csv`](file:///c:/Users/prati/Desktop/facial-identification-system/results/latency.csv), [`results/environment.txt`](file:///c:/Users/prati/Desktop/facial-identification-system/results/environment.txt)

### C. Liveness & Anti-Spoofing Benchmark (`LivenessEval`)
Evaluates bona fide (live) vs presentation attack (spoof) images, calculates threshold-free ROC AUC, and runs an extended threshold sweep ($0.30$ to $0.999$):
```powershell
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LivenessEval"
```
- **Output files:** [`results/liveness_summary.txt`](file:///c:/Users/prati/Desktop/facial-identification-system/results/liveness_summary.txt), [`results/liveness_scores.csv`](file:///c:/Users/prati/Desktop/facial-identification-system/results/liveness_scores.csv), [`results/liveness_roc.csv`](file:///c:/Users/prati/Desktop/facial-identification-system/results/liveness_roc.csv)

---

## 8. Running Automated Unit Tests

Execute the complete test suite across all modules:

```powershell
$env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')
mvn test
```

---

## 9. Troubleshooting Common Issues

| Issue / Error | Cause | Resolution |
|---|---|---|
| `IllegalArgumentException: TEMPLATE_KEY environment variable is not set` | Missing encryption key | Run `$env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')` in your active terminal, or generate one using `setx`. |
| `IllegalStateException: ... Model file not found` | Missing ONNX weights | Verify that `face_detection_yunet_2023mar.onnx`, `w600k_mbf.onnx`, and `best_model.onnx` are located inside `models/`. |
| `Port 8080 was already in use` | Another server instance or service is running | Terminate the process using port 8080: `Stop-Process -Id (Get-NetTCPConnection -LocalPort 8080).OwningProcess -Force` |
| Browser shows *"Camera access denied"* | Missing webcam permissions | Check your browser's site settings for `http://localhost:8080` and allow camera access. Ensure no other application (Zoom, Teams) has locked the camera. |
| `HTTP 429 Too Many Requests` | Rapid camera frame rate | Expected behavior. The server processes one frame at a time without queuing to guarantee low latency. |

---

## 10. Limitations

- **Liveness Model Performance on Spoofs:** On our small presentation attack dataset (`data/liveness/spoof`), the `MiniFAS` anti-spoofing model did not reject print/replay attacks at the default threshold of $0.50$ (APCER was 100% on faces detected by YuNet; 4 low-quality spoofs were blocked solely because no face was detected). The model output high real-probability scores ($>0.98$) for replay samples due to domain discrepancies between the model's training distribution and consumer webcams/screens. Operating at elevated thresholds ($0.995$–$0.999$) or combining multi-frame temporal checks improves rejection, but a specialized domain-adapted anti-spoofing model is recommended for high-security environments.
- **Single Pipeline Lock:** To prevent concurrency race conditions within OpenCV's native C++ state, pipeline inferences are serialized using a non-blocking `ReentrantLock`. Under concurrent requests, non-acquiring threads receive HTTP 429 immediately rather than queuing.
- **Lighting and Pose Sensitivity:** Face detection accuracy drops significantly under severe occlusions, extreme profile angles ($>45^\circ$), or very dim lighting conditions.
