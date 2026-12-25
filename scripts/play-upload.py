#!/usr/bin/env python3
"""Upload Raumlicht to Google Play and move releases between tracks (androidpublisher v3), with
the standard library and the openssl command only (it signs the service account's token request).
See docs/play-release.md for the release flow.

    play-upload.py upload AAB --track internal --notes-from-git          (CI: push to main)
    play-upload.py upload AAB --track alpha --notes-dir DIR --notes-key v0.2.0   (CI: tag v0.2.0)
    play-upload.py promote --from-track alpha --to-track production --user-fraction 0.2
    play-upload.py rollout --track production --user-fraction 0.5     (1.0 completes it)
    play-upload.py complete --track production                        (= rollout 1.0)
    play-upload.py notes --notes-from-git --since-code 130            (print release notes only)

Every command is one edit, nothing is visible on Play before the last call:
    POST oauth2 token  (JWT signed with the service account's key, scope androidpublisher)
    POST   edits                     edits.insert
    ...    GET tracks / bundles, POST bundles (upload), PUT tracks/{track}
    POST   edits/{id}:commit         edits.commit
If a step fails, the edit is deleted (DELETE edits/{id}) and the script exits with an error.

upload never goes to production: production is only reached with promote (and rollout /
complete of a staged rollout there). If Play already has a bundle with the versionCode (the same
commit was uploaded before, e.g. a tag on a commit that is on internal already), upload reuses it
instead of uploading again (Play refuses a versionCode twice).

Release notes (at most 500 characters per language):
  --notes-dir DIR --notes-key KEY   DIR/<lang>/KEY.txt for en-US, de-DE and any other language
                                    folder in DIR; missing or too long: error.
  --notes-from-git                  "• <subject>" of the commits since the highest versionCode on
                                    any Play track (or --since-code N), else since the last v* tag;
                                    the same text for en-US and de-DE, cut at 500 characters.

The service account key (JSON) comes from $PLAY_SERVICE_ACCOUNT_JSON (its content) or
--service-account FILE. It is never printed. --dry-run prints the planned API calls without
network, credentials or openssl (reads of the current state are only printed, so give
--version-code / --since-code where they matter).
"""

import argparse
import base64
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

API = os.environ.get("PLAY_API_BASE", "https://androidpublisher.googleapis.com")
SCOPE = "https://www.googleapis.com/auth/androidpublisher"
DEFAULT_TOKEN_URI = "https://oauth2.googleapis.com/token"
DEFAULT_PACKAGE = "de.soerface.raumlicht"
STATUSES = ("draft", "completed")
NOTES_LIMIT = 500
GIT_NOTES_LANGUAGES = ("en-US", "de-DE")
PRODUCTION = "production"
COMMANDS = ("upload", "promote", "rollout", "complete", "notes")


class Fail(Exception):
    pass


class NotFound(Fail):
    pass


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def jwt_unsigned(client_email: str, token_uri: str, now: int) -> str:
    """header.claims of the token request (RFC 7523), to be signed with RS256."""
    header = {"alg": "RS256", "typ": "JWT"}
    claims = {"iss": client_email, "scope": SCOPE, "aud": token_uri, "iat": now, "exp": now + 3600}
    enc = lambda o: b64url(json.dumps(o, separators=(",", ":")).encode())
    return enc(header) + "." + enc(claims)


def rs256_sign(message: bytes, private_key_pem: str) -> bytes:
    """RSA-SHA256 (PKCS#1 v1.5) with openssl; the key goes through a private temp file."""
    with tempfile.TemporaryDirectory() as d:
        os.chmod(d, 0o700)
        key = os.path.join(d, "key.pem")
        fd = os.open(key, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(private_key_pem)
        try:
            r = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key], input=message,
                               capture_output=True, check=False)
        except FileNotFoundError:
            raise Fail("openssl not found (needed to sign the token request)")
        if r.returncode != 0:
            raise Fail("openssl could not sign with the service account key (is private_key a PEM RSA key?)")
        return r.stdout


def make_jwt(sa: dict, now: int) -> str:
    unsigned = jwt_unsigned(sa["client_email"], sa.get("token_uri") or DEFAULT_TOKEN_URI, now)
    return unsigned + "." + b64url(rs256_sign(unsigned.encode("ascii"), sa["private_key"]))


