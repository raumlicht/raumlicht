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

    def test_tag_notes_for_every_language(self):
        self.write("de-DE", "v0.2.0.txt", "Für 0.2.0\n")
        self.write("en-US", "v0.2.0.txt", "For 0.2.0")
        notes = pu.read_release_notes(os.path.join(self.dir, "notes"), "v0.2.0")
        self.assertEqual(notes, [{"language": "de-DE", "text": "Für 0.2.0"}, {"language": "en-US", "text": "For 0.2.0"}])

    def test_missing_language_fails_clearly(self):
        self.write("de-DE", "v0.2.0.txt", "Für 0.2.0")
        self.write("en-US", "default.txt", "General")
        with self.assertRaisesRegex(pu.Fail, r"missing for v0.2.0: .*en-US/v0.2.0.txt"):
            pu.read_release_notes(os.path.join(self.dir, "notes"), "v0.2.0")

    def test_no_directory_names_both_files(self):
        with self.assertRaisesRegex(pu.Fail, r"de-DE/v1.txt, .*en-US/v1.txt"):
            pu.read_release_notes(os.path.join(self.dir, "nope"), "v1")

    def test_extra_language_folder_is_required_too(self):
        for lang in ("de-DE", "en-US"):
            self.write(lang, "v1.txt", "x")
        os.makedirs(os.path.join(self.dir, "notes", "fr-FR"))
        with self.assertRaisesRegex(pu.Fail, "fr-FR/v1.txt"):
            pu.read_release_notes(os.path.join(self.dir, "notes"), "v1")

    def test_too_long(self):
        self.write("de-DE", "v1.txt", "x" * 501)
        self.write("en-US", "v1.txt", "x")
        with self.assertRaisesRegex(pu.Fail, "500"):
            pu.read_release_notes(os.path.join(self.dir, "notes"), "v1")

    def test_track_body(self):
        self.assertEqual(pu.track_body("alpha", 120, "draft", []),
                         {"track": "alpha", "releases": [{"versionCodes": ["120"], "status": "draft"}]})


class FormatNotesTest(unittest.TestCase):
    def test_all_fit(self):
        self.assertEqual(pu.format_notes(["B", "A", " "]), "• B\n• A")

    def test_cut_with_more_line(self):
        subjects = [f"Commit number {i:03d} with a reasonably long subject line" for i in range(40)]
        text = pu.format_notes(subjects)
        self.assertLessEqual(len(text), 500)
        lines = text.splitlines()
        self.assertEqual(lines[0], "• " + subjects[0])
        kept = len(lines) - 1
        self.assertEqual(lines[-1], f"• … and {40 - kept} more")
        self.assertTrue(all(l.startswith("• Commit number") for l in lines[:-1]))

    def test_single_overlong_subject_is_cut_at_a_word(self):
        text = pu.format_notes(["word " * 200])
        self.assertLessEqual(len(text), 500)
        self.assertTrue(text.endswith("word…"), text[-20:])
        text = pu.format_notes(["word " * 200, "second"])
        self.assertLessEqual(len(text), 500)
        self.assertTrue(text.endswith("…\n• … and 1 more"), text[-30:])

    def test_exactly_the_limit(self):
        self.assertEqual(len(pu.format_notes(["x" * 498])), 500)
        self.assertLessEqual(len(pu.format_notes(["x" * 499])), 500)


