#!/usr/bin/env python3
"""ModFrontLauncher Windows NFC Listener (System Tray + Local Web UI).

Receives NFC UID events from Toss Front 1.5 (LAN / Tailscale) on port 17865,
broadcasts LAN auto-discovery on UDP 17866, and serves a local web management
UI on http://127.0.0.1:17867/. Payment data is never accepted or stored.
"""

from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes as wt
import hmac
import ipaddress
import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
import traceback
import urllib.request
import webbrowser
import winreg
from collections import deque
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

APP_DIR = Path(sys.executable).resolve().parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parent
DATA_DIR = Path(os.environ.get("FRONT_PC_DATA", APP_DIR))
CONFIG_PATH = Path(os.environ.get("FRONT_PC_CONFIG", DATA_DIR / "config.json"))
LOG_PATH = DATA_DIR / "companion.log"
UNKNOWN_LOG = DATA_DIR / "unknown_cards.log"
PENDING_PATH = DATA_DIR / "pending_cards.json"
PROFILE_PATH = DATA_DIR / "active_profile.json"
STATE_PATH = DATA_DIR / "last_apply.json"

AUTOSTART_REG_PATH = r"Software\Microsoft\Windows\CurrentVersion\Run"
AUTOSTART_VALUE_NAME = "ModFrontNfcListener"

TAILSCALE_NET = ipaddress.ip_network("100.64.0.0/10")

DEFAULT_CONFIG = {
    "bind": "0.0.0.0",
    "port": 17865,
    "adminPort": 17867,
    "discoveryPort": 17866,
    "token": "",
    "allowLanOnly": True,
    "maskUid": False,
    "cards": {},
    "profiles": {},
}

CONFIG_LOCK = threading.Lock()
RECENT_EVENTS: deque[dict] = deque(maxlen=40)


def log(message: str) -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    line = f"{datetime.now().isoformat(timespec='seconds')} {message}"
    try:
        if sys.stdout:
            print(line, flush=True)
    except Exception:
        pass
    try:
        with LOG_PATH.open("a", encoding="utf-8") as fh:
            fh.write(line + "\n")
    except Exception:
        pass


def load_config() -> dict:
    with CONFIG_LOCK:
        if not CONFIG_PATH.exists():
            fresh = json.loads(json.dumps(DEFAULT_CONFIG))
            fresh["token"] = secrets.token_hex(12)
            _save_config_locked(fresh)
            return fresh
        with CONFIG_PATH.open("r", encoding="utf-8") as fh:
            data = json.load(fh)
        merged = json.loads(json.dumps(DEFAULT_CONFIG))
        merged.update(data)
        if not str(merged.get("token") or "").strip() or merged.get("token") == "change-me":
            merged["token"] = secrets.token_hex(12)
            _save_config_locked(merged)
        merged.setdefault("cards", {})
        merged.setdefault("profiles", {})
        return merged


def _save_config_locked(cfg: dict) -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    tmp = CONFIG_PATH.with_suffix(".tmp")
    with tmp.open("w", encoding="utf-8") as fh:
        json.dump(cfg, fh, ensure_ascii=False, indent=2)
    tmp.replace(CONFIG_PATH)


def save_config(cfg: dict) -> None:
    with CONFIG_LOCK:
        _save_config_locked(cfg)


def normalize_uid(uid: str) -> str:
    return "".join(ch for ch in str(uid or "").upper() if ch.isalnum())


def is_allowed_client(addr: str, allow_lan_only: bool) -> bool:
    try:
        ip = ipaddress.ip_address(addr)
    except ValueError:
        return False
    if ip.is_loopback or not allow_lan_only:
        return True
    if ip.is_private or ip.is_link_local:
        return True
    if isinstance(ip, ipaddress.IPv4Address) and ip in TAILSCALE_NET:
        return True
    return False


def get_local_ipv4_list() -> list[str]:
    ips: list[str] = []
    try:
        host_ips = socket.gethostbyname_ex(socket.gethostname())[2]
        for ip in host_ips:
            if ip not in ips and not ip.startswith("127.") and not ip.startswith("169.254."):
                ips.append(ip)
    except Exception:
        pass
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        primary = s.getsockname()[0]
        s.close()
        if primary and primary not in ips and not primary.startswith("127."):
            ips.insert(0, primary)
    except Exception:
        pass
    return ips


# ---------------- Windows Auto-Start (HKCU\...\Run) ----------------

def get_autostart_enabled() -> bool:
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, AUTOSTART_REG_PATH) as key:
            val, _ = winreg.QueryValueEx(key, AUTOSTART_VALUE_NAME)
            return bool(str(val).strip())
    except FileNotFoundError:
        return False
    except Exception:
        return False


def set_autostart_enabled(enabled: bool) -> bool:
    if getattr(sys, "frozen", False):
        cmd = f'"{Path(sys.executable).resolve()}" --tray'
    else:
        script = str(Path(__file__).resolve())
        python_exe = Path(sys.executable)
        pythonw = python_exe.with_name("pythonw.exe")
        runner = str(pythonw if pythonw.exists() else python_exe)
        cmd = f'"{runner}" "{script}" --tray'
    try:
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, AUTOSTART_REG_PATH) as key:
            if enabled:
                winreg.SetValueEx(key, AUTOSTART_VALUE_NAME, 0, winreg.REG_SZ, cmd)
            else:
                try:
                    winreg.DeleteValue(key, AUTOSTART_VALUE_NAME)
                except FileNotFoundError:
                    pass
        return get_autostart_enabled()
    except Exception as exc:
        log(f"autostart update failed: {exc}")
        return get_autostart_enabled()


# ---------------- Extensible Action Engine ----------------
# Register new PC actions by adding a handler to ACTION_HANDLERS.

def apply_theme(mode: str) -> str:
    mode = (mode or "").strip()
    if mode.lower() in ("light", "dark"):
        value = 1 if mode.lower() == "light" else 0
        path = r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, path) as key:
            winreg.SetValueEx(key, "AppsUseLightTheme", 0, winreg.REG_DWORD, value)
            winreg.SetValueEx(key, "SystemUsesLightTheme", 0, winreg.REG_DWORD, value)
        ctypes.windll.user32.SendMessageTimeoutW(
            0xFFFF, 0x001A, 0, "ImmersiveColorSet", 0x0002, 1500, None
        )
        return f"테마:{mode.lower()}"
    theme_path = Path(mode)
    if theme_path.suffix.lower() == ".theme" and theme_path.exists():
        os.startfile(str(theme_path))  # type: ignore[attr-defined]
        return f"테마파일:{theme_path.name}"
    raise ValueError(f"지원하지 않는 테마 값: {mode}")