def load_service_account(path):
    if path:
        try:
            with open(path) as f:
                text = f.read()
        except OSError as e:
            raise Fail(f"cannot read the service account file: {e.strerror}")
    else:
        text = os.environ.get("PLAY_SERVICE_ACCOUNT_JSON", "")
        if not text.strip():
            raise Fail("no service account: set PLAY_SERVICE_ACCOUNT_JSON (the key file's JSON) or pass --service-account FILE")
    try:
        sa = json.loads(text)
    except ValueError:
        raise Fail("the service account key is not valid JSON (paste the whole key file)")
    missing = [k for k in ("client_email", "private_key") if not sa.get(k)]
    if sa.get("type") != "service_account" or missing:
        raise Fail("the service account key must be a Google service account JSON key"
                   + (f" (missing {', '.join(missing)})" if missing else ""))
    return sa


# ---- release notes -------------------------------------------------------------------------

def read_release_notes(directory, key, languages=GIT_NOTES_LANGUAGES):
    """[{language, text}] from DIR/<lang>/<key>.txt, for en-US, de-DE and every other language
    folder in DIR. All of them must have the file: a release on a testing track without notes
    in one language would show nothing (or stale text) to those testers."""
    langs = set(languages)
    if os.path.isdir(directory):
        langs |= {l for l in os.listdir(directory) if os.path.isdir(os.path.join(directory, l))}
    notes, missing = [], []
    for lang in sorted(langs):
        p = os.path.join(directory, lang, f"{key}.txt")
        if not os.path.isfile(p):
            missing.append(p)
            continue
        with open(p, encoding="utf-8") as f:
            text = f.read().strip()
        if not text:
            missing.append(p + " (empty)")
        elif len(text) > NOTES_LIMIT:
            raise Fail(f"{p}: {len(text)} characters, Play allows {NOTES_LIMIT}")
        else:
            notes.append({"language": lang, "text": text})
    if missing:
        raise Fail(f"release notes missing for {key}: " + ", ".join(missing)
                   + " (write them, commit, and tag that commit; see docs/play-release.md)")
    return notes


def format_notes(subjects, limit=NOTES_LIMIT):
    """'• subject' lines (newest first) within `limit` characters. What does not fit is counted
    in a last line '• … and N more'; a single overlong subject is cut at a word with '…'."""
    lines = ["• " + s.strip() for s in subjects if s.strip()]
    text = "\n".join(lines)
    if len(text) <= limit:
        return text
    for keep in range(len(lines) - 1, 0, -1):
        candidate = "\n".join(lines[:keep] + [f"• … and {len(lines) - keep} more"])
        if len(candidate) <= limit:
            return candidate
    # not even the newest subject fits with the "more" line: cut it at a word
    more = f"\n• … and {len(lines) - 1} more" if len(lines) > 1 else ""
    first = lines[0][:limit - len(more) - 1]
    if " " in first[2:]:
        first = first[:first.rindex(" ")]
    return first.rstrip() + "…" + more


def git(*args):
    try:
        return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout
    except (OSError, subprocess.CalledProcessError):
        return None


def git_count(rev="HEAD"):
    out = git("rev-list", "--count", rev)
    try:
        return int(out.strip()) if out else None
    except ValueError:
        return None


def git_subjects(since_code=None, head="HEAD"):
    """(subjects newest first, description): the commits after versionCode `since_code`
    (versionCode = commit count, main is linear), else after the last v* tag before HEAD, else
    the last 15."""
    n = git_count(head)
    if n is None:
        raise Fail("no git history here (release notes from git need the full clone)")
    if since_code is not None and 0 < since_code < n:
        args, desc = [f"{head}~{n - since_code}..{head}"], f"since versionCode {since_code}"
    else:
        tag = (git("describe", "--tags", "--abbrev=0", "--match", "v*", f"{head}^") or "").strip()
        if tag:
            args, desc = [f"{tag}..{head}"], f"since tag {tag}"
        else:
            args, desc = ["-15", head], "last 15 commits"
    out = git("log", "--first-parent", "--no-merges", "--format=%s", *args)
    if out is None:
        raise Fail(f"git log {' '.join(args)} failed")
    subjects = [s for s in out.splitlines() if s.strip()]
    if not subjects:   # e.g. HEAD is the tag itself: at least the commit
        subjects = [(git("log", "-1", "--format=%s", head) or "").strip()]
    return subjects, desc


def git_notes(since_code=None, languages=GIT_NOTES_LANGUAGES):
    subjects, desc = git_subjects(since_code)
    text = format_notes(subjects)
    return [{"language": l, "text": text} for l in languages], desc


# ---- Play API --------------------------------------------------------------------------------

