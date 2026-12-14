// FaceTrace Web Application Client
let currentThreshold = 0.15;
let currentLivenessThreshold = 0.50;
let isSending = false;
let isEnrolling = false;
let cameraActive = false;
let mediaStream = null;
let dispatchIntervalId = null;
let renderAnimId = null;
let activeIdentifyPromise = null;
let lastSendTime = 0;
let consecutiveMatches = 0;
let confirmedName = null;
let lastMatchedName = null;

// Cached people list for client-side search & updates
let registeredPeople = [];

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
const videoWrapper = document.getElementById('videoWrapper');
const overlayCanvas = document.getElementById('overlayCanvas');
const overlayCtx = overlayCanvas.getContext('2d');
const serviceBadge = document.getElementById('serviceBadge');
const cameraStatusBadge = document.getElementById('cameraStatusBadge');
const statusBanner = document.getElementById('statusBanner');
const warmupOverlay = document.getElementById('warmupOverlay');
const cameraOffOverlay = document.getElementById('cameraOffOverlay');
const toastContainer = document.getElementById('toastContainer');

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
const cameraToggleBtn = document.getElementById('cameraToggleBtn');
const thresholdSlider = document.getElementById('thresholdSlider');
const sliderValueText = document.getElementById('sliderValueText');
const livenessSlider = document.getElementById('livenessSlider');
const livenessSliderValueText = document.getElementById('livenessSliderValueText');
const livenessBadge = document.getElementById('livenessBadge');
const peopleCountPill = document.getElementById('peopleCountPill');

// Toast Notifications
function showToast(message, type = 'info') {
  const toast = document.createElement('div');
  toast.className = `toast ${type}`;
  toast.textContent = message;
  toastContainer.appendChild(toast);
  setTimeout(() => {
    toast.style.opacity = '0';
    toast.style.transition = 'opacity 0.2s ease';
    setTimeout(() => toast.remove(), 220);
  }, 3200);
}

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
      if (data.peopleCount !== undefined && peopleCountPill) {
        peopleCountPill.textContent = data.peopleCount;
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

// 2. Camera Setup & Toggle
function updateCameraUiState() {
  if (cameraToggleBtn) {
    if (cameraActive) {
      cameraToggleBtn.textContent = 'Stop Camera';
      cameraToggleBtn.className = 'btn danger-btn';
    } else {
      cameraToggleBtn.textContent = 'Start Camera';
      cameraToggleBtn.className = 'btn primary-btn small-btn';
    }
  }
  if (cameraStatusBadge) {
    if (cameraActive) {
      cameraStatusBadge.textContent = 'Camera On';
      cameraStatusBadge.className = 'badge ready';
    } else {
      cameraStatusBadge.textContent = 'Camera Off';
      cameraStatusBadge.className = 'badge';
    }
  }
  if (cameraOffOverlay) {
    cameraOffOverlay.classList.toggle('hidden', cameraActive);
  }
}

async function initCamera() {
  if (mediaStream) return;
  if (cameraToggleBtn) cameraToggleBtn.disabled = true;
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      video: { width: { ideal: 640 }, height: { ideal: 480 }, facingMode: 'user' },
      audio: false
    });
    mediaStream = stream;
    cameraActive = true;
    video.srcObject = stream;
    video.onloadedmetadata = () => {
      video.play();
      overlayCanvas.width = video.videoWidth;
      overlayCanvas.height = video.videoHeight;
      hideBanner();
      updateCameraUiState();
      if (!renderAnimId) {
        renderAnimId = requestAnimationFrame(renderLoop);
      }
      if (!dispatchIntervalId) {
        dispatchIntervalId = setInterval(dispatchRecognitionFrame, 50);
      }
    };
  } catch (err) {
    cameraActive = false;
    updateCameraUiState();
    showBanner('Camera permission denied or camera device not accessible: ' + err.message, 'error');
  } finally {
    if (cameraToggleBtn) cameraToggleBtn.disabled = false;
  }
}

