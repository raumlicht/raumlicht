#!/usr/bin/env python3
"""Offline tests for scripts/play-upload.py: JWT construction and signature (with a throwaway
RSA key made by openssl in a temp dir, never stored), release notes, the dry run, and the full
call sequence against a fake Play API on localhost.

    python3 scripts/test_play_upload.py      (needs openssl on PATH)
"""

import base64
import contextlib
import importlib.util
import io
import json
import os
import subprocess
import tempfile
import threading
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("play_upload", os.path.join(HERE, "play-upload.py"))
pu = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pu)


def unb64url(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


class Tmp(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = self._tmp.name
        self.key = os.path.join(self.dir, "throwaway.pem")
        self.pub = os.path.join(self.dir, "throwaway.pub")
        subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048",
                        "-out", self.key], check=True, capture_output=True)
        subprocess.run(["openssl", "pkey", "-in", self.key, "-pubout", "-out", self.pub],
                       check=True, capture_output=True)
        with open(self.key) as f:
            self.sa = {"type": "service_account", "client_email": "ci@example.iam.gserviceaccount.com",
                       "private_key": f.read(), "token_uri": "https://oauth2.example/token"}
        self.aab = os.path.join(self.dir, "raumlicht-0.1.120-abc.aab")
        with open(self.aab, "wb") as f:
            f.write(b"PK\x03\x04 not really a bundle")

    def tearDown(self):
        self._tmp.cleanup()


class JwtTest(Tmp):
    def test_jwt_header_claims_and_signature(self):
        jwt = pu.make_jwt(self.sa, now=1_800_000_000)
        h, c, s = jwt.split(".")
        self.assertEqual(json.loads(unb64url(h)), {"alg": "RS256", "typ": "JWT"})
        self.assertEqual(json.loads(unb64url(c)), {
            "iss": "ci@example.iam.gserviceaccount.com",
            "scope": "https://www.googleapis.com/auth/androidpublisher",
            "aud": "https://oauth2.example/token",
            "iat": 1_800_000_000, "exp": 1_800_003_600,
        })
        self.assertNotIn("=", jwt)
        sig = os.path.join(self.dir, "sig")
        with open(sig, "wb") as f:
            f.write(unb64url(s))
        r = subprocess.run(["openssl", "dgst", "-sha256", "-verify", self.pub, "-signature", sig],
                           input=f"{h}.{c}".encode(), capture_output=True)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        # a changed claim does not verify
        r = subprocess.run(["openssl", "dgst", "-sha256", "-verify", self.pub, "-signature", sig],
                           input=f"{h}.{c}x".encode(), capture_output=True)
        self.assertNotEqual(r.returncode, 0)

    def test_bad_key_fails_clearly(self):
        with self.assertRaises(pu.Fail):
            pu.make_jwt(dict(self.sa, private_key="-----BEGIN PRIVATE KEY-----\nnope\n-----END PRIVATE KEY-----\n"), 0)

    def test_service_account_from_env(self):
        os.environ["PLAY_SERVICE_ACCOUNT_JSON"] = json.dumps(self.sa)
        try:
            self.assertEqual(pu.load_service_account(None)["client_email"], self.sa["client_email"])
            os.environ["PLAY_SERVICE_ACCOUNT_JSON"] = ""
            with self.assertRaisesRegex(pu.Fail, "PLAY_SERVICE_ACCOUNT_JSON"):
                pu.load_service_account(None)
            os.environ["PLAY_SERVICE_ACCOUNT_JSON"] = '{"type": "authorized_user"}'
            with self.assertRaisesRegex(pu.Fail, "service account"):
                pu.load_service_account(None)
        finally:
            del os.environ["PLAY_SERVICE_ACCOUNT_JSON"]


class NotesTest(Tmp):
    def write(self, lang, name, text):
        os.makedirs(os.path.join(self.dir, "notes", lang), exist_ok=True)
        with open(os.path.join(self.dir, "notes", lang, name), "w", encoding="utf-8") as f:
            f.write(text)

    def test_specific_version_wins_over_default(self):
        self.write("de-DE", "default.txt", "Allgemein\n")
        self.write("de-DE", "120.txt", "Für 120")
        self.write("en-US", "default.txt", "General")
        notes = pu.read_release_notes(os.path.join(self.dir, "notes"), 120)
        self.assertEqual(notes, [{"language": "de-DE", "text": "Für 120"}, {"language": "en-US", "text": "General"}])
        notes = pu.read_release_notes(os.path.join(self.dir, "notes"), 121)
        self.assertEqual(notes[0]["text"], "Allgemein")

    def test_too_long(self):
        self.write("de-DE", "default.txt", "x" * 501)
        with self.assertRaisesRegex(pu.Fail, "500"):
            pu.read_release_notes(os.path.join(self.dir, "notes"), 1)

    def test_track_body(self):
        self.assertEqual(pu.track_body("alpha", 120, "draft", []),
                         {"track": "alpha", "releases": [{"versionCodes": ["120"], "status": "draft"}]})