def track_body(track, version_code, status, notes, name=None):
    release = {"versionCodes": [str(version_code)], "status": status}
    if name:
        release["name"] = name
    if notes:
        release["releaseNotes"] = notes
    return {"track": track, "releases": [release]}


def codes(release):
    return [int(c) for c in release.get("versionCodes") or []]


class Play:
    """The androidpublisher calls; `dry` only prints them (reads return None)."""

    def __init__(self, package, token=None, dry=False):
        self.package, self.token, self.dry = package, token, dry
        self.base = f"{API}/androidpublisher/v3/applications/{urllib.parse.quote(package)}"
        self.upload_base = f"{API}/upload/androidpublisher/v3/applications/{urllib.parse.quote(package)}"

    def call(self, method, url, body=None, data=None, content_type="application/json", summary=None):
        if self.dry:
            print(f"[dry-run] {method} {url}")
            if summary is not None:
                print("          " + summary)
            elif body is not None:
                print("          " + json.dumps(body, ensure_ascii=False))
            return None
        if body is not None:
            data = json.dumps(body).encode()
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Authorization", f"Bearer {self.token}")
        if data is not None:
            req.add_header("Content-Type", content_type)
        try:
            with urllib.request.urlopen(req, timeout=600) as r:
                raw = r.read()
        except urllib.error.HTTPError as e:
            detail = e.read().decode(errors="replace")
            try:
                detail = json.loads(detail)["error"]["message"]
            except (ValueError, KeyError, TypeError):
                pass
            cls = NotFound if e.code == 404 else Fail
            raise cls(f"{method} {url.split('/applications/')[-1]}: HTTP {e.code}: {detail}")
        except urllib.error.URLError as e:
            raise Fail(f"{method} {url}: {e.reason}")
        return json.loads(raw) if raw.strip() else {}

    def insert_edit(self):
        r = self.call("POST", f"{self.base}/edits", body={})
        return "DRY-RUN-EDIT" if self.dry else r["id"]

    def bundle_codes(self, edit):
        r = self.call("GET", f"{self.base}/edits/{edit}/bundles")
        return None if r is None else {int(b["versionCode"]) for b in r.get("bundles") or []}

    def upload_bundle(self, edit, aab_path, expected_code):
        size = os.path.getsize(aab_path)
        url = f"{self.upload_base}/edits/{edit}/bundles?uploadType=media"
        if self.dry:
            self.call("POST", url, summary=f"<{os.path.basename(aab_path)}, {size} bytes, application/octet-stream>")
            return expected_code
        with open(aab_path, "rb") as f:
            data = f.read()
        r = self.call("POST", url, data=data, content_type="application/octet-stream")
        code = int(r["versionCode"])
        if expected_code is not None and code != expected_code:
            raise Fail(f"Play read versionCode {code} from the bundle, expected {expected_code}")
        return code

    def tracks(self, edit):
        r = self.call("GET", f"{self.base}/edits/{edit}/tracks")
        return None if r is None else r.get("tracks") or []

    def get_track(self, edit, track):
        """The track's releases ([] for a track without any); None in a dry run."""
        try:
            r = self.call("GET", f"{self.base}/edits/{edit}/tracks/{urllib.parse.quote(track)}")
        except NotFound:
            return []
        return None if r is None else r.get("releases") or []

    def update_track(self, edit, track, body):
        return self.call("PUT", f"{self.base}/edits/{edit}/tracks/{urllib.parse.quote(track)}", body=body)

    def commit(self, edit, changes_not_sent_for_review=False):
        q = "?changesNotSentForReview=true" if changes_not_sent_for_review else ""
        return self.call("POST", f"{self.base}/edits/{edit}:commit{q}")

    def delete_edit(self, edit):
        try:
            self.call("DELETE", f"{self.base}/edits/{edit}")
        except Fail:
            pass


def access_token(sa, now=None):
    jwt = make_jwt(sa, int(now if now is not None else time.time()))
    data = urllib.parse.urlencode({
        "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
        "assertion": jwt,
    }).encode()
    uri = os.environ.get("PLAY_TOKEN_URI") or sa.get("token_uri") or DEFAULT_TOKEN_URI
    req = urllib.request.Request(uri, data=data, method="POST")
    req.add_header("Content-Type", "application/x-www-form-urlencoded")
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return json.loads(r.read())["access_token"]
    except urllib.error.HTTPError as e:
        detail = e.read().decode(errors="replace")
        try:
            detail = json.loads(detail).get("error_description") or detail
        except ValueError:
            pass
        raise Fail(f"token request failed: HTTP {e.code}: {detail}")


