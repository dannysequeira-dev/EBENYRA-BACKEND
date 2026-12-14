# Thin PowerShell entry point: all logic lives in scripts/graphify.sh. Usage: pwsh scripts/graphify.ps1 status|update|rebuild|query ... (see scripts/graphify.sh)
# The exit code of the shell script is returned unchanged.
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'lib/Find-GitSh.ps1')
$sh = Find-GitSh
& $sh (Join-Path $PSScriptRoot 'graphify.sh') @args
exit $LASTEXITCODE