function stopCamera() {
  cameraActive = false;
  if (dispatchIntervalId) {
    clearInterval(dispatchIntervalId);
    dispatchIntervalId = null;
  }
  if (renderAnimId) {
    cancelAnimationFrame(renderAnimId);
    renderAnimId = null;
  }
  if (mediaStream) {
    mediaStream.getTracks().forEach(track => track.stop());
    mediaStream = null;
  }
  video.srcObject = null;

  targetBox = null;
  currentBox = null;
  consecutiveMatches = 0;
  confirmedName = null;
  lastMatchedName = null;
  overlayCtx.clearRect(0, 0, overlayCanvas.width, overlayCanvas.height);

  videoWrapper.classList.remove('state-match', 'state-spoof');
  fpsDisplay.textContent = 'FPS: 0';
  rttDisplay.textContent = 'RTT: 0 ms';
  decisionText.className = 'decision-label NO_FACE';
  decisionText.textContent = 'CAMERA OFF';
  personNameText.textContent = '—';
  livenessBadge.textContent = 'not checked';
  livenessBadge.className = 'liveness-badge not-checked';
  updateCameraUiState();
}

function toggleCamera() {
  if (cameraActive) {
    stopCamera();
  } else {
    initCamera();
  }
}

// 3. Frame Dispatcher (Max 1 in-flight, >= 100ms interval)
async function dispatchRecognitionFrame() {
  const now = performance.now();
  if (!cameraActive || isEnrolling || isSending || (now - lastSendTime < 100) || video.readyState < 2) {
    return;
  }

  isSending = true;
  lastSendTime = now;

  const scale = Math.min(1.0, 480 / (video.videoWidth || 640));
  const w = Math.round(video.videoWidth * scale);
  const h = Math.round(video.videoHeight * scale);

  offscreenCanvas.width = w;
  offscreenCanvas.height = h;
  offscreenCtx.drawImage(video, 0, 0, w, h);

  offscreenCanvas.toBlob((blob) => {
    if (!blob || !cameraActive || isEnrolling) {
      isSending = false;
      return;
    }
    const reqStart = performance.now();
    activeIdentifyPromise = (async () => {
      try {
        const res = await fetch('/api/identify', {
          method: 'POST',
          headers: { 'Content-Type': 'image/jpeg' },
          body: blob
        });

        if (res.status === 429 || !res.ok) {
          return;
        }

        const data = await res.json();
        const rtt = Math.round(performance.now() - reqStart);
        rttDisplay.textContent = `RTT: ${rtt} ms`;
        if (cameraActive) {
          handleIdentificationResult(data);
        }
      } catch (err) {
        // Network drop or cancelled
      } finally {
        isSending = false;
        activeIdentifyPromise = null;
      }
    })();
  }, 'image/jpeg', 0.7);
}

// 4. Result Handling & Temporal Confirmation
function handleIdentificationResult(data) {
  const dec = data.decision;
  const score = Math.max(0, data.score || 0);
  scoreVal.textContent = score.toFixed(3);
  scoreBarFill.style.width = Math.min(100, Math.round(score * 100)) + '%';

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
  videoWrapper.classList.remove('state-match', 'state-spoof');

  if (dec === 'SPOOF') {
    consecutiveMatches = 0;
    confirmedName = null;
    lastMatchedName = null;
    decisionText.textContent = 'SPOOF';
    personNameText.textContent = 'Spoof suspected';
    currentColor = '#ef4444';
    currentLabel = 'Spoof suspected';
    videoWrapper.classList.add('state-spoof');
  } else if (dec === 'MATCH') {
    const isLive = !data.liveness || !data.liveness.checked || data.liveness.passed;
    if (isLive) {
      if (data.name === lastMatchedName) {
        consecutiveMatches++;
      } else {
        consecutiveMatches = 1;
        lastMatchedName = data.name;
      }
      if (consecutiveMatches >= 3) {
        confirmedName = data.name;
      }
      decisionText.textContent = 'MATCH (' + consecutiveMatches + '/3)';
      personNameText.textContent = confirmedName || (data.name + ' (confirming...)');
      currentColor = '#22c55e';
      currentLabel = confirmedName ? `${confirmedName} (${score.toFixed(2)})` : `Verifying... (${score.toFixed(2)})`;
      videoWrapper.classList.add('state-match');
    } else {
      consecutiveMatches = 0;
      confirmedName = null;
      lastMatchedName = null;
      decisionText.textContent = 'SPOOF';
      personNameText.textContent = 'Spoof suspected';
      currentColor = '#ef4444';
      currentLabel = 'Spoof suspected';
      videoWrapper.classList.add('state-spoof');
    }
  } else if (dec === 'UNKNOWN') {
    consecutiveMatches = 0;
    confirmedName = null;
    lastMatchedName = null;
    decisionText.textContent = 'UNKNOWN';
    personNameText.textContent = 'Unknown Person';
    currentColor = '#ef4444';
    currentLabel = `Unknown (${score.toFixed(2)})`;
    videoWrapper.classList.add('state-spoof');
  } else {
    consecutiveMatches = 0;
    confirmedName = null;
    lastMatchedName = null;
    decisionText.textContent = 'NO FACE';
    personNameText.textContent = '—';
    currentColor = '#64748b';
    currentLabel = '';
  }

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

    overlayCtx.lineWidth = 3;
    overlayCtx.strokeStyle = currentColor;
    overlayCtx.strokeRect(currentBox.x, currentBox.y, currentBox.w, currentBox.h);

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

  if (!cameraActive) {
    renderAnimId = null;
    return;
  }
  renderAnimId = requestAnimationFrame(renderLoop);
}

