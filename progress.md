# AntiGem Box (`ai.antigem.box`) — Progress & Full Testing Guide

Standalone Android **Virtual Space + LSPlant Virtual Xposed (API 82 & API 102) + Isolated PC & AntiGem Companion MCP Automation Bridge** built with Jetpack Compose Material 3.

> **Security & Isolation Design:** Intentionally standalone (separate package `ai.antigem.box`, separate Linux UID, **zero `sharedUserId`** with `ai.antigem` / `ai.antidev`) so cloned third-party apps and Xposed modules can never access AntiGem's host storage, Termux home, or Private Space vault. AntiGem communicates with AntiGem Box solely via a verified Companion Binder handshake that exchanges a session-scoped 256-bit ephemeral Bearer token over `127.0.0.1`, gated by a user-approved cloned-app allowlist.

---

## 1. Architecture Overview

```mermaid
flowchart TB
  PC["PC MCP Client\n(Antigravity / Claude / Cursor / curl)"] -->|"adb forward tcp:8790 tcp:8790"| HTTP["BoxMcpHttpServer (127.0.0.1:8790/mcp)\nStreamable HTTP + SSE (up to 64 MB)"]

  subgraph AntiGem["AntiGem Main App (ai.antigem / ai.antidev · Separate UID)"]
    Agents["5 AI Agents\n(Antigravity / Claude / Codex / OpenCode / DSH)"] -->|"POST /box (X-Device-Id)"| LocalBridge["AndroidLocalBridgeServer (/box)"]
    LocalBridge --> CompMgr["BoxCompanionManager\n• BoxFeature.isActive()\n• App Allowlist (ON by default)\n• Management Tools Gate (OFF by default)"]
    BoxUI["Settings → AntiGem Box\n(BoxSettingsScreen + Search Index)"] --> CompMgr
  end

  CompMgr -->|"1) Binder handshake (TX_PING / TX_ENSURE_MCP)\nVerifies caller UID + release signature"| CompSvc["BoxCompanionService\n(ai.antigem.box.action.COMPANION_BRIDGE)"]
  CompMgr -->|"2) POST http://127.0.0.1:<port>/mcp\nAuthorization: Bearer <256-bit ephemeral token>"| HTTP

  subgraph Host["AntiGem Box Host Process (ai.antigem.box · Separate UID)"]
    CompSvc --> HTTP
    HTTP --> Router["BoxMcpToolRouter (29 tools · v0.4.0-m4)"]
    UI["Jetpack Compose M3 UI (Spaces / Xposed / Engine / MCP)"] --> Repo["VirtualBoxRepository"]
    Router --> Backend["HostMcpBackend"] --> Repo
    Repo --> BCore["Bcore Services\n(BActivityManager, BPackageManager, BUserManager,\nDeviceSpoofManager, BlackBoxMediaStore)"]
    XBridge["BoxXposedBridgeProvider\n(Scope Store + Virtualized Prefs + Live Log Bus)"]
    AutoReg["BoxAutomationProvider\n(Live Cloned-App Binder Registry)"]
  end

  subgraph Guest["Cloned App Process (:p0 .. :p49)"]
    BClient["Bcore Client + libblackbox.so (IOUniformer + Dobby + AntiDetection)"]
    LSP["libantigem_lsplant.so (JingMatrix/LSPlant master + ShadowHook 2.0.1 + xDL)"]
    Dual["Dual Xposed Bridge (API 82 + libxposed API 102)"]
    Auto["InProcessAutomationAgent\n(View/Compose Tree + InputConnection + PixelCopy)"]
    Target["Cloned Target App (APK / Split .apks)"]

    BClient --> LSP --> Dual --> Target
    BClient --> Auto --> Target
  end

  XBridge <-->|"ContentProvider Binder IPC"| Dual
  AutoReg <-->|"Direct IBinder Transactions"| Auto
```

---

## 2. What Is Done

### Milestone 1 — Native LSPlant Engine + Dual Xposed Bridge + Compose Shell ✅
- [x] Standalone multi-module Gradle Kotlin DSL project (`AGP 9.5.1`, `Kotlin 2.3.20`, `Compose BOM 2026.11.01`, `compileSdk = 37.1`, `minSdk = 26`, `NDK 27.2.12479018`).
- [x] **`:xposed-lsplant`** (`libantigem_lsplant.so`, `arm64-v8a` & `armeabi-v7a`, 16 KB ELF page aligned):
  - Vendored **`JingMatrix/LSPlant`** master source (Android 8 through Android 16 `kSdkBaklava` & Android 17 `kSdkCinnamonBun` ART support — avoiding the Maven `6.4` Android 16 `SIGSEGV`).
  - Applied minimal Clang 18 C++23 compatibility patch in `hook_helper.hpp` so it compiles cleanly on NDK 27.2.
  - Wired **ByteDance ShadowHook `2.0.1`** (`SHADOWHOOK_MODE_UNIQUE` + `target -> stub` unhook map) + **xDL** (`xdl_sym` / `xdl_dsym` / `xdl_dsym_prefix`) + **`HiddenApiBypass 6.2`** + stealth trampoline naming (`androidx.core.internal.MethodProxy_`).
  - Exposes live native telemetry (`LSPlantDiagnostics`: Android/API version, ABI, HiddenAPI status, ShadowHook errno, resolved ART symbol count, inline hook count, init latency).