def apply_wallpaper(path: str, style: str | None = None) -> str:
    image = Path(path)
    if not image.exists():
        raise FileNotFoundError(f"배경화면 파일 없음: {path}")
    if style:
        style_map = {"fill": "10", "fit": "6", "stretch": "2", "center": "0", "tile": "0", "span": "22"}
        wallpaper_style = style_map.get(style.lower(), style)
        tile = "1" if style.lower() == "tile" else "0"
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, r"Control Panel\Desktop") as key:
            winreg.SetValueEx(key, "WallpaperStyle", 0, winreg.REG_SZ, str(wallpaper_style))
            winreg.SetValueEx(key, "TileWallpaper", 0, winreg.REG_SZ, tile)
    ok = ctypes.windll.user32.SystemParametersInfoW(20, 0, str(image.resolve()), 0x01 | 0x02)
    if not ok:
        raise OSError("배경화면 변경 실패")
    return f"배경:{image.name}"


def _action_launch_app(action: dict, _cfg: dict) -> str:
    target = str(action.get("path") or action.get("target") or "").strip()
    args = str(action.get("args") or "").strip()
    if not target:
        raise ValueError("실행할 프로그램 경로(path)가 비어 있습니다")
    if args:
        subprocess.Popen([target, *args.split()], creationflags=subprocess.CREATE_NO_WINDOW)
    else:
        os.startfile(target)  # type: ignore[attr-defined]
    return f"실행:{Path(target).name or target}"


def _action_open_url(action: dict, _cfg: dict) -> str:
    url = str(action.get("url") or "").strip()
    if not (url.startswith("http://") or url.startswith("https://")):
        raise ValueError("유효한 http/https URL이 필요합니다")
    webbrowser.open(url)
    return f"URL:{urlparse(url).netloc or url}"


def _action_command(action: dict, _cfg: dict) -> str:
    cmd = str(action.get("command") or action.get("cmd") or "").strip()
    shell_kind = str(action.get("shell") or "powershell").strip().lower()
    cwd_raw = str(action.get("cwd") or "").strip()
    cwd = cwd_raw if (cwd_raw and Path(cwd_raw).is_dir()) else None
    show_terminal = action.get("showTerminal") is not False
    keep_open = action.get("keepOpen") is not False
    if not cmd:
        raise ValueError("실행할 명령어(command)가 비어 있습니다")

    if show_terminal:
        new_console = getattr(subprocess, "CREATE_NEW_CONSOLE", 0x00000010)
        if shell_kind == "wt":
            wt_args = ["wt.exe"]
            if cwd:
                wt_args += ["-d", cwd]
            ps_flag = "-NoExit" if keep_open else "-NonInteractive"
            wt_args += ["powershell.exe", "-NoProfile", ps_flag, "-Command", cmd]
            try:
                subprocess.Popen(wt_args, cwd=cwd)
                return f"터미널(WT):{cmd[:32]}"
            except FileNotFoundError:
                shell_kind = "powershell"
        if shell_kind == "cmd":
            flag = "/k" if keep_open else "/c"
            subprocess.Popen(["cmd.exe", flag, cmd], cwd=cwd, creationflags=new_console)
            return f"터미널(CMD):{cmd[:32]}"
        ps_args = ["powershell.exe", "-NoProfile"]
        if keep_open:
            ps_args.append("-NoExit")
        ps_args += ["-Command", cmd]
        subprocess.Popen(ps_args, cwd=cwd, creationflags=new_console)
        return f"터미널(PS):{cmd[:32]}"

    no_win = getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)
    if shell_kind == "cmd":
        subprocess.Popen(["cmd.exe", "/c", cmd], cwd=cwd, creationflags=no_win)
    else:
        subprocess.Popen(
            ["powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", cmd],
            cwd=cwd,
            creationflags=no_win,
        )
    return f"명령(숨김):{cmd[:32]}"


def _action_webhook(action: dict, _cfg: dict) -> str:
    url = str(action.get("url") or "").strip()
    method = str(action.get("method") or "POST").strip().upper()
    if not (url.startswith("http://") or url.startswith("https://")):
        raise ValueError("유효한 웹훅 URL이 필요합니다")
    headers = {"Content-Type": "application/json"}
    extra_hdr = action.get("headers")
    if isinstance(extra_hdr, dict):
        for k, v in extra_hdr.items():
            headers[str(k)] = str(v)
    body_val = action.get("body")
    data = None
    if method != "GET":
        if isinstance(body_val, (dict, list)):
            data = json.dumps(body_val).encode("utf-8")
        elif body_val is not None:
            data = str(body_val).encode("utf-8")
        else:
            data = b"{}"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=6) as resp:
        return f"웹훅:{resp.status}"


def _action_theme(action: dict, _cfg: dict) -> str:
    return apply_theme(str(action.get("mode") or action.get("value") or "dark"))


def _action_wallpaper(action: dict, _cfg: dict) -> str:
    return apply_wallpaper(str(action.get("path") or ""), action.get("style"))


def _action_setting(action: dict, _cfg: dict) -> str:
    name = str(action.get("name") or "").strip()
    value = action.get("value")
    if name in ("theme", "appTheme", "darkMode"):
        mode = "dark" if str(value).lower() in ("1", "true", "dark", "yes") else "light"
        return apply_theme(mode)
    if name == "wallpaper":
        return apply_wallpaper(str(value))
    profile = {}
    if PROFILE_PATH.exists():
        try:
            profile = json.loads(PROFILE_PATH.read_text(encoding="utf-8"))
        except Exception:
            profile = {}
    profile[name] = value
    profile["updatedAt"] = datetime.now().isoformat(timespec="seconds")
    PROFILE_PATH.write_text(json.dumps(profile, ensure_ascii=False, indent=2), encoding="utf-8")
    return f"설정:{name}={value}"


def _action_profile(action: dict, cfg: dict) -> str:
    prof_name = str(action.get("name") or "").strip()
    prof = (cfg.get("profiles") or {}).get(prof_name)
    if not isinstance(prof, dict):
        raise ValueError(f"프로필 없음: {prof_name}")
    parts = []
    if prof.get("theme"):
        parts.append(apply_theme(str(prof["theme"])))
    if prof.get("wallpaper"):
        parts.append(apply_wallpaper(str(prof["wallpaper"]), prof.get("wallpaperStyle")))
    return ", ".join(parts) if parts else f"프로필:{prof_name}"


ACTION_HANDLERS = {
    "launch_app": _action_launch_app,
    "open_url": _action_open_url,
    "command": _action_command,
    "webhook": _action_webhook,
    "theme": _action_theme,
    "wallpaper": _action_wallpaper,
    "setting": _action_setting,
    "profile": _action_profile,
}


