@echo off
setlocal DisableDelayedExpansion
if not exist "compose.yaml" (
    echo compose.yaml is missing. Extract the complete release ZIP into one folder.
    exit /b 1
)

set "NoDefaultCurrentDirectoryInExePath=1"
set "DOCKER_CONTEXT="
set "DOCKER_HOST="
if exist "%LOCALAPPDATA%\Programs\DockerDesktop\resources\bin\docker.exe" set "PATH=%LOCALAPPDATA%\Programs\DockerDesktop\resources\bin;%PATH%"
if exist "%ProgramFiles%\Docker\Docker\resources\bin\docker.exe" set "PATH=%ProgramFiles%\Docker\Docker\resources\bin;%PATH%"
where.exe "$PATH:docker.exe" >nul 2>&1
if errorlevel 1 (
    echo Docker Desktop is required. Install it and start it in Linux containers mode.
    exit /b 1
)

set "DOCKER=docker.exe --host npipe:////./pipe/dockerDesktopLinuxEngine"
set "COMPOSE=%DOCKER% compose --ansi never --project-name reconcile-v3 --project-directory . --file compose.yaml"
set "SERVICES=database processor backend frontend"
%DOCKER% compose version --short >nul 2>&1
if errorlevel 1 (
    echo Docker Compose v2 is unavailable. Update or repair Docker Desktop.
    exit /b 1
)

set "ENGINE_READY="
for /f "delims=" %%A in ('%DOCKER% info --format "{{.OSType}}" 2^>nul') do if "%%A"=="linux" set "ENGINE_READY=1"
if not defined ENGINE_READY (
    echo Start Docker Desktop in Linux containers mode, wait for its engine, and try again.
    exit /b 1
)

%COMPOSE% config --quiet
if errorlevel 1 (
    echo Compose configuration is invalid. Re-extract the release and check any local .env settings.
    exit /b 1
)

if "%~1"=="stop" goto stop
echo Checking images and starting services. First start may take several minutes.
%COMPOSE% up --no-build --pull missing --wait --wait-timeout 180 %SERVICES%
if errorlevel 1 (
    echo Startup failed. Review the Compose error above. For an occupied port, set RECONCILE_PORT in .env.
    echo Use View Logs in the launcher for database or migration errors.
    exit /b 1
)

set "LOOPBACK_PORT="
for /f "tokens=1,2 delims=:" %%A in ('%COMPOSE% port frontend 8080 2^>nul') do if "%%A"=="127.0.0.1" set "LOOPBACK_PORT=%%B"
for /f "delims=0123456789" %%A in ("%LOOPBACK_PORT%") do set "LOOPBACK_PORT="
if not defined LOOPBACK_PORT (
    echo The application has no loopback port. Check the release configuration.
    exit /b 1
)
set "BINDING=127.0.0.1:%LOOPBACK_PORT%"

"%SystemRoot%\System32\curl.exe" --noproxy "*" --fail --silent --show-error --max-time 5 --output NUL "http://%BINDING%/api/v4/workspaces"
if errorlevel 1 (
    echo The loopback API did not respond successfully. Check the service logs and retry.
    exit /b 1
)
echo Reconcile Engine is running at http://%BINDING%/.
start "" "http://%BINDING%/"
exit /b %errorlevel%

:stop
%COMPOSE% stop --timeout 40 %SERVICES%
if errorlevel 1 (
    echo Compose could not stop the workspace. Check Docker Desktop and the error above.
    exit /b 1
)
echo Services stopped. The workspace database is saved.
exit /b 0
