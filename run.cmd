@echo off
chcp 65001 >nul
cd /d "%~dp0"

if not exist "target\nous-desktop.jar" (
  echo Jar not found, building...
  call mvn -q -DskipTests package || goto :error
)

java -Dfile.encoding=UTF-8 -jar "target\nous-desktop.jar" %*
goto :eof

:error
echo.
echo Build failed. Is Maven installed and on PATH?
pause
