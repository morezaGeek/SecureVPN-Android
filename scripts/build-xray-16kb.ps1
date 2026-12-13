param(
    [Parameter(Mandatory=$true)][string]$XraySource,
    [Parameter(Mandatory=$true)][string]$NativeTools,
    [Parameter(Mandatory=$true)][string]$OutputJniLibs,
    [Parameter(Mandatory=$true)][string]$SymbolsDir
)
$ErrorActionPreference = 'Stop'

if ($NativeTools.Contains(' ')) {
    if (-not ('SecureVpnBuild.NativePath' -as [type])) {
        Add-Type 'using System; using System.Text; using System.Runtime.InteropServices; namespace SecureVpnBuild { public static class NativePath { [DllImport("kernel32.dll", CharSet=CharSet.Unicode)] public static extern uint GetShortPathName(string path, StringBuilder result, uint length); } }'
    }
    $shortPath = New-Object System.Text.StringBuilder 32768
    if ([SecureVpnBuild.NativePath]::GetShortPathName($NativeTools, $shortPath, 32768) -eq 0) { throw 'Cannot resolve NDK short path' }
    $NativeTools = $shortPath.ToString()
}

$env:GOPATH = Join-Path $NativeTools 'gopath'
$env:GOMODCACHE = Join-Path $NativeTools 'gomodcache'
$env:GOCACHE = Join-Path $NativeTools 'gocache-xray'
$env:GOTOOLCHAIN = 'local'
$ndkBin = Join-Path $NativeTools 'android-ndk-r30\toolchains\llvm\prebuilt\windows-x86_64\bin'
$goExe = Join-Path $NativeTools 'go\bin\go.exe'
$llvmObjcopy = Join-Path $ndkBin 'llvm-objcopy.exe'
$llvmStrip = Join-Path $ndkBin 'llvm-strip.exe'

$targets = @(
    @{ Abi='arm64-v8a';   GoArch='arm64'; GoArm='';  Cc='aarch64-linux-android26-clang.cmd' },
    @{ Abi='armeabi-v7a'; GoArch='arm';   GoArm='7'; Cc='armv7a-linux-androideabi26-clang.cmd' },
    @{ Abi='x86';         GoArch='386';   GoArm='';  Cc='i686-linux-android26-clang.cmd' },
    @{ Abi='x86_64';      GoArch='amd64'; GoArm='';  Cc='x86_64-linux-android26-clang.cmd' }
)

$linkFlags = '-R 16384 -s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384'
$rawLinkFlags = '-checklinkname=0 -R 16384 -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384'

Push-Location -LiteralPath $XraySource
try {
    foreach ($t in $targets) {
        $abi = $t.Abi
        $outDir = Join-Path $OutputJniLibs $abi
        $symDir = Join-Path $SymbolsDir $abi
        New-Item -ItemType Directory -Force -Path $outDir, $symDir | Out-Null

        $rawOut = Join-Path $symDir 'libxray.so.raw'
        $symOut = Join-Path $symDir 'libxray.so.sym'
        $finalOut = Join-Path $outDir 'libxray.so'

        $env:GOOS = 'android'
        $env:GOARCH = $t.GoArch
        if ($t.GoArm) { $env:GOARM = $t.GoArm } else { Remove-Item Env:GOARM -ErrorAction SilentlyContinue }
        $env:CGO_ENABLED = '1'
        $env:CC = Join-Path $ndkBin $t.Cc
        $env:CGO_LDFLAGS = '-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384'

        Write-Host "Building libxray.so for $abi ($($t.GoArch))..."
        & $goExe build -v -trimpath -buildvcs=false -ldflags $rawLinkFlags -o $rawOut ./main
        if ($LASTEXITCODE -ne 0) { throw "Xray build failed for $abi" }

        & $llvmObjcopy --only-keep-debug $rawOut $symOut
        if ($LASTEXITCODE -ne 0) { throw "llvm-objcopy failed for $abi" }

        & $llvmStrip --strip-unneeded -o $finalOut $rawOut
        if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed for $abi" }

        Remove-Item -Force $rawOut -ErrorAction SilentlyContinue
        $size = (Get-Item $finalOut).Length
        Write-Host "Ready $abi/libxray.so ($size bytes)"
    }
} finally {
    Pop-Location
}
