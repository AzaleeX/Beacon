#!/usr/bin/env python3
"""Beacon release tooling: versions, CHANGELOG.md and release notes.

The version lives in gradle.properties (beaconVersion) and follows Semantic Versioning. Every change is
written under "## [Unreleased]" in CHANGELOG.md (Keep a Changelog). Releasing is:

    python .github/scripts/release.py prepare minor          # 1.2.3 -> 1.3.0
    python .github/scripts/release.py prepare patch --pre rc # 1.2.3 -> 1.2.4-rc.1
    python .github/scripts/release.py prepare release        # 1.2.4-rc.2 -> 1.2.4
    git commit -am "chore(release): v1.3.0" && git tag v1.3.0 && git push --follow-tags

The tag push makes the Release workflow build, test and draft the GitHub release with notes written
by the "notes" command from the CHANGELOG entry and the jar's own --version --json.

Commands:
    version                         print the version in gradle.properties
    next <bump> [--pre LABEL]       print the version "prepare" would produce
    prepare <bump|X.Y.Z> [--pre LABEL] [--date YYYY-MM-DD] [--from-commits]
    check <tag>                     fail unless the tag, gradle.properties and CHANGELOG.md agree
    previous-tag <version>          print the newest tag older than <version>, if any
    notes <version> --info FILE --dist DIR [--previous TAG] [--nightly SHA]
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PROPERTIES = ROOT / "gradle.properties"
CHANGELOG = ROOT / "CHANGELOG.md"
DEFAULT_BRANCH = "dev"
PRE_LABELS = ("alpha", "beta", "rc")
BUMPS = ("major", "minor", "patch", "release")

# Keep a Changelog sections, in the order the notes show them.
SECTIONS = {
    "Added": "✨ Added",
    "Changed": "🔄 Changed",
    "Deprecated": "⚠️ Deprecated",
    "Removed": "🗑️ Removed",
    "Fixed": "🐛 Fixed",
    "Security": "🔒 Security",
}
UPGRADE_SECTION = "Upgrade notes"

ASSETS = {
    "Beacon.jar": "The proxy: `java -jar Beacon.jar`",
    "Beacon-PNX.jar": "Companion plugin, in `plugins/` of every PowerNukkitX server",
    "beacon-api": "Plugin API, a compile-only dependency for Beacon plugins",
    "start.sh": "Starts Beacon on Linux and macOS, next to `Beacon.jar` (checks Java, sets memory)",
    "start.bat": "Starts Beacon on Windows, next to `Beacon.jar`",
    "SHA256SUMS": "Checksums of the files above",
}


class ReleaseError(Exception):
    pass


# --------------------------------------------------------------------------------------------------
# Semantic versions
# --------------------------------------------------------------------------------------------------

SEMVER = re.compile(
    r"^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"
    r"(?:-((?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*))?"
    r"(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$"
)


@dataclass(frozen=True)
class Version:
    major: int
    minor: int
    patch: int
    pre: tuple = ()

    @staticmethod
    def parse(text: str) -> "Version":
        match = SEMVER.match(text.strip().removeprefix("v"))
        if not match:
            raise ReleaseError(f"'{text}' is not a semantic version (MAJOR.MINOR.PATCH[-pre])")
        pre = tuple(int(p) if p.isdigit() else p for p in match.group(4).split(".")) if match.group(4) else ()
        return Version(int(match.group(1)), int(match.group(2)), int(match.group(3)), pre)

    @property
    def core(self) -> "Version":
        return Version(self.major, self.minor, self.patch)

    @property
    def prerelease(self) -> bool:
        return bool(self.pre)

    def key(self):
        # A pre-release sorts before its release; numeric identifiers before alphanumeric ones.
        pre = tuple((0, p, "") if isinstance(p, int) else (1, 0, p) for p in self.pre)
        return (self.major, self.minor, self.patch, 0 if self.pre else 1, pre)

    def __lt__(self, other: "Version") -> bool:
        return self.key() < other.key()

    def __str__(self) -> str:
        text = f"{self.major}.{self.minor}.{self.patch}"
        return text + ("-" + ".".join(str(p) for p in self.pre) if self.pre else "")


def bump(version: Version, kind: str) -> Version:
    if kind == "major":
        return Version(version.major + 1, 0, 0)
    if kind == "minor":
        return Version(version.major, version.minor + 1, 0)
    if kind == "patch":
        return Version(version.major, version.minor, version.patch + 1)
    raise ReleaseError(f"unknown bump '{kind}', expected one of {', '.join(BUMPS)}")


def next_version(current: Version, tags: list[Version], kind: str, pre: str | None) -> Version:
    """The version after the released ones.

    With no tag yet, the first release is the version already in gradle.properties. "release" turns the
    newest pre-release into its final version. With --pre, a pre-release of the bumped version is made,
    numbered after the ones already tagged (1.3.0-beta.1, 1.3.0-beta.2...).
    """
    if pre is not None and pre not in PRE_LABELS:
        raise ReleaseError(f"unknown pre-release label '{pre}', expected one of {', '.join(PRE_LABELS)}")
    if SEMVER.match(kind.removeprefix("v")):
        explicit = Version.parse(kind)
        if pre:
            raise ReleaseError("give either an explicit version or --pre, not both")
        return explicit
    if kind not in BUMPS:
        raise ReleaseError(f"unknown bump '{kind}', expected one of {', '.join(BUMPS)} or X.Y.Z")

    stable = [t for t in tags if not t.prerelease]
    latest = max(tags) if tags else None
    if kind == "release":
        if latest is None or not latest.prerelease:
            raise ReleaseError("'release' finalizes a pre-release, and the newest tag is not one")
        return latest.core

    if latest is None:
        core = current.core
    else:
        base = max(stable) if stable else Version(0, 0, 0)
        # Bumped from the newest final release, so pre-releases of 1.3.0 lead to 1.3.0, not 1.4.0.
        core = bump(base, kind)
    if pre is None:
        return core
    numbers = [t.pre[1] for t in tags
               if t.core == core and len(t.pre) == 2 and t.pre[0] == pre and isinstance(t.pre[1], int)]
    return Version(core.major, core.minor, core.patch, (pre, max(numbers, default=0) + 1))


# --------------------------------------------------------------------------------------------------
# Repository state
# --------------------------------------------------------------------------------------------------

def git(*args: str, check: bool = True) -> str:
    result = subprocess.run(["git", "-c", "safe.directory=*", *args], cwd=ROOT, capture_output=True,
                            text=True, encoding="utf-8")
    if check and result.returncode != 0:
        raise ReleaseError(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


def tags() -> list[Version]:
    found = []
    for name in git("tag", "--list", "v*").splitlines():
        try:
            found.append(Version.parse(name))
        except ReleaseError:
            pass
    return sorted(found)


def previous_tag(version: Version) -> str | None:
    older = [t for t in tags() if t < version]
    if not version.prerelease:
        # A final release compares with the previous final release, not with its own release candidates.
        older = [t for t in older if not t.prerelease] or older
    return f"v{max(older)}" if older else None


def repository() -> str:
    env = os.environ.get("GITHUB_REPOSITORY")
    if env:
        return env
    url = git("remote", "get-url", "origin", check=False)
    match = re.search(r"github\.com[:/](.+?/.+?)(?:\.git)?$", url)
    return match.group(1) if match else "AzaleeX/Beacon"


def read_version() -> Version:
    match = re.search(r"^beaconVersion\s*=\s*(\S+)\s*$", PROPERTIES.read_text(encoding="utf-8"), re.M)
    if not match:
        raise ReleaseError(f"no beaconVersion in {PROPERTIES.name}")
    return Version.parse(match.group(1))


def write_version(version: Version) -> None:
    text = PROPERTIES.read_text(encoding="utf-8")
    PROPERTIES.write_text(re.sub(r"^beaconVersion\s*=.*$", f"beaconVersion={version}", text, count=1, flags=re.M),
                          encoding="utf-8")


# --------------------------------------------------------------------------------------------------
# CHANGELOG.md
# --------------------------------------------------------------------------------------------------

HEADING = re.compile(r"^## \[(?P<name>[^\]]+)\](?: - (?P<date>\d{4}-\d{2}-\d{2}))?\s*$", re.M)
LINK = re.compile(r"^\[(?P<name>[^\]]+)\]: (?P<url>\S+)\s*$", re.M)


@dataclass
class Entry:
    summary: str
    sections: dict[str, list[str]]  # section name -> bullet items (each may span several lines)

    @property
    def empty(self) -> bool:
        return not self.summary.strip() and not any(self.sections.values())


def changelog_parts(text: str) -> tuple[str, list[tuple[str, str | None, str]], str]:
    """Splits the changelog into its preamble, its entries (name, date, body) and its link block."""
    links_start = len(text)
    for match in LINK.finditer(text):
        links_start = min(links_start, match.start())
        break
    body, links = text[:links_start], text[links_start:]
    headings = list(HEADING.finditer(body))
    if not headings:
        raise ReleaseError("CHANGELOG.md has no '## [Unreleased]' heading")
    preamble = body[:headings[0].start()]
    entries = []
    for i, heading in enumerate(headings):
        end = headings[i + 1].start() if i + 1 < len(headings) else len(body)
        entries.append((heading.group("name"), heading.group("date"), body[heading.end():end].strip("\n")))
    return preamble, entries, links


def parse_entry(body: str) -> Entry:
    summary_lines: list[str] = []
    sections: dict[str, list[str]] = {}
    current: list[str] | None = None
    for line in body.splitlines():
        heading = re.match(r"^### (.+?)\s*$", line)
        if heading:
            current = sections.setdefault(heading.group(1).strip(), [])
            continue
        if current is None:
            summary_lines.append(line)
        elif re.match(r"^\s*[-*] ", line):
            current.append(re.sub(r"^\s*[-*] ", "", line).rstrip())
        elif line.strip() and current:
            current[-1] += "\n" + line.rstrip()
    return Entry("\n".join(summary_lines).strip(), {k: v for k, v in sections.items() if v})


def find_entry(version: Version) -> tuple[str | None, Entry]:
    _, entries, _ = changelog_parts(CHANGELOG.read_text(encoding="utf-8"))
    for name, date, body in entries:
        if name == str(version):
            return date, parse_entry(body)
    raise ReleaseError(f"CHANGELOG.md has no '## [{version}] - YYYY-MM-DD' entry")


def unreleased() -> Entry:
    _, entries, _ = changelog_parts(CHANGELOG.read_text(encoding="utf-8"))
    for name, _, body in entries:
        if name.lower() == "unreleased":
            return parse_entry(body)
    raise ReleaseError("CHANGELOG.md has no '## [Unreleased]' entry")


COMMIT_TYPES = {
    "feat": "Added", "fix": "Fixed", "perf": "Changed", "refactor": "Changed", "revert": "Changed",
    "security": "Security", "deps": "Changed",
}
SKIPPED_TYPES = {"docs", "chore", "ci", "build", "test", "style"}
VERB_SECTIONS = (
    (("add", "adds", "added", "support", "introduce", "new"), "Added"),
    (("fix", "fixes", "fixed", "repair", "correct"), "Fixed"),
    (("remove", "removes", "drop", "drops", "delete"), "Removed"),
    (("deprecate", "deprecates"), "Deprecated"),
)


def classify(subject: str) -> tuple[str | None, str, bool]:
    """Maps a commit subject to (section, text, breaking); section None means it stays out."""
    conventional = re.match(r"^(\w+)(?:\(([^)]*)\))?(!)?: (.+)$", subject)
    if conventional:
        kind, scope, bang, text = conventional.groups()
        breaking = bool(bang)
        if kind == "chore" and scope in ("deps", "dependencies"):
            return "Changed", "Dependencies: " + text, breaking
        if kind in SKIPPED_TYPES:
            return None, text, breaking
        section = COMMIT_TYPES.get(kind, "Changed")
        return section, text[:1].upper() + text[1:], breaking
    first = subject.split()[0].lower() if subject.split() else ""
    for verbs, section in VERB_SECTIONS:
        if first in verbs:
            return section, subject, False
    return "Changed", subject, False


def entry_from_commits(since: str | None) -> Entry:
    span = f"{since}..HEAD" if since else "HEAD"
    sections: dict[str, list[str]] = {}
    for subject in git("log", span, "--no-merges", "--format=%s").splitlines():
        if not subject.strip() or subject.startswith("chore(release)"):
            continue
        section, text, breaking = classify(subject)
        if section:
            sections.setdefault(section, []).append(text)
        if breaking:
            sections.setdefault(UPGRADE_SECTION, []).append(text)
    return Entry("", sections)


def render_entry(entry: Entry) -> str:
    parts = []
    if entry.summary:
        parts.append(entry.summary)
    for name in [*SECTIONS, UPGRADE_SECTION, *[s for s in entry.sections if s not in SECTIONS
                                                and s != UPGRADE_SECTION]]:
        items = entry.sections.get(name)
        if items:
            parts.append(f"### {name}\n\n" + "\n".join("- " + item for item in items))
    return "\n\n".join(parts)


def prepare(kind: str, pre: str | None, date: str, from_commits: bool) -> Version:
    current = read_version()
    known = tags()
    version = next_version(current, known, kind, pre)
    if any(not (t < version) for t in known):
        raise ReleaseError(f"{version} is not newer than every tag (newest: v{max(known)})")

    text = CHANGELOG.read_text(encoding="utf-8")
    preamble, entries, links = changelog_parts(text)
    if any(name == str(version) for name, _, _ in entries):
        raise ReleaseError(f"CHANGELOG.md already has an entry for {version}")
    pending = unreleased()
    previous = previous_tag(version)
    if pending.empty:
        if not from_commits:
            raise ReleaseError("[Unreleased] is empty: write the changes there, or pass --from-commits "
                               "to list the commits since " + (previous or "the first commit"))
        pending = entry_from_commits(previous)
        if pending.empty:
            raise ReleaseError("no change to release: [Unreleased] is empty and there is no new commit")

    rest = [(n, d, b) for n, d, b in entries if n.lower() != "unreleased"]
    out = [preamble.rstrip("\n"), "## [Unreleased]", f"## [{version}] - {date}\n\n{render_entry(pending)}"]
    out += [f"## [{n}]" + (f" - {d}" if d else "") + (f"\n\n{b}" if b else "") for n, d, b in rest]

    repo = repository()
    link_map = {m.group("name"): m.group("url") for m in LINK.finditer(links)}
    link_map["Unreleased"] = f"https://github.com/{repo}/compare/v{version}...{DEFAULT_BRANCH}"
    link_map[str(version)] = (f"https://github.com/{repo}/compare/{previous}...v{version}" if previous
                              else f"https://github.com/{repo}/releases/tag/v{version}")
    ordered = ["Unreleased", str(version)] + [n for n in link_map if n not in ("Unreleased", str(version))]
    link_block = "\n".join(f"[{n}]: {link_map[n]}" for n in ordered)

    CHANGELOG.write_text("\n\n".join(out) + "\n\n" + link_block + "\n", encoding="utf-8")
    write_version(version)
    return version


def check(tag: str) -> Version:
    if not tag.startswith("v"):
        raise ReleaseError(f"release tags start with 'v', like v{tag}")
    version = Version.parse(tag)
    current = read_version()
    if version != current:
        raise ReleaseError(f"tag {tag} does not match beaconVersion={current} in gradle.properties: "
                           "run 'release.py prepare' and commit before tagging")
    date, entry = find_entry(version)
    if not date:
        raise ReleaseError(f"the CHANGELOG.md entry of {version} has no date")
    if entry.empty:
        raise ReleaseError(f"the CHANGELOG.md entry of {version} is empty")
    return version


# --------------------------------------------------------------------------------------------------
# Release notes
# --------------------------------------------------------------------------------------------------

def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def human_size(size: int) -> str:
    for unit in ("B", "KB", "MB"):
        if size < 1024 or unit == "MB":
            return f"{size:.0f} {unit}" if unit == "B" else f"{size:.1f} {unit}"
        size /= 1024
    return f"{size} B"


def describe_asset(name: str) -> str:
    for prefix, text in ASSETS.items():
        if name.startswith(prefix):
            return text
    return ""


def downloads(dist: Path) -> str:
    rows = ["| File | What it is | Size | SHA-256 |", "|---|---|---:|---|"]
    order = list(ASSETS)

    def rank(path: Path) -> tuple[int, str]:
        index = next((i for i, prefix in enumerate(order) if path.name.startswith(prefix)), len(order))
        return index, path.name.lower()

    for path in sorted(dist.iterdir(), key=rank):
        if not path.is_file():
            continue
        checksum = "" if path.name == "SHA256SUMS" else f"`{sha256(path)[:16]}…`"
        rows.append(f"| **`{path.name}`** | {describe_asset(path.name)} | {human_size(path.stat().st_size)} "
                    f"| {checksum} |")
    return "\n".join(rows)


def compatibility(info: dict) -> str:
    bedrock = info["bedrock"]
    protocols = bedrock["protocols"]
    pnx = info.get("powernukkitx") or "see the README"
    return "\n".join([
        "| | |",
        "|---|---|",
        f"| **Minecraft Bedrock** | {bedrock['oldest']} → **{bedrock['latest']}** "
        f"(protocols {protocols[0]} – {protocols[-1]}) |",
        f"| **Built for** | PowerNukkitX **{pnx}**, works with other Bedrock server software |",
        f"| **Java** | {info['java']} or newer |",
        "| **Transports** | RakNet · NetherNet (WebRTC): built-in signaling, NXS or hybrid |",
    ])


def changes(entry: Entry) -> str:
    blocks = []
    for name, title in SECTIONS.items():
        items = entry.sections.get(name)
        if items:
            blocks.append(f"### {title}\n\n" + "\n".join("- " + i for i in items))
    for name, items in entry.sections.items():
        if name not in SECTIONS and name != UPGRADE_SECTION:
            blocks.append(f"### {name}\n\n" + "\n".join("- " + i for i in items))
    return "\n\n".join(blocks) if blocks else "_No user-facing change._"


UPGRADE_STEPS = """<details>
<summary><b>How to upgrade</b></summary>

