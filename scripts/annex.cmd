@echo off
setlocal
pushd "%~dp0.."
if "%~1"=="test-wear" goto testwear
if "%~1"=="build-wear-spike" goto buildspike
if "%~1"=="check-protocol" goto protocol
echo Usage: scripts\annex.cmd test-wear ^| build-wear-spike ^| check-protocol
popd
exit /b 1
:testwear
call apps\wear\gradlew.bat -p apps/wear :core:test :app:lintBaselineDebug
goto done
:buildspike
call apps\wear\gradlew.bat -p apps/wear :app:assembleBaselineDebug
if errorlevel 1 goto done
echo Without native libraries, this is local capture only; authenticated BLE is disabled.
goto done
:protocol
call npm.cmd ci --ignore-scripts
if errorlevel 1 goto done
call npm.cmd test
if errorlevel 1 goto done
call npm.cmd run check
if errorlevel 1 goto done
cargo test --workspace --locked
:done
set "annexResult=%errorlevel%"
popd
exit /b %annexResult%