def load_pending_cards() -> dict:
    if not PENDING_PATH.exists():
        return {}
    try:
        data = json.loads(PENDING_PATH.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def save_pending_cards(pending: dict) -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    PENDING_PATH.write_text(json.dumps(pending, ensure_ascii=False, indent=2), encoding="utf-8")


def record_pending_uid(uid: str, tag_type: str, device: str) -> None:
    pending = load_pending_cards()
    now_iso = datetime.now().isoformat(timespec="seconds")
    prev = pending.get(uid) if isinstance(pending.get(uid), dict) else {}
    pending[uid] = {
        "uid": uid,
        "type": tag_type,
        "device": device,
        "seenCount": int(prev.get("seenCount", 0)) + 1,
        "lastSeen": now_iso,
    }
    save_pending_cards(pending)
    try:
        with UNKNOWN_LOG.open("a", encoding="utf-8") as fh:
            fh.write(f"{now_iso} uid={uid} type={tag_type} device={device}\n")
    except Exception:
        pass


def execute_card_actions(uid: str, card: dict, cfg: dict) -> list[str]:
    actions = card.get("actions") or []
    results: list[str] = []
    for act in actions:
        if not isinstance(act, dict):
            continue
        act_type = str(act.get("type") or "").strip().lower()
        handler = ACTION_HANDLERS.get(act_type)
        if not handler:
            results.append(f"알수없는액션:{act_type}")
            continue
        results.append(handler(act, cfg))
    return results


def process_nfc_event(uid_raw: str, tag_type: str = "NFC", device: str = "toss-front-1.5", simulated: bool = False) -> dict:
    uid = normalize_uid(uid_raw)
    if not uid:
        return {"ok": False, "error": "유효하지 않은 UID입니다."}
    cfg = load_config()
    cards = cfg.get("cards") or {}
    card = cards.get(uid)
    now_iso = datetime.now().isoformat(timespec="seconds")

    if not isinstance(card, dict):
        record_pending_uid(uid, tag_type, device)
        ev = {
            "at": now_iso,
            "uid": uid,
            "type": tag_type,
            "simulated": simulated,
            "matched": False,
            "ok": True,
            "cardName": "",
            "summary": "미등록 카드 (웹 UI에서 등록 가능)",
        }
        RECENT_EVENTS.appendleft(ev)
        log(f"NFC unregistered uid={uid} type={tag_type}")
        return {
            "ok": True,
            "matched": False,
            "uid": uid,
            "cardName": "",
            "summary": "미등록 카드",
        }

    card_name = str(card.get("name") or uid)
    if card.get("enabled") is False:
        ev = {
            "at": now_iso,
            "uid": uid,
            "type": tag_type,
            "simulated": simulated,
            "matched": True,
            "ok": True,
            "cardName": card_name,
            "summary": "비활성화된 카드",
        }
        RECENT_EVENTS.appendleft(ev)
        return {"ok": True, "matched": True, "uid": uid, "cardName": card_name, "summary": "비활성화됨"}

    try:
        results = execute_card_actions(uid, card, cfg)
        summary = ", ".join(results) if results else "동작 없음"
        ev = {
            "at": now_iso,
            "uid": uid,
            "type": tag_type,
            "simulated": simulated,
            "matched": True,
            "ok": True,
            "cardName": card_name,
            "summary": summary,
        }
        RECENT_EVENTS.appendleft(ev)
        STATE_PATH.write_text(json.dumps(ev, ensure_ascii=False, indent=2), encoding="utf-8")
        log(f"NFC applied uid={uid} name={card_name} -> {summary}")
        return {
            "ok": True,
            "matched": True,
            "uid": uid,
            "cardName": card_name,
            "summary": summary,
            "results": results,
        }
    except Exception as exc:
        log(f"NFC action error uid={uid}: {exc}\n{traceback.format_exc()}")
        ev = {
            "at": now_iso,
            "uid": uid,
            "type": tag_type,
            "simulated": simulated,
            "matched": True,
            "ok": False,
            "cardName": card_name,
            "summary": f"오류: {exc}",
        }
        RECENT_EVENTS.appendleft(ev)
        return {"ok": False, "matched": True, "uid": uid, "cardName": card_name, "error": str(exc)}


# ---------------- HTTP Servers (Event Port 17865 + Admin Web UI 17867) ----------------

class EventHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args) -> None:
        return

    def _send_json(self, code: int, obj: dict) -> None:
        raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self) -> None:
        cfg = load_config()
        if not is_allowed_client(self.client_address[0], bool(cfg.get("allowLanOnly", True))):
            self._send_json(403, {"ok": False, "error": "허용되지 않은 네트워크 대역입니다."})
            return
        parsed = urlparse(self.path)
        if parsed.path in ("/", "/api/health", "/health"):
            req_token = (self.headers.get("X-Front-Token") or "").strip()
            expected = str(cfg.get("token") or "").strip()
            token_valid = True if not req_token else (bool(expected) and hmac.compare_digest(req_token, expected))
            self._send_json(
                200,
                {
                    "ok": True,
                    "pcName": socket.gethostname(),
                    "port": int(cfg.get("port", 17865)),
                    "adminPort": int(cfg.get("adminPort", 17867)),
                    "tokenValid": token_valid,
                    "registeredCount": len(cfg.get("cards") or {}),
                    "lastTag": RECENT_EVENTS[0] if RECENT_EVENTS else None,
                },
            )
            return
        self._send_json(404, {"ok": False, "error": "Not found"})

    def do_POST(self) -> None:
        cfg = load_config()
        if not is_allowed_client(self.client_address[0], bool(cfg.get("allowLanOnly", True))):
            self._send_json(403, {"ok": False, "error": "허용되지 않은 네트워크 대역입니다."})
            return
        parsed = urlparse(self.path)
        if parsed.path != "/api/nfc":
            self._send_json(404, {"ok": False, "error": "Not found"})
            return

        req_token = (self.headers.get("X-Front-Token") or "").strip()
        expected = str(cfg.get("token") or "").strip()
        if not expected or not hmac.compare_digest(req_token, expected):
            self._send_json(403, {"ok": False, "error": "공유 토큰(X-Front-Token)이 일치하지 않습니다."})
            return

        try:
            length = int(self.headers.get("Content-Length") or "0")
            raw = self.rfile.read(min(length, 65536))
            payload = json.loads(raw.decode("utf-8") or "{}")
        except Exception:
            self._send_json(400, {"ok": False, "error": "잘못된 JSON 본문입니다."})
            return

        res = process_nfc_event(
            uid_raw=str(payload.get("uid") or ""),
            tag_type=str(payload.get("type") or "NFC"),
            device=str(payload.get("device") or "toss-front-1.5"),
            simulated=bool(payload.get("simulated", False)),
        )
        self._send_json(200 if res.get("ok") else 500, res)


