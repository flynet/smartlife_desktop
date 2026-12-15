@echo off
chcp 65001 >nul
cd /d "%~dp0"

rem The jar is Java 25 bytecode; the check mode itself does not load JavaFX.
if not defined NOUS_JDK set "NOUS_JDK=C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot"
if not exist "%NOUS_JDK%\bin\java.exe" (
  echo JDK 25 not found: %NOUS_JDK%
  echo Set NOUS_JDK to a JDK 25 folder.
  goto :error
)
set "JAVA_HOME=%NOUS_JDK%"
set "PATH=%JAVA_HOME%\bin;%PATH%"

if not exist "target\nous-desktop.jar" (
  echo Jar not found, building...
  call mvn -q -DskipTests package || goto :error
)

"%NOUS_JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -jar "target\nous-desktop.jar" check
goto :eof

:error
echo.
echo Build failed. Is Maven installed and on PATH, and is JDK 25 present?
pause
