# FaceTrace

FaceTrace is a Java 21 face identification system with liveness checking and AES-256-GCM encrypted template storage, running on CPU.

## Pipeline

Each frame or image passes through five sequential CPU stages:

```text
Input Image (BGR)
   │
   ▼
[1. YuNet Detection]        ──► Face bounding box + 5 facial landmarks (eyes, nose, mouth corners)
   │
   ├──► [2. Face Alignment] ──► Similarity warp to 112x112 BGR canonical crop
   │         │
   │         ▼
   │    [4. MobileFaceNet]  ──► 512-dimensional L2-normalized embedding
   │
   └──► [3. MiniFAS]        ──► 1.5x padded 128x128 RGB crop ─► Real probability P(real)
   │
   ▼
[5. 1:N Cosine Matching]    ──► Dot product against decrypted embeddings in memory -> MATCH / UNKNOWN / SPOOF
```

- Liveness checks use the padded face crop from the original image, while embeddings use the landmark-aligned crop.
- Stored templates are decrypted with `TEMPLATE_KEY` in memory during matching and are never stored as plaintext embeddings on disk.

## Project Structure

- `core` — Pure Java/OpenCV/ONNX Runtime pipeline: detection (`FaceDetector`), alignment (`FaceAligner`), liveness (`LivenessChecker`), embedding (`FaceEmbedder`), cosine matching (`Matcher`), AES-256-GCM encryption (`TemplateCrypto`), and CLI diagnostics.
- `storage` — Embedded H2 database persistence (`FaceStore`, `Person`) storing person IDs, names, and encrypted template bytes, plus an enrollment/identification CLI demo.
- `api` — Spring Boot localhost REST server (`127.0.0.1:8080`) with non-blocking lock concurrency control (`HTTP 429` when busy) and an offline HTML/CSS/vanilla-JS web interface.
- `eval` — Evaluation harnesses for LFW verification (`LfwEval`), stage latency (`LatencyEval`), anti-spoofing (`LivenessEval`), and encryption overhead (`EncryptionEval`).
- `scripts` — Windows PowerShell helper script (`scripts/start-server.ps1`) for environment checks and launching the server.

## Requirements

- **JDK:** 21 or newer
- **Maven:** 3.8 or newer
- **OS:** Windows or Linux (64-bit)

## Models

Download the following three ONNX models and place them in `models/` (model weights are not included in this repository):

