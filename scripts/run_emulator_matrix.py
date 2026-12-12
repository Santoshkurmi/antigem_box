#!/usr/bin/env python3
"""
Automated Multi-Version ARM64 Emulator / Device Regression Runner for AntiGem Box.

Runs the deterministic Milestone 1-4 verification suite via ADB + HTTP MCP against any
connected Android device or ARM64 AVD (Android 8 / 10 / 12 / 15 / 16 / 17):
  1. Installs app-debug.apk + sample API 82 & API 102 Xposed module APKs
  2. Launches AntiGem Box and starts the embedded MCP server (port 8790)
  3. Verifies /health (29 tools), box_status (LSPlant ACTIVE), and box_run_self_tests (6/6)
  4. Configures distinct Space 0 vs Space 1 spoof profiles (Build + Settings.Secure.ANDROID_ID)
  5. Sideloads test-target-app into Space 0 & Space 1 via box_install_apk
  6. Scopes mod82 & mod102 to Space 0 ONLY and verifies initial hooks + live prefs hot-reload
  7. Verifies Jetpack Compose InputConnection UTF-8/emoji typing, app_wait_for async polling,
     box_push_media virtual gallery isolation, and FLAG_SECURE-stripped PixelCopy screenshots

Usage:
  # Against an already-booted device or emulator:
  python3 scripts/run_emulator_matrix.py --serial 192.168.1.64:6666

  # Auto-boot a headless ARM64 AVD, test everything, and shut it down cleanly:
  python3 scripts/run_emulator_matrix.py --avd box_api35_arm64

  # Run across multiple AVDs sequentially:
  python3 scripts/run_emulator_matrix.py --avd box_api26_arm64 --avd box_api29_arm64 --avd box_api31_arm64 --avd box_api35_arm64 --avd box_api37_arm64
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
TARGET_APK = ROOT / "samples/test-target-app/build/outputs/apk/debug/test-target-app-debug.apk"
MOD82_APK = ROOT / "samples/test-module-api82/build/outputs/apk/debug/test-module-api82-debug.apk"
MOD102_APK = ROOT / "samples/test-module-api102/build/outputs/apk/debug/test-module-api102-debug.apk"

BOX_PKG = "ai.antigem.box"
TARGET_PKG = "ai.antigem.box.sample.target"
MOD82_PKG = "ai.antigem.box.sample.mod82"
MOD102_PKG = "ai.antigem.box.sample.mod102"

# Valid 1x1 blue PNG for box_push_media verification
TINY_PNG_B64 = (
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
)


def run(cmd: list[str], timeout: int = 120, check: bool = True) -> str:
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=timeout)
    if check and proc.returncode != 0:
        raise RuntimeError(f"Command failed ({proc.returncode}): {' '.join(cmd)}\n{proc.stdout}")
    return proc.stdout.strip()


def adb(serial: str, *args: str, timeout: int = 120, check: bool = True) -> str:
    return run(["adb", "-s", serial, *args], timeout=timeout, check=check)


def list_adb_devices() -> set[str]:
    out = run(["adb", "devices"], check=False)
    devs = set()
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            devs.add(parts[0])
    return devs


def find_emulator_bin() -> str:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or os.path.expanduser("~/android-sdk")
    candidate = Path(sdk) / "emulator" / "emulator"
    if candidate.exists():
        return str(candidate)
    return "emulator"


def boot_avd(avd_name: str, boot_timeout: int) -> tuple[subprocess.Popen, str]:
    before = list_adb_devices()
    emu_bin = find_emulator_bin()
    cmd = [
        emu_bin,
        "-avd", avd_name,
        "-no-window",
        "-no-audio",
        "-no-boot-anim",
        "-gpu", "swiftshader_indirect",
        "-no-snapshot-save",
    ]
    print(f"\n==> Booting AVD '{avd_name}' (timeout={boot_timeout}s)...")
    proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    deadline = time.time() + boot_timeout
    serial = None
    while time.time() < deadline:
        if proc.poll() is not None:
            raise RuntimeError(f"Emulator '{avd_name}' exited early with code {proc.returncode}")
        new_devs = [d for d in (list_adb_devices() - before) if d.startswith("emulator-")]
        if new_devs:
            serial = sorted(new_devs)[0]
            break
        time.sleep(2)
    if not serial:
        proc.terminate()
        raise TimeoutError(f"Timed out waiting for '{avd_name}' to appear in adb devices")

    print(f"    Attached as {serial}; waiting for sys.boot_completed=1...")
    while time.time() < deadline:
        booted = adb(serial, "shell", "getprop", "sys.boot_completed", check=False).strip()
        if booted == "1":
            # Give PackageManager & Launcher a few extra seconds on slow ARM64 TCG boots
            time.sleep(8)
            adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False)
            adb(serial, "shell", "wm", "dismiss-keyguard", check=False)
            return proc, serial
        time.sleep(3)
    proc.terminate()
    raise TimeoutError(f"Timed out waiting for '{avd_name}' ({serial}) boot completion")


def shutdown_avd(proc: subprocess.Popen, serial: str) -> None:
    print(f"==> Shutting down {serial}...")
    adb(serial, "emu", "kill", check=False, timeout=15)
    try:
        proc.wait(timeout=20)
    except subprocess.TimeoutExpired:
        proc.kill()


def mcp_call(port: int, name: str, arguments: dict | None = None, timeout: int = 45) -> dict:
    payload = json.dumps({
        "jsonrpc": "2.0",
        "id": int(time.time() * 1000) % 1000000,
        "method": "tools/call",
        "params": {"name": name, "arguments": arguments or {}},
    }).encode()
    req = urllib.request.Request(
        f"http://127.0.0.1:{port}/mcp",
        data=payload,
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        data = json.loads(resp.read().decode())
    if "error" in data:
        raise RuntimeError(f"MCP error in {name}: {data['error']}")
    content = data.get("result", {}).get("content", [])
    if not content:
        return {}
    if any(c.get("type") == "image" for c in content):
        return {"content": content}
    text = content[0].get("text", "{}")
    try:
        return json.loads(text)
    except Exception:
        return {"raw": text}


def tap_ui_text(serial: str, label: str, min_y: int = 0) -> bool:
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/box_ui.xml", timeout=30)
    xml_data = adb(serial, "shell", "cat", "/sdcard/box_ui.xml", timeout=15)
    root = ET.fromstring(xml_data)
    for node in root.iter("node"):
        if node.attrib.get("text", "") == label:
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
            if m and int(m.group(2)) >= min_y:
                x = (int(m.group(1)) + int(m.group(3))) // 2
                y = (int(m.group(2)) + int(m.group(4))) // 2
                adb(serial, "shell", "input", "tap", str(x), str(y))
                return True
    return False


def start_mcp_server(serial: str, port: int) -> dict:
    adb(serial, "forward", f"tcp:{port}", "tcp:8790")
    adb(serial, "shell", "am", "force-stop", BOX_PKG, check=False)
    time.sleep(1)
    adb(serial, "shell", "am", "start", "-n", f"{BOX_PKG}/.MainActivity")
    time.sleep(4)
    # Tap bottom-nav "MCP" tab, then "Start MCP Server"
    screen_h = 1800
    wm = adb(serial, "shell", "wm", "size", check=False)
    m = re.search(r"(\d+)x(\d+)", wm)
    if m:
        screen_h = int(m.group(2))
    tap_ui_text(serial, "MCP", min_y=int(screen_h * 0.7))
    time.sleep(2)
    tap_ui_text(serial, "Start MCP Server")
    adb(serial, "shell", "rm", "-f", "/sdcard/box_ui.xml", check=False)

    for _ in range(15):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=3) as r:
                return json.loads(r.read().decode())
        except Exception:
            time.sleep(1)
    raise RuntimeError("MCP server did not become healthy on /health after tapping Start MCP Server")


def find_element_id(tree: dict, *, text: str | None = None, editable: bool | None = None) -> str | None:
    for el in tree.get("elements", []):
        if editable is not None and bool(el.get("editable")) != editable:
            continue
        el_text = (el.get("text") or "") + " " + (el.get("desc") or "")
        if text is None or text in el_text:
            return el.get("id")
    return None


def tree_all_text(tree: dict) -> str:
    return "\n".join(
        f"{el.get('text', '')} {el.get('desc', '')}".strip()
        for el in tree.get("elements", [])
    )


def run_suite_on_serial(serial: str, port: int, out_dir: Path, label: str) -> dict:
    results: dict[str, object] = {"label": label, "serial": serial, "checks": {}}
    checks: dict[str, dict] = results["checks"]  # type: ignore[assignment]

    def record(name: str, passed: bool, detail: str) -> None:
        checks[name] = {"passed": passed, "detail": detail}
        mark = "PASS" if passed else "FAIL"
        print(f"  [{mark}] {name}: {detail}")

    sdk = adb(serial, "shell", "getprop", "ro.build.version.sdk")
    rel = adb(serial, "shell", "getprop", "ro.build.version.release")
    abi = adb(serial, "shell", "getprop", "ro.product.cpu.abi")
    results.update({"android_release": rel, "sdk_int": sdk, "abi": abi})
    print(f"==> Testing {label} ({serial}) — Android {rel} (API {sdk}, {abi})")

    # 1. Install APKs
    for apk in (APP_APK, MOD82_APK, MOD102_APK):
        if not apk.exists():
            raise FileNotFoundError(
                f"Missing {apk}. Run ./gradlew :app:assembleDebug :samples:test-target-app:assembleDebug "
                ":samples:test-module-api82:assembleDebug :samples:test-module-api102:assembleDebug"
            )
        adb(serial, "install", "-r", "-g", str(apk), timeout=180)
    if not TARGET_APK.exists():
        raise FileNotFoundError(f"Missing {TARGET_APK}")

    # 2. Start MCP server
    health = start_mcp_server(serial, port)
    record("mcp_health", health.get("status") == "ok" and health.get("tools", 0) >= 29, json.dumps(health))

    # 3. LSPlant engine status & 6-test ART self-test suite
    status = mcp_call(port, "box_status")
    lsplant = status.get("lsplant", {})
    record(
        "lsplant_init",
        bool(lsplant.get("initialized")),
        f"syms={lsplant.get('resolved_symbols')} inline={lsplant.get('inline_hooks')} ms={lsplant.get('init_time_ms')}",
    )

    self_tests = mcp_call(port, "box_run_self_tests")
    record(
        "self_tests_6",
        bool(self_tests.get("all_passed")),
        f"{self_tests.get('passed')}/{self_tests.get('total')}",
    )

    # 4. Ensure Space 1 exists & configure distinct spoof profiles
    spaces = mcp_call(port, "box_list_spaces").get("spaces", [])
    if not any(s.get("id") == 1 for s in spaces):
        mcp_call(port, "box_create_space")

    mcp_call(port, "box_set_device_profile", {
        "space_id": 0, "manufacturer": "OnePlus", "model": "TestBox99", "android_id": "5473ddc9ece355c2",
    })
    mcp_call(port, "box_set_device_profile", {
        "space_id": 1, "preset": "samsung", "android_id": "e3894779523a831c",
    })

    # 5. Sideload test-target-app into Space 0 & Space 1 via app-scoped external storage
    remote_apk = f"/sdcard/Android/data/{BOX_PKG}/files/test-target-app.apk"
    adb(serial, "shell", "mkdir", "-p", f"/sdcard/Android/data/{BOX_PKG}/files")
    adb(serial, "push", str(TARGET_APK), remote_apk)
    for sid in (0, 1):
        res = mcp_call(port, "box_install_apk", {"path": remote_apk, "space_id": sid}, timeout=90)
        if not res.get("ok", True) and "error" in res:
            raise RuntimeError(f"box_install_apk space {sid} failed: {res}")
    adb(serial, "shell", "rm", "-f", remote_apk, check=False)

    # 6. Configure Xposed API 82 & API 102 modules for Space 0 ONLY + initial prefs
    mcp_call(port, "box_set_xposed_config", {"xposed_enabled": True, "builtin_trace": True})
    for mod in (MOD82_PKG, MOD102_PKG):
        mcp_call(port, "box_set_xposed_config", {
            "module_package": mod, "module_enabled": True,
            "space_id": 0, "scope_package": TARGET_PKG, "scope_enabled": True,
        })
        mcp_call(port, "box_set_xposed_config", {
            "module_package": mod, "module_enabled": True,
            "space_id": 1, "scope_package": TARGET_PKG, "scope_enabled": False,
        })

    mcp_call(port, "box_set_xposed_prefs", {
        "module_package": MOD82_PKG, "pref_name": "mod82_prefs",
        "values": {"banner": "EMU_LIVE_82", "counter": 777},
    })
    mcp_call(port, "box_set_xposed_prefs", {
        "module_package": MOD102_PKG, "pref_name": "mod102_prefs",
        "values": {"banner": "EMU_LIVE_102", "active": True},
    })

    # Push a test PNG into Space 0 virtual gallery only
    media_res = mcp_call(port, "box_push_media", {
        "space_id": 0, "base64": TINY_PNG_B64, "filename": "box_emu_sample.png", "mime_type": "image/png",
    })
    record("box_push_media", bool(media_res.get("ok", True) and media_res.get("media_uri")), str(media_res.get("media_uri")))

    # 7. Launch Space 0 target app and verify everything end-to-end
    mcp_call(port, "box_stop_app", {"package": TARGET_PKG, "space_id": 0})
    mcp_call(port, "box_launch_app", {"package": TARGET_PKG, "space_id": 0})
    time.sleep(5)

    tree0 = mcp_call(port, "app_get_ui_tree", {"package": TARGET_PKG, "space_id": 0})
    txt0 = tree_all_text(tree0)
    record("s0_identity_spoof", "OnePlus|TestBox99|5473ddc9ece355c2" in txt0, "OnePlus|TestBox99|5473ddc9ece355c2")
    record(
        "s0_xposed_initial",
        "HOOKED_API82:EMU_LIVE_82#777" in txt0 and "HOOKED_API102:EMU_LIVE_102" in txt0,
        "API 82 + API 102 hooks active",
    )

    # Live prefs hot-reload WITHOUT restarting Space 0 target app
    mcp_call(port, "box_set_xposed_prefs", {
        "module_package": MOD82_PKG, "pref_name": "mod82_prefs",
        "values": {"banner": "HOT_RELOADED_82", "counter": 999},
    })
    mcp_call(port, "box_set_xposed_prefs", {
        "module_package": MOD102_PKG, "pref_name": "mod102_prefs",
        "values": {"banner": "HOT_RELOADED_102", "active": True},
    })
    refresh_id = find_element_id(tree0, text="Refresh Hooks")
    if refresh_id:
        mcp_call(port, "app_tap", {"package": TARGET_PKG, "space_id": 0, "element_id": refresh_id})
        time.sleep(1.5)
    tree0 = mcp_call(port, "app_get_ui_tree", {"package": TARGET_PKG, "space_id": 0})
    txt0 = tree_all_text(tree0)
    record(
        "s0_xposed_hot_reload",
        "HOT_RELOADED_82#999" in txt0 and "HOT_RELOADED_102" in txt0,
        "Live XSharedPreferences + getRemotePreferences reload",
    )

    # Compose OutlinedTextField InputConnection UTF-8/emoji typing + Save Note
    edit_id = find_element_id(tree0, editable=True) or find_element_id(tree0, text="Compose Note")
    type_res = {}
    if edit_id:
        type_res = mcp_call(port, "app_type_text", {
            "package": TARGET_PKG, "space_id": 0, "element_id": edit_id,
            "text": "Hello Compose 🚀 42", "replace": True,
        })
        time.sleep(1)
        mcp_call(port, "app_press_key", {"package": TARGET_PKG, "space_id": 0, "key": "BACK"})
        time.sleep(1)
    tree0 = mcp_call(port, "app_get_ui_tree", {"package": TARGET_PKG, "space_id": 0})
    save_id = find_element_id(tree0, text="Save Note")
    if save_id:
        mcp_call(port, "app_tap", {"package": TARGET_PKG, "space_id": 0, "element_id": save_id})
        time.sleep(1)
    # Trigger Async + app_wait_for
    async_id = find_element_id(tree0, text="Trigger Async")
    wait_res = {}
    if async_id:
        mcp_call(port, "app_tap", {"package": TARGET_PKG, "space_id": 0, "element_id": async_id})
        wait_res = mcp_call(port, "app_wait_for", {
            "package": TARGET_PKG, "space_id": 0, "text": "ASYNC_READY_OK", "timeout_ms": 8000,
        })
    # Refresh Gallery
    gal_id = find_element_id(tree0, text="Refresh Gallery")
    if gal_id:
        mcp_call(port, "app_tap", {"package": TARGET_PKG, "space_id": 0, "element_id": gal_id})
        time.sleep(1.5)
    tree0 = mcp_call(port, "app_get_ui_tree", {"package": TARGET_PKG, "space_id": 0})
    txt0 = tree_all_text(tree0)
    record("s0_compose_input", "SAVED_NOTE:Hello Compose 🚀 42" in txt0, f"mode={type_res.get('mode')}")
    record("s0_app_wait_for", bool(wait_res.get("matched")), f"polls={wait_res.get('polls')} ms={wait_res.get('elapsed_ms')}")
    record("s0_virtual_gallery", "box_emu_sample.png" in txt0, "Visible in Space 0 MediaStore.Images")

    shot0 = mcp_call(port, "app_screenshot", {"package": TARGET_PKG, "space_id": 0, "quality": 75})
    img0 = next((c.get("data") for c in shot0.get("content", []) if c.get("type") == "image"), None)
    if img0:
        out_dir.mkdir(parents=True, exist_ok=True)
        (out_dir / f"{label}_s0.jpg").write_bytes(base64.b64decode(img0))
    record("s0_flag_secure_screenshot", bool(img0 and len(img0) > 4000), f"b64_len={len(img0 or '')}")

    # 8. Launch Space 1 target app and verify strict isolation
    mcp_call(port, "box_stop_app", {"package": TARGET_PKG, "space_id": 1})
    mcp_call(port, "box_launch_app", {"package": TARGET_PKG, "space_id": 1})
    time.sleep(5)
    tree1 = mcp_call(port, "app_get_ui_tree", {"package": TARGET_PKG, "space_id": 1})
    gal1 = find_element_id(tree1, text="Refresh Gallery")
    if gal1:
        mcp_call(port, "app_tap", {"package": TARGET_PKG, "space_id": 1, "element_id": gal1})
        time.sleep(1.5)
        tree1 = mcp_call(port, "app_get_ui_tree", {"package": TARGET_PKG, "space_id": 1})
    txt1 = tree_all_text(tree1)
    record(
        "s1_isolation",
        all(tok in txt1 for tok in ("Samsung|Galaxy S26+|e3894779523a831c", "UNHOOKED_82", "UNHOOKED_102", "SAVED_NOTE:(none)", "count=0")),
        "Distinct identity + unhooked + empty note + empty gallery",
    )
    shot1 = mcp_call(port, "app_screenshot", {"package": TARGET_PKG, "space_id": 1, "quality": 75})
    img1 = next((c.get("data") for c in shot1.get("content", []) if c.get("type") == "image"), None)
    if img1:
        (out_dir / f"{label}_s1.jpg").write_bytes(base64.b64decode(img1))

    all_ok = all(v["passed"] for v in checks.values())
    results["all_passed"] = all_ok
    print(f"==> Result for {label}: {'ALL PASSED' if all_ok else 'FAILURES DETECTED'} "
          f"({sum(1 for v in checks.values() if v['passed'])}/{len(checks)})")
    return results


def main() -> int:
    parser = argparse.ArgumentParser(description="AntiGem Box ARM64 Emulator / Device Regression Runner")
    parser.add_argument("--serial", action="append", default=[], help="ADB serial of an already-running device/emulator")
    parser.add_argument("--avd", action="append", default=[], help="ARM64 AVD name to boot headless, test, and shut down")
    parser.add_argument("--port", type=int, default=8790, help="Local forwarded TCP port for Box MCP server")
    parser.add_argument("--boot-timeout", type=int, default=360, help="Boot timeout in seconds for software ARM64 AVDs")
    parser.add_argument("--out-dir", type=Path, default=ROOT / "build/emulator-reports", help="Output directory for JSON + screenshots")
    args = parser.parse_args()

    if not args.serial and not args.avd:
        parser.error("Provide at least one --serial or --avd")

    summary = []
    for s in args.serial:
        summary.append(run_suite_on_serial(s, args.port, args.out_dir, s.replace(":", "_")))

    for avd_name in args.avd:
        proc = None
        serial = None
        try:
            proc, serial = boot_avd(avd_name, args.boot_timeout)
            summary.append(run_suite_on_serial(serial, args.port, args.out_dir, avd_name))
        except Exception as exc:
            print(f"  [ERROR] {avd_name}: {exc}")
            summary.append({"label": avd_name, "all_passed": False, "error": str(exc)})
        finally:
            if proc is not None and serial is not None:
                shutdown_avd(proc, serial)

    args.out_dir.mkdir(parents=True, exist_ok=True)
    report_path = args.out_dir / "matrix_report.json"
    report_path.write_text(json.dumps(summary, indent=2))
    print(f"\nSaved report to {report_path}")
    return 0 if all(item.get("all_passed") for item in summary) else 1


if __name__ == "__main__":
    sys.exit(main())
