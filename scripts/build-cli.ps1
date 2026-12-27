# Builds the command-line jars and copies them into dist/.
# The CLI jar's manifest names the core jar, so the two must sit in the same folder.
# Run from the repository root: powershell -ExecutionPolicy Bypass -File scripts\build-cli.ps1

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    # Use mvn from PATH if it is there, otherwise the Maven install in the user profile.
    $mvn = if (Get-Command mvn -ErrorAction SilentlyContinue) { "mvn" } else {
        Join-Path $env:USERPROFILE "tools\apache-maven-3.9.9\bin\mvn.cmd"
    }
    & $mvn -B -DskipTests -pl torrential-cli -am package
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }

    $dist = Join-Path $root "dist"
    New-Item -ItemType Directory -Force -Path $dist | Out-Null
    Copy-Item "torrential-core\target\torrential-core-*.jar" $dist -Force
    Copy-Item "torrential-cli\target\torrential-cli-*.jar" $dist -Force
    Write-Output "Built into $dist"
    Get-ChildItem $dist -Filter *.jar | ForEach-Object { Write-Output ("  " + $_.Name) }
} finally {
    Pop-Location
}