ADMIN_HTML = r"""<!doctype html>
<html lang="ko">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>ModFront NFC PC 리스너</title>
  <style>
    :root {
      --bg: #070B13; --panel: #0E1523; --panel2: #131C2E; --border: rgba(255,255,255,0.10);
      --text: #F8FAFC; --muted: #94A3B8; --sky: #38BDF8; --good: #34D399; --warn: #FBBF24; --danger: #F87171;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; }
    body {
      background: linear-gradient(180deg, #0B111E 0%, #060910 100%);
      color: var(--text); min-height: 100vh;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      padding: 20px 18px 40px;
    }
    .shell { max-width: 980px; margin: 0 auto; display: flex; flex-direction: column; gap: 16px; }
    .hdr {
      display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
      background: var(--panel); border: 1px solid var(--border); border-radius: 16px; padding: 14px 18px;
    }
    .hdr h1 { font-size: 18px; font-weight: 800; display: flex; align-items: center; gap: 8px; }
    .pill { font-size: 11.5px; font-weight: 700; padding: 3px 10px; border-radius: 999px; background: rgba(16,185,129,0.18); color: var(--good); }
    .grid2 { display: grid; grid-template-columns: repeat(auto-fit, minmax(310px, 1fr)); gap: 14px; }
    .card {
      background: var(--panel); border: 1px solid var(--border); border-radius: 16px;
      padding: 16px 18px; display: flex; flex-direction: column; gap: 12px;
    }
    .card-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
    .card-head h2 { font-size: 14.5px; font-weight: 800; }
    .muted { font-size: 12px; color: var(--muted); line-height: 1.45; }
    .kv { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 9px 12px; border-radius: 10px; background: rgba(255,255,255,0.035); border: 1px solid rgba(255,255,255,0.06); }
    .mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 12.5px; color: var(--sky); font-weight: 700; word-break: break-all; }
    .row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
    .field { display: flex; flex-direction: column; gap: 5px; font-size: 12px; font-weight: 600; color: #CBD5E1; flex: 1; min-width: 150px; }
    input, select, textarea {
      width: 100%; padding: 8px 10px; border-radius: 9px;
      border: 1px solid var(--border); background: #090E18; color: var(--text);
      font-size: 13px; outline: none;
    }
    input:focus, select:focus, textarea:focus { border-color: var(--sky); }
    .btn {
      padding: 8px 13px; border-radius: 9px; border: 1px solid var(--border);
      background: rgba(255,255,255,0.06); color: var(--text); font-size: 12.5px; font-weight: 700;
      cursor: pointer; white-space: nowrap;
    }
    .btn:hover { background: rgba(255,255,255,0.11); }
    .btn.primary { background: var(--sky); color: #05111E; border-color: transparent; }
    .btn.good { background: rgba(16,185,129,0.20); color: var(--good); border-color: rgba(16,185,129,0.40); }
    .btn.danger { background: rgba(248,113,113,0.16); color: var(--danger); border-color: rgba(248,113,113,0.35); }
    .btn.sm { padding: 5px 9px; font-size: 11.5px; }
    .list { display: flex; flex-direction: column; gap: 8px; }
    .item {
      display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap;
      padding: 10px 12px; border-radius: 11px; background: var(--panel2); border: 1px solid var(--border);
    }
    .toast {
      position: fixed; right: 18px; bottom: 18px; background: #10B981; color: #04130D;
      padding: 10px 15px; border-radius: 11px; font-size: 13px; font-weight: 800;
      display: none; box-shadow: 0 10px 30px rgba(0,0,0,0.4); z-index: 99;
    }
    .toast.err { background: var(--danger); color: #1E0505; }
  </style>
</head>
<body>
  <div class="shell">
    <div class="hdr">
      <h1>📡 ModFront NFC PC 리스너 <span class="pill" id="liveBadge">실행 중</span></h1>
      <div class="row">
        <button class="btn sm good" onclick="simulateTag()">테스트 태그 (SIM0TEST01)</button>
        <label class="row" style="font-size:12.5px;font-weight:700;cursor:pointer">
          <input type="checkbox" id="chkMaskUid" style="width:16px;height:16px" onchange="toggleMaskUid(this.checked)" />
          <span>카드 UID 가리기</span>
        </label>
        <label class="row" style="font-size:12.5px;font-weight:700;cursor:pointer">
          <input type="checkbox" id="chkAutostart" style="width:16px;height:16px" onchange="toggleAutostart(this.checked)" />
          <span>Windows 자동 시작</span>
        </label>
      </div>
    </div>

    <div class="grid2">
      <div class="card">
        <div class="card-head">
          <h2>연결 정보 (런처 NFC 카드에 입력)</h2>
        </div>
        <div class="kv">
          <div><div class="muted">이 PC 주소 (LAN / Tailscale)</div><div class="mono" id="pcIps">-</div></div>
          <button class="btn sm" onclick="copyText(document.getElementById('pcIps').dataset.primary || '')">IP 복사</button>
        </div>
        <div class="kv">
          <div><div class="muted">이벤트 포트 / 자동검색 UDP</div><div class="mono" id="pcPorts">17865 / UDP 17866</div></div>
        </div>
        <div class="row">
          <label class="field">공유 토큰 (X-Front-Token)
            <input type="text" id="inpToken" />
          </label>
          <button class="btn sm" style="margin-top:18px" onclick="copyText(document.getElementById('inpToken').value)">복사</button>
          <button class="btn sm" style="margin-top:18px" onclick="regenToken()">재발급</button>
          <button class="btn sm primary" style="margin-top:18px" onclick="saveToken()">저장</button>
        </div>
      </div>

      <div class="card">
        <div class="card-head">
          <h2>미등록 태그 수신함</h2>
          <button class="btn sm" onclick="clearPending()">비우기</button>
        </div>
        <div class="muted">토스 프론트에 카드를 태그하면 아직 등록되지 않은 UID가 여기 즉시 표시됩니다.</div>
        <div class="list" id="pendingList"><div class="muted">대기 중...</div></div>
      </div>
    </div>

    <div class="card">
      <div class="card-head">
        <h2>NFC 카드 등록 · 동작 편집</h2>
        <span class="muted">추후 커스텀 PC 동작도 이 구조에 바로 추가됩니다</span>
      </div>
      <div class="row">
        <label class="field">카드 UID
          <input type="text" id="edUid" placeholder="예: 04AABBCC 또는 SIM0TEST01" />
        </label>
        <label class="field">카드 이름
          <input type="text" id="edName" placeholder="예: 출근 모드 · 책상 태그" />
        </label>
        <label class="field">동작 종류
          <select id="edType" onchange="renderActionFields()">
            <option value="command">터미널 명령어 실행 (PowerShell / CMD / WT)</option>
            <option value="launch_app">프로그램 / 앱 실행 (launch_app)</option>
            <option value="open_url">웹 URL 열기 (open_url)</option>
            <option value="theme">Windows 다크/라이트 테마 (theme)</option>
            <option value="wallpaper">Windows 배경화면 변경 (wallpaper)</option>
            <option value="webhook">웹훅 / HA 호출 (webhook)</option>
          </select>
        </label>
      </div>
      <div class="row" id="actionParamsRow"></div>
      <div class="row">
        <button class="btn primary" onclick="saveCard()">카드 저장</button>
        <button class="btn" onclick="resetEditor()">입력 초기화</button>
      </div>
    </div>

    <div class="grid2">
      <div class="card">
        <div class="card-head">
          <h2>등록된 NFC 카드 (<span id="cardCount">0</span>)</h2>
        </div>
        <div class="list" id="cardsList"><div class="muted">등록된 카드가 없습니다.</div></div>
      </div>

      <div class="card">
        <div class="card-head">
          <h2>최근 수신 이벤트 로그</h2>
          <button class="btn sm" onclick="clearEvents()">비우기</button>
        </div>
        <div class="list" id="eventsList"><div class="muted">아직 수신된 태그가 없습니다.</div></div>
      </div>
    </div>
  </div>
  <div class="toast" id="toast"></div>

  <script>
    let stateData = null;

    function esc(s) { return String(s ?? "").replace(/[&<>"']/g, m => ({ "&":"&amp;","<":"&lt;",">":"&gt;","\"":"&quot;","'":"&#39;" }[m])); }
    function isMaskUid() {
      const el = document.getElementById("chkMaskUid");
      return el ? !!el.checked : !!(stateData && stateData.config && stateData.config.maskUid);
    }
    function fmtUid(uid) {
      const s = String(uid || "").trim();
      if (!s) return "";
      if (!isMaskUid()) return s;
      if (s.length <= 4) return "••••";
      return "••••" + s.slice(-4);
    }
    function toast(msg, err = false) {
      const el = document.getElementById("toast");
      el.textContent = msg;
      el.className = "toast" + (err ? " err" : "");
      el.style.display = "block";
      clearTimeout(toast._t);
      toast._t = setTimeout(() => { el.style.display = "none"; }, 2600);
    }
    async function copyText(t) {
      if (!t) return;
      try { await navigator.clipboard.writeText(t); toast("복사됨: " + t); }
      catch (_) { toast("복사 실패", true); }
    }

    function renderActionFields(preset) {
      const type = document.getElementById("edType").value;
      const row = document.getElementById("actionParamsRow");
      const a = preset || {};
      if (type === "launch_app") {
        row.innerHTML = `
          <label class="field">실행 파일 / 바로가기 경로<input type="text" id="p_path" placeholder="예: notepad.exe 또는 C:\\Program Files\\..." value="${esc(a.path || "")}" /></label>
          <label class="field">인자 (선택)<input type="text" id="p_args" placeholder="선택 사항" value="${esc(a.args || "")}" /></label>`;
      } else if (type === "open_url") {
        row.innerHTML = `<label class="field">열 URL<input type="text" id="p_url" placeholder="https://..." value="${esc(a.url || "")}" /></label>`;
      } else if (type === "command") {
        row.innerHTML = `
          <label class="field" style="flex:2;min-width:220px">터미널 명령어<input type="text" id="p_cmd" placeholder="예: echo Hello 또는 python script.py" value="${esc(a.command || "")}" /></label>
          <label class="field" style="max-width:170px">셸<select id="p_shell">
            <option value="powershell" ${a.shell !== "cmd" && a.shell !== "wt" ? "selected" : ""}>PowerShell</option>
            <option value="wt" ${a.shell === "wt" ? "selected" : ""}>Windows Terminal</option>
            <option value="cmd" ${a.shell === "cmd" ? "selected" : ""}>CMD</option>
          </select></label>
          <label class="field" style="min-width:180px">작업 폴더 (선택)<input type="text" id="p_cwd" placeholder="예: C:\\Users\\..." value="${esc(a.cwd || "")}" /></label>
          <div class="row" style="width:100%;margin-top:2px">
            <label class="row" style="font-size:12px;cursor:pointer"><input type="checkbox" id="p_show" style="width:15px;height:15px" ${a.showTerminal !== false ? "checked" : ""} /><span>터미널 창 보이기</span></label>
            <label class="row" style="font-size:12px;cursor:pointer;margin-left:10px"><input type="checkbox" id="p_keep" style="width:15px;height:15px" ${a.keepOpen !== false ? "checked" : ""} /><span>실행 후 창 유지</span></label>
          </div>`;
      } else if (type === "theme") {
        row.innerHTML = `<label class="field" style="max-width:220px">모드<select id="p_mode"><option value="dark" ${a.mode !== "light" ? "selected" : ""}>다크 모드</option><option value="light" ${a.mode === "light" ? "selected" : ""}>라이트 모드</option></select></label>`;
      } else if (type === "wallpaper") {
        row.innerHTML = `
          <label class="field">이미지 경로<input type="text" id="p_path" placeholder="C:\\path\\wallpaper.jpg" value="${esc(a.path || "")}" /></label>
          <label class="field" style="max-width:160px">맞춤<select id="p_style"><option value="fill">채우기</option><option value="fit">맞춤</option><option value="center">가운데</option></select></label>`;
      } else if (type === "webhook") {
        row.innerHTML = `
          <label class="field">웹훅 URL<input type="text" id="p_url" placeholder="http://..." value="${esc(a.url || "")}" /></label>
          <label class="field" style="max-width:130px">메서드<select id="p_method"><option value="POST" ${a.method !== "GET" ? "selected" : ""}>POST</option><option value="GET" ${a.method === "GET" ? "selected" : ""}>GET</option></select></label>`;
      }
    }

    function buildActionFromForm() {
      const type = document.getElementById("edType").value;
      if (type === "launch_app") return { type, path: document.getElementById("p_path").value.trim(), args: document.getElementById("p_args").value.trim() };
      if (type === "open_url") return { type, url: document.getElementById("p_url").value.trim() };
      if (type === "command") return {
        type,
        command: document.getElementById("p_cmd").value.trim(),
        shell: document.getElementById("p_shell").value,
        cwd: document.getElementById("p_cwd").value.trim(),
        showTerminal: !!document.getElementById("p_show").checked,
        keepOpen: !!document.getElementById("p_keep").checked
      };
      if (type === "theme") return { type, mode: document.getElementById("p_mode").value };
      if (type === "wallpaper") return { type, path: document.getElementById("p_path").value.trim(), style: document.getElementById("p_style").value };
      if (type === "webhook") return { type, url: document.getElementById("p_url").value.trim(), method: document.getElementById("p_method").value };
      return { type };
    }

    function fillEditorFromPending(uid) {
      document.getElementById("edUid").value = uid;
      document.getElementById("edName").focus();
      toast("UID 입력됨: " + fmtUid(uid));
    }

    function editCard(uid) {
      const c = stateData && stateData.config && stateData.config.cards && stateData.config.cards[uid];
      if (!c) return;
      document.getElementById("edUid").value = uid;
      document.getElementById("edName").value = c.name || "";
      const a0 = (c.actions && c.actions[0]) || { type: "launch_app" };
      document.getElementById("edType").value = a0.type || "launch_app";
      renderActionFields(a0);
    }

    function resetEditor() {
      document.getElementById("edUid").value = "";
      document.getElementById("edName").value = "";
      renderActionFields();
    }

    async function saveCard() {
      const uid = document.getElementById("edUid").value.trim().toUpperCase().replace(/[^A-Z0-9]/g, "");
      const name = document.getElementById("edName").value.trim() || uid;
      if (!uid) { toast("카드 UID를 입력하세요", true); return; }
      const action = buildActionFromForm();
      const res = await fetch("/api/admin/card", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ uid, name, enabled: true, actions: [action] })
      });
      const j = await res.json();
      if (j.ok) { toast("카드 저장 완료: " + name); resetEditor(); loadState(); }
      else toast(j.error || "저장 실패", true);
    }

    async function deleteCard(uid) {
      if (!confirm(fmtUid(uid) + " 카드를 삭제할까요?")) return;
      await fetch("/api/admin/card?uid=" + encodeURIComponent(uid), { method: "DELETE" });
      toast("삭제됨");
      loadState();
    }

    async function runCard(uid) {
      const res = await fetch("/api/admin/simulate", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ uid })
      });
      const j = await res.json();
      toast(j.ok ? ("실행: " + (j.summary || j.cardName || uid)) : ("실패: " + (j.error || "")), !j.ok);
      loadState();
    }

    async function simulateTag() { await runCard("SIM0TEST01"); }

    async function saveToken() {
      const token = document.getElementById("inpToken").value.trim();
      const res = await fetch("/api/admin/settings", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ token })
      });
      const j = await res.json();
      if (j.ok) { toast("토큰 저장됨"); loadState(); }
      else toast(j.error || "실패", true);
    }

    function regenToken() {
      const arr = new Uint8Array(12);
      crypto.getRandomValues(arr);
      document.getElementById("inpToken").value = Array.from(arr, b => b.toString(16).padStart(2, "0")).join("");
    }

    async function toggleAutostart(enabled) {
      const res = await fetch("/api/admin/autostart", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ enabled })
      });
      const j = await res.json();
      toast(j.autostart ? "Windows 자동 시작 등록됨" : "Windows 자동 시작 해제됨");
    }

    async function toggleMaskUid(enabled) {
      const res = await fetch("/api/admin/settings", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ maskUid: !!enabled })
      });
      const j = await res.json();
      if (j.ok) {
        toast(enabled ? "카드 UID 가리기 켜짐" : "카드 UID 가리기 꺼짐");
        loadState();
      }
    }

    async function clearEvents() {
      await fetch("/api/admin/events", { method: "DELETE" });
      toast("수신 로그를 비웠습니다");
      loadState();
    }

    async function clearPending() {
      await fetch("/api/admin/pending", { method: "DELETE" });
      loadState();
    }

    async function loadState() {
      try {
        const res = await fetch("/api/admin/state", { cache: "no-store" });
        const d = await res.json();
        stateData = d;
        document.getElementById("liveBadge").textContent = `${d.pcName} · 실행 중`;
        const ipEl = document.getElementById("pcIps");
        ipEl.textContent = (d.ips && d.ips.length) ? d.ips.join("  /  ") : "127.0.0.1";
        ipEl.dataset.primary = (d.ips && d.ips[0]) || "127.0.0.1";
        document.getElementById("pcPorts").textContent = `${d.config.port} / UDP ${d.config.discoveryPort}`;
        const tok = document.getElementById("inpToken");
        if (document.activeElement !== tok) tok.value = d.config.token || "";
        document.getElementById("chkMaskUid").checked = !!d.config.maskUid;
        document.getElementById("chkAutostart").checked = !!d.autostart;
        const edUidEl = document.getElementById("edUid");
        if (edUidEl) edUidEl.type = d.config.maskUid ? "password" : "text";

        const pend = Object.values(d.pending || {});
        const pEl = document.getElementById("pendingList");
        if (!pend.length) {
          pEl.innerHTML = `<div class="muted">수신된 미등록 태그가 없습니다.</div>`;
        } else {
          pEl.innerHTML = pend.map(p => `
            <div class="item">
              <div><div class="mono">${esc(fmtUid(p.uid))}</div><div class="muted">${esc(p.type)} · ${esc(p.lastSeen)} (${p.seenCount}회)</div></div>
              <button class="btn sm primary" onclick="fillEditorFromPending('${esc(p.uid)}')">등록하기</button>
            </div>`).join("");
        }

        const cards = Object.entries(d.config.cards || {});
        document.getElementById("cardCount").textContent = String(cards.length);
        const cEl = document.getElementById("cardsList");
        if (!cards.length) {
          cEl.innerHTML = `<div class="muted">등록된 NFC 카드가 없습니다. 위에서 등록해 보세요.</div>`;
        } else {
          cEl.innerHTML = cards.map(([uid, c]) => {
            const desc = (c.actions || []).map(a => `${a.type}:${a.path || a.url || a.command || a.mode || a.name || ""}`).join(" · ");
            return `
              <div class="item">
                <div>
                  <div><strong>${esc(c.name || fmtUid(uid))}</strong> <span class="mono" style="margin-left:6px">${esc(fmtUid(uid))}</span></div>
                  <div class="muted">${esc(desc || "동작 없음")}</div>
                </div>
                <div class="row">
                  <button class="btn sm good" onclick="runCard('${esc(uid)}')">실행</button>
                  <button class="btn sm" onclick="editCard('${esc(uid)}')">편집</button>
                  <button class="btn sm danger" onclick="deleteCard('${esc(uid)}')">삭제</button>
                </div>
              </div>`;
          }).join("");
        }

        const evs = d.recentEvents || [];
        const eEl = document.getElementById("eventsList");
        if (!evs.length) {
          eEl.innerHTML = `<div class="muted">아직 수신된 태그가 없습니다.</div>`;
        } else {
          eEl.innerHTML = evs.slice(0, 15).map(e => `
            <div class="item">
              <div>
                <div><span class="mono">${esc(fmtUid(e.uid))}</span> ${e.cardName ? `<strong>${esc(e.cardName)}</strong>` : ""}</div>
                <div class="muted">${esc(e.at)} · ${esc(e.summary)}</div>
              </div>
              <span class="pill" style="background:${e.ok ? "rgba(16,185,129,0.18)" : "rgba(248,113,113,0.18)"};color:${e.ok ? "var(--good)" : "var(--danger)"}">${e.matched ? (e.ok ? "실행됨" : "오류") : "미등록"}</span>
            </div>`).join("");
        }
      } catch (_) {}
    }

    renderActionFields();
    loadState();
    setInterval(loadState, 2500);
  </script>
</body>
</html>
"""


class AdminHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args) -> None:
        return

    def _send_json(self, code: int, obj: dict) -> None:
        raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length") or "0")
        raw = self.rfile.read(min(length, 131072))
        return json.loads(raw.decode("utf-8") or "{}")

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        if parsed.path in ("/", "/index.html"):
            raw = ADMIN_HTML.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)
            return
        if parsed.path == "/api/admin/state":
            cfg = load_config()
            self._send_json(
                200,
                {
                    "ok": True,
                    "pcName": socket.gethostname(),
                    "ips": get_local_ipv4_list(),
                    "config": cfg,
                    "pending": load_pending_cards(),
                    "recentEvents": list(RECENT_EVENTS),
                    "autostart": get_autostart_enabled(),
                    "availableActions": list(ACTION_HANDLERS.keys()),
                },
            )
            return
        self._send_json(404, {"ok": False, "error": "Not found"})

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        try:
            body = self._read_json()
        except Exception:
            self._send_json(400, {"ok": False, "error": "잘못된 JSON"})
            return

        if parsed.path == "/api/admin/card":
            uid = normalize_uid(body.get("uid") or "")
            if not uid:
                self._send_json(400, {"ok": False, "error": "UID가 필요합니다"})
                return
            cfg = load_config()
            cfg["cards"][uid] = {
                "name": str(body.get("name") or uid).strip(),
                "enabled": body.get("enabled") is not False,
                "actions": body.get("actions") if isinstance(body.get("actions"), list) else [],
            }
            save_config(cfg)
            pending = load_pending_cards()
            if uid in pending:
                pending.pop(uid, None)
                save_pending_cards(pending)
            self._send_json(200, {"ok": True, "uid": uid})
            return

        if parsed.path == "/api/admin/settings":
            cfg = load_config()
            if "token" in body:
                token = str(body.get("token") or "").strip()
                if not token:
                    self._send_json(400, {"ok": False, "error": "토큰은 비워둘 수 없습니다"})
                    return
                cfg["token"] = token
            if "maskUid" in body:
                cfg["maskUid"] = bool(body.get("maskUid"))
            save_config(cfg)
            self._send_json(200, {"ok": True, "maskUid": bool(cfg.get("maskUid", False))})
            return

        if parsed.path == "/api/admin/autostart":
            state = set_autostart_enabled(bool(body.get("enabled", False)))
            self._send_json(200, {"ok": True, "autostart": state})
            return

        if parsed.path == "/api/admin/simulate":
            uid = str(body.get("uid") or "SIM0TEST01")
            res = process_nfc_event(uid, tag_type="SIM", device="pc-admin", simulated=True)
            self._send_json(200, res)
            return

        self._send_json(404, {"ok": False, "error": "Not found"})

    def do_DELETE(self) -> None:
        parsed = urlparse(self.path)
        if parsed.path == "/api/admin/pending":
            save_pending_cards({})
            self._send_json(200, {"ok": True})
            return
        if parsed.path == "/api/admin/events":
            RECENT_EVENTS.clear()
            self._send_json(200, {"ok": True})
            return
        if parsed.path == "/api/admin/card":
            from urllib.parse import parse_qs
            qs = parse_qs(parsed.query)
            uid = normalize_uid((qs.get("uid") or [""])[0])
            cfg = load_config()
            if uid in cfg["cards"]:
                cfg["cards"].pop(uid, None)
                save_config(cfg)
            self._send_json(200, {"ok": True})
            return
        self._send_json(404, {"ok": False, "error": "Not found"})