- [x] **`:xposed-bridge`**:
  - `UnifiedHookRegistry`: Single LSPlant native hook per `Method`/`Constructor` dispatching both Legacy API 82 and Modern API 102 hooks in unified priority order with live `unhook()`, `replaceHook()`, and `Invoker.Type.ORIGIN` / `Chain`.
  - **Legacy Xposed API 82**: `de.robv.android.xposed.*` (`XposedBridge`, `XposedHelpers`, `XC_MethodHook`, `XC_MethodReplacement`, `IXposedHookLoadPackage`, `IXposedHookZygoteInit`, `XSharedPreferences`).
  - **Modern `libxposed` API 102**: `BoxXposedInterface` implementing `io.github.libxposed:api:102.0.0` (`XposedModule`, `HookBuilder`, `Hooker` interceptor `Chain`, `Invoker`, `CtorInvoker`, `ExceptionMode`, remote prefs/files).
  - **Module Scanner, Scope Store & Isolated Loader**: Auto-detects both `assets/xposed_init` (API 82) and `META-INF/xposed/{module.prop,java_init.list,scope.list}` (API 100–102), persists per-module/per-space/per-app scopes (`xposed_scopes.json`), loads modules in an isolated `PathClassLoader`, and emits a clear diagnostic warning for legacy `libxposed` API 100 2-arg constructors.
- [x] **6-Test On-Device ART Self-Test Suite** (`BoxSelfTestSuite`): Direct LSPlant hook/backup, Legacy API 82 before/after/replace, Modern API 102 chain/`replaceHook`/`OriginInvoker`, Dual-API coexistence on the same method, constructor `<init>` + static method hooks, and Android framework `Settings.Secure.getString` `ANDROID_ID` spoofing.

### Milestone 2 — Vendored `Bcore` Virtual Container + Cross-Process Virtual Xposed ✅
- [x] Vendored **`Black00Z/Blacks-BlackBox`** (`:Bcore`, `:black-reflection`, `:compiler`, `libblackbox.so` for `arm64-v8a` & `armeabi-v7a` with 16 KB page alignment).
- [x] Modernized `Bcore` to AGP `9.5.1` + `compileSdk = 37` (fixed removed `Context.FINGERPRINT_SERVICE` stub).
- [x] **Privacy hardening:** Disabled upstream's outbound log uploader (`LogSender.java` neutered, default chat ID cleared).
- [x] **Cross-Process Virtual Xposed IPC (`BoxXposedBridgeProvider` + `VirtualXposedClient`)**:
  - Hooks `AppLifecycleCallback.beforeCreateApplication` inside `:p0..:p49`.
  - Applies per-space `DeviceSpoofManager`, boots **LSPlant** in the virtual process, attaches scoped **API 82 & API 102** modules *before* guest `Application.onCreate()`, reports live hook status badges back to the host UI, and streams hook logs live into `XposedLogBus`.
  - Built-in toggleable **`Activity.onResume` LSPlant Trace Hook** so live hooking inside any cloned app is verifiable with zero external Xposed modules installed.
- [x] **Live Spaces & Xposed Compose Tabs**: Multi-space creation/switching/deletion, searchable installed-app clone picker, `.apk`/`.apks` document picker import, Launch/Stop/Clear Data/Remove, per-space Manufacturer/Model/`ANDROID_ID` spoofer + Samsung S26+ preset + GMS/Hide Root/Disable `FLAG_SECURE` toggles, and per-space Xposed module scoping bound to real cloned apps.

### Milestone 3 — Standalone PC MCP Bridge + In-Process Isolated Automation Hook ✅
- [x] **`:mcp-bridge` In-Process Isolated Automation (`InProcessAutomationAgent` + `BoxAutomationProvider`)**:
  - Auto-registers a per-cloned-app `IBinder` channel (`linkToDeath` auto-cleanup) from `:p0..:p49` to the host process.
  - **Zero `AccessibilityService`, zero Root, zero Shizuku** — strictly confined to cloned apps inside AntiGem Box.
  - Supports classic Android `View` hierarchy, Jetpack Compose (`AndroidComposeView` `SemanticsOwner`), and in-process `AccessibilityNodeProvider` fallback (for R8-minified Compose apps) for UI tree extraction (`e1`, `e2`, ...), `PixelCopy` window screenshots (with `View.draw` fallback), synthetic `MotionEvent` tap/long-press/smooth scroll/swipe, `EditText` + Compose `InputConnection.commitText` + `KeyCharacterMap` text input, and `BACK`/`ENTER`/key dispatch.
- [x] **Embedded HTTP/SSE MCP Server (`BoxMcpHttpServer` + `BoxMcpService` + `BoxMcpToolRouter`)**:
  - Supports manual Foreground Service mode on `127.0.0.1:8790` (optional LAN `0.0.0.0` mode with auto-generated Bearer token) AND on-demand Companion Binder mode on `127.0.0.1` with an ephemeral 256-bit Bearer token.
  - Supports **Streamable HTTP (`POST /mcp`, up to 64 MB payloads)**, **Legacy SSE (`GET /sse` + `POST /messages`)**, and **`GET /health` / `GET /tools`**.
  - Exposes **29 MCP tools** (`0.4.0-m4`):
    - **Engine & Diagnostics (2):** `box_status`, `box_run_self_tests`
    - **Spaces & Apps (10):** `box_list_spaces`, `box_create_space`, `box_delete_space`, `box_list_host_apps`, `box_clone_app`, `box_install_apk`, `box_list_cloned_apps`, `box_launch_app`, `box_stop_app`, `box_uninstall_app`
    - **Device Identity & Virtual Gallery (3):** `box_set_device_profile`, `box_push_media`, `box_list_media`
    - **Virtual Xposed & Remote Prefs (5):** `box_list_xposed_modules`, `box_set_xposed_config`, `box_get_xposed_prefs`, `box_set_xposed_prefs`, `box_get_xposed_logs`
    - **In-Process Isolated UI Automation (9):** `app_list_active`, `app_inspect`, `app_get_ui_tree`, `app_screenshot`, `app_tap`, `app_type_text`, `app_scroll`, `app_press_key`, `app_wait_for`
- [x] **Live MCP Tab UI (`McpTab.kt`)**: AntiGem Companion Bridge toggle & live `READY`/`PAIRED`/`DISABLED` card, PC server Start/Stop, port & LAN/Bearer config, copyable `adb forward` / `curl` / PC MCP JSON snippets, live connected cloned-app channel list with 1-tap **In-Process UI Tree Inspector**, and real-time MCP tool call feed.