# ---- track logic (pure, tested offline) ------------------------------------------------------

def highest_code_below(tracks, below):
    """The highest versionCode on any track lower than `below` (the last earlier upload), or None."""
    found = [c for t in tracks for r in t.get("releases") or [] for c in codes(r) if below is None or c < below]
    return max(found) if found else None


def pick_source_release(releases, version_code=None, track="source"):
    """The release to promote: the one with `version_code`, else the track's current release
    (completed, else in progress; the highest versionCode)."""
    if version_code is not None:
        for r in releases:
            if version_code in codes(r):
                return r
        there = ", ".join(str(c) for r in releases for c in codes(r)) or "nothing"
        raise Fail(f"versionCode {version_code} is not on track '{track}' (there: {there})")
    for status in ("completed", "inProgress"):
        rs = [r for r in releases if r.get("status") == status and codes(r)]
        if rs:
            return max(rs, key=lambda r: max(codes(r)))
    raise Fail(f"track '{track}' has no completed or in-progress release to promote")


def fraction_status(fraction):
    if not 0 < fraction <= 1:
        raise Fail(f"--user-fraction must be more than 0 and at most 1, got {fraction}")
    return "completed" if fraction >= 1 else "inProgress"


def promote_body(target, source_release, target_releases, fraction):
    """Target track body: the source release (same versionCodes, name, notes), completed or as a
    staged rollout to `fraction` of the users. A staged rollout keeps the target's completed
    release for everyone else; older in-progress / halted releases on the target are replaced."""
    status = fraction_status(fraction)
    new_codes = codes(source_release)
    release = {"versionCodes": [str(c) for c in new_codes], "status": status}
    for k in ("name", "releaseNotes"):
        if source_release.get(k):
            release[k] = source_release[k]
    if status == "inProgress":
        release["userFraction"] = fraction
    releases = [release]
    for r in target_releases:
        if r.get("status") != "completed" or not codes(r):
            continue
        if set(codes(r)) == set(new_codes):
            raise Fail(f"versionCode {max(new_codes)} is already completed on '{target}'")
        if max(codes(r)) >= max(new_codes):
            raise Fail(f"'{target}' already has versionCode {max(codes(r))}, newer than {max(new_codes)}")
        if status == "inProgress":
            releases.append({k: v for k, v in r.items() if k in ("versionCodes", "status", "name", "releaseNotes")})
    return {"track": target, "releases": releases}


def rollout_body(track, releases, fraction, version_code=None):
    """The staged rollout on `track` with a new user fraction, or (1.0) completed, which replaces
    the previously completed release. A halted rollout is resumed."""
    status = fraction_status(fraction)
    staged = [r for r in releases if r.get("status") in ("inProgress", "halted") and codes(r)
              and (version_code is None or version_code in codes(r))]
    if not staged:
        raise Fail(f"no staged rollout on track '{track}'"
                   + (f" with versionCode {version_code}" if version_code is not None else ""))
    rel = dict(max(staged, key=lambda r: max(codes(r))))
    rel["status"] = status
    rel.pop("userFraction", None)
    out = [rel]
    if status == "inProgress":
        rel["userFraction"] = fraction
        out += [r for r in releases if r.get("status") == "completed"]
    return {"track": track, "releases": out}


# ---- commands --------------------------------------------------------------------------------

def connect(a):
    if a.dry_run:
        print(f"[dry-run] POST <token_uri> (JWT for the service account, scope {SCOPE})")
        return Play(a.package, dry=True)
    sa = load_service_account(a.service_account)
    play = Play(a.package, token=access_token(sa))
    print(f"Signed in as {sa['client_email']}")
    return play


def in_edit(a, play, work):
    edit = play.insert_edit()
    try:
        result = work(edit)
        play.commit(edit, a.changes_not_sent_for_review)
        return result
    except BaseException:
        if not a.dry_run:
            play.delete_edit(edit)
        raise


