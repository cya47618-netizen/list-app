# -*- coding: utf-8 -*-
"""GitHub Releases update checks and safe Windows executable replacement."""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen


def _read_app_version() -> str:
    root = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    try:
        with open(os.path.join(root, "version.txt"), "r", encoding="ascii") as source:
            version = source.read().strip().lstrip("v")
    except OSError:
        version = "1.0.0"
    version_tuple(version)
    return version


RELEASE_API = "https://api.github.com/repos/cya47618-netizen/list-app/releases?per_page=100"
MAX_UPDATE_SIZE = 500 * 1024 * 1024
_VERSION_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)$", re.IGNORECASE)
_WINDOWS_TAG_RE = re.compile(r"^windows-v(\d+\.\d+\.\d+)$", re.IGNORECASE)
_DIGEST_RE = re.compile(r"^sha256:([0-9a-f]{64})$", re.IGNORECASE)
_ALLOWED_DOWNLOAD_HOSTS = {
    "github.com",
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com",
}


class UpdateError(Exception):
    """An update could not be safely checked or installed."""


def version_tuple(version: str) -> tuple[int, int, int]:
    match = _VERSION_RE.fullmatch(str(version).strip())
    if not match:
        raise UpdateError("版本号格式无效；请使用 v主版本.次版本.修订号。")
    return tuple(int(part) for part in match.groups())


APP_VERSION = _read_app_version()


def _read_latest_release() -> dict | None:
    request = Request(
        RELEASE_API,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "List-Windows-Updater",
            "X-GitHub-Api-Version": "2022-11-28",
        },
    )
    try:
        with urlopen(request, timeout=12) as response:
            data = json.loads(response.read().decode("utf-8"))
    except HTTPError as exc:
        if exc.code == 404:
            return None
        raise UpdateError("GitHub 暂时无法检查更新（HTTP %d）。" % exc.code) from exc
    except (URLError, TimeoutError, OSError) as exc:
        raise UpdateError("连接 GitHub 失败，请检查网络后重试。") from exc
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise UpdateError("GitHub 返回的更新信息无法读取。") from exc
    if not isinstance(data, list):
        raise UpdateError("GitHub 返回的更新信息格式无效。")
    candidates = []
    for release in data:
        if not isinstance(release, dict) or release.get("draft") or release.get("prerelease"):
            continue
        match = _WINDOWS_TAG_RE.fullmatch(str(release.get("tag_name", "")))
        if not match:
            continue
        candidates.append((version_tuple(match.group(1)), release))
    return max(candidates, key=lambda item: item[0])[1] if candidates else None


def _release_version(release: dict) -> str:
    match = _WINDOWS_TAG_RE.fullmatch(str(release.get("tag_name", "")))
    if not match:
        raise UpdateError("Windows Release 标签格式无效。")
    return match.group(1)


def _release_asset(release: dict) -> tuple[str, str, str]:
    assets = release.get("assets")
    if not isinstance(assets, list):
        raise UpdateError("此版本没有可用的 Windows 安装包。")
    asset = next((item for item in assets
                  if isinstance(item, dict) and item.get("name") == "List.exe"), None)
    if asset is None:
        raise UpdateError("此版本缺少 List.exe 安装包。")
    digest_match = _DIGEST_RE.fullmatch(str(asset.get("digest", "")))
    if not digest_match:
        raise UpdateError("此版本缺少有效的 SHA-256 校验值，已阻止安装。")
    download_url = asset.get("browser_download_url")
    parsed = urlsplit(str(download_url or ""))
    if parsed.scheme != "https" or parsed.hostname != "github.com":
        raise UpdateError("更新下载地址不是可信的 GitHub HTTPS 地址。")
    return str(download_url), digest_match.group(1).lower(), str(asset.get("size", ""))


def check_for_update() -> dict:
    """Return a display-ready result; network errors remain visible to the UI."""
    try:
        release = _read_latest_release()
        if release is None:
            return {
                "status": "unreleased",
                "current_version": APP_VERSION,
                "message": "GitHub 仓库还没有 Windows Release。",
            }
        latest_version = _release_version(release)
        latest_tuple = version_tuple(latest_version)
        if latest_tuple <= version_tuple(APP_VERSION):
            return {
                "status": "current",
                "current_version": APP_VERSION,
                "latest_version": latest_version,
                "message": "当前已是最新版本。",
            }
        _release_asset(release)
        return {
            "status": "available",
            "current_version": APP_VERSION,
            "latest_version": latest_version,
            "notes": str(release.get("body") or ""),
            "message": "发现新版本。",
        }
    except UpdateError as exc:
        return {
            "status": "error",
            "current_version": APP_VERSION,
            "message": str(exc),
        }


def _verified_release(version: str) -> tuple[str, str, int]:
    release = _read_latest_release()
    if release is None:
        raise UpdateError("GitHub 仓库还没有 Windows Release。")
    latest_version = _release_version(release)
    if version_tuple(latest_version) != version_tuple(version):
        raise UpdateError("更新版本已变化，请重新检查更新。")
    if version_tuple(latest_version) <= version_tuple(APP_VERSION):
        raise UpdateError("当前版本不需要更新。")
    download_url, expected_hash, size_text = _release_asset(release)
    try:
        size = int(size_text)
    except (TypeError, ValueError):
        size = 0
    if size > MAX_UPDATE_SIZE:
        raise UpdateError("更新文件超过允许的大小，已阻止下载。")
    return download_url, expected_hash, size