### Milestone 4 — On-Device Android 16 Hardening, Virtualized Prefs/Media & Deterministic Suite ✅ (Android 16 `CPH2487` Verified)
- [x] Passed full Milestone 1–4 suite (`TC-01`–`TC-35`) on OnePlus `CPH2487` (Android 16, API 36, `arm64-v8a`) and resolved all discovered platform bugs:
  - **Android 16 ART LSPlant `SIGSEGV`**: Switched ShadowHook to `SHADOWHOOK_MODE_UNIQUE`, called `IsJavaDebuggable` before `ClassLinker::Init`, patched `TrivialHandle` + `JniIdManager::EncodeMethodId`.
  - **Android 16 Cached App Freezer (`:black`)**: Added bound `DaemonService` keep-alive (`BIND_IMPORTANT`) + `pingBinder()` liveness check + retry on `RemoteException`, eliminating first-tap clone failures.
  - **Android 14–16 Runtime Permissions**: Rewrote UID/package in `IActivityManagerProxy` (`checkPermissionForDevice` / `checkPermissionWithToken`) and `IPackageManagerProxy` so cloned apps accurately detect granted `POST_NOTIFICATIONS` & `RECORD_AUDIO`.
  - **Android 14–16 System Service & Container Proxies**:
    - `IStorageManagerProxy`: Fixed `Environment.isExternalStorageManager()` empty-volume crash.
    - `BPackageManagerService`: Fixed split-APK directory parsing (unblocking Brave's 82 activities/93 services & Discord).
    - `IConnectivityManagerProxy`: Fixed `getNetworkInfoForUid` UID rewrite.
    - `IMediaRouterServiceProxy`: Rewrote caller package across all `IMediaRouterService` methods (fixing `MediaRouter2.getSystemRoutes` `SecurityException`).
    - `IWifiManagerProxy`: Rewrote caller package across all `IWifiManager` methods + unwrapped `InvocationTargetException` (fixing `WifiManager.getConnectionInfo` crash).
    - `ContentProviderStub`: Added automatic expected-calling-UID retry for inter-virtual-app `ContentProvider` `AttributionSource` validation on Android 12–16.
    - `SystemProviderStub`: Fixed `Settings.Secure.ANDROID_ID` per-space spoofing (`GET_secure` / `android_id`) while preserving Android 16 `Settings.NameValueCache` generation metadata (Space 0 `5473ddc9ece355c2` vs Space 1 `e3894779523a831c`).
    - `IO.cpp` & `IOCore.java`: Fixed prefix-boundary collision (`/data/user/0/ai.antigem` vs `/data/user/0/ai.antigem.box/...`) and added direct XML reading in `DeviceSpoofManager`.
    - `AutomationChannelRegistry` & `InProcessAutomationAgent`: Prevented headless child processes from hijacking UI channels and added `AccessibilityNodeProvider` fallback for R8-minified Compose apps.
- [x] **Virtualized Cross-Process `XSharedPreferences` + `libxposed` API 102 `getRemotePreferences()`**:
  - Backed by `BoxXposedBridgeProvider` (`filesDir/xposed_prefs/<modPkg>/<prefName>.json` with monotonic version tracking) + `RemoteBridgeSharedPreferences.kt` + `box_get_xposed_prefs` / `box_set_xposed_prefs` MCP tools — verified live hot-reload without restarting running cloned apps.
- [x] **Virtual MediaStore Gallery (`box_push_media` & `box_list_media`)**:
  - Supports device file `path` OR direct PC `base64` + `filename` uploads into per-space `BlackBoxMediaStore` (`DCIM/BlackBoxGallery/` & `Movies/BlackBoxGallery/`) — verified via guest `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` query with strict per-space isolation.
- [x] **Jetpack Compose `BasicTextField` / `OutlinedTextField` `InputConnection.commitText`**:
  - Upgraded `app_type_text` to auto-focus Compose inputs and commit full UTF-8 + emoji (`"Hello Compose 🚀 42"`) with `submit=true` IME action and `KeyCharacterMap` fallback.
- [x] **`app_wait_for(text/desc/res_id/gone/timeout_ms)`**:
  - Polling helper over `TX_GET_UI_TREE` returning `matched`, `elapsed_ms`, `polls`, and `matches`.
- [x] **3 Standalone Deterministic Sample Regression APKs**:
  - `:samples:test-target-app` (`ai.antigem.box.sample.target`), `:samples:test-module-api82` (`ai.antigem.box.sample.mod82`), `:samples:test-module-api102` (`ai.antigem.box.sample.mod102`).

### Milestone 5 — AntiGem Main App Standalone Companion Integration ✅ (Implemented & Compile-Verified)
- [x] **Standalone Isolation Preserved**: Zero `sharedUserId`, separate Linux UIDs between `ai.antigem` / `ai.antidev` and `ai.antigem.box`.
- [x] **`antigem_box` Companion Bridge (`:app:assembleDebug` ✅)**:
  - Added `BoxCompanionProtocol.kt`, `BoxCompanionPrefs.kt`, and exported `BoxCompanionService.kt` (`ai.antigem.box.action.COMPANION_BRIDGE`) in `:mcp-bridge` and `AndroidManifest.xml`.
  - Validates kernel `Binder.getCallingUid()` against `ai.antigem` / `ai.antidev` (+ signing certificate match on non-debug builds) and respects the user opt-in switch (`BoxCompanionPrefs`).
  - Returns live status & cloned app catalog (`TX_PING`), auto-starts `BoxMcpHttpServer` on `127.0.0.1` with a fresh 256-bit ephemeral Bearer token + automatic port fallback (`TX_ENSURE_MCP`), and tears down companion-only server sessions on disconnect (`TX_DISCONNECT`).
  - Added **"AntiGem Companion Bridge"** status/kill-switch card in `McpTab.kt` (`READY` / `PAIRED` / `DISABLED`) wired via `BoxViewModel.kt` and `AntiGemBoxApp.kt`.
- [x] **`../antiGem` Main App Integration (`:app:compileDebugKotlin`, `generateStrings`, `generateSettingsIndex` ✅, zero warnings)**:
  - `ai.antigem.data.box.BoxFeature`: Off-by-default switch (`Settings → AntiGem Box`), `ai.antigem.box` install/version detection, GitHub Releases link (`https://github.com/antigem/antigem-box/releases`), and empty-tools `offMcpAnswer()` when off/uninstalled.
  - `ai.antigem.data.box.BoxCompanionManager`: Binds `BoxCompanionService` on demand, caches `(port, token)` with transparent `401`/disconnect re-handshake, annotates `initialize.instructions` with active policy, and enforces:
    - **Require app approval** (ON by default): checks target `package` on all app-targeting tools — including resolving active foreground package via `app_list_active` when `package` is omitted so the allowlist cannot be bypassed.
    - **Allow container & Xposed management** (OFF by default): gates space creation/deletion, cloning/APK install/uninstall, device spoofing, Xposed config/prefs, and `box_push_media`.
    - **Allow agents to auto-start Box** (ON by default).
  - `AndroidLocalBridgeServer.kt`: Added `BOX_MCP_NAME = "box_mcp"` and `POST /box` route protected by AntiGem's `X-Device-Id` local server key (matching `/network`).
  - `BoxSettingsScreen.kt` + `SettingsDialog.kt` (`SettingsSection.VIRTUAL_BOX`) + `SettingsSearchScreen.kt` + `MainActivity.kt` + `app/src/main/assets/i18n/en.json`: Complete Settings page with live companion status, **Open / Get AntiGem Box**, **Test Connection**, policy toggles, live **Approved Cloned Apps** checklist, and full Settings Search indexing.
  - **All 5 Agent MCP Presets** (`box_mcp` → `/box`, gated by `BoxFeature.active`): Antigravity (`SettingsDialog.kt`), Claude Code (`ClaudeSettingsScreen.kt`), Codex (`CodexMcpPage.kt`), OpenCode (`OpenCodeMcpPage.kt`), and DeepSeek Harness (`DshMcpPage.kt`).
- [x] **Repository Hygiene (`.gitignore` & Clean Vendoring)**: Added comprehensive `.gitignore` excluding all Gradle/Kotlin/CMake/NDK build outputs (`build/`, `**/build/`, `.cxx/`, `**/.cxx/`, `.gradle/`, `.kotlin/`), local machine/IDE files, keystores/secrets, and built APKs/logs; stripped nested `.git` metadata & non-build docs/benchmarks from `xposed-lsplant/third_party/lsplant/` (shrinking vendored LSPlant from 27 MB → 1.9 MB and total trackable repo size to **7.4 MB**) with upstream commit hashes preserved in `VENDOR_INFO.md`.

---

## 3. What Is Left

- [ ] **Live On-Device Companion Integration Pass (`TC-36`–`TC-40`)**: Install both updated debug APKs (`ai.antigem.box` + `ai.antidev`) on device and verify the live Binder handshake, allowlist denials/approvals, and agent `box_mcp` tool execution end-to-end.
- [ ] **Multi-Version ARM64 Emulator / Device Regression Pass (Android 8, 10, 12, 15, 17)**: Run the automated ARM64 matrix plan in Section 6 (Android 16 OnePlus `CPH2487` is verified).
- [ ] **Release Distribution**: Publish signed release APKs to `https://github.com/antigem/antigem-box/releases` (matching `BoxFeature.RELEASES_URL` in `antiGem`).

---

## 4. How to Test — Complete Test Case Playbook

### Prerequisites (Run on PC)
1. Install the debug APK on your connected phone:
   ```bash
   adb -s 192.168.1.64:6666 install -r /home/cat/agy_cli_hub/antigem_box/app/build/outputs/apk/debug/app-debug.apk
   ```
2. Launch **AntiGem Box** on the phone. (Optional: grant **All Files Access** in Android Settings → App Info if testing apps that read shared storage.)

---

### Group A — LSPlant Native ART Engine & Dual Xposed Self-Test (Engine Tab)

| ID | Test Case | Steps | Expected Result | Status |
|---|---|---|---|---|
| **TC-01** | LSPlant Init on Android 16 | Open **Engine** tab right after launch. | Status pill shows **`ACTIVE`**, `HiddenAPI = Bypassed`, `ShadowHook = OK (0)`, `ART Syms > 0`, `Inline Hooks > 0`, no crash/`SIGSEGV`. | [x] PASS (`ACTIVE`, `23 syms`, `8 inline`, `22ms`) |
| **TC-02** | Test #1: Direct LSPlant Hook & Backup | Tap **Run 6 Tests** on **Engine** tab. Check card `#1`. | **PASS** — `Hooked -> "hello:LSPlant(world):7#hooked", unhooked cleanly`. | [x] PASS (`7ms`) |
| **TC-03** | Test #2: Legacy Xposed API 82 | Check card `#2`. | **PASS** — `Before/After -> "hello:api82_box:42!", Replacement -> "REPLACED_82"`. | [x] PASS (`9ms`) |
| **TC-04** | Test #3: Modern `libxposed` API 102 | Check card `#3`. | **PASS** — `Chain`, `replaceHook`, and `Invoker.Type.ORIGIN` all pass and unhook cleanly. | [x] PASS (`10ms`) |
| **TC-05** | Test #4: Dual-API Coexistence (82 + 102) | Check card `#4`. | **PASS** — `api82(api102[orig(start->api82->api102)])` proves API 82 & API 102 run nested in priority order on the exact same method. | [x] PASS (`4ms`) |
| **TC-06** | Test #5: Constructor `<init>` & Static Hooks | Check card `#5`. | **PASS** — `<init>` modifies constructor args (`tag=ctor_ok, num=15`), static `multiply(6,7)` returns `43`, both restore after unhook. | [x] PASS (`3ms`) |
| **TC-07** | Test #6: Android Framework `ANDROID_ID` Hook | Check card `#6`. | **PASS** — `Settings.Secure.getString` returns spoofed `antigem_virtual_deadbeef01` and restores real `ANDROID_ID` after unhook. | [x] PASS (`3ms`) |

---

### Group B — Multi-Space Virtual Container & App Cloning (Spaces Tab)

| ID | Test Case | Steps | Expected Result | Status |
|---|---|---|---|---|
| **TC-08** | Default Space Initialization | Open **Spaces** tab. | `Space 0 (Primary)` chip is selected and loads without error. | [x] PASS |
| **TC-09** | Clone Installed Host App | Tap **Clone App**, search for a lightweight app (e.g. Calculator, Notes, Firefox, or a dev test app), tap it. | Progress banner completes; cloned app appears in Space 0 with icon, name, package, and **Launch** button. | [x] PASS (1st tap, `:black` keep-alive) |
| **TC-10** | Launch Cloned App | Tap **Launch** on the cloned app in Space 0. | App opens and runs normally inside `:p0` virtual process without affecting the host copy. | [x] PASS (`ai.antigem`, Brave, Telegram, Authenticator) |
| **TC-11** | Multi-Space Data Isolation | Tap **New Space** (`Space 1`), clone the **same** app into Space 1, save different state/login/settings inside Space 0 vs Space 1. | Both copies maintain 100% separate data, preferences, and storage. | [x] PASS (`ai.antigem` S0 Step 2 vs S1 Welcome) |
| **TC-12** | Stop / Clear Data / Remove | Tap **Stop**, then **Clear Data**, then **Remove** on a cloned app in Space 1. | Process stops, app resets to first-run state after Clear Data, and disappears after Remove; Space 0 copy is untouched. | [x] PASS |
| **TC-13** | Import `.apk` / Split `.apks` Bundle | Tap **Import .apk/.apks** and pick a standalone `.apk` or split `.apks` file from Downloads. | Installs into the active space and launches cleanly. | [x] PASS (`test_hellocompose.apk` in Space 1) |

---

### Group C — Device Identity Spoofing & Container Options (Spaces Tab)

| ID | Test Case | Steps | Expected Result | Status |
|---|---|---|---|---|
| **TC-14** | Per-Space Custom Spoof Profile | Expand **Space 0 Identity & Options**, set Manufacturer `OnePlus`, Model `TestBox99`, tap dice icon for random `ANDROID_ID`, tap **Save Profile**. | Profile persists; launching a cloned Device Info / ID checker app in Space 0 reports the spoofed Manufacturer, Model, and `ANDROID_ID`. | [x] PASS (`OnePlus TestBox99 · 5473ddc9ece355c2`) |
| **TC-15** | Distinct Identity Across Spaces | Apply **S26+ Preset** in Space 1 and keep Space 0 on custom/default profile. | Same cloned Device Info app shows completely different `Build.MODEL` and `ANDROID_ID` between Space 0 and Space 1. | [x] PASS (S0 `OnePlus TestBox99` vs S1 `Samsung Galaxy S26+`) |
| **TC-16** | `FLAG_SECURE` & Hide Root Toggles | Toggle **Disable FLAG_SECURE** ON, open a normally protected screen in a cloned app, and take screenshot (or call `app_screenshot` via MCP). | Screenshot captures content instead of black frame. | [x] PASS (Authenticator & Box Test Target `FLAG_SECURE` stripped) |

---

### Group D — Cross-Process Virtual Xposed Inside Cloned Apps (Xposed + Engine Tabs)

| ID | Test Case | Steps | Expected Result | Status |
|---|---|---|---|---|
| **TC-17** | Built-In LSPlant Activity Trace Hook | On **Xposed** tab, ensure **Enable Xposed in Cloned Apps** and **Built-in LSPlant Activity Trace Hook** are ON. Launch any cloned app in Space 0, navigate 1–2 screens, return to AntiGem Box. | 1) Cloned app card in **Spaces** shows green `LSPlant active · ActivityTrace ON` banner.<br>2) **Engine → Live Logs** shows `[S0:<pkg>] Activity.onResume intercepted in Space 0: ...`. | [x] PASS |
| **TC-18** | Module Discovery (API 82 & API 102) | Install any Legacy Xposed (API 82) and/or Modern `libxposed` (API 100–102) module APK on phone, tap **Rescan** on **Xposed** tab. | Both modules appear with accurate **`Xposed API 82`** / **`libxposed API 100+`** / **`Hybrid`** badges, minAPI, and description. | [x] PASS (AdClose, BypassRootCheckPro, GPS Setter, `mod82`, `mod102`) |
| **TC-19** | Per-Space Module Scoping Isolation | Enable a module, select **Space 0**, check ONLY a cloned target app in Space 0 (leave Space 1 unchecked). Stop & relaunch the app in both Space 0 and Space 1. | Hook activates inside **Space 0** (visible in logs + app behavior) and does **NOT** load or fire in **Space 1**. | [x] PASS (`AdClose`, `mod82`, `mod102` active in S0, unhooked in S1) |

