$ErrorActionPreference = 'Stop'
# Launcher icons and the TV banner are rendered directly at their native
# dimensions by the single canonical renderer, not rescaled independently.
# Retain this entry point for the older workflow, but never redraw a separate
# launcher palette or replace the reviewed PNGs with resized approximations.
if ($PSVersionTable.PSEdition -eq 'Core' -and $IsMacOS -and (Get-Command swift -ErrorAction SilentlyContinue)) {
    & (Join-Path $PSScriptRoot 'GenerateBrandAssets.ps1')
    return
}
throw 'Launcher PNGs are already generated and checked in. To rebuild all resolutions, run swift tools/GenerateBrandAssets.swift on macOS. Do not resize or recolor them independently on Windows.'
