@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"

set "APP=Nous"
set "ICON=src\resources\ComfyUI-dpmpp_sde-5.0-10-2024-10-24 19-09-43-1702.ico"
rem ffmpeg is bundled next to Nous.exe: Java has no H.264/MPEG-TS decoder, and the
rem app-image is meant to run on a machine that has no ffmpeg of its own
set "FFMPEG_DIR=D:\ffmpeg\bin"

rem JavaFX 27 is Java 25 bytecode (class file 69), so Maven and the jlink/jpackage
rem tools must be JDK 25. Override the location with NOUS_JDK.
if not defined NOUS_JDK set "NOUS_JDK=C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot"
if not exist "%NOUS_JDK%\bin\jpackage.exe" (
  echo JDK 25 with jpackage.exe not found: %NOUS_JDK%
  echo Set NOUS_JDK to a JDK 25 folder.
  goto :error
)
set "JAVA_HOME=%NOUS_JDK%"
set "PATH=%JAVA_HOME%\bin;%PATH%"

rem JavaFX is not in the fat jar, so jdeps and jlink read it from the local Maven
rem repository. The jars with the -win classifier carry the native libraries.
set "FX_VER=27.0.1"
set "FX=%USERPROFILE%\.m2\repository\org\openjfx"
set "FXMP=%FX%\javafx-base\%FX_VER%\javafx-base-%FX_VER%-win.jar;%FX%\javafx-graphics\%FX_VER%\javafx-graphics-%FX_VER%-win.jar;%FX%\javafx-controls\%FX_VER%\javafx-controls-%FX_VER%-win.jar;%FX%\javafx-media\%FX_VER%\javafx-media-%FX_VER%-win.jar;%FX%\javafx-web\%FX_VER%\javafx-web-%FX_VER%-win.jar;%FX%\jdk-jsobject\%FX_VER%\jdk-jsobject-%FX_VER%-win.jar"

if not exist "%FX%\javafx-web\%FX_VER%\javafx-web-%FX_VER%-win.jar" (
  echo JavaFX %FX_VER% jars not found in %FX%
  echo Run "mvn -q -DskipTests package" once to download them.
  goto :error
)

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
mkdir "dist\input" >nul || goto :error
copy /b "target\nous-desktop.jar" "dist\input\" >nul || goto :error

set "MODULES="
for /f "usebackq delims=" %%m in (`jdeps --multi-release 25 --module-path "%FXMP%" --print-module-deps "target\nous-desktop.jar"`) do set "MODULES=%%m"
if not defined MODULES goto :error
rem jdeps does not report the TLS provider java.net.http needs for EC key exchange
set "MODULES=%MODULES%,jdk.crypto.ec"
echo modules: %MODULES%

echo [3/4] app image: jlink runtime + %APP%.exe with the app icon
rem jpackage refuses a destination that exists, so the old image is removed first; a retry
rem covers a handle that is released a moment after the app closes
if exist "dist\%APP%" rmdir /s /q "dist\%APP%"
if exist "dist\%APP%" rmdir /s /q "dist\%APP%"
rem --module-path is what jlink uses to find the JavaFX modules; --add-modules puts
rem them into the runtime image; the java-options resolve them in the boot layer and
rem grant the native access JavaFX's WebKit needs on JDK 25 and later.
jpackage --type app-image --input "dist\input" --main-jar nous-desktop.jar --main-class nous.App ^
  --name "%APP%" --dest "dist" --icon "%ICON%" --vendor "Nous" ^
  --module-path "%FXMP%" ^
  --add-modules "%MODULES%" ^
  --java-options "-Dfile.encoding=UTF-8" ^
  --java-options "--enable-native-access=javafx.graphics,javafx.web,javafx.media" ^
  --java-options "--add-modules=javafx.controls,javafx.web" ^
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
echo   dist\%APP%\runtime\bin\java.exe --add-modules=javafx.controls,javafx.web -jar dist\%APP%\app\nous-desktop.jar check
goto :eof

:error
echo.
echo Build failed. Is JDK 25 installed (set NOUS_JDK), and is the app closed?
pause