class DryRunTest(Tmp):
    def test_prints_planned_calls_without_credentials(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = pu.main([self.aab, "--dry-run", "--version-code", "120", "--track", "alpha", "--status", "draft",
                          "--release-notes", os.path.join(HERE, "..", "docs", "play", "release-notes")])
        text = out.getvalue()
        self.assertEqual(rc, 0, text)
        lines = [l.split()[1:3] for l in text.splitlines() if l.startswith("[dry-run] ")]
        base = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/de.soerface.raumlicht"
        self.assertEqual([l[0] for l in lines], ["POST", "POST", "POST", "PUT", "POST"])
        self.assertEqual(lines[1][1], base + "/edits")
        self.assertIn("/upload/androidpublisher/v3/applications/de.soerface.raumlicht/edits/DRY-RUN-EDIT/bundles?uploadType=media", lines[2][1])
        self.assertEqual(lines[3][1], base + "/edits/DRY-RUN-EDIT/tracks/alpha")
        self.assertEqual(lines[4][1], base + "/edits/DRY-RUN-EDIT:commit")
        self.assertIn('"status": "draft"', text)
        self.assertIn('"versionCodes": ["120"]', text)

    def test_missing_aab(self):
        with contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(pu.main([os.path.join(self.dir, "nope.aab"), "--dry-run", "--version-code", "1"]), 1)
        self.assertIn("bundle not found", err.getvalue())

    def test_missing_secret(self):
        os.environ.pop("PLAY_SERVICE_ACCOUNT_JSON", None)
        with contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(pu.main([self.aab]), 1)
        self.assertIn("PLAY_SERVICE_ACCOUNT_JSON", err.getvalue())


class FakePlay(BaseHTTPRequestHandler):
    calls = []
    fail_track = False

    def log_message(self, *a):
        pass

    def reply(self, code, obj):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def handle_any(self):
        n = int(self.headers.get("Content-Length") or 0)
        data = self.rfile.read(n) if n else b""
        path = urllib.parse.urlsplit(self.path).path
        FakePlay.calls.append((self.command, self.path, self.headers.get("Authorization"), data))
        if path == "/token":
            form = urllib.parse.parse_qs(data.decode())
            ok = form.get("grant_type") == ["urn:ietf:params:oauth:grant-type:jwt-bearer"] and form.get("assertion")
            return self.reply(200 if ok else 400, {"access_token": "tok", "expires_in": 3600})
        if self.headers.get("Authorization") != "Bearer tok":
            return self.reply(401, {"error": {"message": "no token"}})
        if self.command == "POST" and path.endswith("/edits"):
            return self.reply(200, {"id": "E1"})
        if self.command == "POST" and path.endswith("/edits/E1/bundles"):
            return self.reply(200, {"versionCode": 120, "sha256": "x"})
        if self.command == "PUT" and "/tracks/" in path:
            if FakePlay.fail_track:
                return self.reply(403, {"error": {"message": "Only releases with status draft may be created on draft app."}})
            return self.reply(200, json.loads(data))
        if self.command == "POST" and path.endswith("/edits/E1:commit"):
            return self.reply(200, {"id": "E1"})
        if self.command == "DELETE" and path.endswith("/edits/E1"):
            return self.reply(204, {})
        return self.reply(404, {"error": {"message": "unexpected " + self.path}})

    do_GET = do_POST = do_PUT = do_DELETE = handle_any


class FakeServerTest(Tmp):
    def setUp(self):
        super().setUp()
        FakePlay.calls, FakePlay.fail_track = [], False
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), FakePlay)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{self.server.server_port}"
        self.old_api, pu.API = pu.API, base
        self.sa["token_uri"] = base + "/token"
        self.sa_file = os.path.join(self.dir, "sa.json")
        with open(self.sa_file, "w") as f:
            json.dump(self.sa, f)

    def tearDown(self):
        pu.API = self.old_api
        self.server.shutdown()
        self.server.server_close()
        super().tearDown()

    def run_main(self, *extra):
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()) as err:
            rc = pu.main([self.aab, "--service-account", self.sa_file, *extra])
        return rc, out.getvalue(), err.getvalue()

    def test_full_sequence(self):
        rc, out, err = self.run_main("--track", "internal", "--version-code", "120")
        self.assertEqual(rc, 0, err)
        seq = [(m, urllib.parse.urlsplit(p).path.split("/applications/")[-1]) for m, p, _, _ in FakePlay.calls]
        self.assertEqual(seq, [
            ("POST", "/token"),
            ("POST", "de.soerface.raumlicht/edits"),
            ("POST", "de.soerface.raumlicht/edits/E1/bundles"),
            ("PUT", "de.soerface.raumlicht/edits/E1/tracks/internal"),
            ("POST", "de.soerface.raumlicht/edits/E1:commit"),
        ])
        self.assertEqual(FakePlay.calls[2][3], b"PK\x03\x04 not really a bundle")
        self.assertIn("/upload/androidpublisher/v3/", FakePlay.calls[2][1])
        track = json.loads(FakePlay.calls[3][3])
        self.assertEqual(track["releases"][0], {"versionCodes": ["120"], "status": "completed"})

    def test_failure_deletes_the_edit(self):
        FakePlay.fail_track = True
        rc, out, err = self.run_main()
        self.assertEqual(rc, 1)
        self.assertIn("draft app", err)
        self.assertEqual(FakePlay.calls[-1][0], "DELETE")

    def test_version_code_mismatch(self):
        rc, out, err = self.run_main("--version-code", "121")
        self.assertEqual(rc, 1)
        self.assertIn("expected 121", err)


if __name__ == "__main__":
    unittest.main()