---

### Group E — Standalone PC MCP Bridge & In-Process Automation (MCP Tab + PC)

#### Setup on Phone + PC
1. Open **MCP** tab in AntiGem Box → tap **Start MCP Server** (verify status badge shows **`RUNNING :8790`** and foreground notification appears).
2. On PC, run port forwarding:
   ```bash
   adb -s 192.168.1.64:6666 forward tcp:8790 tcp:8790
   ```

| ID | Test Case | PC Command / Action | Expected Result | Status |
|---|---|---|---|---|
| **TC-20** | Health & Tool Discovery | `curl -s http://127.0.0.1:8790/health` | Returns `{"status":"ok","server":"antigem-box-mcp","version":"0.4.0-m4","tools":29,...}`. | [x] PASS (`0.4.0-m4`, `29 tools`) |
| **TC-21** | MCP JSON-RPC `initialize` & `tools/list` | Run JSON-RPC `initialize` and `tools/list` against `POST http://127.0.0.1:8790/mcp` (snippet below). | Returns `protocolVersion: "2025-03-26"`, `Mcp-Session-Id` header, and all 29 tool definitions. | [x] PASS (`29 tools`) |
| **TC-22** | Remote Engine Status & Self-Test | Call `box_status` and `box_run_self_tests` via MCP. | Returns `all_passed: true` (`6/6`), and call appears in **MCP tab → Live MCP Tool Calls**. | [x] PASS (`6/6`, live feed verified) |
| **TC-23** | Remote Space & Clone Control | Call `box_list_spaces`, `box_list_host_apps`, `box_clone_app`, `box_launch_app` from PC. | Cloned app launches on phone; `app_list_active` shows the connected `(space_id, package, pid, top_activity)` channel! | [x] PASS |
| **TC-24** | Isolated In-Process UI Tree (No Accessibility!) | With AccessibilityService **OFF**, call `app_get_ui_tree` (or tap **UI Tree** on the MCP tab). | Returns structured JSON with `e1, e2...`, text/desc/res_id, clickable/editable flags, and pixel bounds — works on both Classic Views and Jetpack Compose apps! | [x] PASS (Views: Brave 28 / Auth 19 / Telegram 21 / Discord 12; Compose: HelloCompose 4 / R8 `ai.antigem` 27 / Target App) |
| **TC-25** | Isolated In-Process Screenshot (`PixelCopy`) | Call `app_screenshot` from PC MCP client. | Returns valid base64 `image/jpeg` of ONLY the cloned app window (never the rest of the phone). | [x] PASS (`720x1610` JPEG verified on 7 apps) |
| **TC-26** | In-Process Tap, Type, Scroll, Back | Call `app_tap(element_id="e...")`, `app_type_text(text="hello", submit=true)`, `app_scroll(direction="down")`, `app_press_key(key="BACK")`. | Cloned app visibly responds to every input; Xposed/MCP logs show execution latency. | [x] PASS (HelloCompose, Telegram, Brave, Compose Target App) |

