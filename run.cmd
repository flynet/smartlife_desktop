@echo off
chcp 65001 >nul
cd /d "%~dp0"

rem JavaFX 27 is Java 25 bytecode, so the app and Maven both need JDK 25.
if not defined NOUS_JDK set "NOUS_JDK=C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot"
if not exist "%NOUS_JDK%\bin\java.exe" (
  echo JDK 25 not found: %NOUS_JDK%
  echo Set NOUS_JDK to a JDK 25 folder.
  goto :error
)
set "JAVA_HOME=%NOUS_JDK%"
set "PATH=%JAVA_HOME%\bin;%PATH%"

set "FX_VER=27.0.1"
set "FX=%USERPROFILE%\.m2\repository\org\openjfx"
set "FXMP=%FX%\javafx-base\%FX_VER%\javafx-base-%FX_VER%-win.jar;%FX%\javafx-graphics\%FX_VER%\javafx-graphics-%FX_VER%-win.jar;%FX%\javafx-controls\%FX_VER%\javafx-controls-%FX_VER%-win.jar;%FX%\javafx-media\%FX_VER%\javafx-media-%FX_VER%-win.jar;%FX%\javafx-web\%FX_VER%\javafx-web-%FX_VER%-win.jar;%FX%\jdk-jsobject\%FX_VER%\jdk-jsobject-%FX_VER%-win.jar"

if not exist "target\nous-desktop.jar" (
  echo Jar not found, building...
  call mvn -q -DskipTests package || goto :error
)

"%NOUS_JDK%\bin\java.exe" --module-path "%FXMP%" --add-modules javafx.controls,javafx.web ^
  --enable-native-access=javafx.graphics,javafx.web,javafx.media ^
  -Dfile.encoding=UTF-8 -jar "target\nous-desktop.jar" %*
goto :eof

:error
echo.
echo Build failed. Is Maven installed and on PATH, and is JDK 25 present?
pause
