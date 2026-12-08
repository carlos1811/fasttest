# Smoke: simula harness (cwd != proyecto) y comprueba init + run --json
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Demo = Join-Path $Root "fixtures\demo-java"
$Launcher = Join-Path $Root "scripts\fasttest.cmd"
$Report = [ordered]@{
    ok = $false
    java = $null
    jar = $null
    init_ok = $false
    run_ok = $false
    java_release = $null
    maven_repo = $null
    tests_succeeded = $null
    openapi_ok = $false
    lombok_ok = $false
    surefire_ok = $false
    affected_ok = $false
    multi_ok = $false
    errors = @()
}
$DemoOpenApi = Join-Path $Root "fixtures\demo-openapi"
$DemoLombok = Join-Path $Root "fixtures\demo-lombok"
$DemoSurefire = Join-Path $Root "fixtures\demo-surefire"
$DemoMulti = Join-Path $Root "fixtures\demo-multi"

function Add-Err([string]$m) { $script:Report.errors += $m }

$javaCmd = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    Join-Path $env:JAVA_HOME "bin\java.exe"
} else {
    "java"
}
try {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $verLines = & $javaCmd -version 2>&1
    $ErrorActionPreference = $prev
    $Report.java = ($verLines | ForEach-Object { "$_" } | Where-Object { $_.Trim() } | Select-Object -First 1)
    if (-not $Report.java) { Add-Err "java -version no produjo salida" }
} catch {
    Add-Err "java no disponible: $_"
}

$jarDist = Join-Path $Root "dist\fasttest.jar"
if (Test-Path $jarDist) {
    $Report.jar = $jarDist
} else {
    Add-Err "falta dist/fasttest.jar (necesario para plugin/marketplace)"
}

if (-not (Test-Path $Demo\pom.xml)) {
    Add-Err "no existe fixtures/demo-java/pom.xml"
}

# cwd artificial (harness)
$Harness = Join-Path $env:TEMP ("fasttest-harness-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $Harness | Out-Null
Push-Location $Harness
try {
    if (-not (Test-Path $Launcher)) { throw "no existe $Launcher" }

    $initOut = & $Launcher init --project $Demo 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) {
        Add-Err "init falló (exit $LASTEXITCODE): $initOut"
    } else {
        $Report.init_ok = $true
        if ($initOut -match "java_release:\s*(\d+)") { $Report.java_release = $Matches[1] }
        if ($initOut -match "maven_repo:\s*(.+)") { $Report.maven_repo = $Matches[1].Trim() }
    }

    $jsonOut = & $Launcher run com.example.demo.CalculatorTest --project $Demo --json 2>&1 | Out-String
    $runCode = $LASTEXITCODE
    if ($runCode -ne 0 -and $runCode -ne 2) {
        Add-Err "run falló (exit $runCode): $jsonOut"
    } else {
        $start = $jsonOut.IndexOf("{")
        $end = $jsonOut.LastIndexOf("}")
        if ($start -lt 0 -or $end -lt $start) {
            Add-Err "run no devolvió JSON: $jsonOut"
        } else {
            $jsonBody = $jsonOut.Substring($start, $end - $start + 1)
            $obj = $jsonBody | ConvertFrom-Json
            $Report.run_ok = [bool]$obj.ok
            $Report.tests_succeeded = $obj.tests_succeeded
            if (-not $obj.ok) {
                Add-Err ("run ok=false failures=" + ($obj.failures | ConvertTo-Json -Compress))
            }
        }
    }

    # Run directo sin init previo (auto init) partiendo de target limpio
    function Test-CleanRun([string]$label, [string]$dir, [string]$test) {
        if (-not (Test-Path (Join-Path $dir "pom.xml"))) { Add-Err "${label}: falta $dir\pom.xml"; return $false }
        Remove-Item -Recurse -Force (Join-Path $dir "target"), (Join-Path $dir ".fasttest") -ErrorAction SilentlyContinue
        $out = & $Launcher run $test --project $dir --json 2>&1 | Out-String
        $s = $out.IndexOf("{"); $e = $out.LastIndexOf("}")
        if ($s -lt 0 -or $e -lt $s) { Add-Err "${label}: run no devolvió JSON: $out"; return $false }
        $o = $out.Substring($s, $e - $s + 1) | ConvertFrom-Json
        if (-not $o.ok) { Add-Err ("$label ok=false failures=" + ($o.failures | ConvertTo-Json -Compress)) }
        return [bool]$o.ok
    }
    # OpenAPI: generate-sources + fuentes generadas
    $Report.openapi_ok = Test-CleanRun "openapi" $DemoOpenApi "com.example.pets.PetRepositoryTest"
    # Lombok + MapStruct en annotationProcessorPaths, release 17, Maven Wrapper del proyecto
    $Report.lombok_ok = Test-CleanRun "lombok" $DemoLombok "com.example.people.PersonMapperTest"
    # JUnit 6 + argLine (agente Mockito), systemPropertyVariables, environmentVariables y cwd
    $Report.surefire_ok = Test-CleanRun "surefire" $DemoSurefire "com.example.greet.GreetingServiceTest"
    # Tras un build limpio no hay cambios pendientes: --affected no ejecuta nada
    $out = & $Launcher run --affected --project $DemoSurefire --json 2>&1 | Out-String
    $s = $out.IndexOf("{"); $e = $out.LastIndexOf("}")
    if ($s -ge 0 -and $e -gt $s) {
        $o = $out.Substring($s, $e - $s + 1) | ConvertFrom-Json
        $Report.affected_ok = [bool]$o.ok -and $o.tests_found -eq 0
        if (-not $Report.affected_ok) { Add-Err "affected: esperaba ok y 0 tests: $out" }
    } else {
        Add-Err "affected: run no devolvió JSON: $out"
    }
    # Multi-módulo: app depende de core (sin instalar); init va por el reactor con -pl app -am
    Remove-Item -Recurse -Force (Join-Path $DemoMulti "core\target"), (Join-Path $DemoMulti "target") -ErrorAction SilentlyContinue
    $Report.multi_ok = Test-CleanRun "multi" (Join-Path $DemoMulti "app") "com.example.multi.app.InvoiceTest"
} catch {
    Add-Err "$_"
} finally {
    Pop-Location
    Remove-Item -Recurse -Force $Harness -ErrorAction SilentlyContinue
}

$Report.ok = $Report.init_ok -and $Report.run_ok -and $Report.openapi_ok -and $Report.lombok_ok -and $Report.surefire_ok -and $Report.affected_ok -and $Report.multi_ok -and ($Report.errors.Count -eq 0)
$Report | ConvertTo-Json -Depth 5
if (-not $Report.ok) { exit 1 }
exit 0
