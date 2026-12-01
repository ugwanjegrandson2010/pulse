#!/usr/bin/env python3
"""Resolve the Compose/AndroidX/Shizuku classpath for packaging/android/typecheck.sh.

Gradle cannot resolve this graph without the Android plugin (the artifacts are AARs, not jars),
and `@aar` notation does not follow transitives. So we walk the POM graph ourselves and pull
`classes.jar` out of each AAR — which is exactly what AGP does internally.

Two repositories are tried for every coordinate: Google's Maven (where AndroidX, Compose,
Navigation and Glance live) and Maven Central (where Shizuku, kotlinx and the test stack live).
Neither repository alone has everything this module depends on.

AndroidX POMs express intra-group versions as `${project.version}`, which a naive walk skips, so
the KMP-split artifacts that matter are also listed explicitly as roots.
"""
import io
import os
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

BASES = [
    "https://dl.google.com/dl/android/maven2/",
    "https://repo1.maven.org/maven2/",
]
NS = "{http://maven.apache.org/POM/4.0.0}"

ROOTS = [
    # ---------------------------------------------------------------- what the app declares
    ("androidx.compose.ui", "ui", "1.7.6"),
    ("androidx.compose.foundation", "foundation", "1.7.6"),
    ("androidx.compose.material3", "material3", "1.3.1"),
    ("androidx.compose.runtime", "runtime", "1.7.6"),
    ("androidx.activity", "activity-compose", "1.9.3"),
    ("androidx.lifecycle", "lifecycle-runtime-compose", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-viewmodel-compose", "2.8.7"),
    ("androidx.navigation", "navigation-compose", "2.8.9"),
    ("androidx.glance", "glance", "1.1.1"),
    ("androidx.glance", "glance-appwidget", "1.1.1"),
    ("dev.rikka.shizuku", "api", "13.1.5"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-android", "1.10.2"),
    ("org.jetbrains.kotlinx", "kotlinx-serialization-json", "1.8.1"),
    # ---------------------------------------------------------------- KMP-split artifacts the
    # `${project.version}` placeholders hide from the walk
    ("androidx.activity", "activity", "1.9.3"),
    ("androidx.activity", "activity-android", "1.9.3"),
    ("androidx.lifecycle", "lifecycle-runtime", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-runtime-android", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-common", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-common-jvm", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-viewmodel", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-viewmodel-android", "2.8.7"),
    ("androidx.lifecycle", "lifecycle-viewmodel-savedstate", "2.8.7"),
    ("androidx.savedstate", "savedstate", "1.2.1"),
    ("androidx.savedstate", "savedstate-android", "1.2.1"),
    ("androidx.core", "core", "1.13.1"),
    ("androidx.core", "core-ktx", "1.13.1"),
    ("androidx.compose.ui", "ui-graphics", "1.7.6"),
    ("androidx.compose.ui", "ui-text", "1.7.6"),
    ("androidx.compose.ui", "ui-unit", "1.7.6"),
    ("androidx.compose.ui", "ui-geometry", "1.7.6"),
    ("androidx.compose.ui", "ui-util", "1.7.6"),
    ("androidx.navigation", "navigation-common", "2.8.9"),
    ("androidx.navigation", "navigation-runtime", "2.8.9"),
    ("androidx.navigation", "navigation-compose-android", "2.8.9"),
    ("androidx.glance", "glance-android", "1.1.1"),
    ("androidx.glance", "glance-appwidget-android", "1.1.1"),
    ("androidx.glance", "glance-material3", "1.1.1"),
    # ---------------------------------------------------------------- test stack (typecheck of
    # the test source set): Maven Central only
    ("junit", "junit", "4.13.2"),
    ("org.robolectric", "robolectric", "4.18.1"),
    ("androidx.test", "core-ktx", "1.7.0"),
    ("androidx.test", "core", "1.7.0"),
    ("androidx.test.ext", "junit-ktx", "1.3.0"),
    ("androidx.test.ext", "junit", "1.3.0"),
    ("androidx.test", "runner", "1.7.0"),
    ("androidx.test", "monitor", "1.7.0"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-test", "1.10.2"),
    # Compose UI test (the instrumented smoke test type-checks against these locally too).
    ("androidx.compose.ui", "ui-test-junit4", "1.7.6"),
    ("androidx.compose.ui", "ui-test", "1.7.6"),
    ("androidx.compose.ui", "ui-test-manifest", "1.7.6"),
]

CACHE = os.environ.get("PULSE_AAR_CACHE", os.path.join(os.path.expanduser("~"), ".cache", "pulse-aar"))


def fetch(url: str):
    path = os.path.join(CACHE, re.sub(r"[^A-Za-z0-9._-]", "_", url))
    if os.path.exists(path):
        return open(path, "rb").read()
    try:
        data = urllib.request.urlopen(url, timeout=20).read()
    except Exception:
        return None
    os.makedirs(CACHE, exist_ok=True)
    with open(path, "wb") as fh:
        fh.write(data)
    return data


def fetch_any(path: str, ext: str):
    """Try every repository for one coordinate path; the first hit wins."""
    for base in BASES:
        blob = fetch(f"{base}{path}.{ext}")
        if blob is not None:
            return blob
    return None


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: aar-classpath.py <output-dir>", file=sys.stderr)
        return 2
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)

    seen, queue, aars, jars = set(), list(ROOTS), {}, {}
    tried = 0
    while queue:
        group, artifact, version = queue.pop(0)
        if (group, artifact) in seen:
            continue
        seen.add((group, artifact))
        tried += 1
        if tried % 25 == 0:
            print(f"  … {tried} coordinates, {len(queue)} queued", file=sys.stderr, flush=True)
        path = f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}"
        pom = fetch_any(path, "pom")
        if pom is None:
            continue
        try:
            root = ET.fromstring(pom)
        except ET.ParseError:
            continue
        deps = root.find(f"{NS}dependencies")
        if deps is not None:
            for dep in deps.findall(f"{NS}dependency"):
                dg = dep.findtext(f"{NS}groupId")
                da = dep.findtext(f"{NS}artifactId")
                dv = dep.findtext(f"{NS}version")
                scope = dep.findtext(f"{NS}scope") or "compile"
                optional = dep.findtext(f"{NS}optional") or "false"
                if not (dg and da and dv) or scope in ("test", "provided", "system"):
                    continue
                if optional == "true":
                    continue
                if "$" in dv or (dg, da) in seen:
                    continue  # ${project.version} and friends are covered by the explicit roots
                queue.append((dg, da, dv))

        aar = fetch_any(path, "aar")
        if aar:
            aars[(group, artifact, version)] = aar
            continue
        jar = fetch_any(path, "jar")
        if jar:
            jars[(group, artifact, version)] = jar

    written = 0
    for (_, artifact, version), blob in aars.items():
        try:
            with zipfile.ZipFile(io.BytesIO(blob)) as zf:
                if "classes.jar" in zf.namelist():
                    with open(os.path.join(out, f"{artifact}-{version}.jar"), "wb") as fh:
                        fh.write(zf.read("classes.jar"))
                    written += 1
        except zipfile.BadZipFile:
            print(f"  skipped unreadable AAR {artifact}-{version}", file=sys.stderr)
    for (_, artifact, version), blob in jars.items():
        with open(os.path.join(out, f"{artifact}-{version}.jar"), "wb") as fh:
            fh.write(blob)
        written += 1

    print(f"resolved {len(aars)} AARs and {len(jars)} JARs; wrote {written} classpath entries to {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
