@echo off
setlocal
REM FastTest launcher (Windows) — usa dist\fasttest.jar (plugin) o target\*.jar (dev)
set "SCRIPT_DIR=%~dp0"
set "ROOT=%SCRIPT_DIR%.."
set "JAR="

if exist "%ROOT%\dist\fasttest.jar" set "JAR=%ROOT%\dist\fasttest.jar"
if not defined JAR if exist "%ROOT%\target\fasttest-0.2.0.jar" set "JAR=%ROOT%\target\fasttest-0.2.0.jar"
if not defined JAR (
  for %%F in ("%ROOT%\target\fasttest-*.jar") do if not defined JAR set "JAR=%%~fF"
)

if not defined JAR (
  echo error: no se encontro dist\fasttest.jar ni target\fasttest-*.jar
  echo Compila: mvn -q -f "%ROOT%\pom.xml" package
  echo Luego: copy /Y "%ROOT%\target\fasttest-*.jar" "%ROOT%\dist\fasttest.jar"
  exit /b 1
)

if "%JAVA_HOME%"=="" (
  java -jar "%JAR%" %*
) else (
  "%JAVA_HOME%\bin\java.exe" -jar "%JAR%" %*
)
exit /b %ERRORLEVEL%