1. Stop Beacon with `end` in its console.
2. Replace `Beacon.jar`, and `Beacon-PNX.jar` in `plugins/` of every PowerNukkitX server. With Docker,
   `docker compose build --pull && docker compose up -d` instead.
3. Start Beacon. New `config.yml` sections are appended on their own; the previous file is kept as
   `config.yml.bak`.
4. Keep `nethernet-identity.pem` and the `nethernet/` folder: players pin the identity key and the NXS
   registration lives there.

Check what you run with `java -jar Beacon.jar --version`.
</details>"""


def header(repo: str, ref: str, title: str, subtitle: str) -> str:
    return "\n".join([
        '<p align="center">',
        f'  <img src="https://raw.githubusercontent.com/{repo}/{ref}/assets/icon.png" width="96" alt="Beacon">',
        "</p>",
        f'<h1 align="center">{title}</h1>',
        f'<p align="center">{subtitle}</p>',
    ])


CODE = re.compile(r"```[\s\S]*?```|`[^`\n]*`")
MENTION = re.compile(r"(?<![\w`/.])@([A-Za-z0-9][\w-]*)")


def no_mentions(text: str) -> str:
    """Puts a bare @word outside code in backticks: GitHub would read it as a user and list them as a contributor."""
    parts, last = [], 0
    for code in CODE.finditer(text):
        parts.append(MENTION.sub(r"`@\1`", text[last:code.start()]))
        parts.append(code.group(0))
        last = code.end()
    parts.append(MENTION.sub(r"`@\1`", text[last:]))
    return "".join(parts)


def notes(version: str, info: dict, dist: Path, previous: str | None, nightly: str | None) -> str:
    repo = repository()
    out: list[str] = ["<!-- Written by .github/scripts/release.py from CHANGELOG.md -->"]

    if nightly:
        entry = unreleased()
        short = nightly[:7]
        out.append(header(repo, nightly, "Beacon nightly",
                          f"<code>{info['version']}</code> · built from "
                          f"<a href=\"https://github.com/{repo}/commit/{nightly}\"><code>{short}</code></a> "
                          f"on {dt.date.today().isoformat()}"))
        out.append("> [!WARNING]\n> Development build of the `dev` branch, replaced on every push. Not for "
                   "production: use a [release](https://github.com/" + repo + "/releases/latest) instead.")
        out.append("## 🧭 Compatibility\n\n" + compatibility(info))
        out.append("## 📝 Changes since " + (previous or "the beginning") + "\n\n" + changes(entry))
        if previous:
            commits = git("log", f"{previous}..{nightly}", "--no-merges", "--format=- %s (%h)", check=False)
            if commits:
                out.append("<details>\n<summary><b>Commits</b></summary>\n\n" + commits + "\n</details>")
        out.append("## 📦 Downloads\n\n" + downloads(dist))
        return no_mentions("\n\n".join(out) + "\n")

    parsed = Version.parse(version)
    date, entry = find_entry(parsed)
    out.append(header(repo, f"v{parsed}", f"Beacon {parsed}",
                      "<b>Bedrock proxy for PowerNukkitX</b> · released " + (date or "soon")))
    if entry.summary:
        out.append("\n".join("> " + line if line else ">" for line in entry.summary.splitlines()))
    if parsed.prerelease:
        out.append("> [!IMPORTANT]\n> **Pre-release** for testing. Report problems in the issues before it "
                   "becomes a final release.")
    upgrade = entry.sections.get(UPGRADE_SECTION)
    breaking = previous and Version.parse(previous).major < parsed.major and parsed.major > 0
    if upgrade or breaking:
        out.append("> [!CAUTION]\n> This release needs action when upgrading: read **Upgrade notes** below.")

    out.append("## 🧭 Compatibility\n\n" + compatibility(info))
    out.append("## 📝 What's changed\n\n" + changes(entry))
    upgrade_block = "## ⬆️ Upgrade notes\n\n"
    if upgrade:
        upgrade_block += "\n".join("- " + item for item in upgrade) + "\n\n"
    out.append(upgrade_block + UPGRADE_STEPS)
    out.append("## 📦 Downloads\n\n" + downloads(dist) + "\n\n"
               "<details>\n<summary>Verify the files</summary>\n\n```bash\nsha256sum -c SHA256SUMS\n```\n</details>")
    if previous:
        out.append(f"**Full changelog**: [`{previous}...v{parsed}`]"
                   f"(https://github.com/{repo}/compare/{previous}...v{parsed}) · "
                   f"[CHANGELOG.md](https://github.com/{repo}/blob/v{parsed}/CHANGELOG.md)")
    else:
        out.append(f"**Full changelog**: [CHANGELOG.md](https://github.com/{repo}/blob/v{parsed}/CHANGELOG.md)")
    return no_mentions("\n\n".join(out) + "\n")


# --------------------------------------------------------------------------------------------------

def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("version")
    p_next = commands.add_parser("next")
    p_next.add_argument("bump")
    p_next.add_argument("--pre", choices=PRE_LABELS)
    p_prepare = commands.add_parser("prepare")
    p_prepare.add_argument("bump")
    p_prepare.add_argument("--pre", choices=PRE_LABELS)
    p_prepare.add_argument("--date", default=dt.date.today().isoformat())
    p_prepare.add_argument("--from-commits", action="store_true")
    p_check = commands.add_parser("check")
    p_check.add_argument("tag")
    p_previous = commands.add_parser("previous-tag")
    p_previous.add_argument("version")
    p_notes = commands.add_parser("notes")
    p_notes.add_argument("version")
    p_notes.add_argument("--info", required=True, type=Path)
    p_notes.add_argument("--dist", required=True, type=Path)
    p_notes.add_argument("--previous")
    p_notes.add_argument("--nightly", metavar="SHA")
    args = parser.parse_args(argv)

    if sys.stdout.encoding and sys.stdout.encoding.lower() != "utf-8":
        sys.stdout.reconfigure(encoding="utf-8")
    try:
        if args.command == "version":
            print(read_version())
        elif args.command == "next":
            print(next_version(read_version(), tags(), args.bump, args.pre))
        elif args.command == "prepare":
            if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", args.date):
                raise ReleaseError("--date must be YYYY-MM-DD")
            print(prepare(args.bump, args.pre, args.date, args.from_commits))
        elif args.command == "check":
            print(check(args.tag))
        elif args.command == "previous-tag":
            print(previous_tag(Version.parse(args.version)) or "")
        elif args.command == "notes":
            info = json.loads(args.info.read_text(encoding="utf-8"))
            print(notes(args.version, info, args.dist, args.previous or None, args.nightly), end="")
    except ReleaseError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