def cmd_upload(a):
    if not os.path.isfile(a.aab):
        raise Fail(f"bundle not found: {a.aab}")
    if not a.aab.endswith(".aab"):
        raise Fail(f"not an .aab: {a.aab}")
    track = a.track.strip()
    if not track:
        raise Fail("empty --track")
    if track == PRODUCTION:
        raise Fail("upload never goes to production: upload to a testing track, then `promote` it "
                   "(docs/play-release.md)")
    if a.notes_dir and a.notes_from_git:
        raise Fail("--notes-dir and --notes-from-git exclude each other")
    if a.notes_dir and not a.notes_key:
        raise Fail("--notes-dir needs --notes-key (the file name, e.g. the tag)")
    # a tag's notes are checked before anything is sent
    file_notes = read_release_notes(a.notes_dir, a.notes_key) if a.notes_dir else []
    code = a.version_code if a.version_code is not None else (git_count() if a.dry_run else None)
    if a.dry_run and code is None:
        raise Fail("--dry-run needs --version-code (no git history here)")

    play = connect(a)

    def work(edit):
        existing = play.bundle_codes(edit)
        if code is not None and existing is not None and code in existing:
            print(f"Play already has versionCode {code}: using that bundle, not uploading {os.path.basename(a.aab)}")
            got = code
        else:
            got = play.upload_bundle(edit, a.aab, code)
            print(f"{'Would upload' if a.dry_run else 'Uploaded'} {os.path.basename(a.aab)}: versionCode {got}")
        notes = file_notes
        if a.notes_from_git:
            since = a.since_code
            if since is None:
                tracks = play.tracks(edit)
                since = None if tracks is None else highest_code_below(tracks, got)
            notes, desc = git_notes(since)
            print(f"Release notes from git, {desc}:\n" + notes[0]["text"])
        try:
            play.update_track(edit, track, track_body(track, got, a.status, notes, a.release_name))
        except Fail as e:
            # An app never published on any track ("draft app") only takes draft releases.
            if not (a.draft_on_draft_app and a.status != "draft" and "draft app" in str(e)):
                raise
            print(f"warning: {e}\nThe app is still a draft on Play: uploading as draft instead; "
                  "roll out the first release in the Play Console.")
            a.status = "draft"
            play.update_track(edit, track, track_body(track, got, a.status, notes, a.release_name))
        return got, notes

    got, notes = in_edit(a, play, work)
    langs = ", ".join(n["language"] for n in notes) or "none"
    verb = "Would publish" if a.dry_run else "Published"
    print(f"{verb} versionCode {got} to track '{track}' as {a.status} (release notes: {langs})")
    if a.status == "draft":
        print("Draft: roll it out in the Play Console (Test and release > the track).")
    return 0


def cmd_promote(a):
    if a.from_track == a.to_track:
        raise Fail("--from-track and --to-track are the same")
    fraction_status(a.user_fraction)
    play = connect(a)

    def work(edit):
        source = play.get_track(edit, a.from_track)
        target = play.get_track(edit, a.to_track)
        if source is None:   # dry run: the current state is unknown
            vc = a.version_code if a.version_code is not None else f"<current release on {a.from_track}>"
            src = {"versionCodes": [str(vc)], "status": "completed", "releaseNotes": "<copied from the source release>"}
            body = promote_body(a.to_track, dict(src, versionCodes=["0"]), [], a.user_fraction)
            body["releases"][0].update(versionCodes=src["versionCodes"], releaseNotes=src["releaseNotes"])
        else:
            src = pick_source_release(source, a.version_code, a.from_track)
            body = promote_body(a.to_track, src, target, a.user_fraction)
        play.update_track(edit, a.to_track, body)
        return body["releases"][0]

    rel = in_edit(a, play, work)
    how = "completely" if rel["status"] == "completed" else f"to {rel['userFraction']:.0%} of the users"
    verb = "Would promote" if a.dry_run else "Promoted"
    print(f"{verb} versionCode {', '.join(rel['versionCodes'])} from '{a.from_track}' to '{a.to_track}', rolled out {how}")
    if a.to_track == PRODUCTION and not a.dry_run:
        print("Production changes go through Google's review before users get them (Play Console > Publishing overview).")
    return 0


def cmd_rollout(a):
    status = fraction_status(a.user_fraction)
    play = connect(a)

    def work(edit):
        releases = play.get_track(edit, a.track)
        if releases is None:   # dry run
            vc = a.version_code if a.version_code is not None else f"<staged release on {a.track}>"
            rel = {"versionCodes": [str(vc)], "status": status}
            if status == "inProgress":
                rel["userFraction"] = a.user_fraction
            body = {"track": a.track, "releases": [rel]}
        else:
            body = rollout_body(a.track, releases, a.user_fraction, a.version_code)
        play.update_track(edit, a.track, body)
        return body["releases"][0]

    rel = in_edit(a, play, work)
    verb = "Would set" if a.dry_run else "Set"
    how = "completed (all users)" if rel["status"] == "completed" else f"{rel['userFraction']:.0%} of the users"
    print(f"{verb} the rollout of versionCode {', '.join(rel['versionCodes'])} on '{a.track}' to {how}")
    return 0