| File | Purpose | Source |
|---|---|---|
| `face_detection_yunet_2023mar.onnx` | Face detection & 5-point landmarks | [OpenCV Zoo — YuNet](https://github.com/opencv/opencv_zoo/tree/master/models/face_detection_yunet) |
| `w600k_mbf.onnx` | 512-d face embedding (MobileFaceNet) | [InsightFace `buffalo_sc`](https://github.com/deepinsight/insightface/tree/master/python-package) |
| `best_model.onnx` | Face anti-spoofing / liveness (MiniFAS variant) | [`facenox/face-antispoof-onnx`](https://github.com/facenox/face-antispoof-onnx) |

> **License Note:** InsightFace models (`w600k_mbf.onnx`) are provided for non-commercial research use only. Check each upstream repository's license before use.

## Setup

Clone the repository and enter the project directory:

```bash
git clone <repository-url>
cd face-trace
```

Generate a 32-byte Base64 encryption key for `TEMPLATE_KEY` (use your own generated key; never commit or share a real key).

**Windows (PowerShell):**
```powershell
# 1. Generate a 32-byte Base64 key
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)

# 2. Save it to your User environment (replace the placeholder)
setx TEMPLATE_KEY "<YOUR_32_BYTE_BASE64_KEY>"

# 3. Load it into the current terminal session
$env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')
```

**Linux (Bash):**
```bash
export TEMPLATE_KEY="$(openssl rand -base64 32)"
```

Build the project and start the server:

```bash
mvn clean package -DskipTests
java -jar api/target/api-1.0.0-SNAPSHOT.jar
```

On Windows, you can also launch the server with:

```powershell
.\scripts\start-server.ps1
```

Open `http://localhost:8080` in your browser to use the web interface.

## Evaluation

All benchmarks live in the `eval` module and write output artifacts under `results/`.

### 1. LFW Verification (`LfwEval`)

Requires the LFW dataset in `data/lfw/` (including `pairs.txt`):

```bash
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LfwEval" "-Dexec.args=data/lfw"
```

- **Outputs:** `results/lfw_summary.txt`, `results/lfw_scores.csv`, `results/lfw_roc.csv`, `results/environment.txt`
- **Measured results** (from `results/lfw_summary.txt`, 6,000 pairs, 0 detection failures):
  - 10-fold CV accuracy: `0.9682 ± 0.0067`
  - Best single-threshold accuracy: `0.9692` (threshold `0.1840`)
  - Equal Error Rate (EER): `0.0510` (threshold `0.1130`, FAR `0.0507`, FRR `0.0513`)

### 2. Stage Latency (`LatencyEval`)

Benchmarks `decode`, `detect`, `align`, `liveness`, `embed`, `total`, and 1:N cosine matching across synthetic galleries (`N = 100` to `100,000`) on 200 sampled LFW images (seed 42, 20 warm-up iterations):

```bash
# Single isolated run (e.g., threads=default or threads=1)
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LatencyEval" "-Dexec.args=--threads default --run 1 --csv results/latency.csv"

# Summarize multi-run CSV
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LatencyEval" "-Dexec.args=--summarize results/latency.csv results/latency_summary.txt"
```

- **Outputs:** `results/latency.csv`, `results/latency_summary.txt`
- **Measured results** (from `results/latency_summary.txt`, 3 isolated JVM runs per thread setting; ranges show per-run medians across the 3 runs):
  - `threads=default`:
    - `decode`: `1.38–2.89 ms` (median of medians `2.807 ms`, median p95 `8.420 ms`)
    - `detect`: `6.04–11.96 ms` (median of medians `8.926 ms`, median p95 `17.817 ms`)
    - `align`: `0.24–0.36 ms` (median of medians `0.273 ms`, median p95 `0.573 ms`)
    - `liveness`: `9.71–17.77 ms` (median of medians `10.552 ms`, median p95 `22.608 ms`)
    - `embed`: `8.25–13.99 ms` (median of medians `13.689 ms`, median p95 `35.239 ms`)
    - `total`: `26.13–49.18 ms` (median of medians `40.590 ms`, median p95 `91.063 ms`)
    - `match`: `0.04–0.07 ms` (`N=100`), `0.38–1.23 ms` (`N=1,000`), `6.64–12.49 ms` (`N=10,000`), `57.27–93.52 ms` (`N=100,000`)
  - `threads=1`:
    - `decode`: `1.06–2.41 ms` (median of medians `1.068 ms`, median p95 `2.230 ms`)
    - `detect`: `5.69–7.65 ms` (median of medians `5.698 ms`, median p95 `8.876 ms`)
    - `align`: `0.32–0.36 ms` (median of medians `0.316 ms`, median p95 `0.586 ms`)
    - `liveness`: `8.25–13.40 ms` (median of medians `8.495 ms`, median p95 `14.444 ms`)
    - `embed`: `16.05–26.71 ms` (median of medians `16.403 ms`, median p95 `26.981 ms`)
    - `total`: `32.41–49.47 ms` (median of medians `32.530 ms`, median p95 `54.883 ms`)
    - `match`: `0.04–0.13 ms` (`N=100`), `0.35–0.56 ms` (`N=1,000`), `5.72–8.55 ms` (`N=10,000`), `60.06–64.72 ms` (`N=100,000`)
  - Latency varies significantly between runs on the same host (exceeding 15% spread on most stages) and will vary between machines depending on CPU architecture, thermal throttling, power plan, and background load.

### 3. Liveness Evaluation (`LivenessEval`)

Evaluates live images in `data/liveness/live/` and presentation-attack images in `data/liveness/spoof/`:

```bash
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.LivenessEval"
```

- **Outputs:** `results/liveness_summary.txt`, `results/liveness_scores.csv`, `results/liveness_roc.csv`
- **Measured results** (from `results/liveness_summary.txt`, default threshold `0.50`):
  - Live accepted: `9 / 9` (`BPCER: 0.0000`)
  - Spoof rejected by liveness model (over detected faces): `0 / 14` (`APCER: 1.0000`)
  - Spoof blocked only because no face was detected: `4 / 18` (`APCER` over all spoof attempts: `0.7778`)
  - Threshold-free ROC AUC: `0.8016` over detected spoofs (`0.8367` on the 7-image live subset)

### 4. Encryption Overhead (`EncryptionEval`)

Benchmarks AES-256-GCM encryption and decryption on synthetic 512-float unit vectors (2,048-byte plaintext, 1,000 single-template iterations after 20 warm-up, plus 5 repeats per gallery size):

```bash
mvn -q exec:java -pl eval "-Dexec.mainClass=com.faceid.eval.EncryptionEval"
```

- **Outputs:** `results/encryption.csv`, `results/encryption_summary.txt`
- **Measured results** (from `results/encryption_summary.txt`):
  - The benchmark uses 2,076-byte templates (2,048 B ciphertext + 12 B nonce + 16 B tag). Template sizes in the live database are slightly smaller and vary; this difference has not been investigated.
  - Single template encrypt: mean `486.50 µs`, median `138.50 µs`, p95 `2422.70 µs`, min `63.10 µs`, max `33414.60 µs`
  - Single template decrypt: mean `483.89 µs`, median `108.20 µs`, p95 `1550.40 µs`, min `60.80 µs`, max `36482.00 µs`
  - Gallery load & decrypt (5 runs):
    - `N = 100`: median `101.02 ms` (`62.5–167.8 ms`)
    - `N = 1,000`: median `20.27 ms` (`14.7–81.2 ms`)
    - `N = 10,000`: median `157.28 ms` (`118.3–214.8 ms`)
    - `N = 100,000`: median `1885.40 ms` (`1625.7–2078.6 ms`)
    - N=100 is slower than N=1,000, probably because it ran first, during JVM warm-up; this was not verified.

## Limitations

- **LFW accuracy gap:** Measured 10-fold LFW verification accuracy (`0.9682`) is about 3 percentage points below the MobileFaceNet model's published figure; the cause of this difference was not investigated.
- **Liveness rejection failure at default threshold:** On our small test set (`data/liveness/`), the MiniFAS model did not reject any detected print or replay spoof at the default threshold (`0.50`). Any explanation for why those spoofs scored high is an untested possibility, not an established finding.
- **Security and testing scope:** AES-256-GCM provides encryption at rest for stored database records, not biometric template protection. Decrypted embeddings exist in memory during matching, and encryption at rest does not protect them against anyone who has the key or the running process. No presentation injection-attack testing or demographic fairness/bias evaluation was performed.

## Privacy

- **Encrypted storage:** Only encrypted 512-d embeddings and person labels are written to the embedded H2 database (`data/faceid.mv.db`).
- **No image persistence:** Camera frames submitted to the API are decoded in memory and are never written to disk.
- **Localhost binding:** The server binds exclusively to `127.0.0.1:8080`.
- **Consent:** Obtain explicit consent from individuals before enrolling their biometric templates.

## Tests

Ensure `TEMPLATE_KEY` is set in your environment, then run:

```bash
mvn test
```

## Authors and usage

Dr. Amit Kumar (Mentor), Pratibha Manral, Kartik Rawat, Sahil Kumar, Praval Rawat  
Graphic Era Deemed to be University, Dehradun, India.

Code is for academic use; the models keep their own licenses.
