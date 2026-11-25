// Face Identification Web Application Client
let currentThreshold = 0.15;
let isSending = false;
let lastSendTime = 0;
let consecutiveMatches = 0;
let confirmedName = null;
let lastMatchedName = null;

// Interpolated box state
let currentBox = null;
let targetBox = null;
let currentLabel = 'NO FACE';
let currentColor = '#64748b';

// FPS & RTT
let frameCount = 0;
let lastFpsTime = performance.now();

// Offscreen canvas for frame extraction
const offscreenCanvas = document.createElement('canvas');
const offscreenCtx = offscreenCanvas.getContext('2d');

// DOM elements
const video = document.getElementById('webcamVideo');
const overlayCanvas = document.getElementById('overlayCanvas');
const overlayCtx = overlayCanvas.getContext('2d');
const serviceBadge = document.getElementById('serviceBadge');
const statusBanner = document.getElementById('statusBanner');
const warmupOverlay = document.getElementById('warmupOverlay');

const decisionText = document.getElementById('decisionText');
const personNameText = document.getElementById('personNameText');
const scoreVal = document.getElementById('scoreVal');
const threshDisplay = document.getElementById('threshDisplay');
const scoreBarFill = document.getElementById('scoreBarFill');
const thresholdMarker = document.getElementById('thresholdMarker');

const latDetect = document.getElementById('latDetect');
const latAlign = document.getElementById('latAlign');
const latLiveness = document.getElementById('latLiveness');
const latEmbed = document.getElementById('latEmbed');
const latMatch = document.getElementById('latMatch');
const latTotal = document.getElementById('latTotal');

const fpsDisplay = document.getElementById('fpsDisplay');
const rttDisplay = document.getElementById('rttDisplay');
const thresholdSlider = document.getElementById('thresholdSlider');
const sliderValueText = document.getElementById('sliderValueText');
const livenessSlider = document.getElementById('livenessSlider');
const livenessSliderValueText = document.getElementById('livenessSliderValueText');
const livenessBadge = document.getElementById('livenessBadge');
let currentLivenessThreshold = 0.50;

// Tabs
function switchTab(tabId) {
  document.querySelectorAll('.tab-btn').forEach(b => b.classList.remove('active'));
  document.querySelectorAll('.tab-content').forEach(c => c.classList.remove('active'));
  if (tabId === 'monitor') {
    document.getElementById('tabMonitorBtn').classList.add('active');
    document.getElementById('tabMonitor').classList.add('active');
  } else if (tabId === 'enroll') {
    document.getElementById('tabEnrollBtn').classList.add('active');
    document.getElementById('tabEnroll').classList.add('active');
  } else if (tabId === 'people') {
    document.getElementById('tabPeopleBtn').classList.add('active');
    document.getElementById('tabPeople').classList.add('active');
    loadPeople();
  }
}

// 1. Health & Server Initialization Check
async function checkHealth() {
  try {
    const res = await fetch('/api/health');
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const data = await res.json();
    if (data.status === 'UP') {
      serviceBadge.textContent = 'Server Ready';
      serviceBadge.className = 'badge ready';
      warmupOverlay.classList.add('hidden');
      updateThresholdDisplay(data.threshold);
      if (data.livenessThreshold !== undefined) {
        updateLivenessThresholdDisplay(data.livenessThreshold);
      }
    } else {
      serviceBadge.textContent = 'Warming Up';
      serviceBadge.className = 'badge';
      warmupOverlay.classList.remove('hidden');
      setTimeout(checkHealth, 1000);
    }
  } catch (err) {
    serviceBadge.textContent = 'Server Unreachable';
    serviceBadge.className = 'badge error';
    showBanner('Cannot connect to server. Ensure Spring Boot is running on localhost:8080.', 'error');
    setTimeout(checkHealth, 2500);
  }
}

function showBanner(msg, type = 'error') {
  statusBanner.textContent = msg;
  statusBanner.className = 'status-banner ' + type;
}

function hideBanner() {
  statusBanner.className = 'status-banner hidden';
}

function updateThresholdDisplay(val) {
  currentThreshold = parseFloat(val);
  thresholdSlider.value = currentThreshold.toFixed(2);
  sliderValueText.textContent = currentThreshold.toFixed(2);
  threshDisplay.textContent = currentThreshold.toFixed(3);
  thresholdMarker.style.left = (currentThreshold * 100) + '%';
}

function updateLivenessThresholdDisplay(val) {
  currentLivenessThreshold = parseFloat(val);
  livenessSlider.value = currentLivenessThreshold.toFixed(3);
  livenessSliderValueText.textContent = currentLivenessThreshold.toFixed(3);
}

