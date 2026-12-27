# Builds the modules, then starts the JavaFX front end.
# Extra arguments are passed to the app, e.g.: run-gui.ps1 --demo
# Uses mvn from PATH, else Maven from %USERPROFILE%\tools\apache-maven-3.9.9, else $env:MAVEN_HOME.
# The first run downloads OpenJFX from Maven Central.
Set-Location (Join-Path $PSScriptRoot '..')

$mvn = (Get-Command mvn.cmd -ErrorAction SilentlyContinue).Source
if (-not $mvn) {
    $candidates = @(
        (Join-Path $env:USERPROFILE 'tools\apache-maven-3.9.9\bin\mvn.cmd'),
        $(if ($env:MAVEN_HOME) { Join-Path $env:MAVEN_HOME 'bin\mvn.cmd' })
    )
    $mvn = $candidates | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
}
if (-not $mvn) {
    Write-Error 'Maven not found. Put mvn on PATH, or set MAVEN_HOME to your Maven folder.'
    exit 1
}

& $mvn -q install -DskipTests
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
if ($args.Count -gt 0) {
    & $mvn -pl torrential-gui javafx:run "-Djavafx.args=$($args -join ' ')"
} else {
    & $mvn -pl torrential-gui javafx:run
}
