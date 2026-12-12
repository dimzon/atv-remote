# Сборка injector.dex: javac (android.jar) -> jar -> d8 -> classpath-ресурс core-protocol.
# Запуск из корня репозитория: pwsh tools/injector/build.ps1
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$sdk = $null
foreach ($candidate in @($env:ANDROID_HOME, 'C:\Users\User\Android\Sdk')) {
    if ($candidate -and (Test-Path (Join-Path $candidate 'platforms\android-36\android.jar'))) {
        $sdk = $candidate
        break
    }
}
if (-not $sdk) { throw 'Android SDK (android-36) not found: set ANDROID_HOME or fix local.properties' }
$androidJar = Join-Path $sdk 'platforms\android-36\android.jar'
$d8 = Join-Path $sdk 'build-tools\36.0.0\d8.bat'

$build = Join-Path $PSScriptRoot 'build'
if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force (Join-Path $build 'classes') | Out-Null
New-Item -ItemType Directory -Force (Join-Path $build 'out') | Out-Null

$src = Join-Path $PSScriptRoot 'src\io\github\dimzon\atvremote\injector\Main.java'
& javac --release 8 -cp $androidJar -d (Join-Path $build 'classes') $src
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

& jar cf (Join-Path $build 'injector.jar') -C (Join-Path $build 'classes') .
if ($LASTEXITCODE -ne 0) { throw 'jar failed' }

& $d8 --output (Join-Path $build 'out') (Join-Path $build 'injector.jar')
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

$resources = Join-Path $root 'core-protocol\src\main\resources'
New-Item -ItemType Directory -Force $resources | Out-Null
Copy-Item (Join-Path $build 'out\classes.dex') (Join-Path $resources 'injector.bin') -Force
$size = (Get-Item (Join-Path $resources 'injector.bin')).Length
Write-Host "injector.bin -> core-protocol/src/main/resources/injector.bin ($size bytes)"