#### Copy-Paste `curl` Smoke Test Script (Run on PC after `adb forward`)
```bash
# 1. Health check
curl -s http://127.0.0.1:8790/health

# 2. MCP initialize
curl -s -X POST http://127.0.0.1:8790/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"smoke","version":"1.0"}}}'

# 3. Run 6-test LSPlant + Dual-Xposed suite remotely
curl -s -X POST http://127.0.0.1:8790/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"box_run_self_tests","arguments":{}}}'

# 4. List spaces & active cloned-app automation channels
curl -s -X POST http://127.0.0.1:8790/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"app_list_active","arguments":{}}}'

# 5. Dump live in-process UI tree of active cloned app (zero AccessibilityService!)
curl -s -X POST http://127.0.0.1:8790/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"app_get_ui_tree","arguments":{}}}'

# 6. Fetch live cross-process Xposed logs
curl -s -X POST http://127.0.0.1:8790/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"box_get_xposed_logs","arguments":{"limit":30}}}'
```

#### PC MCP Client Config (Antigravity / Claude / Cursor / VS Code)
```json
{
  "mcpServers": {
    "antigem-box": {
      "url": "http://127.0.0.1:8790/mcp"
    }
  }
}
```

---

### Group F — Real-World App Compatibility Matrix (Milestone 4 Stress Tests)

