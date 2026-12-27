# Builds Torrential as a Windows application with its own Torrential.exe and a bundled Java runtime,
# so it starts without Maven or an installed JDK. Output: dist\Torrential\Torrential.exe
#
# Run from the repository root:  powershell -ExecutionPolicy Bypass -File scripts\package-app.ps1
# Output goes to the dist folder of the main checkout, even when this is run from a git worktree, so builds are not
# left inside a worktree that may be deleted. Pass -OutDir to put them somewhere else.
# Needs JDK 21 or newer with jpackage (JAVA_HOME or PATH) and the Maven cache already filled (builds offline).
#
# If the WiX Toolset 3 is available, it also builds Torrential-<version>.exe, a setup program that installs
# to the user's Programs folder, adds a Start menu entry and a desktop shortcut, and can be uninstalled from
# Windows Settings. WiX is looked for on PATH, then in %USERPROFILE%\tools\wix314 (the portable zip from
# github.com/wixtoolset/wix3/releases, unzipped there). Without WiX only the app folder is made.
# Pass -SkipSetup to build the app folder only.
#
# CODE SIGNING (optional). Windows 11's Smart App Control blocks unsigned programs, so a build meant to be installed on
# such a machine must be signed with a certificate from a certificate authority Microsoft trusts. Give ONE of:
#   -CertThumbprint <hex>   a certificate (with its private key) in the Windows certificate store, for example one on a
#                           hardware token; Windows asks for the token's PIN while signing.
#   -PfxFile <file.pfx>     a certificate file. The password is read from the TORRENTIAL_PFX_PASSWORD environment
#                           variable, never from the command line, which PowerShell keeps in its history.
#   -SignCommand "<cmd>"    your certificate vendor's own signing tool, for keys that live in a cloud service
#                           (Azure Trusted Signing, DigiCert KeyLocker, SSL.com eSigner and the like). "{file}" is replaced
#                           with the file's path, for example:  -SignCommand "signtool sign /dlib ... {file}"
# -TimestampUrl (default http://timestamp.digicert.com) adds a trusted time to each signature, so it stays valid after
# the certificate expires; -NoTimestamp skips that. With signing on, the script signs every program file in the app folder
# that is not already signed, and makes a signed Torrential-<version>.msi in place of the .exe setup: the .exe setup
# unpacks an unsigned MSI of its own at run time, which Smart App Control would block again.
param(
    [switch]$SkipSetup,
    [string]$OutDir,
    [string]$CertThumbprint,
    [string]$PfxFile,
    [string]$SignCommand,
    [string]$TimestampUrl = "http://timestamp.digicert.com",
    [switch]$NoTimestamp
)

# Maven and the JDK tools print warnings on stderr; PowerShell 5 would treat those as errors under "Stop".
$ErrorActionPreference = "Continue"

# ---------------------------------------------------------------------------------------------- signing helpers
$signing = [bool]($CertThumbprint -or $PfxFile -or $SignCommand)
if (@($CertThumbprint, $PfxFile, $SignCommand | Where-Object { $_ }).Count -gt 1) {
    throw "Use only one of -CertThumbprint, -PfxFile and -SignCommand."
}

# The certificate is found, and checked, before the long build starts, so a mistake costs seconds and not minutes.
$cert = $null
if ($PfxFile) {
    if (-not (Test-Path $PfxFile)) { throw "Certificate file not found: $PfxFile" }
    if (-not $env:TORRENTIAL_PFX_PASSWORD) {
        throw "Set the TORRENTIAL_PFX_PASSWORD environment variable to the .pfx password. It is not taken on the command line."
    }
    $cert = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 -ArgumentList $PfxFile, $env:TORRENTIAL_PFX_PASSWORD
} elseif ($CertThumbprint) {
    $wanted = $CertThumbprint -replace "\s", ""
    $cert = Get-ChildItem Cert:\CurrentUser\My, Cert:\LocalMachine\My -ErrorAction SilentlyContinue |
        Where-Object { $_.Thumbprint -eq $wanted } | Select-Object -First 1
    if (-not $cert) { throw "No certificate with thumbprint $wanted in the CurrentUser or LocalMachine personal store." }
}
if ($cert) {
    if (-not $cert.HasPrivateKey) { throw "The certificate has no private key available here, so it cannot sign." }
    $uses = @($cert.EnhancedKeyUsageList | ForEach-Object { $_.ObjectId })
    if ($uses.Count -gt 0 -and ($uses -notcontains "1.3.6.1.5.5.7.3.3")) { throw "That certificate is not meant for code signing." }
    if ($cert.NotAfter -lt (Get-Date)) { throw "That certificate expired on $($cert.NotAfter)." }
    Write-Output "Signing with: $($cert.Subject), valid until $($cert.NotAfter.ToString('yyyy-MM-dd'))"
}

