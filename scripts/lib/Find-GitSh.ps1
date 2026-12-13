# Finds a POSIX sh: Git for Windows ships one next to git.exe; elsewhere sh is on the PATH.
function Find-GitSh {
  $git = (Get-Command git -ErrorAction Stop).Source
  $dir = Split-Path -Parent $git
  for ($i = 0; $i -lt 4 -and $dir; $i++) {
    foreach ($candidate in @('bin/sh.exe', 'usr/bin/sh.exe')) {
      $path = Join-Path $dir $candidate
      if (Test-Path -LiteralPath $path) { return $path }
    }
    $dir = Split-Path -Parent $dir
  }
  $sh = Get-Command sh -ErrorAction SilentlyContinue
  if ($sh) { return $sh.Source }
  throw 'No POSIX sh found: install Git for Windows.'
}
