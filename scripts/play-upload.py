#!/usr/bin/env python3
"""Upload an Android App Bundle to Google Play (androidpublisher v3), with the standard library
and the openssl command only (it signs the service account's token request).

    scripts/play-upload.py build/play/raumlicht-0.1.120-abcdef12.aab \\
        --track internal --status completed --release-notes docs/play/release-notes

What it does, as one edit (nothing is visible on Play before the last call):
    POST oauth2 token  (JWT signed with the service account's key, scope androidpublisher)
    POST   edits                     edits.insert
    POST   edits/{id}/bundles        bundles.upload (the AAB)
    PUT    edits/{id}/tracks/{track} tracks.update (one release with this version code)
    POST   edits/{id}:commit         edits.commit
If a step fails, the edit is deleted (DELETE edits/{id}) and the script exits with an error.

The service account key (JSON) comes from $PLAY_SERVICE_ACCOUNT_JSON (its content) or
--service-account FILE. It is never printed. Tracks: internal, alpha (closed testing),
beta (open testing), production, or the name of a custom closed track.

Release notes (optional): DIR/<language>/<versionCode>.txt, else DIR/<language>/default.txt,
for every language folder in DIR (e.g. de-DE, en-US); at most 500 characters each.

--dry-run prints the planned API calls without network, credentials or openssl.
See docs/play-release.md.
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


class Fail(Exception):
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


def read_release_notes(directory, version_code):
    """[{language, text}] from DIR/<lang>/<versionCode>.txt or DIR/<lang>/default.txt."""
    if not directory:
        return []
    if not os.path.isdir(directory):
        raise Fail(f"release notes directory not found: {directory}")
    notes = []
    for lang in sorted(os.listdir(directory)):
        d = os.path.join(directory, lang)
        if not os.path.isdir(d):
            continue
        for name in (f"{version_code}.txt", "default.txt"):
            p = os.path.join(d, name)
            if os.path.isfile(p):
                with open(p, encoding="utf-8") as f:
                    text = f.read().strip()
                if len(text) > NOTES_LIMIT:
                    raise Fail(f"{p}: {len(text)} characters, Play allows {NOTES_LIMIT}")
                if text:
                    notes.append({"language": lang, "text": text})
                break
    return notes


def track_body(track, version_code, status, notes, name=None):
    release = {"versionCodes": [str(version_code)], "status": status}
    if name:
        release["name"] = name
    if notes:
        release["releaseNotes"] = notes
    return {"track": track, "releases": [release]}


class Play:
    """The androidpublisher calls; `dry` only prints them."""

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
            raise Fail(f"{method} {url.split('/applications/')[-1]}: HTTP {e.code}: {detail}")
        except urllib.error.URLError as e:
            raise Fail(f"{method} {url}: {e.reason}")
        return json.loads(raw) if raw.strip() else {}

    def insert_edit(self):
        r = self.call("POST", f"{self.base}/edits", body={})
        return "DRY-RUN-EDIT" if self.dry else r["id"]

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


def git_count():
    try:
        return int(subprocess.run(["git", "rev-list", "--count", "HEAD"], capture_output=True,
                                  text=True, check=True).stdout.strip())
    except (OSError, subprocess.CalledProcessError, ValueError):
        return None


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("aab", help="the signed .aab")
    p.add_argument("--package", default=DEFAULT_PACKAGE)
    p.add_argument("--track", default="internal")
    p.add_argument("--status", default="completed", choices=STATUSES,
                   help="completed: roll out to the track; draft: prepare it, roll out in the Play Console")
    p.add_argument("--release-notes", metavar="DIR", help="DIR/<lang>/<versionCode>.txt or default.txt")
    p.add_argument("--release-name", help="release name shown in the Play Console (default: Play's, the versionName)")
    p.add_argument("--version-code", type=int,
                   help="expected versionCode (checked against the bundle; default for --dry-run: git commit count)")
    p.add_argument("--service-account", metavar="FILE", help="JSON key file (default: $PLAY_SERVICE_ACCOUNT_JSON)")
    p.add_argument("--changes-not-sent-for-review", action="store_true",
                   help="commit with changesNotSentForReview=true (when Play asks for it)")
    p.add_argument("--dry-run", action="store_true", help="print the planned API calls, send nothing")
    a = p.parse_args(argv)

    try:
        if not os.path.isfile(a.aab):
            raise Fail(f"bundle not found: {a.aab}")
        if not a.aab.endswith(".aab"):
            raise Fail(f"not an .aab: {a.aab}")
        if not a.track.strip():
            raise Fail("empty --track")
        code = a.version_code if a.version_code is not None else (git_count() if a.dry_run else None)
        if a.dry_run and code is None:
            raise Fail("--dry-run needs --version-code (no git history here)")

        if a.dry_run:
            play = Play(a.package, dry=True)
            print(f"[dry-run] POST <token_uri> (JWT for the service account, scope {SCOPE})")
        else:
            sa = load_service_account(a.service_account)
            play = Play(a.package, token=access_token(sa))
            print(f"Signed in as {sa['client_email']}")

        edit = play.insert_edit()
        try:
            code = play.upload_bundle(edit, a.aab, code)
            print(f"{'Would upload' if a.dry_run else 'Uploaded'} {os.path.basename(a.aab)}: versionCode {code}")
            notes = read_release_notes(a.release_notes, code)
            body = track_body(a.track, code, a.status, notes, a.release_name)
            play.update_track(edit, a.track, body)
            play.commit(edit, a.changes_not_sent_for_review)
        except BaseException:
            if not a.dry_run:
                play.delete_edit(edit)
            raise
        langs = ", ".join(n["language"] for n in notes) or "none"
        verb = "Would publish" if a.dry_run else "Published"
        print(f"{verb} versionCode {code} to track '{a.track}' as {a.status} (release notes: {langs})")
        if a.status == "draft":
            print("Draft: roll it out in the Play Console (Test and release > the track).")
        return 0
    except Fail as e:
        print(f"error: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
