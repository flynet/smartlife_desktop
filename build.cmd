@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"

set "APP=Nous"
set "ICON=src\resources\ComfyUI-dpmpp_sde-5.0-10-2024-10-24 19-09-43-1702.ico"

if not exist "%ICON%" (
  echo Icon not found: %ICON%
  goto :error
)

echo [0/3] closing a running copy of the app (jar and exe are locked while it runs)
taskkill /f /im "%APP%.exe" >nul 2>&1
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*nous-desktop.jar*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }" >nul 2>&1

echo [1/3] fat-jar
call mvn -q -DskipTests clean package || goto :error

echo [2/3] staging the jar and the modules jdeps detects
if exist "dist\input" rmdir /s /q "dist\input"
mkdir "dist\input"
copy /b "target\nous-desktop.jar" "dist\input\" >nul || goto :error

set "MODULES="
for /f "usebackq delims=" %%m in (`jdeps --multi-release 21 --print-module-deps "target\nous-desktop.jar"`) do set "MODULES=%%m"
if not defined MODULES goto :error
rem jdeps does not report the TLS provider java.net.http needs for EC key exchange
set "MODULES=%MODULES%,jdk.crypto.ec"
echo modules: %MODULES%

echo [3/3] app image: jlink runtime + %APP%.exe with the app icon
if exist "dist\%APP%" rmdir /s /q "dist\%APP%"
jpackage --type app-image --input "dist\input" --main-jar nous-desktop.jar --main-class nous.App ^
  --name "%APP%" --dest "dist" --icon "%ICON%" --vendor "Nous" ^
  --add-modules "%MODULES%" ^
  --java-options "-Dfile.encoding=UTF-8" ^
  --jlink-options "--strip-debug --no-man-pages --no-header-files" || goto :error

echo.
echo Ready: dist\%APP%\%APP%.exe
echo Double-click it, or check the build from here:
echo   dist\%APP%\runtime\bin\java.exe -jar dist\%APP%\app\nous-desktop.jar check
goto :eof

:error
echo.
echo Build failed. Is JDK 21 on PATH (jpackage.exe), and is the app closed?
pause