class GitNotesTest(unittest.TestCase):
    """Release notes from the commit subjects of a throwaway repository."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.old = os.getcwd()
        os.chdir(self._tmp.name)
        env = dict(GIT_AUTHOR_NAME="T", GIT_AUTHOR_EMAIL="t@example", GIT_COMMITTER_NAME="T",
                   GIT_COMMITTER_EMAIL="t@example")
        self.env = {**os.environ, **env}
        self.g("init", "-q", "-b", "main")
        for i in range(1, 8):   # versionCodes 1..7
            self.g("commit", "-q", "--allow-empty", "-m", f"Change {i}")
            if i == 3:
                self.g("tag", "v0.1")
            if i == 5:
                self.g("tag", "latest")   # the rolling Forgejo release tag: not a version

    def g(self, *args):
        subprocess.run(["git", *args], check=True, capture_output=True, env=self.env)

    def tearDown(self):
        os.chdir(self.old)
        self._tmp.cleanup()

    def test_since_version_code(self):
        subjects, desc = pu.git_subjects(5)
        self.assertEqual(subjects, ["Change 7", "Change 6"])
        self.assertIn("versionCode 5", desc)

    def test_since_last_v_tag(self):
        subjects, desc = pu.git_subjects(None)
        self.assertEqual(subjects, ["Change 7", "Change 6", "Change 5", "Change 4"])
        self.assertIn("v0.1", desc)

    def test_nothing_on_play_newer_than_head(self):
        subjects, _ = pu.git_subjects(7)   # not below HEAD: falls back to the tag
        self.assertEqual(subjects[0], "Change 7")

    def test_both_languages(self):
        notes, _ = pu.git_notes(6)
        self.assertEqual(notes, [{"language": "en-US", "text": "• Change 7"}, {"language": "de-DE", "text": "• Change 7"}])

    def test_notes_command(self):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(pu.main(["notes", "--notes-from-git", "--since-code", "6"]), 0)
        self.assertIn("--- en-US (10 characters)\n• Change 7", out.getvalue())


class TrackLogicTest(unittest.TestCase):
    ALPHA = [{"versionCodes": ["130"], "status": "completed", "name": "0.1.130-abc",
              "releaseNotes": [{"language": "en-US", "text": "New"}]},
             {"versionCodes": ["120"], "status": "draft"}]

    def test_highest_code_below(self):
        tracks = [{"track": "internal", "releases": [{"versionCodes": ["131"]}, {"versionCodes": ["140"]}]},
                  {"track": "alpha", "releases": self.ALPHA}]
        self.assertEqual(pu.highest_code_below(tracks, 140), 131)
        self.assertEqual(pu.highest_code_below(tracks, 120), None)
        self.assertEqual(pu.highest_code_below([], 5), None)

    def test_pick_source(self):
        self.assertEqual(pu.pick_source_release(self.ALPHA)["name"], "0.1.130-abc")
        self.assertEqual(pu.pick_source_release(self.ALPHA, 120)["status"], "draft")
        with self.assertRaisesRegex(pu.Fail, "125 is not on track"):
            pu.pick_source_release(self.ALPHA, 125)
        with self.assertRaisesRegex(pu.Fail, "no completed"):
            pu.pick_source_release([{"versionCodes": ["1"], "status": "draft"}])

    def test_promote_staged_keeps_the_current_production_release(self):
        prod = [{"versionCodes": ["110"], "status": "completed", "name": "old"},
                {"versionCodes": ["115"], "status": "halted", "userFraction": 0.1}]
        body = pu.promote_body("production", self.ALPHA[0], prod, 0.2)
        self.assertEqual(body["releases"], [
            {"versionCodes": ["130"], "status": "inProgress", "userFraction": 0.2, "name": "0.1.130-abc",
             "releaseNotes": [{"language": "en-US", "text": "New"}]},
            {"versionCodes": ["110"], "status": "completed", "name": "old"},
        ])

    def test_promote_complete_replaces(self):
        body = pu.promote_body("production", self.ALPHA[0], [{"versionCodes": ["110"], "status": "completed"}], 1.0)
        self.assertEqual([r["status"] for r in body["releases"]], ["completed"])
        self.assertNotIn("userFraction", body["releases"][0])

    def test_promote_refuses_older_or_same(self):
        with self.assertRaisesRegex(pu.Fail, "already completed"):
            pu.promote_body("production", self.ALPHA[0], [{"versionCodes": ["130"], "status": "completed"}], 0.2)
        with self.assertRaisesRegex(pu.Fail, "newer than 130"):
            pu.promote_body("production", self.ALPHA[0], [{"versionCodes": ["140"], "status": "completed"}], 0.2)
        with self.assertRaisesRegex(pu.Fail, "user-fraction"):
            pu.promote_body("production", self.ALPHA[0], [], 0)
        with self.assertRaisesRegex(pu.Fail, "user-fraction"):
            pu.promote_body("production", self.ALPHA[0], [], 1.5)

    def test_rollout(self):
        prod = [{"versionCodes": ["110"], "status": "completed"},
                {"versionCodes": ["130"], "status": "inProgress", "userFraction": 0.2}]
        self.assertEqual(pu.rollout_body("production", prod, 0.5)["releases"], [
            {"versionCodes": ["130"], "status": "inProgress", "userFraction": 0.5},
            {"versionCodes": ["110"], "status": "completed"}])
        self.assertEqual(pu.rollout_body("production", prod, 1.0)["releases"], [
            {"versionCodes": ["130"], "status": "completed"}])
        halted = [{"versionCodes": ["130"], "status": "halted", "userFraction": 0.2}]
        self.assertEqual(pu.rollout_body("production", halted, 0.3)["releases"][0]["status"], "inProgress")
        with self.assertRaisesRegex(pu.Fail, "no staged rollout"):
            pu.rollout_body("production", prod[:1], 1.0)
        with self.assertRaisesRegex(pu.Fail, "with versionCode 99"):
            pu.rollout_body("production", prod, 1.0, 99)


class DryRunTest(Tmp):
    BASE = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/de.soerface.raumlicht"

    def dry(self, *args):
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()) as err:
            rc = pu.main(list(args))
        text = out.getvalue()
        calls = [l.split()[1:3] for l in text.splitlines() if l.startswith("[dry-run] ")]
        return rc, text + err.getvalue(), calls

    def test_upload_prints_planned_calls_without_credentials(self):
        notes = os.path.join(self.dir, "notes")
        for lang in ("de-DE", "en-US"):
            os.makedirs(os.path.join(notes, lang))
            with open(os.path.join(notes, lang, "v0.2.0.txt"), "w") as f:
                f.write("Notes " + lang)
        rc, text, calls = self.dry("upload", self.aab, "--dry-run", "--version-code", "120", "--track", "alpha",
                                   "--status", "draft", "--notes-dir", notes, "--notes-key", "v0.2.0")
        self.assertEqual(rc, 0, text)
        self.assertEqual([c[0] for c in calls], ["POST", "POST", "GET", "POST", "PUT", "POST"])
        self.assertEqual(calls[1][1], self.BASE + "/edits")
        self.assertEqual(calls[2][1], self.BASE + "/edits/DRY-RUN-EDIT/bundles")
        self.assertIn("/upload/androidpublisher/v3/applications/de.soerface.raumlicht/edits/DRY-RUN-EDIT/bundles?uploadType=media", calls[3][1])
        self.assertEqual(calls[4][1], self.BASE + "/edits/DRY-RUN-EDIT/tracks/alpha")
        self.assertEqual(calls[5][1], self.BASE + "/edits/DRY-RUN-EDIT:commit")
        self.assertIn('"status": "draft"', text)
        self.assertIn('"versionCodes": ["120"]', text)
        self.assertIn('{"language": "en-US", "text": "Notes en-US"}', text)

    def test_old_form_and_notes_from_git(self):
        rc, text, calls = self.dry(self.aab, "--dry-run", "--version-code", "120", "--notes-from-git")
        self.assertEqual(rc, 0, text)
        self.assertIn(["GET", self.BASE + "/edits/DRY-RUN-EDIT/tracks"], calls)
        self.assertIn("Release notes from git", text)
        self.assertIn('"language": "de-DE"', text)

    def test_production_upload_is_refused(self):
        rc, text, calls = self.dry("upload", self.aab, "--dry-run", "--version-code", "1", "--track", "production")
        self.assertEqual(rc, 1)
        self.assertIn("never goes to production", text)
        self.assertEqual(calls, [])

    def test_missing_tag_notes_fail_before_any_call(self):
        rc, text, calls = self.dry("upload", self.aab, "--dry-run", "--version-code", "1", "--track", "alpha",
                                   "--notes-dir", os.path.join(HERE, "..", "docs", "play", "release-notes"),
                                   "--notes-key", "v999.does-not-exist")
        self.assertEqual(rc, 1)
        self.assertIn("release notes missing for v999.does-not-exist", text)
        self.assertEqual(calls, [])

    def test_promote(self):
        rc, text, calls = self.dry("promote", "--dry-run")
        self.assertEqual(rc, 0, text)
        self.assertEqual(calls[2:], [["GET", self.BASE + "/edits/DRY-RUN-EDIT/tracks/alpha"],
                                     ["GET", self.BASE + "/edits/DRY-RUN-EDIT/tracks/production"],
                                     ["PUT", self.BASE + "/edits/DRY-RUN-EDIT/tracks/production"],
                                     ["POST", self.BASE + "/edits/DRY-RUN-EDIT:commit"]])
        self.assertIn('"status": "inProgress"', text)
        self.assertIn('"userFraction": 0.2', text)
        self.assertIn("Would promote versionCode <current release on alpha> from 'alpha' to 'production', rolled out to 20% of the users", text)

    def test_complete(self):
        rc, text, calls = self.dry("complete", "--dry-run", "--version-code", "130")
        self.assertEqual(rc, 0, text)
        self.assertIn('{"track": "production", "releases": [{"versionCodes": ["130"], "status": "completed"}]}', text)

    def test_missing_aab(self):
        rc, text, _ = self.dry(os.path.join(self.dir, "nope.aab"), "--dry-run", "--version-code", "1")
        self.assertEqual(rc, 1)
        self.assertIn("bundle not found", text)

    def test_missing_secret(self):
        os.environ.pop("PLAY_SERVICE_ACCOUNT_JSON", None)
        rc, text, _ = self.dry(self.aab)
        self.assertEqual(rc, 1)
        self.assertIn("PLAY_SERVICE_ACCOUNT_JSON", text)


class FakePlay(BaseHTTPRequestHandler):
    calls = []
    fail_track = False
    bundles = []
    tracks = {}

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
        if self.command == "GET" and path.endswith("/edits/E1/bundles"):
            return self.reply(200, {"bundles": [{"versionCode": c} for c in FakePlay.bundles]})
        if self.command == "GET" and path.endswith("/edits/E1/tracks"):
            return self.reply(200, {"tracks": [{"track": t, "releases": r} for t, r in FakePlay.tracks.items()]})
        if self.command == "GET" and "/edits/E1/tracks/" in path:
            t = path.rsplit("/", 1)[1]
            if t not in FakePlay.tracks:
                return self.reply(404, {"error": {"message": "Track not found"}})
            return self.reply(200, {"track": t, "releases": FakePlay.tracks[t]})
        if self.command == "POST" and path.endswith("/edits/E1/bundles"):
            return self.reply(200, {"versionCode": 120, "sha256": "x"})
        if self.command == "PUT" and "/tracks/" in path:
            if FakePlay.fail_track and json.loads(data)["releases"][0]["status"] != "draft":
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
        FakePlay.calls, FakePlay.fail_track, FakePlay.bundles, FakePlay.tracks = [], False, [], {}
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
            ("GET", "de.soerface.raumlicht/edits/E1/bundles"),
            ("POST", "de.soerface.raumlicht/edits/E1/bundles"),
            ("PUT", "de.soerface.raumlicht/edits/E1/tracks/internal"),
            ("POST", "de.soerface.raumlicht/edits/E1:commit"),
        ])
        self.assertEqual(FakePlay.calls[3][3], b"PK\x03\x04 not really a bundle")
        self.assertIn("/upload/androidpublisher/v3/", FakePlay.calls[3][1])
        track = json.loads(FakePlay.calls[4][3])
        self.assertEqual(track["releases"][0], {"versionCodes": ["120"], "status": "completed"})

    def test_existing_bundle_is_reused(self):
        FakePlay.bundles = [119, 120]
        rc, out, err = self.run_main("--track", "alpha", "--version-code", "120")
        self.assertEqual(rc, 0, err)
        self.assertIn("using that bundle", out)
        self.assertNotIn(("POST", "de.soerface.raumlicht/edits/E1/bundles"),
                         [(m, urllib.parse.urlsplit(p).path.split("/applications/")[-1]) for m, p, _, _ in FakePlay.calls])
        self.assertEqual(json.loads(FakePlay.calls[-2][3])["releases"][0]["versionCodes"], ["120"])

    def test_notes_since_the_highest_code_on_play(self):
        # (this repository's history; the fake bundle is versionCode 120, 121 is newer)
        FakePlay.tracks = {"internal": [{"versionCodes": ["118"], "status": "completed"}],
                           "alpha": [{"versionCodes": ["121"], "status": "draft"}]}
        rc, out, err = self.run_main("--version-code", "120", "--notes-from-git")
        self.assertEqual(rc, 0, err)
        self.assertIn("Release notes from git, since versionCode 118", out)
        notes = json.loads(FakePlay.calls[-2][3])["releases"][0]["releaseNotes"]
        self.assertEqual([n["language"] for n in notes], ["en-US", "de-DE"])
        self.assertLessEqual(len(notes[0]["text"]), 500)

    def promote(self, *extra):
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()) as err:
            rc = pu.main(["promote", "--service-account", self.sa_file, *extra])
        return rc, out.getvalue(), err.getvalue()

    def test_promote_to_production_staged(self):
        notes = [{"language": "en-US", "text": "New"}]
        FakePlay.tracks = {"alpha": [{"versionCodes": ["130"], "status": "completed", "releaseNotes": notes}]}
        rc, out, err = self.promote()
        self.assertEqual(rc, 0, err)
        seq = [(m, urllib.parse.urlsplit(p).path.split("/edits/E1")[-1]) for m, p, _, _ in FakePlay.calls[2:]]
        self.assertEqual(seq, [("GET", "/tracks/alpha"), ("GET", "/tracks/production"),
                               ("PUT", "/tracks/production"), ("POST", ":commit")])
        self.assertEqual(json.loads(FakePlay.calls[-2][3])["releases"], [
            {"versionCodes": ["130"], "status": "inProgress", "userFraction": 0.2, "releaseNotes": notes}])
        self.assertIn("rolled out to 20% of the users", out)

    def test_promote_unknown_version_deletes_the_edit(self):
        FakePlay.tracks = {"alpha": [{"versionCodes": ["130"], "status": "completed"}]}
        rc, out, err = self.promote("--version-code", "131")
        self.assertEqual(rc, 1)
        self.assertIn("131 is not on track 'alpha'", err)
        self.assertEqual(FakePlay.calls[-1][0], "DELETE")

    def test_draft_app_fallback(self):
        FakePlay.fail_track = "once"
        rc, out, err = self.run_main("--version-code", "120", "--draft-on-draft-app")
        self.assertEqual(rc, 0, err)
        self.assertIn("as draft", out)
        self.assertEqual(json.loads(FakePlay.calls[-2][3])["releases"][0]["status"], "draft")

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