// 2. Camera Setup
async function initCamera() {
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      video: { width: { ideal: 640 }, height: { ideal: 480 }, facingMode: 'user' },
      audio: false
    });
    video.srcObject = stream;
    video.onloadedmetadata = () => {
      video.play();
      overlayCanvas.width = video.videoWidth;
      overlayCanvas.height = video.videoHeight;
      hideBanner();
      requestAnimationFrame(renderLoop);
      setInterval(dispatchRecognitionFrame, 50);
    };
  } catch (err) {
    showBanner('Camera permission denied or camera device not accessible: ' + err.message, 'error');
  }
}

// 3. Frame Dispatcher (Max 1 in-flight, >= 100ms interval)
async function dispatchRecognitionFrame() {
  const now = performance.now();
  if (isSending || (now - lastSendTime < 100) || video.readyState < 2) {
    return;
  }

  isSending = true;
  lastSendTime = now;

  // Downscale to at most 480px wide
  const scale = Math.min(1.0, 480 / (video.videoWidth || 640));
  const w = Math.round(video.videoWidth * scale);
  const h = Math.round(video.videoHeight * scale);

  offscreenCanvas.width = w;
  offscreenCanvas.height = h;
  // Un-mirrored draw from native video element
  offscreenCtx.drawImage(video, 0, 0, w, h);

  offscreenCanvas.toBlob(async (blob) => {
    if (!blob) {
      isSending = false;
      return;
    }
    const reqStart = performance.now();
    try {
      const res = await fetch('/api/identify', {
        method: 'POST',
        headers: { 'Content-Type': 'image/jpeg' },
        body: blob
      });

      if (res.status === 429) {
        // Server was busy processing another request -> ignore gracefully
        return;
      }
      if (!res.ok) return;

      const data = await res.json();
      const rtt = Math.round(performance.now() - reqStart);
      rttDisplay.textContent = `RTT: ${rtt} ms`;
      handleIdentificationResult(data);
    } catch (err) {
      // Network drop or cancelled
    } finally {
      isSending = false;
    }
  }, 'image/jpeg', 0.7);
}

// 4. Result Handling & Temporal Confirmation
function handleIdentificationResult(data) {
  const dec = data.decision;
  const score = Math.max(0, data.score || 0);
  scoreVal.textContent = score.toFixed(3);
  scoreBarFill.style.width = Math.min(100, Math.round(score * 100)) + '%';

  // Timings
  if (data.timing) {
    latDetect.textContent = data.timing.detectMs.toFixed(1);
    latAlign.textContent = data.timing.alignMs.toFixed(1);
    if (latLiveness && data.timing.livenessMs !== undefined) {
      latLiveness.textContent = data.timing.livenessMs.toFixed(1);
    }
    latEmbed.textContent = data.timing.embedMs.toFixed(1);
    latMatch.textContent = data.timing.matchMs.toFixed(2);
    latTotal.textContent = data.timing.totalMs.toFixed(1);
  }

  // Liveness badge: green 'Live 0.97', red 'Spoof suspected 0.31', grey 'not checked'
  if (!data.liveness || !data.liveness.checked) {
    livenessBadge.textContent = 'not checked';
    livenessBadge.className = 'liveness-badge not-checked';
  } else {
    const pReal = (data.liveness.pReal !== null && data.liveness.pReal !== undefined) ? data.liveness.pReal : 0;
    const passed = data.liveness.passed;
    if (passed && dec !== 'SPOOF') {
      livenessBadge.textContent = `Live ${pReal.toFixed(2)}`;
      livenessBadge.className = 'liveness-badge live';
    } else {
      livenessBadge.textContent = `Spoof suspected ${pReal.toFixed(2)}`;
      livenessBadge.className = 'liveness-badge spoof';
    }
  }

  decisionText.className = 'decision-label ' + dec;

  if (dec === 'SPOOF') {
    consecutiveMatches = 0;
    confirmedName = null;
    lastMatchedName = null;
    decisionText.textContent = 'SPOOF';
    personNameText.textContent = 'Spoof suspected';
    currentColor = '#ef4444';
    currentLabel = 'Spoof suspected';
  } else if (dec === 'MATCH') {
    const isLive = !data.liveness || !data.liveness.checked || data.liveness.passed;
    if (isLive) {
      if (data.name === lastMatchedName) {
        consecutiveMatches++;
      } else {
        consecutiveMatches = 1;
        lastMatchedName = data.name;
      }
      // Require 3 consecutive live results before confirming a name
      if (consecutiveMatches >= 3) {
        confirmedName = data.name;
      }
      decisionText.textContent = 'MATCH (' + consecutiveMatches + '/3)';
      personNameText.textContent = confirmedName || (data.name + ' (confirming...)');
      currentColor = '#22c55e';
      currentLabel = confirmedName ? `${confirmedName} (${score.toFixed(2)})` : `Verifying... (${score.toFixed(2)})`;
    } else {
      consecutiveMatches = 0;
      confirmedName = null;
      lastMatchedName = null;
      decisionText.textContent = 'SPOOF';
      personNameText.textContent = 'Spoof suspected';
      currentColor = '#ef4444';
      currentLabel = 'Spoof suspected';
    }
  } else if (dec === 'UNKNOWN') {
    consecutiveMatches = 0;
    confirmedName = null;
    lastMatchedName = null;
    decisionText.textContent = 'UNKNOWN';
    personNameText.textContent = 'Unknown Person';
    currentColor = '#ef4444';
    currentLabel = `Unknown (${score.toFixed(2)})`;
  } else {
    consecutiveMatches = 0;
    confirmedName = null;
    lastMatchedName = null;
    decisionText.textContent = 'NO FACE';
    personNameText.textContent = '—';
    currentColor = '#64748b';
    currentLabel = '';
  }

  // Update target box for smooth interpolation
  if (data.box && dec !== 'NO_FACE') {
    const W = overlayCanvas.width;
    const H = overlayCanvas.height;
    targetBox = {
      x: data.box.x * W,
      y: data.box.y * H,
      w: data.box.width * W,
      h: data.box.height * H
    };
  } else {
    targetBox = null;
  }
}

