param(
    [string]$Serial = "",
    [string]$ApkPath = "app/build/outputs/apk/debug/app-debug.apk"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path $ApkPath)) {
    throw "APK not found at $ApkPath. Run assembleDebug first."
}

$adbArgs = @()
if ([string]::IsNullOrWhiteSpace($Serial)) {
    $devices = (& adb devices) | Select-String "^\S+\s+device$" | ForEach-Object { ($_ -split "\s+")[0] }
    if ($devices.Count -eq 0) {
        throw "No connected ADB device found."
    }
    $Serial = $devices[0]
}
$adbArgs = @("-s", $Serial)
Write-Host "Using ADB device: $Serial"

& adb @adbArgs logcat -b crash -c
& adb @adbArgs install -r -d $ApkPath
if ($LASTEXITCODE -ne 0) { throw "adb install failed ($LASTEXITCODE)" }

& adb @adbArgs shell am force-stop com.savewave.app
& adb @adbArgs shell am start -W -n com.savewave.app/.MainActivity
if ($LASTEXITCODE -ne 0) { throw "am start failed ($LASTEXITCODE)" }

Start-Sleep -Seconds 3

$mediaSess = (& adb @adbArgs shell dumpsys media_session) -join "`n"
if ($mediaSess -notmatch "com\.savewave\.app") {
    Write-Warning "MediaSession for com.savewave.app not yet active (normal before first playback)."
} else {
    Write-Host "MediaSession active for com.savewave.app"
}

$crashes = (& adb @adbArgs logcat -b crash -d) -join "`n"
if ($crashes -match "com\.savewave\.app|FATAL EXCEPTION") {
    Write-Error "Crash detected in logcat:`n$crashes"
    exit 1
}

Write-Host "ADB smoke check passed on $Serial with zero crashes."
