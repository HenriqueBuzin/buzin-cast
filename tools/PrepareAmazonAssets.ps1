param([Parameter(Mandatory=$true)][string]$CaptureDirectory)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$assetRoot = Join-Path $PSScriptRoot '..\store\amazon\images'
$captureRoot = Join-Path $assetRoot 'screenshots\pt-BR'
New-Item -ItemType Directory -Path $captureRoot -Force | Out-Null

function Export-StorePng([string]$InputPath, [string]$OutputPath, [int]$Width, [int]$Height) {
    $sourceImage = [System.Drawing.Image]::FromFile($InputPath)
    $outputImage = [System.Drawing.Bitmap]::new($Width, $Height, [System.Drawing.Imaging.PixelFormat]::Format24bppRgb)
    $drawing = [System.Drawing.Graphics]::FromImage($outputImage)
    try {
        $drawing.Clear([System.Drawing.ColorTranslator]::FromHtml('#1A1A1A'))
        $drawing.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $drawing.DrawImage($sourceImage, [System.Drawing.Rectangle]::new(0, 0, $Width, $Height))
        $outputImage.Save($OutputPath, [System.Drawing.Imaging.ImageFormat]::Png)
    } finally { $drawing.Dispose(); $outputImage.Dispose(); $sourceImage.Dispose() }
}

$captureNames = @('01-conectar.png','04-ferramentas.png','02-configuracoes.png','03-sobre.png')
foreach ($captureName in $captureNames) {
    if (-not (Test-Path -LiteralPath (Join-Path $CaptureDirectory $captureName) -PathType Leaf)) {
        throw "Missing capture: $captureName. Generate the complete four-screen set first."
    }
}
& (Join-Path $PSScriptRoot 'GenerateBrandAssets.ps1') -StoreDirectory $assetRoot
foreach ($captureName in $captureNames) {
    $capturePath = Join-Path $CaptureDirectory $captureName
    $captureImage = [System.Drawing.Image]::FromFile($capturePath)
    try {
        if ($captureImage.Width -ne 1920 -or $captureImage.Height -ne 1080) { throw "Capture must be native 1920x1080: $captureName" }
    } finally { $captureImage.Dispose() }
    # Native-size re-encoding to RGB24; no cropping, overlays or UI modification.
    Export-StorePng $capturePath (Join-Path $captureRoot $captureName) 1920 1080
}

# The logo-free graphite background is exported with the icons by
# GenerateBrandAssets.ps1 above. Do not redraw it separately here: that would
# risk reviving the previous orbit motif or creating divergent store artwork.
Write-Output 'Amazon assets exported from approved artwork and real Fire TV screenshots.'
