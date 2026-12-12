# Thin PowerShell entry point: all logic lives in scripts/pull-checked.sh. Usage: pwsh scripts/pull-checked.ps1
# The exit code of the shell script is returned unchanged.
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'lib/Find-GitSh.ps1')
$sh = Find-GitSh
& $sh (Join-Path $PSScriptRoot 'pull-checked.sh') @args
exit $LASTEXITCODE
