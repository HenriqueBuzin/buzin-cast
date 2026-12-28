param([string]$StoreDirectory)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot

# The canonical PNGs are drawn in one place by GenerateBrandAssets.swift and
# checked into the repository. Export them byte-for-byte on Windows; rendering
# the wordmark with a different platform/font would produce different artwork.
if ($StoreDirectory) {
    $sourceRoot = Join-Path $repo 'store/amazon/images'
    New-Item -ItemType Directory -Path $StoreDirectory -Force | Out-Null
    $destinationRoot = (Resolve-Path -LiteralPath $StoreDirectory).ProviderPath
    foreach ($name in @('icon-512.png','icon-114.png','fire-tv-icon-1280x720.png','fire-tv-background-1920x1080.png')) {
        $source = [IO.Path]::GetFullPath((Join-Path $sourceRoot $name))
        $target = [IO.Path]::GetFullPath((Join-Path $destinationRoot $name))
        if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
            throw "Missing canonical artwork: $source. Regenerate via GenerateBrandAssets.swift on macOS."
        }
        if (-not [String]::Equals($source, $target, [StringComparison]::OrdinalIgnoreCase)) {
            Copy-Item -LiteralPath $source -Destination $target -Force
        }
    }
    Write-Output 'Exported the checked-in canonical Buzin Cast artwork.'
    return
}

if ($PSVersionTable.PSEdition -eq 'Core' -and $IsMacOS -and (Get-Command swift -ErrorAction SilentlyContinue)) {
    & swift (Join-Path $PSScriptRoot 'GenerateBrandAssets.swift')
    if ($LASTEXITCODE -ne 0) { throw 'Canonical brand renderer failed.' }
    return
}

throw 'Artwork regeneration now uses CoreGraphics/CoreText on macOS: swift tools/GenerateBrandAssets.swift. The generated PNGs are checked in; use -StoreDirectory to export them unchanged on Windows.'
