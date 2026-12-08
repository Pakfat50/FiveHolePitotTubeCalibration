@echo off
setlocal
pushd "%~dp0" || exit /b 1
if not defined JAVA_HOME if exist "jdk\bin\java.exe" set "JAVA_HOME=%CD%\jdk"
python launch.py %*
set "result=%errorlevel%"
popd
if not "%result%"=="0" pause
exit /b %result%