# ---------------- UDP Auto-Discovery Broadcaster ----------------

def discovery_loop(stop_evt: threading.Event) -> None:
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    except Exception:
        pass
    pc_name = socket.gethostname()
    while not stop_evt.is_set():
        try:
            cfg = load_config()
            dport = int(cfg.get("discoveryPort", 17866))
            eport = int(cfg.get("port", 17865))
            msg = f"FRONTPC1 {eport} {pc_name}".encode("utf-8")
            sock.sendto(msg, ("255.255.255.255", dport))
        except Exception:
            pass
        stop_evt.wait(3.0)
    try:
        sock.close()
    except Exception:
        pass


# ---------------- Pure Win32 System Tray Icon (Zero External Dependencies) ----------------

WM_DESTROY = 0x0002
WM_COMMAND = 0x0111
WM_USER = 0x0400
WM_TRAY = WM_USER + 20
WM_LBUTTONDBLCLK = 0x0203
WM_RBUTTONUP = 0x0205

NIM_ADD = 0x00000000
NIM_DELETE = 0x00000002
NIF_MESSAGE = 0x00000001
NIF_ICON = 0x00000002
NIF_TIP = 0x00000004
IDI_APPLICATION = 32512
MF_STRING = 0x00000000
MF_SEPARATOR = 0x00000800
MF_CHECKED = 0x00000008
TPM_RIGHTBUTTON = 0x0002

