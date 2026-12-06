@echo off
setlocal
REM FastTest launcher (Windows) — sin .exe propio; usa java -jar
set "SCRIPT_DIR=%~dp0"
set "ROOT=%SCRIPT_DIR%.."
set "JAR=%ROOT%\target\fasttest-0.1.0.jar"

if not exist "%JAR%" (
  echo error: no existe %JAR%
  echo Compila primero: mvn -q -f "%ROOT%\pom.xml" package
  exit /b 1
)

if "%JAVA_HOME%"=="" (
  java -jar "%JAR%" %*
) else (
  "%JAVA_HOME%\bin\java.exe" -jar "%JAR%" %*
)
exit /b %ERRORLEVEL%
