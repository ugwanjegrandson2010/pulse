# Builds the Windows installer. Run on Windows with JDK 17+ on PATH.
#
#   powershell -ExecutionPolicy Bypass -File packaging/windows/build-msi.ps1
#
# jpackage needs WiX 3.x on PATH for --type msi. When WiX is missing the script
# falls back to a portable app-image zip, which is still a runnable artifact.
# The MSI is unsigned in v1.1.0; sign it after building if a certificate exists.

$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot "..\..")
Set-Location $root

$version = if ($env:PULSE_VERSION) { $env:PULSE_VERSION } else { "1.1.0" }
$dist = Join-Path $root "build\dist"
New-Item -ItemType Directory -Force -Path $dist | Out-Null

$gradle = if ($env:PULSE_GRADLE) { $env:PULSE_GRADLE } else { "gradle" }
& $gradle --no-daemon --console=plain :app-desktop:fatJar
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }

$jar = Join-Path $root "app-desktop\build\libs\pulse-$version.jar"
if (-not (Test-Path $jar)) { throw "Missing $jar" }

$input = Join-Path $dist "jpackage-input"
Remove-Item -Recurse -Force $input -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $input | Out-Null
Copy-Item $jar (Join-Path $input "pulse.jar")

$icon = Join-Path $root "assets\icons\pulse.ico"
$hasWix = $null -ne (Get-Command candle.exe -ErrorAction SilentlyContinue) -and
          $null -ne (Get-Command light.exe -ErrorAction SilentlyContinue)

if ($hasWix) {
  $args = @(
    "--type", "msi",
    "--name", "Pulse",
    "--app-version", $version,
    "--vendor", "Pulse maintainers",
    "--description", "Hardware inspector and real-time system monitor",
    "--input", $input,
    "--main-jar", "pulse.jar",
    "--main-class", "dev.pulse.app.MainKt",
    "--java-options", "-Xmx512m",
    "--dest", $dist,
    "--win-menu",
    "--win-shortcut",
    "--win-per-user-install"
  )
  if (Test-Path $icon) { $args += @("--icon", $icon) }
  & jpackage @args
  if ($LASTEXITCODE -ne 0) { throw "jpackage msi failed" }
  Write-Host "wrote $dist\Pulse-$version.msi"
} else {
  Write-Warning "WiX not found; building a portable app-image instead of an MSI."
  $image = Join-Path $dist "Pulse"
  Remove-Item -Recurse -Force $image -ErrorAction SilentlyContinue
  $args = @(
    "--type", "app-image",
    "--name", "Pulse",
    "--app-version", $version,
    "--vendor", "Pulse maintainers",
    "--input", $input,
    "--main-jar", "pulse.jar",
    "--main-class", "dev.pulse.app.MainKt",
    "--java-options", "-Xmx512m",
    "--dest", $dist
  )
  if (Test-Path $icon) { $args += @("--icon", $icon) }
  & jpackage @args
  if ($LASTEXITCODE -ne 0) { throw "jpackage app-image failed" }
  Compress-Archive -Path $image -DestinationPath (Join-Path $dist "pulse-$version-windows-x64.zip") -Force
  Write-Host "wrote $dist\pulse-$version-windows-x64.zip"
}
