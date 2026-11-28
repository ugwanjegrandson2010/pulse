#!/usr/bin/env python3
"""Resolve the Compose/AndroidX classpath for packaging/android/typecheck.sh.

Gradle cannot resolve this graph without the Android plugin (the artifacts are AARs, not jars),
and `@aar` notation does not follow transitives. So we walk the POM graph ourselves and pull
`classes.jar` out of each AAR — which is exactly what AGP does internally.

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

BASE = "https://dl.google.com/dl/android/maven2/"
NS = "{http://maven.apache.org/POM/4.0.0}"

ROOTS = [
    # what the app declares
    ("androidx.compose.ui", "ui", "1.7.6"),
    ("androidx.compose.foundation", "foundation", "1.7.6"),
    ("androidx.compose.material3", "material3", "1.3.1"),
    ("androidx.compose.runtime", "runtime", "1.7.6"),
    ("androidx.activity", "activity-compose", "1.9.3"),
    ("androidx.lifecycle", "lifecycle-runtime-compose", "2.8.7"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-android", "1.10.2"),
    # KMP-split artifacts the `${project.version}` placeholders hide from the walk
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
]

CACHE = os.environ.get("PULSE_AAR_CACHE", os.path.join(os.path.expanduser("~"), ".cache", "pulse-aar"))


def fetch(url: str):
    path = os.path.join(CACHE, re.sub(r"[^A-Za-z0-9._-]", "_", url))
    if os.path.exists(path):
        return open(path, "rb").read()
    try:
        data = urllib.request.urlopen(url, timeout=90).read()
    except Exception:
        return None
    os.makedirs(CACHE, exist_ok=True)
    with open(path, "wb") as fh:
        fh.write(data)
    return data


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: aar-classpath.py <output-dir>", file=sys.stderr)
        return 2
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)

    seen, queue, aars, jars = set(), list(ROOTS), {}, {}
    while queue:
        group, artifact, version = queue.pop(0)
        if (group, artifact) in seen:
            continue
        seen.add((group, artifact))
        path = group.replace(".", "/")
        pom = fetch(f"{BASE}{path}/{artifact}/{version}/{artifact}-{version}.pom")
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
                if not (dg and da and dv) or scope in ("test", "provided"):
                    continue
                if "$" in dv or (dg, da) in seen:
                    continue  # ${project.version} and friends are covered by the explicit roots
                queue.append((dg, da, dv))

        aar = fetch(f"{BASE}{path}/{artifact}/{version}/{artifact}-{version}.aar")
        if aar:
            aars[(group, artifact, version)] = aar
            continue
        jar = fetch(f"{BASE}{path}/{artifact}/{version}/{artifact}-{version}.jar")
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
