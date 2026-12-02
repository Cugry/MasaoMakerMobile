"""Inspect a publication tree or the exact blobs staged for its next commit."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
BINARY_LIST = "tools/approved-binaries.json"
PRIVATE_DIRS = {".android", ".codex", ".idea", ".vscode", ".gradle", ".kotlin",
                "build", "verification", "evidence", "private", "publish-staging",
                "remote-cache", "audit-output", "__pycache__"}
PRIVATE_EXT = {".jks", ".keystore", ".pfx", ".pem", ".key", ".p12", ".apk", ".aab", ".apks",
               ".idsig", ".img", ".qcow2", ".hprof", ".perfetto-trace", ".mtr", ".trace",
               ".masao-project", ".masao-analysis", ".log", ".zip", ".sqlite", ".db"}
PRIVATE_NAMES = {"local.properties", "keystore.properties", "signing.properties", "adbkey",
                 "adbkey.pub", "google-services.json"}
TEXT_EXT = {".kt", ".kts", ".txt", ".md", ".properties", ".xml", ".sh", ".bat", ".py", ".js",
            ".cjs", ".json", ".html", ".sha256", ".pro", ".yml", ".yaml"}
RULES = {
    "local user path": re.compile(rb"(?i)(?:[a-z]:[\\/]+(?:Users|[^\\/\s]+[\\/]+Documents)[\\/]+[^\\/\s]+|/(?:Users|home)/[a-z0-9._-]+/)"),
    "private key": re.compile(rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----"),
    "credential token": re.compile(rb"(?:gh[pousr]_[a-zA-Z0-9]{30,}|github_pat_[a-zA-Z0-9_]{55,}|AIza[0-9A-Za-z_-]{35}|(?:AKIA|ASIA)[0-9A-Z]{16}|sk-(?:proj-|live_)[A-Za-z0-9_-]{24,}|xox[baprs]-[a-zA-Z0-9-]{24,})"),
    "credential assignment": re.compile(rb'''(?i)(?:client_secret|storePassword|keyPassword|refresh_token|access_token|api_key|private_key_id)["']?\s*[:=]\s*["'][\w+=/-]{12,}["']'''),
    "authenticated URL": re.compile(rb"https?://[^\s/:@]+:[^/@\s]+@[a-z0-9.-]+\.[a-z]{2,}",re.I),
    "device log or serial": re.compile(rb"(?im)^(?:List of devices attached|--------- beginning of (?:main|system)|DUMP OF SERVICE)|(?:ro\.(?:boot\.)?serialno\s*[:=]\s*|adb(?:\.exe)?\s+-s\s+)[A-Za-z0-9]{7,}\b"),
}
def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)

def staged_entries():
    for entry in git("ls-files", "--stage", "-z").split(b"\0"):
        if entry:
            fields, path = entry.split(b"\t",1)
            mode, oid, stage = fields.split()
            yield os.fsdecode(path), mode in (b"100644", b"100755") and stage == b"0", oid

def linked(path):
    s = path.lstat()
    return stat.S_ISLNK(s.st_mode) or bool(getattr(s,"st_file_attributes",0) & 1024)

def disk_entries():
    for folder, dirs, names in os.walk(ROOT, followlinks=False):
        parent = Path(folder)
        for name in dirs[:]:
            p = parent/name
            if p == ROOT/".git":
                dirs.remove(name)
            elif linked(p) or name.lower() in PRIVATE_DIRS or name.lower().endswith(".avd"):
                dirs.remove(name)
                yield p.relative_to(ROOT).as_posix(), False, None
        for name in names:
            p = parent/name
            if p == ROOT/".git":
                continue
            yield p.relative_to(ROOT).as_posix(), not linked(p) and stat.S_ISREG(p.lstat().st_mode), None

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--staged", action="store_true", help="inspect Git index content")
    staged = ap.parse_args().staged
    entries = list(staged_entries() if staged else disk_entries())
    def content(name, oid):
        return git("cat-file", "blob", oid) if staged else (ROOT/name).read_bytes()
    table = next((content(n, oid) for n, regular, oid in entries if regular and n == BINARY_LIST), None)
    if not table:
        raise SystemExit("Missing approved binary manifest")
    approved = json.loads(table)
    seen = set()
    errors = []
    for name, regular, oid in entries:
        p = PurePosixPath(name)
        lower = p.name.lower()
        bad = (not regular or any(x.lower() in PRIVATE_DIRS or x.lower().endswith(".avd") for x in p.parts)
               or lower.startswith((".env","github_publication_", "logcat", "dumpsys"))
               or lower in PRIVATE_NAMES or p.suffix.lower() in PRIVATE_EXT)
        if bad:
            errors.append((name,"private file, directory, or link"))
            continue
        data = content(name, oid)
        if name in approved:
            seen.add(name)
            if hashlib.sha256(data).hexdigest() != approved[name]:
                errors.append((name,"binary checksum changed"))
            continue
        if p.suffix.lower() not in TEXT_EXT and name not in {"LICENSE","gradlew",".gitignore",".gitattributes"}:
            errors.append((name,"unexpected format"))
            continue
        try:
            data.decode("utf-8-sig")
        except UnicodeDecodeError:
            errors.append((name,"unexpected binary content"))
            continue
        if b"\0" in data:
            errors.append((name,"binary content in a text file"))
        for label, regex in RULES.items():
            for match in regex.finditer(data):
                # These three tests explicitly exercise URL credential rejection.
                if label == "authenticated URL" and name.startswith("core/src/test/") and re.match(rb"https?://(?:user:pass|u:p)@example\.(?:org|com|test)\b",match[0],re.I):
                    continue
                line = 1 + data.count(bytes([10]),0,match.start())
                errors.append((name,f"{label} at line {line}"))
                break
    errors.extend((name,"missing approved binary") for name in sorted(approved.keys()-seen))
    for name, issue in errors:
        print(f"{name} - {issue}")
    print(f"{len(entries)} entries, {len(errors)} findings")
    return bool(errors)

if __name__ == "__main__":
    sys.exit(main())