function Test-Signed([string]$Path) {
    return [bool](Get-AuthenticodeSignature -FilePath $Path).SignerCertificate
}

function Add-Signature([string]$Path) {
    # jpackage marks the launcher read-only, and a read-only file cannot be signed.
    $item = Get-Item -LiteralPath $Path
    if ($item.IsReadOnly) { $item.IsReadOnly = $false }
    if ($SignCommand) {
        & cmd /c ($SignCommand -replace "\{file\}", ('"' + $Path + '"'))
        if ($LASTEXITCODE -ne 0) { throw "The signing command failed for $Path" }
    } else {
        $options = @{ FilePath = $Path; Certificate = $cert; HashAlgorithm = "SHA256" }
        if (-not $NoTimestamp) { $options.TimestampServer = $TimestampUrl }
        $result = Set-AuthenticodeSignature @options
        if (-not $result.SignerCertificate) { throw "Could not sign ${Path}: $($result.StatusMessage)" }
    }
    # Trust the file, not the tool's exit code: a file with no signature afterwards must stop the build.
    if (-not (Test-Signed $Path)) { throw "$Path still has no signature after signing." }
}

# Signs the program files in a folder that carry no signature yet. Files that are already signed, such as the Java runtime's
# own, keep their publisher's signature.
function Add-SignaturesToFolder([string]$Folder) {
    $unsigned = @(Get-ChildItem $Folder -Recurse -File -Include *.exe, *.dll | Where-Object { -not (Test-Signed $_.FullName) })
    Write-Output ("Signing {0} unsigned program files in {1}..." -f $unsigned.Count, $Folder)
    foreach ($file in $unsigned) { Add-Signature $file.FullName }
}

