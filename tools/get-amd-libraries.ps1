# Copies AMD's FidelityFX libraries out of a DualRDNA release jar, so the mod can be built.
param([Parameter(Mandatory)][string]$Jar)
$ErrorActionPreference = 'Stop'
$expected = [ordered]@{
    'amd_fidelityfx_denoiser_dx12.dll'      = '4ca5182d5c8a855441e0c82673716e4776f9afcfadfdb4225d2fc6113b0f853c'
    'amd_fidelityfx_framegeneration_vk.dll' = 'd002dabff8c5e71eaa715fc99438cd4dc81230262a7897b16bc402efec3498b4'
    'amd_fidelityfx_loader_dx12.dll'        = 'e2191d3c0828be45eb8affd4e3ec0378f2293adc345b772a7170edcf3b021ecb'
    'amd_fidelityfx_loader_vk.dll'          = '38a56a01fb3565c0757d9f5c1e4e69de4b65e5f2e5769b323b200dc1f142bab9'
    'amd_fidelityfx_upscaler_vk.dll'        = '4a7e895af6e0b615d40a84d59eb8c2b1054ad91cdd0c739567940270d51bdab7'
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$target = (Resolve-Path (Join-Path $PSScriptRoot '..\src\client\resources\fsr')).Path
$zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Jar).Path)
try {
    foreach ($name in $expected.Keys) {
        $entry = $zip.GetEntry("fsr/$name")
        if (-not $entry) { throw "$name is not in this jar. Use a DualRDNA 1.11.0 release jar." }
        $file = Join-Path $target $name
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $file, $true)
        if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $expected[$name]) {
            Remove-Item -LiteralPath $file
            throw "$name is not the expected version."
        }
        Write-Output "Copied $name"
    }
} finally { $zip.Dispose() }