// 5. Render Loop (Smooth Canvas Overlay with requestAnimationFrame)
function renderLoop() {
  frameCount++;
  const now = performance.now();
  if (now - lastFpsTime >= 1000) {
    fpsDisplay.textContent = `FPS: ${frameCount}`;
    frameCount = 0;
    lastFpsTime = now;
  }

  overlayCtx.clearRect(0, 0, overlayCanvas.width, overlayCanvas.height);

  if (targetBox) {
    if (!currentBox) {
      currentBox = { ...targetBox };
    } else {
      const alpha = 0.25;
      currentBox.x += (targetBox.x - currentBox.x) * alpha;
      currentBox.y += (targetBox.y - currentBox.y) * alpha;
      currentBox.w += (targetBox.w - currentBox.w) * alpha;
      currentBox.h += (targetBox.h - currentBox.h) * alpha;
    }

    // Draw bounding box
    overlayCtx.lineWidth = 3;
    overlayCtx.strokeStyle = currentColor;
    overlayCtx.strokeRect(currentBox.x, currentBox.y, currentBox.w, currentBox.h);

    // Draw label banner
    if (currentLabel) {
      overlayCtx.font = 'bold 15px sans-serif';
      const textWidth = overlayCtx.measureText(currentLabel).width;
      const bannerH = 22;
      const bannerY = Math.max(0, currentBox.y - bannerH);

      overlayCtx.fillStyle = currentColor;
      overlayCtx.fillRect(currentBox.x, bannerY, textWidth + 12, bannerH);

      overlayCtx.fillStyle = '#ffffff';
      overlayCtx.fillText(currentLabel, currentBox.x + 6, bannerY + 16);
    }
  } else {
    currentBox = null;
  }

  requestAnimationFrame(renderLoop);
}

// 6. Threshold Configuration Slider
thresholdSlider.addEventListener('input', (e) => {
  const val = parseFloat(e.target.value);
  sliderValueText.textContent = val.toFixed(2);
  threshDisplay.textContent = val.toFixed(3);
  thresholdMarker.style.left = (val * 100) + '%';
});

thresholdSlider.addEventListener('change', async (e) => {
  const val = parseFloat(e.target.value);
  try {
    const res = await fetch('/api/config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ threshold: val })
    });
    if (res.ok) {
      const data = await res.json();
      updateThresholdDisplay(data.threshold);
    }
  } catch (err) {
    showBanner('Failed to update threshold on server.', 'error');
  }
});

livenessSlider.addEventListener('input', (e) => {
  const val = parseFloat(e.target.value);
  livenessSliderValueText.textContent = val.toFixed(3);
});

livenessSlider.addEventListener('change', async (e) => {
  const val = parseFloat(e.target.value);
  try {
    const res = await fetch('/api/config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ livenessThreshold: val })
    });
    if (res.ok) {
      const data = await res.json();
      if (data.livenessThreshold !== undefined) {
        updateLivenessThresholdDisplay(data.livenessThreshold);
      }
    }
  } catch (err) {
    showBanner('Failed to update liveness threshold on server.', 'error');
  }
});

