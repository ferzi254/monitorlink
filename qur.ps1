# Builds both applications without Gradle:  .\qur.ps1        (APK qovluğuna yazır)
#                                           .\qur.ps1 -Test  (yalnız kompüterdəki testlər)
param([switch]$Test, [ValidateSet('telefon', 'monitor')][string[]]$Only = @('monitor', 'telefon'))

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = 'D:\Android\jdk17\bin'
$sdk = 'D:\Android\sdk'
$tools = "$sdk\build-tools\35.0.1"
$androidJar = "$sdk\platforms\android-35\android.jar"
$work = Join-Path $env:TEMP 'monitorlink-build'

function Invoke-Tool([string]$exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($exe)) xəta verdi ($LASTEXITCODE)" }
}

# javac and d8 read long file lists from a file; paths contain spaces, so they are quoted.
function Write-ArgFile([string]$path, [string[]]$files) {
    $lines = $files | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }
    [IO.File]::WriteAllLines($path, $lines, (New-Object Text.UTF8Encoding $false))
}

function Get-Sources([string[]]$dirs) {
    $dirs | ForEach-Object { Get-ChildItem -LiteralPath $_ -Recurse -File -Filter *.java } | ForEach-Object { $_.FullName }
}

function New-CleanDir([string]$path) {
    if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Recurse -Force }
    New-Item -ItemType Directory -Force $path | Out-Null
}

if ($Test) {
    $out = "$work\test"
    New-CleanDir $out
    $src = @(Get-Sources "$root\ortaq\java") + @("$root\telefon\java\az\monitorlink\phone\BrowserServer.java", "$root\monitor\java\az\monitorlink\car\Adb.java") + @(Get-Sources "$root\test")
    Write-ArgFile "$out\src.txt" $src
    Invoke-Tool "$jdk\javac.exe" @('-encoding', 'UTF-8', '-d', $out, "@$out\src.txt")
    foreach ($t in 'LinkTest', 'az.monitorlink.car.AdbTest', 'az.monitorlink.phone.BrowserTest') {
        Invoke-Tool "$jdk\java.exe" @('-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-cp', $out, $t, "$root\telefon\assets\index.html")
    }
    return
}

# The same key must sign every version, otherwise Android refuses to install an update.
$keystore = "$root\imza\monitorlink.keystore"
if (-not (Test-Path -LiteralPath $keystore)) {
    New-Item -ItemType Directory -Force "$root\imza" | Out-Null
    Invoke-Tool "$jdk\keytool.exe" @('-genkeypair', '-keystore', $keystore, '-storepass', 'monitorlink', '-alias', 'app',
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10950', '-dname', 'CN=MonitorLink')
}

New-Item -ItemType Directory -Force "$root\APK" | Out-Null
$names = @{ telefon = 'MonitorLink-Telefon.apk'; monitor = 'MonitorLink-Monitor.apk' }

foreach ($app in $Only) {
    $dir = "$root\$app"
    $out = "$work\$app"
    New-CleanDir $out
    New-Item -ItemType Directory "$out\gen", "$out\classes", "$out\dex" | Out-Null
    [xml]$manifest = Get-Content -LiteralPath "$dir\AndroidManifest.xml" -Encoding UTF8
    $min = $manifest.manifest.'uses-sdk'.minSdkVersion

    Invoke-Tool "$tools\aapt2.exe" @('compile', '--dir', "$dir\res", '-o', "$out\res.zip")
    $link = @('link', '-o', "$out\base.apk", '-I', $androidJar, '--manifest', "$dir\AndroidManifest.xml", '--java', "$out\gen")
    if ($app -eq 'telefon') {
        # The phone carries the monitor application and offers it to Android monitors for download.
        New-Item -ItemType Directory "$out\assets" | Out-Null
        Copy-Item -LiteralPath "$root\APK\$($names.monitor)" "$out\assets\monitor.apk"
        $link += @('-A', "$dir\assets", '-A', "$out\assets")
    }
    Invoke-Tool "$tools\aapt2.exe" ($link + "$out\res.zip")

    Write-ArgFile "$out\src.txt" (Get-Sources "$root\ortaq\java", "$root\ortaq\android", "$dir\java", "$out\gen")
    Invoke-Tool "$jdk\javac.exe" @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options', '-Xlint:-deprecation', '-nowarn',
        '-bootclasspath', "$androidJar;$tools\core-lambda-stubs.jar", '-d', "$out\classes", "@$out\src.txt")

    Invoke-Tool "$jdk\jar.exe" @('cf', "$out\classes.jar", '-C', "$out\classes", '.')
    Invoke-Tool "$jdk\java.exe" @('-cp', "$tools\lib\d8.jar", 'com.android.tools.r8.D8', '--release', '--min-api', $min,
        '--lib', $androidJar, '--output', "$out\dex", "$out\classes.jar")
    Invoke-Tool "$jdk\jar.exe" @('uf', "$out\base.apk", '-C', "$out\dex", 'classes.dex')

    $apk = "$root\APK\$($names[$app])"
    Invoke-Tool "$tools\zipalign.exe" @('-f', '4', "$out\base.apk", "$out\aligned.apk")
    Invoke-Tool "$jdk\java.exe" @('-jar', "$tools\lib\apksigner.jar", 'sign', '--ks', $keystore, '--ks-pass', 'pass:monitorlink',
        '--v4-signing-enabled', 'false', '--out', $apk, "$out\aligned.apk")
    Invoke-Tool "$jdk\java.exe" @('-jar', "$tools\lib\apksigner.jar", 'verify', $apk)
    '{0}: {1:N0} KB' -f $apk, ((Get-Item -LiteralPath $apk).Length / 1KB)
}
