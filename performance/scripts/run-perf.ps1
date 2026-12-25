<#
.SYNOPSIS
  Runs one JMeter scenario of issue #47 in non-GUI mode against the isolated perf environment.
.EXAMPLE
  ./performance/scripts/run-perf.ps1 -Scenario S1
  ./performance/scripts/run-perf.ps1 -Scenario S3 -Profile full -Threads 100
  ./performance/scripts/run-perf.ps1 -Reset
#>
param(
    [ValidateSet('S1', 'S2', 'S3', 'S4', 'S5', 'S7', 'S8')] [string] $Scenario,
    [ValidateSet('baseline', 'full')] [string] $Profile = 'baseline',
    [Alias('Host')] [string] $TargetHost = '127.0.0.1',
    [int] $Port = 0,
    [int] $Threads = 0,
    [int] $Duration = 0,
    [string[]] $Prop = @(),
    [switch] $NoReset,
    [switch] $Reset,
    [string] $JMeter = ''
)
$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$python = (Get-Command python -ErrorAction SilentlyContinue).Source
if (-not $python) { throw 'Python 3 is required (standard library only).' }
if ($Reset) { & $python (Join-Path $root 'performance\scripts\perfctl.py') reset; exit $LASTEXITCODE }
if (-not $Scenario) { throw 'Pass -Scenario S1..S8.' }
$cliArgs = @((Join-Path $root 'performance\scripts\perfctl.py'), 'run', '--scenario', $Scenario, '--profile', $Profile, '--host', $TargetHost)
if ($Port -gt 0) { $cliArgs += @('--port', $Port) }
if ($Threads -gt 0) { $cliArgs += @('--threads', $Threads) }
if ($Duration -gt 0) { $cliArgs += @('--duration', $Duration) }
foreach ($p in $Prop) { $cliArgs += @('--prop', $p) }
if ($NoReset) { $cliArgs += '--no-reset' }
if ($JMeter) { $cliArgs += @('--jmeter', $JMeter) }
& $python @cliArgs
exit $LASTEXITCODE
