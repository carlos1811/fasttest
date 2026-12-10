# Auditoría argLine: unit tests + JVM real con blob largo de --add-opens (el fallo Unrecognized option).
$ErrorActionPreference = "Continue"
$Root = Split-Path -Parent $PSScriptRoot
$Mvn = Get-ChildItem -Path "$env:USERPROFILE\.m2\wrapper\dists\apache-maven-3.9*\*\*\bin\mvn.cmd" -ErrorAction SilentlyContinue |
    Select-Object -First 1 -ExpandProperty FullName
if (-not $Mvn) {
    Write-Error "no hay Maven 3.9+ en ~/.m2/wrapper/dists"
    exit 1
}
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    $env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot"
}
$Java = Join-Path $env:JAVA_HOME "bin\java.exe"
function Invoke-Mvn {
    param([string[]]$MavenArgs)
    $null = & $Mvn -f (Join-Path $Root "pom.xml") @MavenArgs 2>&1
    return [int]$LASTEXITCODE
}
$Report = [ordered]@{
    ok = $false
    unit_ok = $false
    jvm_argfile_ok = $false
    demo_surefire_ok = $false
    legacy_cache_ok = $false
    testJvmArgs_count = $null
    testJvmArgs_max_len = $null
    errors = @()
}
function Add-Err([string]$m) { $script:Report.errors += $m; Write-Host "ERROR: $m" -ForegroundColor Red }

Write-Host "== mvn test (SurefireConfig) =="
$code = Invoke-Mvn @("-q", "test")
if ($code -ne 0) {
    Add-Err "mvn test falló (exit $code)"
} else {
    $Report.unit_ok = $true
}

Write-Host "== package =="
$code = Invoke-Mvn @("-q", "package", "-DskipTests")
if ($code -ne 0) { Add-Err "mvn package falló (exit $code)"; $Report | ConvertTo-Json -Depth 5; exit 1 }
$Jar = Join-Path $Root "dist\fasttest.jar"