# ---------------------------------------------------------------------------------------------------- the build
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    $mvn = if (Get-Command mvn -ErrorAction SilentlyContinue) { "mvn" } else {
        Join-Path $env:USERPROFILE "tools\apache-maven-3.9.9\bin\mvn.cmd"
    }
    $jpackage = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\jpackage.exe"))) {
        Join-Path $env:JAVA_HOME "bin\jpackage.exe"
    } else { (Get-Command jpackage -ErrorAction Stop).Source }
    $jdeps = Join-Path (Split-Path -Parent $jpackage) "jdeps.exe"

    # In a linked worktree the shared .git folder sits in the main checkout; its parent is where builds belong.
    if (-not $OutDir) {
        $common = (& git rev-parse --path-format=absolute --git-common-dir) 2>$null
        $mainRoot = if ($common) { Split-Path -Parent ($common -replace "/", "\") } else { $root }
        $OutDir = Join-Path $mainRoot "dist"
    }
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

    # jpackage versions are numbers only, so "0.1.0-SNAPSHOT" becomes "0.1.0".
    $version = ([xml](Get-Content "pom.xml")).project.version -replace "-.*$", ""

    # Quiet the JVM warnings Maven itself prints on newer JDKs (they are about Maven's own libraries, not this app).
    $jdkMajor = [int](((& $jpackage --version) -split "\.")[0])
    $mavenOptsBefore = $env:MAVEN_OPTS
    $env:MAVEN_OPTS = "$env:MAVEN_OPTS --enable-native-access=ALL-UNNAMED" + $(if ($jdkMajor -ge 23) { " --sun-misc-unsafe-memory-access=allow" } else { "" })

    Write-Output "Building the jars..."
    & $mvn -o -B -q -DskipTests -pl torrential-gui -am package
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }

    $work = Join-Path $OutDir "build"
    $libs = Join-Path $work "libs"
    $fx = Join-Path $work "javafx"
    Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path $libs, $fx | Out-Null

    # The app's own jars go on the class path; the JavaFX jars stay outside it and go on the module path.
    Get-ChildItem "torrential-core\target\torrential-core-*.jar", "torrential-gui\target\torrential-gui-*.jar" |
        Where-Object { $_.Name -notmatch "sources|javadoc|tests" } | Copy-Item -Destination $libs
    & $mvn -o -B -q -pl torrential-gui dependency:copy-dependencies "-DoutputDirectory=$fx" -DincludeScope=runtime "-DincludeGroupIds=org.openjfx"
    if ($LASTEXITCODE -ne 0) { throw "Could not collect the JavaFX jars" }
    $guiJar = (Get-ChildItem $libs -Filter "torrential-gui-*.jar").Name

    # Which Java modules the app needs, worked out from its own code, plus the ones JavaFX and HTTPS reach for.
    $cp = (Get-ChildItem $libs, $fx -Filter *.jar | ForEach-Object { $_.FullName }) -join ";"
    $found = & $jdeps --multi-release 21 --ignore-missing-deps --print-module-deps -cp $cp (Join-Path $libs $guiJar) (Join-Path $libs (Get-ChildItem $libs -Filter "torrential-core-*.jar").Name)
    $modules = (($found -split ",") + @("java.base", "java.desktop", "java.logging", "java.prefs", "java.net.http", "java.naming", "java.xml", "jdk.unsupported") |
        ForEach-Object { $_.Trim() } | Where-Object { $_ } | Sort-Object -Unique) -join ","
    Write-Output "Java modules: $modules"

    $dest = $OutDir
    $description = "A BitTorrent client"
    $vendor = "Vikas Dubey"
    Remove-Item (Join-Path $dest "Torrential") -Recurse -Force -ErrorAction SilentlyContinue
    $common = @(
        "--name", "Torrential", "--app-version", $version, "--vendor", $vendor,
        "--description", $description,
        "--icon", (Join-Path $root "torrential-gui\src\main\resources\icons\torrential.ico"),
        "--input", $libs, "--main-jar", $guiJar, "--main-class", "com.vikasdubey.torrential.gui.Main",
        "--add-modules", $modules,
        "--app-content", $fx,
        "--java-options", '--module-path "$APPDIR\..\javafx" --add-modules javafx.controls',
        # Tells Preferences which program to register for magnet links: this exe itself.
        "--java-options", '-Dtorrential.launcher="$APPDIR\..\Torrential.exe"',
        "--dest", $dest
    )
    Write-Output "Making the app folder..."
    & $jpackage --type app-image @common
    if ($LASTEXITCODE -ne 0) { throw "jpackage failed" }
    Write-Output "Built $dest\Torrential\Torrential.exe"

    if ($signing) { Add-SignaturesToFolder (Join-Path $dest "Torrential") }

    if (-not $SkipSetup) {
        $wix = Join-Path $env:USERPROFILE "tools\wix314"
        if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue) -and (Test-Path (Join-Path $wix "candle.exe"))) {
            # jpackage finds WiX only through PATH, so add it for this run alone.
            $env:PATH = "$wix;$env:PATH"
        }
        if (Get-Command candle.exe -ErrorAction SilentlyContinue) {
            # jpackage marks its output read-only, so it cannot overwrite the previous build's file. Remove old ones first.
            $setupExe = Join-Path $dest "Torrential-$version.exe"
            $setupMsi = Join-Path $dest "Torrential-$version.msi"
            Remove-Item $setupExe, $setupMsi -Force -ErrorAction SilentlyContinue
            if ((Test-Path $setupExe) -or (Test-Path $setupMsi)) {
                throw "Cannot replace the previous setup in $dest. Close the setup program if it is open, then run this again."
            }
            # The upgrade id is fixed so that a newer setup replaces an older install instead of sitting beside it.
            $setupOptions = @("--win-per-user-install", "--win-menu", "--win-menu-group", "Torrential", "--win-shortcut",
                "--win-dir-chooser", "--win-upgrade-uuid", "18f7d90d-02e3-4331-9322-3360ec0a8436")
            if ($signing) {
                Write-Output "WiX found; making the signed installer (.msi) from the signed app folder..."
                & $jpackage --type msi --app-image (Join-Path $dest "Torrential") --name Torrential --app-version $version `
                    --vendor $vendor --description $description --dest $dest @setupOptions
                if ($LASTEXITCODE -ne 0) { throw "jpackage (installer) failed" }
                Add-Signature $setupMsi
                Write-Output "Built and signed $setupMsi"
            } else {
                Write-Output "WiX found; making the setup program..."
                & $jpackage --type exe @common @setupOptions
                if ($LASTEXITCODE -ne 0) { throw "jpackage (setup program) failed" }
                Write-Output "Built the setup program in $dest (unsigned: Windows 11 Smart App Control may block it)"
            }
        } else {
            Write-Output "WiX Toolset 3 not found (PATH or $wix), so no setup program was made."
        }
    }

    if ($signing) {
        Write-Output "Signatures:"
        foreach ($file in @((Join-Path $dest "Torrential\Torrential.exe"), (Join-Path $dest "Torrential-$version.msi"))) {
            if (Test-Path $file) {
                $s = Get-AuthenticodeSignature -FilePath $file
                Write-Output ("  {0}: {1}, signer {2}" -f (Split-Path -Leaf $file), $s.Status, $s.SignerCertificate.Subject)
            }
        }
        Write-Output "  Status 'Valid' means Windows trusts the signer. 'UnknownError' or 'NotTrusted' means signed, but by a certificate Windows does not trust (a self-signed test certificate, for instance); Smart App Control will still block it."
    }
} finally {
    Pop-Location
    $env:MAVEN_OPTS = $mavenOptsBefore
    if ($cert) { $cert.Reset() }
    # The intermediate jars are only needed while building.
    if ($work) { Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue }
}
