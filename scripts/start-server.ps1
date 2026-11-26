# scripts/start-server.ps1
# Helper script to load environment, verify model files, and launch the Spring Boot server.

$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectRoot = Split-Path -Parent $scriptDir
Set-Location $projectRoot

Write-Host "==================================================" -ForegroundColor Cyan
Write-Host "       Starting Facial Identification System      " -ForegroundColor Cyan
Write-Host "==================================================" -ForegroundColor Cyan

# 1. Load TEMPLATE_KEY from user environment if not in process
if ([string]::IsNullOrWhiteSpace($env:TEMPLATE_KEY)) {
    $env:TEMPLATE_KEY = [System.Environment]::GetEnvironmentVariable('TEMPLATE_KEY', 'User')
}

if ([string]::IsNullOrWhiteSpace($env:TEMPLATE_KEY)) {
    Write-Host "[ERROR] TEMPLATE_KEY environment variable is missing!" -ForegroundColor Red
    Write-Host "Please generate and persist a 32-byte Base64 key using:" -ForegroundColor Yellow
    Write-Host '  $b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)' -ForegroundColor Yellow
    Write-Host '  setx TEMPLATE_KEY "<paste-value>"' -ForegroundColor Yellow
    exit 1
} else {
    Write-Host "[OK] TEMPLATE_KEY is configured." -ForegroundColor Green
}

# 2. Check model files in models/
$modelsDir = Join-Path $projectRoot "models"
$requiredModels = @(
    "face_detection_yunet_2023mar.onnx",
    "w600k_mbf.onnx",
    "best_model.onnx"
)

$missingModels = @()
foreach ($model in $requiredModels) {
    $modelPath = Join-Path $modelsDir $model
    if (-not (Test-Path $modelPath)) {
        $missingModels += $model
    }
}

if ($missingModels.Count -gt 0) {
    Write-Host "`n[ERROR] The following model file(s) are missing from $modelsDir :" -ForegroundColor Red
    foreach ($m in $missingModels) {
        Write-Host "  - $m" -ForegroundColor Red
    }
    Write-Host "`nPlease download the missing model(s) and place them in the 'models/' folder." -ForegroundColor Yellow
    exit 1
} else {
    Write-Host "[OK] All required ONNX model files are present." -ForegroundColor Green
}

# 3. Check for built jar file
$jarPath = Join-Path $projectRoot "api\target\api-1.0.0-SNAPSHOT.jar"
if (-not (Test-Path $jarPath)) {
    Write-Host "`n[INFO] $jarPath not found. Building project with Maven..." -ForegroundColor Yellow
    mvn clean package -DskipTests
    if (-not (Test-Path $jarPath)) {
        Write-Host "[ERROR] Build failed to generate $jarPath" -ForegroundColor Red
        exit 1
    }
}

Write-Host "`nStarting Spring Boot application on http://127.0.0.1:8080 ..." -ForegroundColor Cyan
Write-Host "Press Ctrl+C to stop the server.`n" -ForegroundColor Gray

# 4. Start the jar
java -jar $jarPath