# JVM real: argfile con ~15 --add-opens (simulando project.json mal troceado → expandido)
Write-Host "== JVM @argfile con muchos --add-opens =="
$pkgs = @(
    "java.lang","java.lang.invoke","java.lang.reflect","java.io","java.net",
    "java.nio","java.util","java.util.concurrent","java.time","java.text",
    "java.math","java.security","sun.nio.ch","sun.security.util","java.util.stream"
)
$blob = ($pkgs | ForEach-Object { "--add-opens java.base/$_=ALL-UNNAMED" }) -join " "
$Work = Join-Path $env:TEMP ("ft-argline-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $Work | Out-Null
try {
    # Expandir como FastTest (vía un mini chequeo: cada flag en su línea)
    $argfile = Join-Path $Work "java.args"
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($p in $pkgs) {
        $lines.Add("--add-opens")
        $lines.Add("java.base/$p=ALL-UNNAMED")
    }
    $lines.Add("-version")
    $lines | Set-Content -Path $argfile -Encoding ascii
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $out = & $Java "@$argfile" 2>&1 | Out-String
    $ErrorActionPreference = $prev
    if ($out -match "Unrecognized option") {
        Add-Err "JVM rechazó argfile bien troceado: $out"
    } elseif ($LASTEXITCODE -ne 0 -and $out -notmatch "version") {
        Add-Err "java @argfile falló: $out"
    } else {
        $Report.jvm_argfile_ok = $true
    }

    # Control negativo: un solo argv con todo el blob → debe fallar (documenta el bug original)
    $bad = Join-Path $Work "bad.args"
    # En argfile, una línea = un argv; comillas hacen que sea un solo argv con espacios
    Set-Content -Path $bad -Value ("`"$blob`"") -Encoding ascii
    $ErrorActionPreference = "Continue"
    $badOut = & $Java "@$bad" -version 2>&1 | Out-String
    $ErrorActionPreference = $prev
    if ($badOut -notmatch "Unrecognized option") {
        Add-Err "control negativo: esperaba Unrecognized option con blob en un argv; got: $badOut"
    } else {
        Write-Host "OK control negativo: blob en un argv → Unrecognized option"
    }
} finally {
    Remove-Item -Recurse -Force $Work -ErrorAction SilentlyContinue
}

$Demo = Join-Path $Root "fixtures\demo-surefire"
Write-Host "== demo-surefire init + run =="
Remove-Item -Recurse -Force (Join-Path $Demo "target"), (Join-Path $Demo ".fasttest") -ErrorAction SilentlyContinue
$init = & $Java -jar $Jar init --project $Demo 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { Add-Err "init demo-surefire: $init" }
else {
    $state = Get-Content (Join-Path $Demo ".fasttest\project.json") -Raw | ConvertFrom-Json
    $args = @($state.testJvmArgs)
    $Report.testJvmArgs_count = $args.Count
    $Report.testJvmArgs_max_len = ($args | Measure-Object -Property Length -Maximum).Maximum
    Write-Host "testJvmArgs ($($args.Count)):"
    $args | ForEach-Object { Write-Host ("  len={0} {1}" -f $_.Length, $_) }
    if ($Report.testJvmArgs_max_len -gt 200) {
        Add-Err "testJvmArgs tiene un elemento demasiado largo (max=$($Report.testJvmArgs_max_len)); probable mal troceo"
    }
    $jammed = $args | Where-Object { $_ -match '\s--?[A-Za-z]' }
    if ($jammed) {
        Add-Err "testJvmArgs con opciones embebidas: $($jammed -join ' | ')"
    }
    $hasOpens = ($args -contains "--add-opens") -and ($args -contains "java.base/java.lang=ALL-UNNAMED")
    if (-not $hasOpens) { Add-Err "faltan --add-opens troceados en project.json" }

    $run = & $Java -jar $Jar run GreetingServiceTest --project $Demo --json 2>&1 | Out-String
    $s = $run.IndexOf("{"); $e = $run.LastIndexOf("}")
    if ($s -lt 0) { Add-Err "run sin JSON: $run" }
    else {
        $o = $run.Substring($s, $e - $s + 1) | ConvertFrom-Json
        if (-not $o.ok) { Add-Err ("demo-surefire ok=false: " + ($o.failures | ConvertTo-Json -Compress)) }
        else { $Report.demo_surefire_ok = $true }
    }
}

Write-Host "== caché legacy (un blob ~950 chars, como el bug real) =="
$state = Get-Content (Join-Path $Demo ".fasttest\project.json") -Raw | ConvertFrom-Json
# Mismos opens/exports que exige GreetingServiceTest + relleno hasta ~950 chars
$real = @(
    "java.lang","java.lang.invoke","java.lang.reflect","java.io","java.net",
    "java.nio","java.util","java.util.concurrent","java.time","java.text",
    "java.math","java.security","java.util.stream","java.util.regex","java.util.function",
    "java.lang.ref","java.nio.charset","java.nio.file","java.util.zip","java.util.jar"
)
$legacyBlob = (($real | ForEach-Object { "--add-opens java.base/$_=ALL-UNNAMED" }) -join " ")
$legacyBlob += " --add-exports java.base/sun.nio.ch=ALL-UNNAMED"
Write-Host "legacy blob length=$($legacyBlob.Length)"
if ($legacyBlob.Length -lt 900) { Add-Err "legacy blob demasiado corto ($($legacyBlob.Length)); ajustar relleno" }
$agent = ($state.testJvmArgs | Where-Object { $_ -like "-javaagent:*" } | Select-Object -First 1)
# Un solo elemento con todo: reproduce project.json roto del usuario
$state.testJvmArgs = @($legacyBlob, $agent, "-Xshare:off")
($state | ConvertTo-Json -Depth 8) | Set-Content (Join-Path $Demo ".fasttest\project.json") -Encoding UTF8
$run2 = & $Java -jar $Jar run GreetingServiceTest --project $Demo --json 2>&1 | Out-String
$s = $run2.IndexOf("{"); $e = $run2.LastIndexOf("}")
if ($s -lt 0) { Add-Err "legacy run sin JSON: $run2" }
elseif ($run2 -match "Unrecognized option") { Add-Err "legacy blob no expandido: $run2" }
else {
    $o = $run2.Substring($s, $e - $s + 1) | ConvertFrom-Json
    if (-not $o.ok) { Add-Err ("legacy ok=false: " + ($o.failures | ConvertTo-Json -Compress)) }
    else { $Report.legacy_cache_ok = $true }
}

$Report.ok = $Report.unit_ok -and $Report.jvm_argfile_ok -and $Report.demo_surefire_ok -and $Report.legacy_cache_ok -and ($Report.errors.Count -eq 0)
$Report | ConvertTo-Json -Depth 5
if (-not $Report.ok) { exit 1 }
exit 0
