@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"

set "APP=Nous"
set "ICON=src\resources\ComfyUI-dpmpp_sde-5.0-10-2024-10-24 19-09-43-1702.ico"
rem ffmpeg is bundled next to Nous.exe: Java has no H.264/MPEG-TS decoder, and the
rem app-image is meant to run on a machine that has no ffmpeg of its own
set "FFMPEG_DIR=D:\ffmpeg\bin"

if not exist "%ICON%" (
  echo Icon not found: %ICON%
  goto :error
)

echo [0/4] closing a running copy of the app (jar and exe are locked while it runs)
taskkill /f /im "%APP%.exe" >nul 2>&1
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*nous-desktop.jar*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }" >nul 2>&1
rem ffmpeg is started by the app with the app folder as its working directory, so an ffmpeg
rem that outlives the app locks dist\Nous and the rmdir below fails on it
taskkill /f /im ffmpeg.exe >nul 2>&1

echo [1/4] fat-jar
call mvn -q -DskipTests clean package || goto :error

echo [2/4] staging the jar and the modules jdeps detects
if exist "dist\input" rmdir /s /q "dist\input"
mkdir "dist\input"
copy /b "target\nous-desktop.jar" "dist\input\" >nul || goto :error

set "MODULES="
for /f "usebackq delims=" %%m in (`jdeps --multi-release 21 --print-module-deps "target\nous-desktop.jar"`) do set "MODULES=%%m"
if not defined MODULES goto :error
rem jdeps does not report the TLS provider java.net.http needs for EC key exchange
set "MODULES=%MODULES%,jdk.crypto.ec"
echo modules: %MODULES%

echo [3/4] app image: jlink runtime + %APP%.exe with the app icon
rem jpackage refuses a destination that exists, so the old image is removed first; a retry
rem covers a handle that is released a moment after the app closes
if exist "dist\%APP%" rmdir /s /q "dist\%APP%"
if exist "dist\%APP%" rmdir /s /q "dist\%APP%"
jpackage --type app-image --input "dist\input" --main-jar nous-desktop.jar --main-class nous.App ^
  --name "%APP%" --dest "dist" --icon "%ICON%" --vendor "Nous" ^
  --add-modules "%MODULES%" ^
  --java-options "-Dfile.encoding=UTF-8" ^
  --jlink-options "--strip-debug --no-man-pages --no-header-files" || goto :error

echo [4/4] ffmpeg next to %APP%.exe, with its license
if not exist "%FFMPEG_DIR%\ffmpeg.exe" (
  echo ffmpeg not found in %FFMPEG_DIR% - the app will look for ffmpeg on the machine
  goto :ready
)
rem ffmpeg.exe is a shared build, so the dlls it loads must sit in the same folder; Windows
rem resolves them from the folder of the exe. Ffmpeg.find sees this copy as "next to the app"
copy /b "%FFMPEG_DIR%\ffmpeg.exe" "dist\%APP%\" >nul || goto :error
copy /b "%FFMPEG_DIR%\*.dll" "dist\%APP%\" >nul || goto :error
copy /b "D:\ffmpeg\LICENSE.txt" "dist\%APP%\ffmpeg-license.txt" >nul || goto :error
copy /b "src\resources\ffmpeg-notice.txt" "dist\%APP%\ffmpeg-notice.txt" >nul || goto :error

:ready
echo.
echo Ready: dist\%APP%\%APP%.exe
echo Double-click it, or check the build from here:
echo   dist\%APP%\runtime\bin\java.exe -jar dist\%APP%\app\nous-desktop.jar check
goto :eof

:error
echo.
echo Build failed. Is JDK 21 on PATH (jpackage.exe), and is the app closed?
pause
