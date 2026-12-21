@echo off
setlocal
cd /d "%~dp0"
call gradlew.bat --console=plain -q jar
if errorlevel 1 goto failed
if not defined MINDUSTRY_JAR if exist local.properties (
    for /f "tokens=1,* delims==" %%i in (local.properties) do if "%%i"=="mindustryJar" set "MINDUSTRY_JAR=%%j"
)
if not defined MINDUSTRY_JAR set "MINDUSTRY_JAR=%CD%\libs\desktop.jar"
if not exist "%MINDUSTRY_JAR%" goto failed
set "JRE=java"
if defined JAVA_HOME set "JRE=%JAVA_HOME%\bin\java.exe"
"%JRE%" -cp "build\libs\planet-pvp.jar;%MINDUSTRY_JAR%" planetpvp.host.PlanetHost "%CD%\planet-data" %1
if not errorlevel 1 exit /b 0
:failed
echo Host failed. Check JDK 17, local.properties and the console messages.
pause
exit /b 1
