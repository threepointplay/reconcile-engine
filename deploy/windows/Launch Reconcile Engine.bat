@echo off
setlocal DisableDelayedExpansion
pushd "%~dp0" || exit /b 1
call "Compose Reconcile Engine.cmd" start
set "RESULT=%errorlevel%"
popd
if not "%RESULT%"=="0" pause
exit /b %RESULT%
