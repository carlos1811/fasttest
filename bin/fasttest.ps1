# FastTest launcher (PowerShell) — java -jar, sin .exe propio
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Jar = Join-Path $Root "target\fasttest-0.1.0.jar"

if (-not (Test-Path $Jar)) {
    Write-Error "No existe $Jar. Compila: mvn -q -f `"$Root\pom.xml`" package"
}

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
& $java -jar $Jar @args
exit $LASTEXITCODE
