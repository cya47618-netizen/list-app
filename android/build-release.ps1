$ErrorActionPreference = "Stop"

$android = $PSScriptRoot
$app = Join-Path $android "app"
$signingDir = Join-Path $env:LOCALAPPDATA "List\signing"
$keystore = Join-Path $signingDir "list-release.p12"
$protectedPassword = Join-Path $signingDir "store-password.dpapi"
$alias = "list-release"
$bundledJdk = Get-ChildItem -LiteralPath (Join-Path $env:LOCALAPPDATA "ListBuild") `
    -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue | Select-Object -First 1
if (!$bundledJdk) { throw "JDK 17 was not found. Install JDK 17 for Android builds." }
$env:JAVA_HOME = $bundledJdk.FullName
$env:PATH = (Join-Path $env:JAVA_HOME "bin") + ";" + $env:PATH

if (!(Test-Path $signingDir)) {
    New-Item -ItemType Directory -Force -Path $signingDir | Out-Null
}

$keytool = Get-Command keytool.exe -ErrorAction SilentlyContinue
$keytoolPath = $null
if (!$keytool) {
    $bundledKeytool = Join-Path $env:LOCALAPPDATA "ListBuild\jdk-17.0.21.1+2\bin\keytool.exe"
    if (Test-Path $bundledKeytool) {
        $keytoolPath = $bundledKeytool
    } else {
        throw "keytool was not found. Install JDK 17 and add it to PATH."
    }
} else {
    $keytoolPath = $keytool.Source
}

if (!(Test-Path $keystore)) {
    $random = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($random) } finally { $rng.Dispose() }
    $password = [Convert]::ToBase64String($random).TrimEnd("=").Replace("+", "-").Replace("/", "_")
    $env:LIST_RELEASE_STORE_PASSWORD = $password
    $env:LIST_RELEASE_KEY_PASSWORD = $password
    try {
        & $keytoolPath -genkeypair -noprompt -alias $alias -keyalg RSA -keysize 3072 `
            -validity 10000 -dname "CN=List App, OU=Release, O=List, C=CN" `
            -storetype PKCS12 -keystore $keystore `
            -storepass:env LIST_RELEASE_STORE_PASSWORD -keypass:env LIST_RELEASE_KEY_PASSWORD
        if ($LASTEXITCODE -ne 0) { throw "Release keystore creation failed." }
        $securePassword = ConvertTo-SecureString $password -AsPlainText -Force
        ConvertFrom-SecureString $securePassword | Set-Content -Path $protectedPassword -Encoding ASCII
        $securePassword.Dispose()
    } finally {
        $password = $null
        Remove-Item Env:\LIST_RELEASE_STORE_PASSWORD,Env:\LIST_RELEASE_KEY_PASSWORD -ErrorAction SilentlyContinue
    }
} elseif (!(Test-Path $protectedPassword)) {
    throw "Keystore exists but the local DPAPI password is missing; refusing to replace the key."
}

