<#
.SYNOPSIS
Register the flex-odbc-trino sidecar with the installed flex-odbc host.

.DESCRIPTION
Writes the 64-bit ODBCINST.INI driver key for host-launched mode:
ProtocolType=protobuf, SidecarLaunchExecutable=<java.exe>,
SidecarLaunchArgs=-jar "<jar>", and SqlDialect=ansi.

The script is a dry run unless -Apply is passed. -Apply requires an elevated
PowerShell (HKLM write).

.PARAMETER DriverName
Driver key name. Default: flex-odbc-trino (a distinct key, so the installed
flex-odbc sample key and its DSNs are not overwritten). Pass -DriverName
flex-odbc to replace the installed key deliberately.

Note: host 0.1.1 resolves the flex-odbc fallback driver key; per-driver key
resolution (ADR 0032) is a later host feature. With the 0.1.1 host, use
-DriverName flex-odbc (or set FLEX_ODBC_ODBCINST_ROOT to an isolated HKCU
root) for the driver to launch this sidecar.

.PARAMETER JarPath
Path to flex-odbc-trino-sidecar.jar. Default: target\flex-odbc-trino-sidecar.jar
relative to the repository root.

.PARAMETER JavaExe
Path to java.exe. Default: the java on PATH.

.PARAMETER ConfigPath
Optional sidecar properties file passed as --config in SidecarLaunchArgs.

.PARAMETER Apply
Actually write the registry. Without it the script prints the planned values.
#>
[CmdletBinding()]
param(
    [string]$DriverName = 'flex-odbc-trino',
    [string]$JarPath = '',
    [string]$JavaExe = '',
    [string]$ConfigPath = '',
    [switch]$Apply
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($JarPath)) {
    $JarPath = Join-Path $repoRoot 'target\flex-odbc-trino-sidecar.jar'
}
$JarPath = (Resolve-Path -LiteralPath $JarPath -ErrorAction Stop).Path
if (-not (Test-Path -LiteralPath $JarPath -PathType Leaf)) {
    throw "sidecar jar not found: $JarPath"
}

if ([string]::IsNullOrWhiteSpace($JavaExe)) {
    $java = Get-Command java -ErrorAction Stop
    $JavaExe = $java.Source
}
$JavaExe = (Resolve-Path -LiteralPath $JavaExe -ErrorAction Stop).Path

$launchArgs = "-jar `"$JarPath`""
if (-not [string]::IsNullOrWhiteSpace($ConfigPath)) {
    $ConfigPath = (Resolve-Path -LiteralPath $ConfigPath -ErrorAction Stop).Path
    if (-not (Test-Path -LiteralPath $ConfigPath -PathType Leaf)) {
        throw "sidecar config file not found: $ConfigPath"
    }
    $launchArgs = "$launchArgs --config `"$ConfigPath`""
}

$installDir = 'C:\Program Files\flex-odbc'
$hostDll = Join-Path $installDir 'flex_odbc.dll'
$setupDll = Join-Path $installDir 'flex_odbc_setup.dll'
$setupSchema = Join-Path $repoRoot 'config\setup-schema.json'

$keyPath = "HKLM:\SOFTWARE\ODBC\ODBCINST.INI\$DriverName"
$driversPath = 'HKLM:\SOFTWARE\ODBC\ODBCINST.INI\ODBC Drivers'

$values = [ordered]@{
    Driver                  = $hostDll
    Setup                   = $setupDll
    SetupSchema             = $setupSchema
    APILevel                = '1'
    ConnectFunctions        = 'YYN'
    DriverODBCVer           = '03.50'
    FileUsage               = '0'
    SQLLevel                = '0'
    ProtocolType            = 'protobuf'
    SidecarLaunchExecutable = $JavaExe
    SidecarLaunchArgs       = $launchArgs
    SidecarLaunchTimeoutMs  = '30000'
    SidecarIdleTimeoutMs    = '300000'
    TransportMaxCallMs      = '3600000'
    SqlDialect              = 'ansi'
}

$stale = @(
    'TransportEndpoint', 'TransportTlsCert', 'TransportTlsKey',
    'TransportTlsServerName', 'TransportTokenFile', 'TransportIdleTimeoutMs',
    'SidecarCommand', 'TransportType', 'IpcTimeoutMs'
)

if ($DriverName -eq 'flex-odbc') {
    Write-Warning 'DriverName flex-odbc replaces the installed flex-odbc driver key and its DSNs.'
}

Write-Host "Driver key: $keyPath"
foreach ($name in $values.Keys) {
    Write-Host ("  {0,-24} = {1}" -f $name, $values[$name])
}
Write-Host "  (remove stale: $($stale -join ', '))"

if (-not $Apply) {
    Write-Host ''
    Write-Host 'Dry run. Re-run with -Apply from an elevated PowerShell to write the registry.'
    return
}

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw '-Apply requires an elevated PowerShell (HKLM write).'
}

if (-not (Test-Path -LiteralPath $hostDll -PathType Leaf)) {
    throw "flex-odbc host DLL not found: $hostDll"
}

New-Item -Path $keyPath -Force | Out-Null
foreach ($name in $values.Keys) {
    New-ItemProperty -Path $keyPath -Name $name -Value $values[$name] `
        -PropertyType String -Force | Out-Null
}
foreach ($name in $stale) {
    Remove-ItemProperty -Path $keyPath -Name $name -ErrorAction SilentlyContinue
}

New-Item -Path $driversPath -Force | Out-Null
New-ItemProperty -Path $driversPath -Name $DriverName -Value 'Installed' `
    -PropertyType String -Force | Out-Null

Write-Host ''
Write-Host "Registered '$DriverName' for host-launched mode."
