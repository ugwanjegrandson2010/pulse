Name:           pulse
Version:        1.2.0
Release:        1%{?dist}
Summary:        Hardware inspector and real-time system monitor
License:        MIT
URL:            https://github.com/ugwanjegrandson2010/pulse
BuildArch:      noarch
# A desktop launch requires the AWT libraries omitted by the headless RPM.
Requires:       (java-17-openjdk or java-21-openjdk or java-25-openjdk)

Source0:        pulse.jar
Source1:        dev.pulse.monitor.desktop
Source2:        dev.pulse.monitor.svg

%description
Pulse reports hardware specifications (CPU, memory, GPU, storage, network,
firmware) and monitors CPU, memory, disk, network, GPU and battery in real time,
with local history, process inspection and user-owned backup and sync.

This build is unsigned. Verify it against the published SHA256SUMS.

%prep
# Nothing to unpack: the fat jar is the source payload.

%build
# Nothing to compile: the jar is built by Gradle before rpmbuild runs.

%install
install -d %{buildroot}%{_datadir}/java/pulse
install -m 0644 %{SOURCE0} %{buildroot}%{_datadir}/java/pulse/pulse.jar

install -d %{buildroot}%{_bindir}
cat > %{buildroot}%{_bindir}/pulse <<'LAUNCH'
#!/bin/sh
set -e
JAVA_BIN="${PULSE_JAVA:-java}"
exec "$JAVA_BIN" -Xmx512m -Dfile.encoding=UTF-8 \
  -Dpulse.data="${PULSE_DATA:-$HOME/.local/share/pulse}" \
  -jar /usr/share/java/pulse/pulse.jar "$@"
LAUNCH
chmod 0755 %{buildroot}%{_bindir}/pulse

install -d %{buildroot}%{_datadir}/applications
install -m 0644 %{SOURCE1} %{buildroot}%{_datadir}/applications/dev.pulse.monitor.desktop

install -d %{buildroot}%{_datadir}/icons/hicolor/scalable/apps
install -m 0644 %{SOURCE2} %{buildroot}%{_datadir}/icons/hicolor/scalable/apps/dev.pulse.monitor.svg

%files
%{_datadir}/java/pulse/pulse.jar
%{_bindir}/pulse
%{_datadir}/applications/dev.pulse.monitor.desktop
%{_datadir}/icons/hicolor/scalable/apps/dev.pulse.monitor.svg

%changelog
* Tue Dec 1 2026 Pulse maintainers <maintainers@pulse.invalid> - 1.2.0-1
- Android app: seven Compose screens, refcounted 2 s sampling, a foreground
  service, a real-time home-screen widget, a persistent SQLite store, the
  shared alert rules and an optional Shizuku process tier. Release APKs are
  signed; instrumented tests pass at API 26 and 36 in CI.
- Instrumented test names are camelCase (DEX below 040 rejects spaces).
* Sat Nov 28 2026 Pulse maintainers <maintainers@pulse.invalid> - 1.1.0-1
- Headless terminal interface (`pulse --tui`): six screens over the same pipeline,
  auto-selected when there is no display; 14-check selftest.
- Portable core: the SQLite store and the HTTP remotes moved into their own
  modules, so `:core` no longer needs JDBC or java.net.http.
- Demo mode no longer writes synthetic samples into real history.
- Signed apt and pacman repositories, plus an AUR PKGBUILD.

* Thu Nov 26 2026 Pulse maintainers <maintainers@pulse.invalid> - 1.0.0-1
- First release: hardware specifications, real-time monitoring, local history,
  process inspection, insights, alerts, backup and folder sync.
