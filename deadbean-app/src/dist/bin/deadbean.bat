@echo off
rem Starts DeadBean. Finds a suitable Java by itself when the default one is too old.
setlocal
set "JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
"%JAVA%" -version >nul 2>&1
if errorlevel 1 (
    echo DeadBean needs Java 21 or newer. Get it from https://adoptium.net 1>&2
    exit /b 1
)
"%JAVA%" -jar "%~dp0..\lib\deadbean.jar" %*
exit /b %errorlevel%