// 6. Threshold Configuration Sliders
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
      showToast(`Match threshold set to ${data.threshold.toFixed(2)}`, 'info');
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
        showToast(`Liveness threshold set to ${data.livenessThreshold.toFixed(3)}`, 'info');
      }
    }
  } catch (err) {
    showBanner('Failed to update liveness threshold on server.', 'error');
  }
});

// Shared webcam capture helper (5 frames)
async function captureWebcamBurst(progressBar, progressText, strip, onCancel) {
  const frames = [];
  const captureCanvas = document.createElement('canvas');
  const captureCtx = captureCanvas.getContext('2d');

  for (let i = 1; i <= 5; i++) {
    if (!cameraActive) {
      onCancel();
      return null;
    }
    progressText.textContent = `Capturing frame ${i} of 5...`;
    progressBar.style.width = (i * 20) + '%';

    captureCanvas.width = video.videoWidth || 640;
    captureCanvas.height = video.videoHeight || 480;
    captureCtx.drawImage(video, 0, 0);

    const blob = await new Promise(r => captureCanvas.toBlob(r, 'image/jpeg', 0.85));
    frames.push(blob);

    const thumb = document.createElement('img');
    thumb.src = URL.createObjectURL(blob);
    strip.appendChild(thumb);

    await new Promise(r => setTimeout(r, 380));
  }
  return frames;
}

// 7. Enrollment Workflow (Webcam or Upload)
let capturedFrames = [];