// 7. Enrollment Workflow
let capturedFrames = [];

async function startCapture() {
  const name = document.getElementById('enrollName').value.trim();
  if (!name) {
    alert('Please enter a name first.');
    return;
  }

  capturedFrames = [];
  const captureBtn = document.getElementById('captureBtn');
  const progressContainer = document.getElementById('enrollProgressContainer');
  const progressBar = document.getElementById('enrollProgressBar');
  const progressText = document.getElementById('enrollProgressText');
  const strip = document.getElementById('thumbnailStrip');
  const submitBtn = document.getElementById('submitEnrollBtn');
  const enrollStatus = document.getElementById('enrollStatus');

  strip.innerHTML = '';
  enrollStatus.textContent = '';
  captureBtn.disabled = true;
  submitBtn.classList.add('hidden');
  progressContainer.classList.remove('hidden');

  for (let i = 1; i <= 5; i++) {
    progressText.textContent = `Capturing frame ${i} of 5...`;
    progressBar.style.width = (i * 20) + '%';

    // Capture frame
    offscreenCanvas.width = video.videoWidth || 640;
    offscreenCanvas.height = video.videoHeight || 480;
    offscreenCtx.drawImage(video, 0, 0);

    const blob = await new Promise(r => offscreenCanvas.toBlob(r, 'image/jpeg', 0.8));
    capturedFrames.push(blob);

    // Show thumbnail
    const thumb = document.createElement('img');
    thumb.src = URL.createObjectURL(blob);
    strip.appendChild(thumb);

    await new Promise(r => setTimeout(r, 400));
  }

  progressText.textContent = '5 frames captured. Click Save Enrollment to proceed.';
  captureBtn.disabled = false;
  submitBtn.classList.remove('hidden');
}

async function submitEnrollment() {
  const name = document.getElementById('enrollName').value.trim();
  const submitBtn = document.getElementById('submitEnrollBtn');
  const enrollStatus = document.getElementById('enrollStatus');

  submitBtn.disabled = true;
  enrollStatus.textContent = 'Sending frames to server...';

  const formData = new FormData();
  formData.append('name', name);
  capturedFrames.forEach((blob, idx) => {
    formData.append('frames', blob, `frame_${idx}.jpg`);
  });

  try {
    const res = await fetch('/api/enroll', {
      method: 'POST',
      body: formData
    });
    const data = await res.json();
    if (res.ok) {
      enrollStatus.textContent = `Success: ${data.message}`;
      enrollStatus.style.color = 'var(--success)';
      document.getElementById('enrollName').value = '';
      document.getElementById('thumbnailStrip').innerHTML = '';
      document.getElementById('enrollProgressContainer').classList.add('hidden');
      submitBtn.classList.add('hidden');
      loadPeople();
    } else {
      enrollStatus.textContent = 'Enrollment failed: ' + (data.error || 'Server error');
      enrollStatus.style.color = 'var(--danger)';
    }
  } catch (err) {
    enrollStatus.textContent = 'Network error: ' + err.message;
    enrollStatus.style.color = 'var(--danger)';
  } finally {
    submitBtn.disabled = false;
  }
}

// 8. People List & Deletion
async function loadPeople() {
  const listEl = document.getElementById('peopleList');
  listEl.innerHTML = '<li>Loading identities...</li>';
  try {
    const res = await fetch('/api/people');
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const people = await res.json();
    if (!people || people.length === 0) {
      listEl.innerHTML = '<li>No people enrolled yet.</li>';
      return;
    }
    listEl.innerHTML = '';
    people.forEach(p => {
      const li = document.createElement('li');
      li.innerHTML = `
        <span><strong>${escapeHtml(p.name)}</strong> (ID: ${p.id})</span>
        <button class="btn danger-btn" onclick="deletePerson(${p.id}, '${escapeHtml(p.name)}')">Delete</button>
      `;
      listEl.appendChild(li);
    });
  } catch (err) {
    listEl.innerHTML = `<li style="color:var(--danger)">Failed to load: ${err.message}</li>`;
  }
}

async function deletePerson(id, name) {
  if (!confirm(`Are you sure you want to delete ${name}? All enrolled templates for this person will be deleted.`)) {
    return;
  }
  try {
    const res = await fetch(`/api/people/${id}`, { method: 'DELETE' });
    if (res.ok) {
      loadPeople();
    } else {
      alert('Failed to delete person.');
    }
  } catch (err) {
    alert('Error deleting person: ' + err.message);
  }
}

function escapeHtml(str) {
  return (str || '').replace(/[&<>'"]/g, tag => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;'
  }[tag] || tag));
}

// Startup
checkHealth();
initCamera();