def stage_update(version: str, executable: str | None = None,
                 frozen: bool | None = None) -> tuple[str, str]:
    """Download and hash-check the current release beside the running EXE."""
    if frozen is None:
        frozen = bool(getattr(sys, "frozen", False))
    if not frozen:
        raise UpdateError("自动安装仅支持 Windows EXE 版本。")
    try:
        target = Path(executable or sys.executable).resolve(strict=True)
    except (OSError, RuntimeError) as exc:
        raise UpdateError("无法定位当前程序文件。") from exc

    download_url, expected_hash, expected_size = _verified_release(version)
    request = Request(
        download_url,
        headers={"User-Agent": "List-Windows-Updater", "Accept": "application/octet-stream"},
    )
    staged_path = None
    digest = hashlib.sha256()
    downloaded = 0
    try:
        with urlopen(request, timeout=30) as response:
            host = urlsplit(response.geturl()).hostname
            if urlsplit(response.geturl()).scheme != "https" or host not in _ALLOWED_DOWNLOAD_HOSTS:
                raise UpdateError("更新下载跳转到了不可信的地址。")
            with tempfile.NamedTemporaryFile(
                mode="wb", prefix=target.name + ".update-",
                suffix=".exe", dir=str(target.parent), delete=False,
            ) as output:
                staged_path = output.name
                while True:
                    chunk = response.read(1024 * 256)
                    if not chunk:
                        break
                    downloaded += len(chunk)
                    if downloaded > MAX_UPDATE_SIZE:
                        raise UpdateError("更新文件超过允许的大小，下载已中止。")
                    digest.update(chunk)
                    output.write(chunk)
    except UpdateError:
        if staged_path and os.path.exists(staged_path):
            os.remove(staged_path)
        raise
    except (HTTPError, URLError, TimeoutError, OSError) as exc:
        if staged_path and os.path.exists(staged_path):
            os.remove(staged_path)
        raise UpdateError("下载更新失败，请检查网络和程序目录权限。") from exc

    if expected_size and downloaded != expected_size:
        os.remove(staged_path)
        raise UpdateError("更新文件大小与 GitHub 发布信息不一致。")
    if not hmac.compare_digest(digest.hexdigest(), expected_hash):
        os.remove(staged_path)
        raise UpdateError("更新文件 SHA-256 校验失败，已删除下载文件。")
    return staged_path, str(target)


def _ps_quote(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def schedule_replacement(staged_path: str, executable: str) -> None:
    """Replace the EXE after all instances exit, then relaunch it."""
    if os.name != "nt":
        raise UpdateError("自动替换仅支持 Windows。")
    staged = str(Path(staged_path).resolve(strict=True))
    target = str(Path(executable).resolve(strict=True))
    temp_dir = os.environ.get("TEMP") or tempfile.gettempdir()
    script_path = None
    log_path = str(Path(os.environ.get("LOCALAPPDATA", temp_dir)) / "List" / "update.log")
    script = r"""
$ErrorActionPreference = 'Stop'
$staged = __STAGED__
$target = __TARGET__
$log = __LOG__
$name = [IO.Path]::GetFileNameWithoutExtension($target)
$backup = $target + '.previous'
try {
  while (@(Get-Process -Name $name -ErrorAction SilentlyContinue |
      Where-Object { $_.Path -and [string]::Equals($_.Path, $target,
        [StringComparison]::OrdinalIgnoreCase) }).Count -gt 0) {
    Start-Sleep -Milliseconds 500
  }
  if (Test-Path -LiteralPath $backup) { Remove-Item -LiteralPath $backup -Force }
  Move-Item -LiteralPath $target -Destination $backup -Force
  try {
    Move-Item -LiteralPath $staged -Destination $target -Force
  } catch {
    Move-Item -LiteralPath $backup -Destination $target -Force
    throw
  }
  Start-Process -FilePath $target
  Remove-Item -LiteralPath $backup -Force
} catch {
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $log) | Out-Null
  $_.Exception.Message | Set-Content -LiteralPath $log -Encoding UTF8
}
Remove-Item -LiteralPath $PSCommandPath -Force -ErrorAction SilentlyContinue
""".replace("__STAGED__", _ps_quote(staged)).replace(
        "__TARGET__", _ps_quote(target)).replace("__LOG__", _ps_quote(log_path))
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", suffix=".ps1", prefix="list-update-",
            dir=temp_dir, delete=False,
        ) as helper:
            script_path = helper.name
            helper.write(script)
        powershell = shutil.which("powershell.exe") or "powershell.exe"
        subprocess.Popen(
            [powershell, "-NoProfile", "-ExecutionPolicy", "Bypass",
             "-WindowStyle", "Hidden", "-File", script_path],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            close_fds=True,
        )
    except OSError as exc:
        if script_path and os.path.exists(script_path):
            os.remove(script_path)
        raise UpdateError("无法启动更新程序，请检查 Windows 权限。") from exc