IDM_OPEN_UI = 1001
IDM_SIMULATE = 1002
IDM_AUTOSTART = 1003
IDM_EXIT = 1004


class NOTIFYICONDATAW(ctypes.Structure):
    _fields_ = [
        ("cbSize", wt.DWORD),
        ("hWnd", wt.HWND),
        ("uID", wt.UINT),
        ("uFlags", wt.UINT),
        ("uCallbackMessage", wt.UINT),
        ("hIcon", wt.HICON),
        ("szTip", wt.WCHAR * 128),
        ("dwState", wt.DWORD),
        ("dwStateMask", wt.DWORD),
        ("szInfo", wt.WCHAR * 256),
        ("uVersion", wt.UINT),
        ("szInfoTitle", wt.WCHAR * 64),
        ("dwInfoFlags", wt.DWORD),
    ]


WNDPROCTYPE = ctypes.WINFUNCTYPE(ctypes.c_longlong, wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM)


class WNDCLASSW(ctypes.Structure):
    _fields_ = [
        ("style", wt.UINT),
        ("lpfnWndProc", WNDPROCTYPE),
        ("cbClsExtra", ctypes.c_int),
        ("cbWndExtra", ctypes.c_int),
        ("hInstance", wt.HINSTANCE),
        ("hIcon", wt.HICON),
        ("hCursor", wt.HANDLE),
        ("hbrBackground", wt.HBRUSH),
        ("lpszMenuName", wt.LPCWSTR),
        ("lpszClassName", wt.LPCWSTR),
    ]