async function startCapture() {
  if (!cameraActive) {
    showToast('Camera is stopped. Click Start Camera or upload photos instead.', 'error');
    return;
  }
  const name = document.getElementById('enrollName').value.trim();
  if (!name) {
    showToast('Please enter a name before capturing.', 'error');
    document.getElementById('enrollName').focus();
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

  const frames = await captureWebcamBurst(progressBar, progressText, strip, () => {
    capturedFrames = [];
    progressText.textContent = 'Capture cancelled (camera stopped).';
    captureBtn.disabled = false;
  });

  if (!frames) return;
  capturedFrames = frames;
  progressText.textContent = '5 frames captured. Click Save Enrollment to proceed.';
  captureBtn.disabled = false;
  submitBtn.classList.remove('hidden');
}

function handleEnrollFiles(event) {
  const files = Array.from(event.target.files || []);
  event.target.value = '';
  if (files.length === 0) return;

  capturedFrames = files;
  const strip = document.getElementById('thumbnailStrip');
  const progressContainer = document.getElementById('enrollProgressContainer');
  const progressBar = document.getElementById('enrollProgressBar');
  const progressText = document.getElementById('enrollProgressText');
  const submitBtn = document.getElementById('submitEnrollBtn');
  const enrollStatus = document.getElementById('enrollStatus');

  strip.innerHTML = '';
  enrollStatus.textContent = '';
  files.forEach(file => {
    const thumb = document.createElement('img');
    thumb.src = URL.createObjectURL(file);
    strip.appendChild(thumb);
  });

  progressContainer.classList.remove('hidden');
  progressBar.style.width = '100%';
  progressText.textContent = `${files.length} photo(s) selected. Click Save Enrollment to proceed.`;
  submitBtn.classList.remove('hidden');
}

async function postFramesWithLockWait(url, formData) {
  isEnrolling = true;
  try {
    if (activeIdentifyPromise) {
      await activeIdentifyPromise.catch(() => {});
    }

    let res;
    for (let attempt = 0; attempt < 5; attempt++) {
      res = await fetch(url, { method: 'POST', body: formData });
      if (res.status !== 429) {
        return res;
      }
      await new Promise(r => setTimeout(r, 150));
    }
    return res;
  } finally {
    isEnrolling = false;
  }
}

async function submitEnrollment() {
  const name = document.getElementById('enrollName').value.trim();
  const submitBtn = document.getElementById('submitEnrollBtn');
  const enrollStatus = document.getElementById('enrollStatus');

  if (!name) {
    showToast('Please enter a name first.', 'error');
    document.getElementById('enrollName').focus();
    return;
  }
  if (!capturedFrames || capturedFrames.length === 0) {
    showToast('Capture or upload at least one photo first.', 'error');
    return;
  }

  submitBtn.disabled = true;
  enrollStatus.textContent = 'Sending frames to server...';
  enrollStatus.style.color = 'var(--text-muted)';

  const formData = new FormData();
  formData.append('name', name);
  capturedFrames.forEach((blob, idx) => {
    formData.append('frames', blob, `frame_${idx}.jpg`);
  });

  try {
    const res = await postFramesWithLockWait('/api/enroll', formData);
    const data = await res.json();
    if (res.ok && data.enrolledCount > 0) {
      enrollStatus.textContent = `Success: ${data.message}`;
      enrollStatus.style.color = 'var(--success)';
      document.getElementById('enrollName').value = '';
      document.getElementById('thumbnailStrip').innerHTML = '';
      document.getElementById('enrollProgressContainer').classList.add('hidden');
      submitBtn.classList.add('hidden');
      capturedFrames = [];
      showToast(`Enrolled ${name}`, 'success');
      loadPeople();
    } else if (res.ok) {
      enrollStatus.textContent = `${data.message} — ensure your face is clearly visible.`;
      enrollStatus.style.color = 'var(--warning)';
      showToast('No valid live face found in captured frames', 'error');
    } else {
      enrollStatus.textContent = 'Enrollment failed: ' + (data.error || 'Server error');
      enrollStatus.style.color = 'var(--danger)';
      showToast(data.error || 'Enrollment failed', 'error');
    }
  } catch (err) {
    enrollStatus.textContent = 'Network error: ' + err.message;
    enrollStatus.style.color = 'var(--danger)';
    showToast('Network error during enrollment', 'error');
  } finally {
    submitBtn.disabled = false;
  }
}

// 8. People List, Search, Rename, Update, Delete
const AVATAR_COLORS = ['#0284c7', '#2563eb', '#7c3aed', '#0d9488', '#db2777', '#d97706', '#059669'];

function avatarColorFor(name) {
  let hash = 0;
  for (let i = 0; i < name.length; i++) {
    hash = ((hash << 5) - hash) + name.charCodeAt(i);
    hash |= 0;
  }
  return AVATAR_COLORS[Math.abs(hash) % AVATAR_COLORS.length];
}

function initialsFor(name) {
  const parts = (name || '?').trim().split(/[\s_]+/).filter(Boolean);
  if (parts.length === 0) return '?';
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
}

async function loadPeople() {
  const listEl = document.getElementById('peopleList');
  const summaryEl = document.getElementById('peopleSummaryText');
  listEl.innerHTML = '<li class="empty-state">Loading identities...</li>';
  try {
    const res = await fetch('/api/people');
    if (!res.ok) throw new Error('HTTP ' + res.status);
    registeredPeople = await res.json();
    if (peopleCountPill) {
      peopleCountPill.textContent = registeredPeople.length;
    }
    const totalTemplates = registeredPeople.reduce((sum, p) => sum + (p.templateCount || 0), 0);
    if (summaryEl) {
      summaryEl.textContent = registeredPeople.length === 0
        ? 'No people enrolled yet.'
        : `${registeredPeople.length} person(s) • ${totalTemplates} encrypted template(s)`;
    }
    renderPeopleList();
  } catch (err) {
    listEl.innerHTML = `<li class="empty-state" style="color:#fca5a5;">Failed to load: ${escapeHtml(err.message)}</li>`;
  }
}

function renderPeopleList() {
  const listEl = document.getElementById('peopleList');
  const query = (document.getElementById('peopleSearchInput')?.value || '').trim().toLowerCase();

  const filtered = registeredPeople.filter(p => {
    if (!query) return true;
    return p.name.toLowerCase().includes(query) || String(p.id).includes(query);
  });

  if (filtered.length === 0) {
    listEl.innerHTML = registeredPeople.length === 0
      ? '<li class="empty-state">No people enrolled yet. Switch to <strong>Enroll Person</strong> to add one.</li>'
      : '<li class="empty-state">No matching identities found.</li>';
    return;
  }

  listEl.innerHTML = '';
  filtered.forEach(p => {
    const tplCount = p.templateCount !== undefined ? p.templateCount : 0;
    const li = document.createElement('li');
    li.className = 'person-row';
    li.innerHTML = `
      <div class="person-main">
        <div class="person-avatar" style="background:${avatarColorFor(p.name)}">${escapeHtml(initialsFor(p.name))}</div>
        <div class="person-info">
          <div class="person-row-name">${escapeHtml(p.name)}</div>
          <div class="person-row-meta">ID #${p.id} &bull; ${tplCount} template${tplCount === 1 ? '' : 's'}</div>
        </div>
      </div>
      <div class="person-actions">
        <button class="btn secondary-btn small-btn" onclick="openRenameModal(${p.id})">Rename</button>
        <button class="btn ghost-btn small-btn" onclick="openUpdateModal(${p.id})">Update</button>
        <button class="btn danger-btn" onclick="openDeleteModal(${p.id})">Delete</button>
      </div>
    `;
    listEl.appendChild(li);
  });
}

// Custom Modals (Rename, Delete, Update Templates)
function findPersonLocal(id) {
  return registeredPeople.find(p => p.id === id);
}

function handleBackdropClick(event, modalId) {
  if (event.target.id === modalId) {
    if (modalId === 'appModal') closeAppModal();
    if (modalId === 'updateModal') closeUpdateModal();
  }
}

document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') {
    closeAppModal();
    closeUpdateModal();
  }
});

