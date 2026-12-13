# Thin PowerShell entry point: all logic lives in scripts/push-checked.sh. Usage: pwsh scripts/push-checked.ps1 [remote [branch]]
# The exit code of the shell script (a gate's code, or git's) is returned unchanged.
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'lib/Find-GitSh.ps1')
$sh = Find-GitSh
& $sh (Join-Path $PSScriptRoot 'push-checked.sh') @args
exit $LASTEXITCODE
