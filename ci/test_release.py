from __future__ import annotations

import base64
import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from copy import deepcopy
from email.parser import BytesParser
from email.policy import default
from unittest.mock import patch
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import last_release as last
import release
import update_manifest


class ReleaseValidationTests(unittest.TestCase):
    def test_update_manifest_binds_exact_jar_metadata_and_stable_compatibility(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            jar = Path(temp_dir) / 'odyssey-mod.jar'
            self._jar(jar)
            with zipfile.ZipFile(jar) as archive:
                metadata = json.loads(archive.read('fabric.mod.json'))
            metadata['environment'] = 'client'
            metadata['depends'] = {key: '>=1' for key in update_manifest.DEPENDENCIES}
            with zipfile.ZipFile(jar, 'w') as archive:
                archive.writestr('fabric.mod.json', json.dumps(metadata))
                archive.writestr('odyssey.mixins.json', '{}')
                archive.writestr(release.ENTRYPOINT_CLASS, b'class bytes')
                archive.writestr('updates/odyssey-update-helper.jar', b'helper fixture')
            output = Path(temp_dir) / 'update.manifest'
            update_manifest.create_manifest(jar, 'v1.2.3', output)
            fields = dict(line.split('=', 1) for line in output.read_text().splitlines())
            self.assertEqual(fields['sha256'], release.sha256_file(jar))
            self.assertEqual(int(fields['size']), jar.stat().st_size)
            self.assertEqual(fields['url'], 'https://github.com/alps-vale/odyssey-mod/releases/download/v1.2.3/odyssey-mod.jar')
            self.assertEqual(fields['requires.java'], '>=1')
            with self.assertRaises(release.ReleaseError):
                update_manifest.create_manifest(jar, 'v1.2.3-rc.1', output)

    def test_semver_tags_and_prerelease(self) -> None:
        self.assertEqual(release.parse_tag("v1.2.3"), "1.2.3")
        self.assertEqual(release.parse_tag("v0.1.0-rc.2"), "0.1.0-rc.2")
        for tag in ("1.2.3", "v01.2.3", "v1.2", "v1.2.3-01"):
            with self.subTest(tag=tag), self.assertRaises(release.ReleaseError):
                release.parse_tag(tag)

    def test_the_changelog_names_the_version_and_its_notes(self) -> None:
        text = "# Changelog\n\n## 0.4.0\n\n- New.\n- Better.\n\n## 0.3.9\n\n- Old.\n"
        self.assertEqual(release.changelog_release(text), ("0.4.0", "- New.\n- Better."))
        for broken in ("# Changelog\n", "## next\n\n- New.\n", "## 0.4.0\n\n## 0.3.9\n\n- Old.\n"):
            with self.subTest(broken=broken), self.assertRaises(release.ReleaseError):
                release.changelog_release(broken)

    def test_only_an_unreleased_or_the_released_commit_builds_the_real_version(self) -> None:
        with patch.object(release, "Path") as path, \
                patch.object(release, "_git", return_value="here"), patch.object(release, "tag_commit") as tag:
            path.return_value.read_text.return_value = "## 0.4.0\n\n- New.\n"
            for commit, version in ((None, "0.4.0"), ("here", "0.4.0"), ("elsewhere", "0.4.0-SNAPSHOT")):
                tag.return_value = commit
                with self.subTest(commit=commit):
                    self.assertEqual(release.build_version(), version)

    def _found(self, artifacts: list[dict], runs: dict[int, dict], jobs: dict[int, list[dict]]):
        def gh(_, path: str) -> str:
            if "/artifacts?" in path:
                self.assertIn("name=odyssey-1.2.3-abc&", path)
                return json.dumps({"artifacts": artifacts})
            run = int(path.split("/runs/")[1].split("/")[0])
            return json.dumps({"jobs": jobs[run]} if "/jobs" in path else {"id": run, **runs[run]})
        with patch.object(release, "_gh", side_effect=gh):
            return release.tested_build("team/mod", "1.2.3", "abc")

    def test_a_release_takes_only_a_build_of_ours_whose_checks_passed(self) -> None:
        ours = {"head_repository": {"id": 1}, "repository": {"id": 1}, "event": "pull_request",
                "path": ".github/workflows/odyssey.yml"}
        artifact = {"id": 7, "expired": False, "workflow_run": {"id": 5}}
        good = [{"name": "build (ubuntu-24.04)", "conclusion": "success"}, {"name": "updater (windows-2025)", "conclusion": "success"}]
        self.assertEqual(self._found([artifact], {5: ours}, {5: good}), (7, True))
        self.assertEqual(self._found([artifact], {5: ours}, {5: [good[0], {**good[1], "conclusion": "skipped"}]}), (7, True))
        self.assertEqual(self._found([artifact], {5: ours}, {5: [good[0], {**good[1], "conclusion": "failure"}]}), (7, False))
        self.assertEqual(self._found([artifact], {5: ours}, {5: [good[0], {**good[1], "conclusion": None}]}), (7, None))
        self.assertEqual(self._found([artifact], {5: ours}, {5: good[1:]}), (7, None))
        for change in ({"head_repository": {"id": 2}}, {"path": ".github/workflows/other.yml"}, {"event": "pull_request_target"}):
            with self.subTest(change=change):
                self.assertIsNone(self._found([artifact], {5: {**ours, **change}}, {5: good}))
        self.assertIsNone(self._found([{**artifact, "expired": True}], {5: ours}, {5: good}))
        second = {"id": 8, "expired": False, "workflow_run": {"id": 6}}
        self.assertEqual(self._found([artifact, second], {5: ours, 6: {**ours, "event": "push"}},
                                     {5: [{**good[0], "conclusion": "failure"}], 6: good}), (8, True))

    def test_a_promoted_build_must_match_its_version_and_source(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            jar, record = Path(temp_dir) / release.JAR_NAME, Path(temp_dir) / "release-artifact.json"
            self._jar(jar)
            record.write_text(json.dumps({**release.validate_jar(jar, "1.2.3"), "source_tree": "abc"}))
            release.verify_artifact(jar, record, "1.2.3", "abc")
            for version, tree in (("1.2.4", "abc"), ("1.2.3", "def")):
                with self.subTest(version=version, tree=tree), self.assertRaises(release.ReleaseError):
                    release.verify_artifact(jar, record, version, tree)

    def _jar(self, path: Path, version: str = "1.2.3") -> None:
        manifest = {
            "id": "odyssey",
            "version": version,
            "entrypoints": {"client": [{"adapter": "kotlin", "value": "org.odyssey.mod.OdysseyMod"}]},
            "mixins": ["odyssey.mixins.json"],
        }
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("fabric.mod.json", json.dumps(manifest))
            archive.writestr("odyssey.mixins.json", "{}")
            archive.writestr("org/odyssey/mod/OdysseyMod.class", b"class bytes")

    def test_only_expected_remapped_jar_and_manifest_version_are_accepted(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            jar = Path(temp_dir) / "odyssey-mod.jar"
            self._jar(jar)
            self.assertEqual(release.validate_jar(jar, "1.2.3")["mod_id"], "odyssey")
            with self.assertRaises(release.ReleaseError):
                release.validate_jar(jar, "2.0.0")
            dev_jar = jar.with_name("odyssey-mod-dev.jar")
            dev_jar.write_bytes(jar.read_bytes())
            with self.assertRaises(release.ReleaseError):
                release.validate_jar(dev_jar, "1.2.3")

    def test_ordered_card_bounds_notes_and_attaches_only_jar_after_version_links(self) -> None:
        body = "@everyone <@123456> " + ("release notes " * 1000)
        release_url = "https://github.com/alps-vale/odyssey-mod/releases/tag/v1.2.3"
        jar_url = "https://github.com/alps-vale/odyssey-mod/releases/download/v1.2.3/odyssey-mod.jar"
        payload = release.discord_payload("v1.2.3", body, release_url, jar_url)
        release.verify_payload(payload)
        self.assertEqual(payload["allowed_mentions"], {"parse": [], "users": [], "roles": []})
        self.assertNotIn("username", payload)
        self.assertNotIn("avatar_url", payload)
        self.assertEqual(payload["flags"], release.COMPONENTS_V2)
        card = payload["components"][0]["components"]
        self.assertLessEqual(sum(len(c["content"]) for c in card if c["type"] == 10), 4000)
        self.assertIn("Full release notes", card[0]["content"])
        self.assertIn(jar_url, card[-2]["content"])
        self.assertEqual(card[-1], {"type": 13, "file": {"url": "attachment://odyssey-mod.jar"}})
        self.assertEqual([item["filename"] for item in payload["attachments"]], [release.JAR_NAME])
        self.assertNotIn("description", payload["attachments"][0])  # Unsupported by Components V2.
        content_type, data = release._multipart(payload, b"real fixture bytes")
        parsed = BytesParser(policy=default).parsebytes(
            f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode() + data)
        files = [part for part in parsed.iter_parts() if part.get_filename()]
        self.assertEqual([part.get_filename() for part in files], [release.JAR_NAME])
        self.assertEqual(files[0].get_payload(decode=True), b"real fixture bytes")

    def test_readback_rejects_wrong_order_extra_attachment_or_different_jar(self) -> None:
        url = "https://github.com/alps-vale/odyssey-mod/releases/tag/v1.2.3"
        jar_url = "https://github.com/alps-vale/odyssey-mod/releases/download/v1.2.3/odyssey-mod.jar"
        message = release.discord_payload("v1.2.3", "Changes", url, jar_url)
        message.update({"channel_id": release.CHANNEL_ID, "mention_everyone": False,
                        "mentions": [], "mention_roles": [],
                        "webhook_id": None,
                        "author": {"id": release.BOT_ID, "username": "Wayfinder",
                                   "bot": True, "avatar": "live-bot-avatar"}})
        message["attachments"][0]["url"] = "https://cdn.discordapp.com/fixture.jar"
        # Discord adds IDs and resolves attachment:// to the uploaded file's CDN URL.
        message["components"][0]["id"] = 1
        message["components"][0]["components"][-1]["file"]["url"] = message["attachments"][0]["url"]
        def verify(candidate):
            release.verify_message(candidate, expected_jar=b"jar", release_url=url, jar_url=jar_url,
                                   tag="v1.2.3", expected_body="Changes")
        with patch.object(release, "_download", return_value=b"jar"):
            verify(message)
            components_only = deepcopy(message)
            components_only["attachments"] = []
            components_only["components"][0]["components"][-1]["name"] = release.JAR_NAME
            verify(components_only)
            wrong_order = deepcopy(message)
            wrong_order["components"][0]["components"].reverse()
            extra_file = deepcopy(message)
            extra_file["attachments"].append({"filename": "unnecessary.md", "url": "https://example.invalid"})
            wrong_sender = deepcopy(message)
            wrong_sender["author"]["bot"] = False
            wrong_author = deepcopy(message)
            wrong_author["author"]["id"] = "another-webhook"
            wrong_webhook = deepcopy(message)
            wrong_webhook["webhook_id"] = "another-webhook"
            for invalid in (wrong_order, extra_file, wrong_sender, wrong_author, wrong_webhook):
                with self.assertRaises(release.ReleaseError): verify(invalid)
        with patch.object(release, "_download", return_value=b"different jar"):
            with self.assertRaises(release.ReleaseError): verify(message)

    def test_pending_or_mismatched_receipt_never_authorizes_a_repost(self) -> None:
        base = {"tag": "v1.2.3", "source_sha": "abc", "jar_sha256": "def",
                "notes_sha256": "ghi", "channel_id": release.CHANNEL_ID}
        sent = {**base, "state": "sent", "message_id": "discord-id"}
        self.assertEqual(release.receipt_allows_reuse(sent, tag="v1.2.3", source_sha="abc",
                                                      jar_sha="def", notes_sha="ghi"), "discord-id")
        for receipt in ({**base, "state": "pending"}, {**sent, "source_sha": "other"}, {**base, "state": "sent"}):
            with self.subTest(receipt=receipt), self.assertRaises(release.ReleaseError):
                release.receipt_allows_reuse(receipt, tag="v1.2.3", source_sha="abc",
                                             jar_sha="def", notes_sha="ghi")

    def test_pending_backend_receipt_resumes_with_the_same_key_without_new_identity(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            jar = Path(temp_dir) / release.JAR_NAME
            self._jar(jar)
            data = jar.read_bytes()
            url = "https://github.com/alps-vale/odyssey-mod/releases/tag/v1.2.3"
            jar_url = "https://github.com/alps-vale/odyssey-mod/releases/download/v1.2.3/odyssey-mod.jar"
            publisher_url = "https://odyssey.notes.supply/api/v1/automations/releases/messages/odyssey-mod:v1.2.3"
            pending = {"tag": "v1.2.3", "source_sha": "source", "channel_id": release.CHANNEL_ID,
                "jar_sha256": release.hashlib.sha256(data).hexdigest(),
                "notes_sha256": release.hashlib.sha256(b"Changes\n").hexdigest(),
                "state": "pending", "publisher": "bot-api", "publisher_url": publisher_url}
            message = release.discord_payload("v1.2.3", "Changes", url, jar_url)
            message.update({"id": "700", "channel_id": release.CHANNEL_ID,
                "mention_everyone": False, "mentions": [], "mention_roles": [], "webhook_id": None,
                "author": {"id": release.BOT_ID, "bot": True}})
            message["attachments"][0]["url"] = "https://cdn.discordapp.com/fixture.jar"
            message["components"][0]["components"][-1]["file"]["url"] = message["attachments"][0]["url"]
            with patch.object(release, "_publisher_url", return_value=publisher_url), \
                    patch.object(release, "_oidc_token", return_value="fixture-only-oidc"), \
                    patch.object(release, "_load_release", return_value={"url": url, "body": "Changes",
                        "assets": [{"name": release.JAR_NAME, "url": jar_url}]}), \
                    patch.object(release, "_verify_github_jar"), \
                    patch.object(release, "_receipt_asset", return_value=pending), \
                    patch.object(release, "_upload_receipt") as upload, \
                    patch.object(release, "_request_json", return_value={"author_id": release.BOT_ID,
                        "message": message}) as request, \
                    patch.object(release, "_bot_readback", return_value=message), \
                    patch.object(release, "_download", return_value=data):
                self.assertIn("700 verified", release.announce("v1.2.3", "alps-vale/odyssey-mod", "source", jar))
                self.assertEqual(request.call_args.args[0], publisher_url)
                self.assertEqual(upload.call_args.args[2]["state"], "sent")
                request.reset_mock()
                pending["publisher"] = "old-webhook"
                with self.assertRaises(release.ReleaseError):
                    release.announce("v1.2.3", "alps-vale/odyssey-mod", "source", jar)
                request.assert_not_called()

    def test_supplementary_unicode_keeps_the_card_within_discord_limits(self) -> None:
        payload = release.discord_payload("v1.2.3", "𐀀" * 5000,
            "https://github.com/alps-vale/odyssey-mod/releases/tag/v1.2.3",
            "https://github.com/alps-vale/odyssey-mod/releases/download/v1.2.3/odyssey-mod.jar")
        release.verify_payload(payload)
        self.assertLessEqual(sum(release.utf16_length(c["content"])
            for c in payload["components"][0]["components"] if c["type"] == 10), 4000)

    def test_preflight_checks_the_real_bot_without_announcing(self) -> None:
        with patch.dict(release.os.environ, {"ODYSSEY_ANNOUNCEMENTS_URL":
                "https://odyssey.notes.supply/api/v1/automations/releases/messages"}), \
                patch.object(release, "_oidc_token", return_value="fixture-only-oidc"), \
                patch.object(release, "_request_json", return_value={"dry_run": True,
                    "author_id": release.BOT_ID, "channel_id": release.CHANNEL_ID}) as request:
            self.assertIn("without sending", release.publisher_preflight())
            self.assertTrue(request.call_args.args[0].endswith("?dry_run=true"))
            request.return_value = {"dry_run": False, "author_id": release.BOT_ID,
                "channel_id": release.CHANNEL_ID}
            with self.assertRaises(release.ReleaseError): release.publisher_preflight()

    def test_publisher_endpoint_and_oidc_audience_are_explicit(self) -> None:
        with patch.dict(release.os.environ, {"ODYSSEY_ANNOUNCEMENTS_URL":
                "https://odyssey.notes.supply/api/v1/automations/releases/messages"}):
            self.assertEqual(release._publisher_url("v1.2.3"),
                "https://odyssey.notes.supply/api/v1/automations/releases/messages/odyssey-mod:v1.2.3")
        with patch.dict(release.os.environ, {"ODYSSEY_ANNOUNCEMENTS_URL": "https://attacker.invalid"}):
            with self.assertRaises(release.ReleaseError): release._publisher_url("v1.2.3")
        with patch.dict(release.os.environ, {
            "ACTIONS_ID_TOKEN_REQUEST_URL": "https://token.actions.githubusercontent.com/request?existing=1",
            "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "fixture-only-runner-token",
        }), patch.object(release, "_request_json", return_value={"value": "fixture-only-oidc"}) as request:
            self.assertEqual(release._oidc_token(), "fixture-only-oidc")
            url = request.call_args.args[0]
            self.assertEqual(dict(release.urllib.parse.parse_qsl(release.urllib.parse.urlsplit(url).query)),
                {"existing": "1", "audience": "https://odyssey.notes.supply/api/v1/automations"})
            self.assertEqual(request.call_args.kwargs["headers"],
                {"Authorization": "Bearer fixture-only-runner-token"})
        with patch.dict(release.os.environ, {"ACTIONS_ID_TOKEN_REQUEST_URL": "https://attacker.invalid"}):
            with self.assertRaises(release.ReleaseError): release._oidc_token()


class LastReleaseTests(unittest.TestCase):
    def test_only_a_new_stable_version_and_a_pinned_public_asset(self):
        for version in ("0.1.0", "0.3.21", "0.4.0", "0.5.0-rc", "0.5.01", "v0.5.0"):
            with self.subTest(version=version), self.assertRaises(release.ReleaseError):
                last.location("example/game", version, "1" * 64, ["v0.4.0", "v0.5.0-beta"])
        with self.assertRaises(release.ReleaseError):
            last.location("example/game/other", "0.5.0", "1" * 64, [])

    def test_repack_changes_only_the_dependency_and_adds_one_class(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            base = last.location("example/game", "1.2.3", "1" * 64, [])
            jar = folder / last.SOURCE
            deps = {"fabric-api": "*", "fabricloader": ">=0.18.4", "minecraft": "1.21.11", "java": ">=21"}
            meta = {"id": "odyssey", "version": "1.2.3", "environment": "client", "depends": deps,
                    "entrypoints": {"client": ["longhall.game.Mod"]}, "mixins": ["odyssey.mixins.json"]}
            raw = json.dumps(meta).encode()
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("fabric.mod.json", raw)
                archive.writestr("odyssey.mixins.json", "{}")
                for name in ("Brand", "game/Mod", "net/Update", "net/Install"):
                    archive.writestr(f"longhall/{name}.class", b"fixture")
            digest = release.sha256_file(jar)
            manifest = folder / last.MANIFEST
            fields = dict(format=1, version="1.2.3", url=f"{base}/download/v1.2.3/{jar.name}",
                          sha256=digest, metadataSha256=hashlib.sha256(raw).hexdigest(), size=jar.stat().st_size)
            fields.update({f"requires.{k}": v for k, v in deps.items()})
            manifest.write_text("".join(f"{k}={v}\n" for k, v in fields.items()))
            key = subprocess.check_output(["openssl", "genpkey", "-algorithm", "Ed25519"])
            public = subprocess.check_output(["openssl", "pkey", "-pubout", "-outform", "DER"], input=key)
            signature = subprocess.check_output(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", "/dev/stdin",
                                                 "-in", manifest], input=key)
            (folder / (last.MANIFEST + ".sig")).write_bytes(signature)

            def listing(key):
                return "".join(f'public static final java.lang.String {k} = "{v}";\n' for k, v in
                               dict(ID="odyssey", VERSION="1.2.3", RELEASES=base, UPDATE_KEY=key).items())

            with patch.object(last.subprocess, "check_output", return_value=listing("")):
                with self.assertRaises(release.ReleaseError):
                    last.verify_source(folder, base, "1.2.3", digest)
            first, second = folder / "first", folder / "second"
            with patch.object(last.subprocess, "check_output", return_value=listing(base64.b64encode(public).decode())):
                for address, pin in [(base, "0" * 64), (base + "-other", digest)]:
                    with self.assertRaises(release.ReleaseError):
                        last.verify_source(folder, address, "1.2.3", pin)
                for out in first, second:
                    last.repack(folder, base, "1.2.3", digest, out)
                manifest.write_bytes(manifest.read_bytes() + b"\n")
                with self.assertRaises(subprocess.CalledProcessError):
                    last.verify_source(folder, base, "1.2.3", digest)
            self.assertEqual((first / release.JAR_NAME).read_bytes(), (second / release.JAR_NAME).read_bytes())
            with zipfile.ZipFile(jar) as source, zipfile.ZipFile(first / release.JAR_NAME) as result:
                self.assertEqual(set(result.namelist()), set(source.namelist()) | {release.ENTRYPOINT_CLASS})
                for name in set(source.namelist()) - {"fabric.mod.json"}:
                    self.assertEqual(result.read(name), source.read(name))
                deps[last.KOTLIN] = ">=1.13.13+kotlin.2.4.10"
                self.assertEqual(json.loads(result.read("fabric.mod.json")), meta)
                self.assertTrue(result.read(release.ENTRYPOINT_CLASS).startswith(bytes.fromhex("cafebabe")))
            legacy = dict(line.split("=", 1) for line in (first / "update.manifest").read_text().splitlines())
            self.assertEqual(legacy["sha256"], release.sha256_file(first / release.JAR_NAME))
            self.assertEqual({k[9:]: v for k, v in legacy.items() if k.startswith("requires.")}, deps)


if __name__ == "__main__":
    unittest.main()
