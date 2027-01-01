# ZeroTier Portal Edition - Build Script (Windows PowerShell)
# Usage:
#   .\tools\build-portal.ps1 -BuildType Debug
#   .\tools\build-portal.ps1 -BuildType Release
param(
    [ValidateSet("Debug", "Release")]
    [string]$BuildType = "Release"
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
$CoreDir = Join-Path $RepoRoot "externals\core"
$PatchFile = Join-Path $RepoRoot "tools\core-patches\0001-jni-1.16.2.patch"

Push-Location $RepoRoot
$patchApplied = $false
try {
    $gitCmd = Get-Command git -ErrorAction SilentlyContinue
    if ($gitCmd) {
        & git -C $CoreDir apply --check $PatchFile 2>$null
        if ($LASTEXITCODE -eq 0) {
            Write-Host "Applying ZeroTierOne 1.16.2 JNI patch..."
            & git -C $CoreDir apply $PatchFile
            $patchApplied = $true
        } else {
            Write-Host "JNI patch appears already applied, continuing..."
        }
    }

    $task = if ($BuildType -eq "Release") { ":app:assembleRelease" } else { ":app:assembleDebug" }
    Write-Host "Running unit tests and building $task ..."
    & .\gradlew.bat :app:testDebugUnitTest $task --no-daemon
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed with exit code $LASTEXITCODE"
    }

    $apkDir = Join-Path $RepoRoot ("app\build\outputs\apk\" + $BuildType.ToLower())
    Get-ChildItem $apkDir -Filter "*.apk" | ForEach-Object {
        $hash = (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower()
        Write-Host "APK   : $($_.FullName)"
        Write-Host "Size  : $($_.Length) bytes"
        Write-Host "SHA256: $hash"
    }
} finally {
    if ($patchApplied) {
        Write-Host "Reverting ZeroTierOne submodule JNI patch to keep submodule clean..."
        & git -C $CoreDir apply -R $PatchFile
    }
    Pop-Location
}