def run_win32_tray(admin_url: str, event_port: int, stop_evt: threading.Event, on_shutdown) -> None:
    user32 = ctypes.windll.user32
    shell32 = ctypes.windll.shell32
    kernel32 = ctypes.windll.kernel32

    user32.DefWindowProcW.argtypes = [wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM]
    user32.DefWindowProcW.restype = ctypes.c_longlong
    user32.RegisterClassW.argtypes = [ctypes.POINTER(WNDCLASSW)]
    user32.RegisterClassW.restype = wt.ATOM
    user32.CreateWindowExW.argtypes = [
        wt.DWORD, wt.LPCWSTR, wt.LPCWSTR, wt.DWORD,
        ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
        wt.HWND, wt.HMENU, wt.HINSTANCE, wt.LPVOID,
    ]
    user32.CreateWindowExW.restype = wt.HWND
    user32.DestroyWindow.argtypes = [wt.HWND]
    user32.DestroyWindow.restype = wt.BOOL
    user32.LoadIconW.argtypes = [wt.HINSTANCE, wt.LPCWSTR]
    user32.LoadIconW.restype = wt.HICON
    user32.CreatePopupMenu.argtypes = []
    user32.CreatePopupMenu.restype = wt.HMENU
    user32.AppendMenuW.argtypes = [wt.HMENU, wt.UINT, ctypes.c_size_t, wt.LPCWSTR]
    user32.AppendMenuW.restype = wt.BOOL
    user32.TrackPopupMenu.argtypes = [wt.HMENU, wt.UINT, ctypes.c_int, ctypes.c_int, ctypes.c_int, wt.HWND, wt.LPVOID]
    user32.TrackPopupMenu.restype = wt.BOOL
    user32.DestroyMenu.argtypes = [wt.HMENU]
    user32.DestroyMenu.restype = wt.BOOL
    user32.SetForegroundWindow.argtypes = [wt.HWND]
    user32.SetForegroundWindow.restype = wt.BOOL
    user32.PostMessageW.argtypes = [wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM]
    user32.PostMessageW.restype = wt.BOOL
    user32.GetMessageW.argtypes = [ctypes.POINTER(wt.MSG), wt.HWND, wt.UINT, wt.UINT]
    user32.GetMessageW.restype = ctypes.c_int
    user32.TranslateMessage.argtypes = [ctypes.POINTER(wt.MSG)]
    user32.TranslateMessage.restype = wt.BOOL
    user32.DispatchMessageW.argtypes = [ctypes.POINTER(wt.MSG)]
    user32.DispatchMessageW.restype = ctypes.c_longlong
    shell32.Shell_NotifyIconW.argtypes = [wt.DWORD, ctypes.POINTER(NOTIFYICONDATAW)]
    shell32.Shell_NotifyIconW.restype = wt.BOOL
    kernel32.GetModuleHandleW.argtypes = [wt.LPCWSTR]
    kernel32.GetModuleHandleW.restype = wt.HINSTANCE

    def show_menu(hwnd: int) -> None:
        menu = user32.CreatePopupMenu()
        user32.AppendMenuW(menu, MF_STRING, IDM_OPEN_UI, "웹 설정 열기 (127.0.0.1)")
        user32.AppendMenuW(menu, MF_STRING, IDM_SIMULATE, "테스트 태그 보내기 (SIM0TEST01)")
        auto_flags = MF_STRING | (MF_CHECKED if get_autostart_enabled() else 0)
        user32.AppendMenuW(menu, auto_flags, IDM_AUTOSTART, "Windows 자동 시작")
        user32.AppendMenuW(menu, MF_SEPARATOR, 0, None)
        user32.AppendMenuW(menu, MF_STRING, IDM_EXIT, "종료")
        pt = wt.POINT()
        user32.GetCursorPos(ctypes.byref(pt))
        user32.SetForegroundWindow(hwnd)
        user32.TrackPopupMenu(menu, TPM_RIGHTBUTTON, pt.x, pt.y, 0, hwnd, None)
        user32.PostMessageW(hwnd, 0, 0, 0)
        user32.DestroyMenu(menu)

    @WNDPROCTYPE
    def wnd_proc(hwnd, msg, wparam, lparam):
        if msg == WM_TRAY:
            if lparam == WM_LBUTTONDBLCLK:
                webbrowser.open(admin_url)
            elif lparam == WM_RBUTTONUP:
                show_menu(hwnd)
            return 0
        if msg == WM_COMMAND:
            cmd_id = wparam & 0xFFFF
            if cmd_id == IDM_OPEN_UI:
                webbrowser.open(admin_url)
            elif cmd_id == IDM_SIMULATE:
                threading.Thread(target=process_nfc_event, args=("SIM0TEST01", "SIM", "tray", True), daemon=True).start()
            elif cmd_id == IDM_AUTOSTART:
                set_autostart_enabled(not get_autostart_enabled())
            elif cmd_id == IDM_EXIT:
                stop_evt.set()
                user32.PostQuitMessage(0)
            return 0
        if msg == WM_DESTROY:
            stop_evt.set()
            user32.PostQuitMessage(0)
            return 0
        return user32.DefWindowProcW(hwnd, msg, wparam, lparam)

    hinst = kernel32.GetModuleHandleW(None)
    cls_name = f"ModFrontNfcTray_{os.getpid()}"
    wc = WNDCLASSW()
    wc.lpfnWndProc = wnd_proc
    wc.hInstance = hinst
    wc.lpszClassName = cls_name
    user32.RegisterClassW(ctypes.byref(wc))

    hwnd = user32.CreateWindowExW(0, cls_name, "ModFront NFC Listener", 0, 0, 0, 0, 0, 0, 0, hinst, None)
    nid = NOTIFYICONDATAW()
    nid.cbSize = ctypes.sizeof(NOTIFYICONDATAW)
    nid.hWnd = hwnd
    nid.uID = 1
    nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP
    nid.uCallbackMessage = WM_TRAY
    nid.hIcon = user32.LoadIconW(0, ctypes.cast(IDI_APPLICATION, wt.LPCWSTR))
    nid.szTip = f"ModFront NFC 리스너 (포트 {event_port})"
    shell32.Shell_NotifyIconW(NIM_ADD, ctypes.byref(nid))

    msg = wt.MSG()
    try:
        while not stop_evt.is_set():
            ret = user32.GetMessageW(ctypes.byref(msg), None, 0, 0)
            if ret <= 0:
                break
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))
    finally:
        shell32.Shell_NotifyIconW(NIM_DELETE, ctypes.byref(nid))
        user32.DestroyWindow(hwnd)
        on_shutdown()


def acquire_single_instance_mutex() -> int | None:
    kernel32 = ctypes.windll.kernel32
    kernel32.CreateMutexW.restype = wt.HANDLE
    handle = kernel32.CreateMutexW(None, False, "Local\\ModFrontNfcListenerMutex")
    if ctypes.GetLastError() == 183:  # ERROR_ALREADY_EXISTS
        return None
    return handle


def main() -> int:
    parser = argparse.ArgumentParser(description="ModFrontLauncher Windows NFC Listener")
    parser.add_argument("--tray", action="store_true", help="Run with Windows system tray icon")
    parser.add_argument("--no-tray", action="store_true", help="Run in headless console mode")
    parser.add_argument("--open-ui", action="store_true", help="Open local web UI on startup")
    parser.add_argument("--simulate", metavar="UID", help="Simulate a single NFC UID locally and exit")
    args = parser.parse_args()

    cfg = load_config()
    if args.simulate:
        res = process_nfc_event(args.simulate, tag_type="SIM", device="cli", simulated=True)
        print(json.dumps(res, ensure_ascii=False, indent=2))
        return 0 if res.get("ok") else 1

    admin_port = int(cfg.get("adminPort", 17867))
    event_port = int(cfg.get("port", 17865))
    bind_addr = str(cfg.get("bind", "0.0.0.0"))
    admin_url = f"http://127.0.0.1:{admin_port}/"

    mutex_handle = acquire_single_instance_mutex()
    if mutex_handle is None:
        log("Already running; opening local web UI.")
        webbrowser.open(admin_url)
        return 0

    stop_evt = threading.Event()
    event_server = ThreadingHTTPServer((bind_addr, event_port), EventHandler)
    admin_server = ThreadingHTTPServer(("127.0.0.1", admin_port), AdminHandler)

    t_event = threading.Thread(target=event_server.serve_forever, daemon=True)
    t_admin = threading.Thread(target=admin_server.serve_forever, daemon=True)
    t_disc = threading.Thread(target=discovery_loop, args=(stop_evt,), daemon=True)
    t_event.start()
    t_admin.start()
    t_disc.start()

    log(f"ModFront NFC Listener started: events={bind_addr}:{event_port}, admin={admin_url}, ips={get_local_ipv4_list()}")
    # Open web UI automatically when double-clicked as frozen EXE without --tray (autostart passes --tray)
    if args.open_ui or (getattr(sys, "frozen", False) and not args.tray and not args.no_tray):
        webbrowser.open(admin_url)

    def shutdown_servers() -> None:
        stop_evt.set()
        try:
            event_server.shutdown()
            admin_server.shutdown()
        except Exception:
            pass
        log("ModFront NFC Listener stopped.")

    use_tray = args.tray or (not args.no_tray and os.name == "nt")
    if use_tray:
        run_win32_tray(admin_url, event_port, stop_evt, shutdown_servers)
    else:
        try:
            while not stop_evt.is_set():
                time.sleep(0.5)
        except KeyboardInterrupt:
            shutdown_servers()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
