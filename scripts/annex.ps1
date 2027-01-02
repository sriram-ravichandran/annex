param([ValidateSet('check-protocol','test-wear','build-wear','build-wear-spike','test-ios','build-ios')][string]$Task = 'test-wear')
$ErrorActionPreference = 'Stop'
$annexRoot = Split-Path -Parent $PSScriptRoot
Push-Location $annexRoot
try {
    switch ($Task) {
        'check-protocol' {
            & npm.cmd ci --ignore-scripts; if ($LASTEXITCODE -ne 0) { throw 'npm install failed' }
            & npm.cmd test; if ($LASTEXITCODE -ne 0) { throw 'Protocol contract tests failed' }
            & npm.cmd run check; if ($LASTEXITCODE -ne 0) { throw 'Repository checks failed' }
            & cargo test --workspace --locked; if ($LASTEXITCODE -ne 0) { throw 'Native security tests failed or were blocked; inspect the output.' }
        }
        'test-wear' { & apps/wear/gradlew.bat -p apps/wear :core:test :app:testBaselineDebugUnitTest; if ($LASTEXITCODE -ne 0) { throw 'Wear tests failed' } }
        'build-wear' { & "$PSScriptRoot/build-native-android.ps1"; & apps/wear/gradlew.bat -p apps/wear :app:assembleBaselineDebug; if ($LASTEXITCODE -ne 0) { throw 'Wear build failed' } }
        'build-wear-spike' { & apps/wear/gradlew.bat -p apps/wear :app:assembleBaselineDebug; if ($LASTEXITCODE -ne 0) { throw 'Wear spike build failed' }; Write-Warning 'Without native libraries this APK can collect local baseline health, but authenticated BLE is disabled.' }
        default { throw 'iOS builds and tests require macOS. Use the Makefile on a Mac.' }
    }
} finally { Pop-Location }
