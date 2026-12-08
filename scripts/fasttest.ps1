# FastTest launcher (PowerShell) — dist/fasttest.jar (plugin) o target/*.jar (dev)
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Jar = Join-Path $Root "dist\fasttest.jar"
if (-not (Test-Path $Jar)) {
    $candidates = Get-ChildItem (Join-Path $Root "target") -Filter "fasttest-*.jar" -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending
    if ($candidates) { $Jar = $candidates[0].FullName }
}
if (-not (Test-Path $Jar)) {
    Write-Error "No existe dist/fasttest.jar ni target/fasttest-*.jar. Compila: mvn -q -f `"$Root\pom.xml`" package"
}

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
& $java -jar $Jar @args
exit $LASTEXITCODE