| ID | Target App | Clones & Launches? | Login / Storage Works? | LSPlant Trace Hooks? | In-Process UI Tree + Screenshot? | Notes (Android 16) |
|---|---|---|---|---|---|---|
| **TC-27** | Simple Utility / Compose App (`HelloCompose`, `ai.antigem`, Authenticator) | [x] | [x] | [x] | [x] | Full Compose + R8 Compose + Views + runtime permissions verified on Android 16 |
| **TC-28** | Browser (`com.brave.browser`, Split APKs) | [x] | [x] | [x] | [x] | Split APKs parsed (82 activities, 93 services); onboarding & NTP launch cleanly; Chromium `isolatedProcess` web renderer exits cleanly under non-root proxy processes (standard non-root container limit) |
| **TC-29** | Telegram (`org.telegram.messenger`) | [x] | [x] | [x] | [x] | Launches natively, MCP `tap` / `type_text` (`+98 000 012 34`) / `BACK` / `PixelCopy` verified |
| **TC-30** | Heavy Split-APK Apps (`com.discord` + `app.rvx.android.youtube`) | [x] | [x] | [x] | [x] | **`com.discord` PASS**: Split APKs + React Native + `.so`, 12 UI nodes + 56 KB `PixelCopy` welcome screen. **`app.rvx.android.youtube`**: Boots cleanly through `MainActivity.onResume` with LSPlant + microG after `IMediaRouterService`/`IWifiManager`/`ContentProvider` fixes, then exits on ReVanced's external GmsCore check. |

---

### Group G — Milestone 4 End-to-End Deterministic Suite (`:samples:test-target-app` + `mod82` + `mod102`)