def cmd_notes(a):
    if a.notes_dir:
        if not a.notes_key:
            raise Fail("--notes-dir needs --notes-key")
        notes, desc = read_release_notes(a.notes_dir, a.notes_key), f"{a.notes_dir}/<lang>/{a.notes_key}.txt"
    else:
        notes, desc = git_notes(a.since_code)
        desc = "commit subjects " + desc
    print(f"Release notes ({desc}):")
    for n in notes:
        print(f"--- {n['language']} ({len(n['text'])} characters)\n{n['text']}")
    return 0


def parser():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = p.add_subparsers(dest="command", required=True)

    def common(sp):
        sp.add_argument("--package", default=DEFAULT_PACKAGE)
        sp.add_argument("--service-account", metavar="FILE", help="JSON key file (default: $PLAY_SERVICE_ACCOUNT_JSON)")
        sp.add_argument("--changes-not-sent-for-review", action="store_true",
                        help="commit with changesNotSentForReview=true (when Play asks for it)")
        sp.add_argument("--dry-run", action="store_true", help="print the planned API calls, send nothing")

    def notes_args(sp):
        sp.add_argument("--notes-dir", "--release-notes", metavar="DIR", dest="notes_dir",
                        help="DIR/<lang>/<KEY>.txt for every language folder (a tag's notes)")
        sp.add_argument("--notes-key", metavar="KEY", help="file name without .txt, e.g. the tag v0.2.0")
        sp.add_argument("--notes-from-git", action="store_true",
                        help="commit subjects since the last upload to Play (or --since-code)")
        sp.add_argument("--since-code", type=int, metavar="N",
                        help="with --notes-from-git: the commits after versionCode N (default: the highest on Play)")

    u = sub.add_parser("upload", help="upload a bundle to a testing track")
    u.add_argument("aab", help="the signed .aab")
    u.add_argument("--track", default="internal",
                   help="internal, alpha (closed testing), beta (open testing) or a custom closed track; never production")
    u.add_argument("--status", default="completed", choices=STATUSES,
                   help="completed: roll out to the track; draft: prepare it, roll out in the Play Console")
    u.add_argument("--release-name", help="release name shown in the Play Console (default: Play's, the versionName)")
    u.add_argument("--version-code", type=int,
                   help="expected versionCode (checked against the bundle; default for --dry-run: git commit count)")
    u.add_argument("--draft-on-draft-app", action="store_true",
                   help="if Play refuses the release because the app was never published yet, upload it as draft")
    notes_args(u)
    common(u)

    pr = sub.add_parser("promote", help="copy a release from one track to another, without rebuilding")
    pr.add_argument("--from-track", default="alpha")
    pr.add_argument("--to-track", default=PRODUCTION)
    pr.add_argument("--version-code", type=int, help="default: the current release on --from-track")
    pr.add_argument("--user-fraction", type=float, default=0.2,
                    help="staged rollout share, 1.0 = everyone at once (default 0.2)")
    common(pr)

    ro = sub.add_parser("rollout", help="change the user fraction of a staged rollout (1.0 completes it)")
    ro.add_argument("--track", default=PRODUCTION)
    ro.add_argument("--user-fraction", type=float, required=True)
    ro.add_argument("--version-code", type=int, help="default: the staged release on the track")
    common(ro)

    co = sub.add_parser("complete", help="complete a staged rollout (= rollout --user-fraction 1)")
    co.add_argument("--track", default=PRODUCTION)
    co.add_argument("--version-code", type=int, help="default: the staged release on the track")
    common(co)

    no = sub.add_parser("notes", help="print the release notes an upload would use (no network)")
    notes_args(no)
    return p


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    if argv and argv[0] not in COMMANDS and not argv[0].startswith("-"):
        argv.insert(0, "upload")   # the old form: play-upload.py AAB ...
    a = parser().parse_args(argv)
    try:
        if a.command == "upload":
            return cmd_upload(a)
        if a.command == "promote":
            return cmd_promote(a)
        if a.command == "complete":
            a.user_fraction = 1.0
            return cmd_rollout(a)
        if a.command == "rollout":
            return cmd_rollout(a)
        return cmd_notes(a)
    except Fail as e:
        print(f"error: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