function closeAppModal() {
  document.getElementById('appModal').classList.add('hidden');
  document.getElementById('modalError').classList.add('hidden');
}

function showModalError(msg) {
  const errEl = document.getElementById('modalError');
  errEl.textContent = msg;
  errEl.classList.remove('hidden');
}

function openRenameModal(id) {
  const person = findPersonLocal(id);
  if (!person) return;

  const modal = document.getElementById('appModal');
  const title = document.getElementById('modalTitle');
  const body = document.getElementById('modalBody');
  const confirmBtn = document.getElementById('modalConfirmBtn');

  document.getElementById('modalError').classList.add('hidden');
  title.textContent = 'Rename Identity';
  body.innerHTML = `
    <p>Update the display name for <strong>${escapeHtml(person.name)}</strong> (ID #${person.id}). Existing encrypted face templates stay intact.</p>
    <div class="form-group" style="margin-bottom:0;">
      <label for="renameInput">New Name</label>
      <input type="text" id="renameInput" value="${escapeHtml(person.name)}" autocomplete="off">
    </div>
  `;

  confirmBtn.textContent = 'Save Name';
  confirmBtn.className = 'btn primary-btn';
  confirmBtn.disabled = false;
  confirmBtn.onclick = () => submitRename(person.id);

  modal.classList.remove('hidden');
  const input = document.getElementById('renameInput');
  setTimeout(() => {
    input.focus();
    input.select();
  }, 20);
  input.onkeydown = (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      submitRename(person.id);
    }
  };
}