$encrypted = Get-Content -Path $protectedPassword -Raw
$securePassword = ConvertTo-SecureString $encrypted.Trim()
$passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePassword)
try {
    $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)
    $env:LIST_RELEASE_STORE_PASSWORD = $password
    $env:LIST_RELEASE_KEY_PASSWORD = $password
    $env:LIST_RELEASE_KEY_ALIAS = $alias
    $env:LIST_RELEASE_KEYSTORE = $keystore

    $gradle = Get-Command gradle.bat -ErrorAction SilentlyContinue
    $gradlePath = $null
    if (!$gradle) {
        $bundledGradle = Join-Path $env:LOCALAPPDATA "ListBuild\gradle-8.7\bin\gradle.bat"
        if (Test-Path $bundledGradle) {
            $gradlePath = $bundledGradle
        } else {
            throw "Gradle 8.7 was not found. Install Gradle or add gradle to PATH."
        }
    } else {
        $gradlePath = $gradle.Source
    }

    $sdk = $env:ANDROID_SDK_ROOT
    if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    if (!(Test-Path (Join-Path $sdk "platforms\android-34\android.jar"))) {
        throw "Android SDK Platform 34 is required."
    }
    $env:ANDROID_SDK_ROOT = $sdk
    $env:ANDROID_HOME = $sdk
    $apksigner = Join-Path $sdk "build-tools\34.0.0\apksigner.bat"
    if (!(Test-Path $apksigner)) { throw "Android apksigner was not found." }
    $apk = Join-Path $android "List.apk"
    $previousSigner = $null
    if (Test-Path $apk) {
        $previousSignature = & $apksigner verify --print-certs $apk 2>&1
        if ($LASTEXITCODE -ne 0) { throw "Existing APK signature verification failed." }
        $previousMatch = [regex]::Match(($previousSignature -join "`n"),
            "Signer #1 certificate SHA-256 digest:\s*([0-9a-f]{64})",
            [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
        if (!$previousMatch.Success) { throw "Existing APK signer fingerprint could not be read." }
        $previousSigner = $previousMatch.Groups[1].Value.ToLowerInvariant()
    }

    & $gradlePath -p $android clean testDebugUnitTest assembleRelease --no-daemon `
        --max-workers=1
    if ($LASTEXITCODE -ne 0) { throw "Android tests or release build failed." }

    $builtApk = Join-Path $app "build\outputs\apk\release\app-release.apk"
    if (!(Test-Path $builtApk)) { throw "Signed release APK was not produced." }
    Copy-Item -LiteralPath $builtApk -Destination $apk -Force

    $signatureOutput = & $apksigner verify --verbose --print-certs $apk 2>&1
    if ($LASTEXITCODE -ne 0) { throw "APK signature verification failed." }
    $signatureMatch = [regex]::Match(($signatureOutput -join "`n"),
        "Signer #1 certificate SHA-256 digest:\s*([0-9a-f]{64})",
        [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
    if (!$signatureMatch.Success) { throw "New APK signer fingerprint could not be read." }
    if ($previousSigner -and
        $signatureMatch.Groups[1].Value.ToLowerInvariant() -ne $previousSigner) {
        throw "The rebuilt APK is not signed with the existing release key."
    }
    $signatureOutput

    $aapt = Join-Path $sdk "build-tools\34.0.0\aapt.exe"
    if (!(Test-Path $aapt)) { throw "Android aapt was not found." }
    $manifestDump = & $aapt dump xmltree $apk AndroidManifest.xml 2>&1
    if ($LASTEXITCODE -ne 0) { throw "APK manifest inspection failed." }
    if (($manifestDump -join "`n") -match "OverlayService|BootReceiver|ReminderReceiver|SYSTEM_ALERT_WINDOW|FOREGROUND_SERVICE|RECEIVE_BOOT_COMPLETED") {
        throw "APK still declares a floating widget or startup service."
    }

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead($apk)
    try {
        $names = @($archive.Entries | ForEach-Object { $_.FullName })
        if ($names | Where-Object { $_ -match "(^|/)(plans|state)\.json$" }) {
            throw "APK unexpectedly contains private plan or check-in data."
        }
        if ($names -notcontains "assets/plans.example.json") {
            throw "APK is missing the generic example plan."
        }
        foreach ($asset in @("index.html", "plans.example.json")) {
            $sourcePath = Join-Path $android "..\windows\web\$asset"
            $entry = $archive.GetEntry("assets/$asset")
            if (!$entry) { throw "APK is missing the shared Windows asset: $asset" }
            $sourceBytes = [IO.File]::ReadAllBytes($sourcePath)
            $archiveStream = $entry.Open()
            $memory = New-Object IO.MemoryStream
            try {
                $archiveStream.CopyTo($memory)
                $apkBytes = $memory.ToArray()
            } finally {
                $memory.Dispose()
                $archiveStream.Dispose()
            }
            if ([Convert]::ToBase64String($sourceBytes) -ne [Convert]::ToBase64String($apkBytes)) {
                throw "APK asset does not exactly match the Windows source: $asset"
            }
        }
    } finally {
        $archive.Dispose()
    }
    Get-Item -LiteralPath $apk | Select-Object FullName,Length
} finally {
    Remove-Item Env:\LIST_RELEASE_STORE_PASSWORD,Env:\LIST_RELEASE_KEY_PASSWORD,`
        Env:\LIST_RELEASE_KEY_ALIAS,Env:\LIST_RELEASE_KEYSTORE -ErrorAction SilentlyContinue
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer)
    $securePassword.Dispose()
    $password = $null
}
