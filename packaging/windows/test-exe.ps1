# Run on a clean Windows x64 runner with the installer and ZIP in build/dist.
$ErrorActionPreference = 'Stop'
$version = if ($env:PULSE_VERSION) { $env:PULSE_VERSION } else { '1.2.0' }
$dist = Join-Path $PSScriptRoot '../../build/dist'
$installer = (Resolve-Path (Join-Path $dist "Pulse-$version-windows-x64.exe")).Path
$archive = (Resolve-Path (Join-Path $dist "pulse-$version-windows-x64.zip")).Path
$installed = Join-Path $env:LOCALAPPDATA 'Pulse'
$portable = Join-Path ([System.IO.Path]::GetTempPath()) "Pulse portable $([guid]::NewGuid())"
$registry = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse'

if ((Test-Path $installed) -or (Test-Path $registry)) {
    throw 'Use a clean Windows account for the Pulse installer smoke test.'
}

function Assert-SelfTest($lines, $exitCode) {
    $lines | Write-Host
    if ($exitCode -ne 0 -or -not ($lines -match '^SELFTEST PASS')) {
        throw "Packaged selftest failed (exit $exitCode)."
    }
}

try {
    $install = Start-Process -FilePath $installer -ArgumentList '/S' -Wait -PassThru
    if ($install.ExitCode -ne 0 -or -not (Test-Path $registry)) {
        throw "Installer failed (exit $($install.ExitCode))."
    }
    $shortcut = Join-Path ([Environment]::GetFolderPath('Programs')) 'Pulse\Pulse.lnk'
    if (-not (Test-Path $shortcut)) { throw 'Pulse Start menu shortcut was not created.' }
    $link = (New-Object -ComObject WScript.Shell).CreateShortcut($shortcut)
    if ($link.TargetPath -ine (Join-Path $installed 'runtime\bin\javaw.exe')) {
        throw "Unexpected Start menu shortcut target: $($link.TargetPath)"
    }
    $output = & (Join-Path $installed 'pulse.cmd') --selftest
    Assert-SelfTest $output $LASTEXITCODE

    Expand-Archive -LiteralPath $archive -DestinationPath $portable
    $output = & (Join-Path $portable 'pulse.cmd') --selftest
    Assert-SelfTest $output $LASTEXITCODE
} finally {
    if (Test-Path $portable) { Remove-Item -LiteralPath $portable -Recurse -Force }
    $uninstaller = Join-Path $installed 'Uninstall.exe'
    if (Test-Path $uninstaller) {
        $uninstall = Start-Process -FilePath $uninstaller -ArgumentList '/S' -Wait -PassThru
        if ($uninstall.ExitCode -ne 0 -or (Test-Path $registry) -or (Test-Path $installed)) {
            throw "Uninstaller did not clean up (exit $($uninstall.ExitCode))."
        }
    }
}