| ID | Test Case | Steps | Expected Result | Status |
|---|---|---|---|---|
| **TC-31** | Per-Space Spoofed `Build` + `Settings.Secure.ANDROID_ID` | Sideload `test-target-app.apk` into Space 0 (`OnePlus TestBox99`) & Space 1 (`Samsung Galaxy S26+`) via `box_install_apk`. | Space 0 sees `OnePlus\|TestBox99\|5473ddc9ece355c2`; Space 1 sees `Samsung\|Galaxy S26+\|e3894779523a831c` (host real ID never leaked). | [x] PASS |
| **TC-32** | Dual Standalone Xposed Modules (API 82 + API 102) + Live Prefs Hot-Reload | Scope `mod82` & `mod102` to Space 0 ONLY; update prefs via `box_set_xposed_prefs` while app is running; tap **Refresh Hooks**. | Space 0 hot-reloads `HOOKED_API82:HOT_RELOADED_82#999` & `HOOKED_API102:HOT_RELOADED_102` with zero restart; Space 1 stays `UNHOOKED_82` / `UNHOOKED_102`. | [x] PASS |
| **TC-33** | Compose `OutlinedTextField` `InputConnection` UTF-8/Emoji Input | Call `app_type_text(element_id=..., text="Hello Compose 🚀 42")` on Compose field and tap **Save Note**. | Uses `mode: "InputConnection"`, renders & persists `SAVED_NOTE:Hello Compose 🚀 42` in Space 0 (`(none)` in Space 1). | [x] PASS |
| **TC-34** | `app_wait_for` Async UI Polling | Tap **Trigger Async** (1.2s delay), call `app_wait_for(text="ASYNC_READY_OK", timeout_ms=5000)`. | Polls automatically (`7 polls`, `1353ms`) and returns `matched: true` with node bounds (`ASYNC_STATE:ASYNC_READY_OK`). | [x] PASS |
| **TC-35** | Virtual MediaStore Gallery (`box_push_media` & `box_list_media`) | Push base64 PNG `box_m4_sample.png` into Space 0 via `box_push_media`; tap **Refresh Gallery** in Space 0 & Space 1. | Space 0 `MediaStore.Images` sees `GALLERY:count=1\|latest=box_m4_sample.png`; Space 1 sees `GALLERY:count=0\|latest=none`. | [x] PASS |

---

### Group H — AntiGem Main App Standalone Companion Integration (Milestone 5)