async function submitRename(id) {
  const input = document.getElementById('renameInput');
  const confirmBtn = document.getElementById('modalConfirmBtn');
  const newName = (input.value || '').trim();
  if (!newName) {
    showModalError('Name cannot be empty.');
    input.focus();
    return;
  }

  confirmBtn.disabled = true;
  confirmBtn.textContent = 'Saving...';
  try {
    const res = await fetch(`/api/people/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name: newName })
    });
    const data = await res.json();
    if (!res.ok) {
      showModalError(data.error || 'Failed to rename person.');
      return;
    }
    closeAppModal();
    confirmedName = null;
    lastMatchedName = null;
    consecutiveMatches = 0;
    showToast(`Renamed to ${data.name}`, 'success');
    loadPeople();
  } catch (err) {
    showModalError('Network error: ' + err.message);
  } finally {
    confirmBtn.disabled = false;
    confirmBtn.textContent = 'Save Name';
  }
}

function openDeleteModal(id) {
  const person = findPersonLocal(id);
  if (!person) return;

  const modal = document.getElementById('appModal');
  const title = document.getElementById('modalTitle');
  const body = document.getElementById('modalBody');
  const confirmBtn = document.getElementById('modalConfirmBtn');

  document.getElementById('modalError').classList.add('hidden');
  title.textContent = 'Delete Identity';
  const count = person.templateCount || 0;
  body.innerHTML = `
    <p>Are you sure you want to delete <strong>${escapeHtml(person.name)}</strong> (ID #${person.id})?</p>
    <p style="margin-top:6px;">All <strong>${count}</strong> enrolled encrypted template${count === 1 ? '' : 's'} for this person will be permanently removed.</p>
  `;

  confirmBtn.textContent = 'Delete';
  confirmBtn.className = 'btn danger-btn';
  confirmBtn.disabled = false;
  confirmBtn.onclick = () => submitDelete(person.id, person.name);

  modal.classList.remove('hidden');
}

async function submitDelete(id, name) {
  const confirmBtn = document.getElementById('modalConfirmBtn');
  confirmBtn.disabled = true;
  confirmBtn.textContent = 'Deleting...';
  try {
    const res = await fetch(`/api/people/${id}`, { method: 'DELETE' });
    if (!res.ok) {
      const data = await res.json().catch(() => ({}));
      showModalError(data.error || 'Failed to delete person.');
      return;
    }
    closeAppModal();
    if (confirmedName === name || lastMatchedName === name) {
      confirmedName = null;
      lastMatchedName = null;
      consecutiveMatches = 0;
    }
    showToast(`Deleted ${name}`, 'success');
    loadPeople();
  } catch (err) {
    showModalError('Network error: ' + err.message);
  } finally {
    confirmBtn.disabled = false;
    confirmBtn.textContent = 'Delete';
  }
}

// Update Face Templates Modal
let updateTargetPerson = null;
let updateMode = 'append';
let updateFrames = [];

function openUpdateModal(id) {
  const person = findPersonLocal(id);
  if (!person) return;

  updateTargetPerson = person;
  updateFrames = [];
  setUpdateMode('append');

  document.getElementById('updateModalTitle').textContent = `Update Templates — ${person.name}`;
  document.getElementById('updateModalSubtitle').textContent =
    `ID #${person.id} • Currently ${person.templateCount || 0} template(s)`;
  document.getElementById('updateThumbnailStrip').innerHTML = '';
  document.getElementById('updateProgressContainer').classList.add('hidden');
  document.getElementById('updateStatus').textContent = '';
  document.getElementById('submitUpdateBtn').classList.add('hidden');
  document.getElementById('updateCaptureBtn').disabled = false;

  document.getElementById('updateModal').classList.remove('hidden');
}

function closeUpdateModal() {
  document.getElementById('updateModal').classList.add('hidden');
  updateTargetPerson = null;
  updateFrames = [];
}

function setUpdateMode(mode) {
  updateMode = mode;
  document.getElementById('modeAppendBtn').classList.toggle('active', mode === 'append');
  document.getElementById('modeReplaceBtn').classList.toggle('active', mode === 'replace');
}

async function startUpdateCapture() {
  if (!cameraActive) {
    showToast('Camera is stopped. Click Start Camera or upload photos instead.', 'error');
    return;
  }

  updateFrames = [];
  const captureBtn = document.getElementById('updateCaptureBtn');
  const progressContainer = document.getElementById('updateProgressContainer');
  const progressBar = document.getElementById('updateProgressBar');
  const progressText = document.getElementById('updateProgressText');
  const strip = document.getElementById('updateThumbnailStrip');
  const submitBtn = document.getElementById('submitUpdateBtn');
  const statusEl = document.getElementById('updateStatus');

  strip.innerHTML = '';
  statusEl.textContent = '';
  captureBtn.disabled = true;
  submitBtn.classList.add('hidden');
  progressContainer.classList.remove('hidden');

  const frames = await captureWebcamBurst(progressBar, progressText, strip, () => {
    updateFrames = [];
    progressText.textContent = 'Capture cancelled (camera stopped).';
    captureBtn.disabled = false;
  });

  if (!frames) return;
  updateFrames = frames;
  progressText.textContent = '5 frames captured. Click Save Update to apply.';
  captureBtn.disabled = false;
  submitBtn.classList.remove('hidden');
}

function handleUpdateFiles(event) {
  const files = Array.from(event.target.files || []);
  event.target.value = '';
  if (files.length === 0) return;

  updateFrames = files;
  const strip = document.getElementById('updateThumbnailStrip');
  const progressContainer = document.getElementById('updateProgressContainer');
  const progressBar = document.getElementById('updateProgressBar');
  const progressText = document.getElementById('updateProgressText');
  const submitBtn = document.getElementById('submitUpdateBtn');
  const statusEl = document.getElementById('updateStatus');

  strip.innerHTML = '';
  statusEl.textContent = '';
  files.forEach(file => {
    const thumb = document.createElement('img');
    thumb.src = URL.createObjectURL(file);
    strip.appendChild(thumb);
  });

  progressContainer.classList.remove('hidden');
  progressBar.style.width = '100%';
  progressText.textContent = `${files.length} photo(s) selected. Click Save Update to apply.`;
  submitBtn.classList.remove('hidden');
}

async function submitUpdateTemplates() {
  if (!updateTargetPerson || updateFrames.length === 0) return;

  const submitBtn = document.getElementById('submitUpdateBtn');
  const statusEl = document.getElementById('updateStatus');
  const target = updateTargetPerson;

  submitBtn.disabled = true;
  statusEl.textContent = 'Updating templates on server...';
  statusEl.style.color = 'var(--text-muted)';

  const formData = new FormData();
  formData.append('mode', updateMode);
  updateFrames.forEach((blob, idx) => {
    formData.append('frames', blob, `update_${idx}.jpg`);
  });

  try {
    const res = await postFramesWithLockWait(`/api/people/${target.id}/frames`, formData);
    const data = await res.json();
    if (!res.ok) {
      statusEl.textContent = data.error || 'Update failed.';
      statusEl.style.color = 'var(--danger)';
      showToast(data.error || 'Template update failed', 'error');
      return;
    }

    if (data.enrolledCount > 0) {
      showToast(data.message, 'success');
      closeUpdateModal();
      loadPeople();
    } else {
      statusEl.textContent = data.message || 'No live face detected in the submitted frames.';
      statusEl.style.color = 'var(--warning)';
    }
  } catch (err) {
    statusEl.textContent = 'Network error: ' + err.message;
    statusEl.style.color = 'var(--danger)';
  } finally {
    submitBtn.disabled = false;
  }
}

function escapeHtml(str) {
  return (str || '').replace(/[&<>'"]/g, tag => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;'
  }[tag] || tag));
}

// Startup
updateCameraUiState();
checkHealth();
initCamera();
