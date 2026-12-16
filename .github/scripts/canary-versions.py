"""Chooses the framework versions for the weekly canary (.github/workflows/canary.yml).

For each catalog version the canary replaces, finds on Maven Central the newest release of the same line as the pinned
one (same major for the latest lines, same major and minor for the older Spring Boot 3.5 and Micronaut 4.10 lines),
with no two-week wait: the canary only warns, it adopts nothing. For the latest lines it also finds the newest
pre-release (milestone, RC, beta) of that major, when it is newer than the newest release.

Prints a JSON list to stdout, one entry per build: the catalog version's name, the pinned and the chosen version, the
Gradle tasks to run, and whether the version is a pre-release. An entry whose chosen version is the pinned one is kept:
the canary still runs it, so a week without a new release still checks the build.

Usage: python3 .github/scripts/canary-versions.py  (from the repository root)
"""

import json
import re
import sys
import time
import urllib.error
import urllib.request

CENTRAL = "https://repo1.maven.org/maven2"

# name: (artifact whose versions are the line's, the line is the pinned version's first N parts, tasks, preview)
LINES = {
    "springBoot": ("org.springframework.boot:spring-boot-dependencies", 1, ":spring:check", True),
    "springBoot3": ("org.springframework.boot:spring-boot-dependencies", 2, ":spring-boot3:check", False),
    "micronautPlatform": ("io.micronaut.platform:micronaut-platform", 1, ":micronaut:check", True),
    "micronaut4Platform": ("io.micronaut.platform:micronaut-platform", 2, ":micronaut4:check", False),
    "quarkus": ("io.quarkus:quarkus-bom", 1, ":quarkus:it:check", True),
}

RELEASE = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:\.Final)?$")
# Spring and Micronaut: 4.2.0-M1, 4.2.0-RC1; Quarkus: 4.1.0.Alpha1, 4.1.0.Beta1, 4.1.0.CR1.
PRE_RELEASE = re.compile(r"^(\d+)\.(\d+)\.(\d+)[.-](M|Alpha|Beta|RC|CR)(\d+)$")
STAGE = {"M": 0, "Alpha": 0, "Beta": 1, "RC": 2, "CR": 2}


def key(version):
    """Sorts versions; a pre-release sorts before its release. None for any other kind (snapshots, odd names)."""
    if m := RELEASE.match(version):
        return (int(m[1]), int(m[2]), int(m[3]), 9, 0)
    if m := PRE_RELEASE.match(version):
        return (int(m[1]), int(m[2]), int(m[3]), STAGE[m[4]], int(m[5]))
    return None


def pinned_versions():
    """The catalog versions, from gradle/libs.versions.toml and gradle/pinned-versions.gradle."""
    found = {}
    with open("gradle/libs.versions.toml", encoding="utf-8") as toml:
        for m in re.finditer(r'^(\w+)\s*=\s*"([^"]+)"', toml.read(), re.MULTILINE):
            found[m[1]] = m[2]
    with open("gradle/pinned-versions.gradle", encoding="utf-8") as pinned:
        for m in re.finditer(r"version\('(\w+)',\s*'([^']+)'\)", pinned.read()):
            found[m[1]] = m[2]
    return found


# Maven Central answers 429 Too Many Requests at times (2026-12-16: to this script, so the whole canary failed):
# a 429 or a 5xx is retried, three times at most, after Retry-After seconds or 30, 60 and 120 seconds.
RETRY_WAITS = (30, 60, 120)


def fetch(url):
    for wait in RETRY_WAITS + (None,):
        try:
            with urllib.request.urlopen(url, timeout=30) as response:
                return response.read().decode("utf-8")
        except urllib.error.HTTPError as error:
            if wait is None or not (error.code == 429 or error.code >= 500):
                raise
            retry_after = error.headers.get("Retry-After", "")
            wait = int(retry_after) if retry_after.isdigit() else wait
            print(f"{url}: HTTP {error.code}, retrying in {wait} s", file=sys.stderr)
            time.sleep(wait)


_published = {}


def published(coordinates):
    """The artifact's versions, fetched once: two lines share Spring Boot's and Micronaut's artifacts."""
    if coordinates not in _published:
        group, artifact = coordinates.split(":")
        url = f"{CENTRAL}/{group.replace('.', '/')}/{artifact}/maven-metadata.xml"
        _published[coordinates] = re.findall(r"<version>([^<]+)</version>", fetch(url))
    return _published[coordinates]


def main():
    pinned = pinned_versions()
    builds = []
    for name, (coordinates, parts, tasks, has_preview) in LINES.items():
        current = pinned[name]
        line = tuple(key(current)[:parts])
        versions = [v for v in published(coordinates) if key(v) and key(v)[:parts] == line]
        releases = [v for v in versions if RELEASE.match(v)]
        newest = max(releases, key=key)
        if key(newest) < key(current):
            newest = current  # the pinned version is always a release; never test an older one
        builds.append({"name": name, "pinned": current, "version": newest, "tasks": tasks, "preview": False})
        if has_preview:
            pre = [v for v in versions if PRE_RELEASE.match(v) and key(v) > key(newest)]
            if pre:
                builds.append({"name": name, "pinned": current, "version": max(pre, key=key), "tasks": tasks,
                               "preview": True})
    json.dump(builds, sys.stdout)


if __name__ == "__main__":
    main()
