# -*- coding: utf-8 -*-
"""GitHub update metadata and download verification tests."""
import hashlib
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import updater  # noqa: E402


class FakeResponse:
    def __init__(self, content, url="https://release-assets.githubusercontent.com/List.exe"):
        self.content = content
        self.url = url
        self.read_count = 0

    def __enter__(self):
        return self

    def __exit__(self, *_args):
        return False

    def read(self, _size=-1):
        if self.read_count:
            return b""
        self.read_count += 1
        return self.content

    def geturl(self):
        return self.url


def release_with_asset(content=b"new exe", digest=None):
    digest = digest or hashlib.sha256(content).hexdigest()
    return {
        "tag_name": "windows-v1.0.4",
        "body": "Release notes",
        "assets": [{
            "name": "List.exe",
            "digest": "sha256:" + digest,
            "size": len(content),
            "browser_download_url": "https://github.com/cya47618-netizen/list-app/releases/download/windows-v1.0.4/List.exe",
        }],
    }


class TestUpdater(unittest.TestCase):
    def test_version_parsing(self):
        self.assertEqual(updater.version_tuple("v1.2.3"), (1, 2, 3))
        with self.assertRaises(updater.UpdateError):
            updater.version_tuple("latest")

    def test_no_release_is_reported(self):
        with mock.patch.object(updater, "_read_latest_release", return_value=None):
            self.assertEqual(updater.check_for_update()["status"], "unreleased")

    def test_update_requires_valid_release_digest(self):
        release = release_with_asset()
        with mock.patch.object(updater, "_read_latest_release", return_value=release):
            result = updater.check_for_update()
        self.assertEqual(result["status"], "available")
        self.assertEqual(result["latest_version"], "1.0.4")

        release["assets"][0]["digest"] = ""
        with mock.patch.object(updater, "_read_latest_release", return_value=release):
            result = updater.check_for_update()
        self.assertEqual(result["status"], "error")
        self.assertIn("SHA-256", result["message"])

    def test_stage_update_checks_hash_before_returning_file(self):
        content = b"verified update binary"
        release = release_with_asset(content)
        with tempfile.TemporaryDirectory() as td:
            target = os.path.join(td, "List.exe")
            with open(target, "wb") as file:
                file.write(b"old exe")
            with mock.patch.object(updater, "_read_latest_release", return_value=release), \
                    mock.patch.object(updater, "urlopen", return_value=FakeResponse(content)):
                staged, executable = updater.stage_update(
                    "1.0.4", executable=target, frozen=True)
            try:
                self.assertTrue(os.path.samefile(executable, target))
                with open(staged, "rb") as file:
                    self.assertEqual(file.read(), content)
            finally:
                os.remove(staged)

    def test_stage_update_rejects_bad_hash_and_source_mode(self):
        content = b"unexpected binary"
        release = release_with_asset(content, digest="0" * 64)
        with tempfile.TemporaryDirectory() as td:
            target = os.path.join(td, "List.exe")
            with open(target, "wb") as file:
                file.write(b"old exe")
            with mock.patch.object(updater, "_read_latest_release", return_value=release), \
                    mock.patch.object(updater, "urlopen", return_value=FakeResponse(content)):
                with self.assertRaisesRegex(updater.UpdateError, "SHA-256"):
                    updater.stage_update("1.0.4", executable=target, frozen=True)
                with self.assertRaisesRegex(updater.UpdateError, "EXE"):
                    updater.stage_update("1.0.4", executable=target, frozen=False)
            self.assertEqual(os.listdir(td), ["List.exe"])

    def test_selects_newest_windows_release_not_android_release(self):
        releases = [
            {"tag_name": "android-v9.0.0", "assets": []},
            {"tag_name": "windows-v1.0.3", "assets": []},
            {"tag_name": "windows-v1.0.10", "assets": []},
            {"tag_name": "windows-v2.0.0", "draft": True},
        ]
        response = FakeResponse(json.dumps(releases).encode("utf-8"))
        with mock.patch.object(updater, "urlopen", return_value=response):
            selected = updater._read_latest_release()
        self.assertEqual(selected["tag_name"], "windows-v1.0.10")


if __name__ == "__main__":
    unittest.main()
