$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$outDir = Join-Path $root 'build\install\xmpro-desktop\shell'
$cacheDir = Join-Path $root 'build\webview2-pkg'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
New-Item -ItemType Directory -Force -Path $cacheDir | Out-Null

$nupkg = Join-Path $cacheDir 'webview2.nupkg'
$extractDir = Join-Path $cacheDir 'extracted'
if (-not (Test-Path (Join-Path $extractDir 'lib\net462\Microsoft.Web.WebView2.WinForms.dll'))) {
    $url = 'https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/1.0.2903.40/microsoft.web.webview2.1.0.2903.40.nupkg'
    Write-Host "Downloading Microsoft.Web.WebView2 NuGet package..."
    Invoke-WebRequest -Uri $url -OutFile $nupkg -UseBasicParsing
    if (Test-Path $extractDir) { Remove-Item $extractDir -Recurse -Force }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::ExtractToDirectory($nupkg, $extractDir)
}

$coreDll = Join-Path $extractDir 'lib\net462\Microsoft.Web.WebView2.Core.dll'
$wfDll = Join-Path $extractDir 'lib\net462\Microsoft.Web.WebView2.WinForms.dll'
$loaderDll = Join-Path $extractDir 'runtimes\win-x64\native\WebView2Loader.dll'

Copy-Item $coreDll $outDir -Force
Copy-Item $wfDll $outDir -Force
Copy-Item $loaderDll $outDir -Force

$csc = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$src = Join-Path $PSScriptRoot 'XmproShell.cs'
$exe = Join-Path $outDir 'xmpro-shell.exe'
$ico = Join-Path $root 'xmpro.ico'

$cscArgs = @(
    '/nologo',
    '/target:winexe',
    '/platform:x64',
    '/optimize+',
    "/out:$exe",
    '/r:System.Windows.Forms.dll',
    '/r:System.Drawing.dll',
    '/r:System.Net.Http.dll',
    "/r:$outDir\Microsoft.Web.WebView2.Core.dll",
    "/r:$outDir\Microsoft.Web.WebView2.WinForms.dll"
)
if (Test-Path $ico) {
    $cscArgs += "/win32icon:$ico"
}
$cscArgs += $src

& $csc @cscArgs

if ($LASTEXITCODE -ne 0) { throw "csc.exe failed with exit code $LASTEXITCODE" }
Write-Host "Built native WebView2 shell: $exe"
