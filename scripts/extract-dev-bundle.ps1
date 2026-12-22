<#
.SYNOPSIS
Extract or upgrade the flex-odbc developer bundle under flex-odbc-dev.

.DESCRIPTION
The bundle ships the prebuilt conformance harness, mock sidecar,
flex_odbc_test.dll, test-data, proto, docs, and sample sources. Extracting it
to the unversioned flex-odbc-dev directory lets Java developers run the
harness without a Rust toolchain or the flex-odbc target directory.

.PARAMETER ZipPath
Path to flex-odbc-<version>-dev-x64.zip.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ZipPath
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$target = Join-Path $repoRoot 'flex-odbc-dev'
$zip = (Resolve-Path -LiteralPath $ZipPath -ErrorAction Stop).Path
if (-not (Test-Path -LiteralPath $zip -PathType Leaf)) {
    throw "bundle zip not found: $zip"
}

New-Item -ItemType Directory -Force -Path $target | Out-Null
Expand-Archive -LiteralPath $zip -DestinationPath $target -Force

Write-Host "Extracted $zip -> $target"