| ID | Test Case | Steps | Expected Result | Status |
|---|---|---|---|---|
| **TC-36** | Off by Default & Companion Detection | Open AntiGem → **Settings → AntiGem Box**. Check switch state and companion card before & after installing `ai.antigem.box`. | Switch is OFF by default; `box_mcp` does not appear in agent presets until ON + installed; shows **Get AntiGem Box** (GitHub Releases) when missing and **Open AntiGem Box** + version when installed. | [ ] Pending live device install |
| **TC-37** | Verified Binder Handshake & Ephemeral Token | Turn on **AntiGem Box** in AntiGem Settings, tap **Test Connection** (without manually starting Box's PC server). | Pairs over `BoxCompanionService`, displays live version / LSPlant / spaces / 29 tools / cloned app list; Box's **MCP** tab shows **`PAIRED`** with `ai.antidev` (or `ai.antigem`). | [ ] Pending live device install |
| **TC-38** | Cloned-App Allowlist Enforcement (Default ON) | Add `box_mcp` preset in an agent; ask it to launch or read an unchecked app, then check that app in **Settings → AntiGem Box → Approved Cloned Apps** and retry. | Unapproved app (and omitted `package` targeting an unapproved foreground app) returns JSON-RPC `-32001` denial; approved app launches and automates cleanly. | [ ] Pending live device install |
| **TC-39** | Container & Xposed Management Gate (Default OFF) | With **Allow container & Xposed management** OFF, call `box_clone_app` / `box_set_xposed_prefs` / `box_push_media`; toggle ON and retry. | Blocked with clear settings prompt when OFF; succeeds once enabled by user. | [ ] Pending live device install |
| **TC-40** | All 5 Agent Presets & Kill-Switch Disconnect | Verify `AntiGem Box` (`box_mcp` → `/box`) preset appears in Antigravity, Claude Code, Codex, OpenCode, and DeepSeek Harness; disable **Allow AntiGem App Connection** in Box's MCP tab. | Preset appears in all 5 agents when active; toggling Box's kill switch immediately stops the companion server and blocks further `/box` calls. | [ ] Pending live device install |

---

## 5. Build Artifacts, Compile Checks & Native Library Checklist

- Debug APK paths (`antigem_box`):
  - Main companion app: `app/build/outputs/apk/debug/app-debug.apk` (`v0.4.0-m4`)
  - Deterministic sample target: `samples/test-target-app/build/outputs/apk/debug/test-target-app-debug.apk`
  - Sample Xposed API 82 module: `samples/test-module-api82/build/outputs/apk/debug/test-module-api82-debug.apk`
  - Sample `libxposed` API 102 module: `samples/test-module-api102/build/outputs/apk/debug/test-module-api102-debug.apk`
- Packaged native binaries (`arm64-v8a` & `armeabi-v7a`, 16 KB page aligned):
  - `libantigem_lsplant.so` — JingMatrix/LSPlant master + xDL prefix resolver
  - `libblackbox.so` — Blacks-BlackBox `Bcore` (`IOUniformer` + `Dobby` + `VirtualSpoof`)
  - `libshadowhook.so` — ByteDance ShadowHook `2.0.1`
  - `libc++_shared.so` — NDK 27.2 C++ STL
- Compile check commands (debug only, never release/install):
  ```bash
  # AntiGem Box + sample regression APKs
  ./gradlew :app:assembleDebug :samples:test-target-app:assembleDebug :samples:test-module-api82:assembleDebug :samples:test-module-api102:assembleDebug --console=plain

  # Main AntiGem app companion integration check
  cd ../antiGem && ./gradlew :app:compileDebugKotlin --console=plain
  ```

---

## 6. Future Plan — Multi-Version ARM64 Emulator Testing Matrix (Android 8 / 10 / 12 / 15 / 17)

Because `antigem_box` ships ARM-only native libraries (`libantigem_lsplant.so`, `libshadowhook.so`, `libblackbox.so` for `arm64-v8a` & `armeabi-v7a`) that inline-hook `libart.so` / `libc.so` directly in-process, **ARM64 (`arm64-v8a`) AVDs** must be used on `x86_64` hosts to validate the exact same binaries that ship to real Android phones (Android's `libndk_translation` on `x86_64` emulators cannot inline-hook `x86_64` `libart.so`).

> **Performance & Disk Notes:**
> - On an `x86_64` PC, `arm64-v8a` AVDs run via QEMU software emulation (~2–4 min boot per AVD); run headless with `-no-window -no-audio -no-boot-anim -gpu swiftshader_indirect`.
> - Each system image uses ~1–1.5 GB of disk (~6–7 GB total for all 5 target images below).
> - If ultra-fast KVM testing on `x86_64` AVDs is ever desired later, `x86_64` native support can be added by compiling `Dobby` for `x86_64` (using Dobby in place of ShadowHook on `x86_64` while keeping ShadowHook on ARM phones).

### 6.1 Target Android Version Matrix

| Android Version (API) | Why This Version Matters | System Image ID (`sdkmanager`) | AVD Name | LSPlant 6/6 | Multi-Space + Spoof (`ANDROID_ID`) | Dual Xposed + Hot-Reload | Compose + `app_wait_for` + Gallery | Status |
|---|---|---|---|---|---|---|---|---|
| **Android 8.0 (API 26)** | `minSdk` floor & Oreo ART | `system-images;android-26;google_apis;arm64-v8a` | `box_api26_arm64` | [ ] | [ ] | [ ] | [ ] | Pending |
| **Android 10 (API 29)** | Scoped storage & pre-`AttributionSource` Binder | `system-images;android-29;google_apis;arm64-v8a` | `box_api29_arm64` | [ ] | [ ] | [ ] | [ ] | Pending |
| **Android 12 (API 31)** | `AttributionSource` enforcement introduced | `system-images;android-31;google_apis;arm64-v8a` | `box_api31_arm64` | [ ] | [ ] | [ ] | [ ] | Pending |
| **Android 15 (API 35)** | 16 KB page size + Android 14–15 freezer & permissions | `system-images;android-35;google_apis;arm64-v8a` | `box_api35_arm64` | [ ] | [ ] | [ ] | [ ] | Pending |
| **Android 16 (API 36)** | Current flagship baseline (OnePlus `CPH2487`) | Real ARM64 device (`192.168.1.64:6666`) | — | [x] | [x] | [x] | [x] | **PASS ✅** |
| **Android 17 (API 37.0)** | Next-gen `kSdkCinnamonBun` ART & latest Binder APIs | `system-images;android-37.0;google_apis;arm64-v8a` | `box_api37_arm64` | [ ] | [ ] | [ ] | [ ] | Pending |

### 6.2 Step 1 — Download the ARM64 System Images (One-Time)
```bash
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
"$SDK/cmdline-tools/latest/bin/sdkmanager" \
  "system-images;android-26;google_apis;arm64-v8a" \
  "system-images;android-29;google_apis;arm64-v8a" \
  "system-images;android-31;google_apis;arm64-v8a" \
  "system-images;android-35;google_apis;arm64-v8a" \
  "system-images;android-37.0;google_apis;arm64-v8a"
```

### 6.3 Step 2 — Create the 5 Headless ARM64 AVDs (One-Time)
```bash
AVD="$SDK/cmdline-tools/latest/bin/avdmanager"
echo "no" | "$AVD" create avd -n box_api26_arm64 -k "system-images;android-26;google_apis;arm64-v8a" -d pixel_6 --force
echo "no" | "$AVD" create avd -n box_api29_arm64 -k "system-images;android-29;google_apis;arm64-v8a" -d pixel_6 --force
echo "no" | "$AVD" create avd -n box_api31_arm64 -k "system-images;android-31;google_apis;arm64-v8a" -d pixel_6 --force
echo "no" | "$AVD" create avd -n box_api35_arm64 -k "system-images;android-35;google_apis;arm64-v8a" -d pixel_6 --force
echo "no" | "$AVD" create avd -n box_api37_arm64 -k "system-images;android-37.0;google_apis;arm64-v8a" -d pixel_6 --force
```

### 6.4 Step 3 — Build Debug APKs & Run the Automated Matrix Runner
Use the included zero-dependency runner [`scripts/run_emulator_matrix.py`](scripts/run_emulator_matrix.py) to boot each ARM64 AVD headless, install `app-debug.apk` + `mod82` + `mod102`, sideload `test-target-app` into Space 0 & Space 1, run the full MCP regression suite (`lsplant_init`, `self_tests_6`, `s0_identity_spoof`, `s0_xposed_initial`, `s0_xposed_hot_reload`, `s0_compose_input`, `s0_app_wait_for`, `s0_virtual_gallery`, `s0_flag_secure_screenshot`, `s1_isolation`), save JSON + `PixelCopy` screenshots under `build/emulator-reports/`, and shut down each AVD cleanly:

```bash
# 1. Build main APK + 3 deterministic sample APKs
./gradlew :app:assembleDebug :samples:test-target-app:assembleDebug :samples:test-module-api82:assembleDebug :samples:test-module-api102:assembleDebug --console=plain

# 2. Run against a single AVD (e.g. Android 17 first):
python3 scripts/run_emulator_matrix.py --avd box_api37_arm64

# 3. Or run the full 5-version ARM64 matrix sequentially:
python3 scripts/run_emulator_matrix.py \
  --avd box_api26_arm64 \
  --avd box_api29_arm64 \
  --avd box_api31_arm64 \
  --avd box_api35_arm64 \
  --avd box_api37_arm64

# (Also works against any real connected ADB phone:)
python3 scripts/run_emulator_matrix.py --serial 192.168.1.64:6666
```

### 6.5 What to Inspect If Any Version Fails
- **Android 8 / 10 (`API 26` / `29`)**: Check `adb logcat -d | grep -E "LSPlant|ShadowHook|Bcore|AndroidRuntime"` for pre-Android-12 `AttributionSource` reflection guards or legacy `ActivityManager` Binder signatures.
- **Android 12 / 15 (`API 31` / `35`)**: Check `ContentProviderStub` (`AttributionSource`), `IMediaRouterServiceProxy`, and `IActivityManagerProxy` permission checks.
- **Android 17 (`API 37.0`)**: Check `LSPlant` `kSdkCinnamonBun` symbol resolution count (`box_status`), ART `ClassLinker`/`JniIdManager` hooks, and any newly added `IActivityManager` / `IPackageManager` / `ISettings` Binder methods in `Bcore`.
