param(
    [Parameter(Mandatory)][string]$Archive,
    [Parameter(Mandatory)][string]$Manifest,
    [Parameter(Mandatory)][string]$Destination
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$lock = ConvertFrom-StringData (Get-Content -LiteralPath $Manifest -Raw)
if ((Get-FileHash -LiteralPath $Archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne $lock['archive.sha256']) {
    throw 'Fingerprint runtime archive SHA-256 mismatch.'
}
$names = @($lock.Keys | Where-Object { $_.StartsWith('file.') } | ForEach-Object { $_.Substring(5) })
if ($names.Count -ne 10) { throw 'Unexpected fingerprint runtime manifest.' }
$archiveRoot = [IO.Path]::GetFileNameWithoutExtension($lock['archive.name'])
$destinationPath = [IO.Path]::GetFullPath($Destination)
if (-not $destinationPath.EndsWith('\fingerprint-qualification-app-resources\windows\fingerprint-runtime', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Destination must be the dedicated qualification resource directory.'
}
for ($ancestor = $destinationPath; $ancestor; $ancestor = [IO.Path]::GetDirectoryName($ancestor)) {
    if (Test-Path -LiteralPath $ancestor) {
        $item = Get-Item -LiteralPath $ancestor -Force
        if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Fingerprint runtime destination has an unsafe ancestor.'
        }
    }
}
$null = [IO.Directory]::CreateDirectory($destinationPath)
$existing = @(Get-ChildItem -LiteralPath $destinationPath -Force)
if ($existing | Where-Object { $_.PSIsContainer -or $_.Attributes -band [IO.FileAttributes]::ReparsePoint -or ($_.Name -notin ($names + 'PROVENANCE.txt')) }) {
    throw 'Unexpected content in fingerprint runtime destination.'
}
foreach ($entry in $existing) { Remove-Item -LiteralPath $entry.FullName }
$zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Archive).Path)
try {
    foreach ($name in $names) {
        if ($name -notmatch '^[a-zA-Z0-9._-]+$') { throw 'Invalid runtime file name.' }
        $entryPath = if ($name -eq 'LICENSE.txt') { "$archiveRoot/$name" } else { "$archiveRoot/bin/$name" }
        $matches = @($zip.Entries | Where-Object FullName -ceq $entryPath)
        if ($matches.Count -ne 1) { throw "Missing or duplicate runtime entry: $name" }
        $target = Join-Path $destinationPath $name
        [IO.Compression.ZipFileExtensions]::ExtractToFile($matches[0], $target)
        if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant() -ne $lock["file.$name"]) {
            throw "Fingerprint runtime file SHA-256 mismatch: $name"
        }
    }
} finally {
    $zip.Dispose()
}

$ffmpeg = Join-Path $destinationPath 'ffmpeg.exe'
$ffprobe = Join-Path $destinationPath 'ffprobe.exe'
$version = (& $ffmpeg -version) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0 -or $version -notmatch '--enable-chromaprint' -or
    $version -notmatch '--enable-gpl' -or $version -notmatch '--enable-version3' -or
    $version -match '--enable-nonfree|--enable-libfdk-aac') { throw 'Unexpected FFmpeg build configuration.' }
$muxers = (& $ffmpeg -hide_banner -muxers) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0 -or $muxers -notmatch '(?m)^\s*E\s+chromaprint\s+') { throw 'Chromaprint muxer missing.' }
$probeVersion = (& $ffprobe -version) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0 -or $probeVersion -notmatch '^ffprobe version n8\.1\.3-1018-g945159fc5b-20261130') {
    throw 'Unexpected FFprobe version.'
}
@(
    'LOCAL QUALIFICATION ONLY. Redistribution has not been approved; complete corresponding source is required.',
    'License: GNU GPL version 3 (LICENSE.txt).',
    "Archive: $($lock['archive.url'])",
    "Archive SHA-256: $($lock['archive.sha256'])",
    "FFmpeg source: $($lock['source.ffmpeg'])",
    "Upstream build recipes and dependency pins: $($lock['source.build'])",
    $version
) | Set-Content -LiteralPath (Join-Path $destinationPath 'PROVENANCE.txt') -Encoding UTF8
Write-Host 'Verified fingerprint runtime prepared for local qualification.'
