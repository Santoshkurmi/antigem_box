# Vendored LSPlant & xDL Source Info

This directory contains vendored native sources compiled directly by
`xposed-lsplant/src/main/cpp/CMakeLists.txt` into `libantigem_lsplant.so`.

## Upstream Base Commits
- **JingMatrix/LSPlant**: `2d22a122fbd061b57501c678908d57f2616b5e0d` (LGPL-3.0, see `LICENSE`)
- **dex_builder**: `0c27690d88e217d1d2f0f53658cc140b43520b18`
- **parallel_hashmap**: `0cd57d29a959256ed66b2afdd1009928fc625d09` (`v2.0.0-5-g0cd57d2`)
- **hexhacking/xDL**: `1e0b6254165a2ddcbd32f77a371700c69155acf8` (`v2.4.0-1-g1e0b625`, MIT, see `test/src/main/jni/external/xDL/LICENSE`)

## Local Patches Included
Patched for **Android 16 (API 36) ART stability** and **NDK 27.2 Clang 18 C++23** compatibility:
- `lsplant/src/main/jni/art/mirror/class.cxx`
- `lsplant/src/main/jni/art/runtime/class_linker.cxx`
- `lsplant/src/main/jni/art/runtime/jit/jit.cxx`
- `lsplant/src/main/jni/art/runtime/jni/jni_id_manager.cxx`
- `lsplant/src/main/jni/include/utils/hook_helper.hpp`
- `lsplant/src/main/jni/lsplant.cc`

## Trimmed Non-Build Directories
Nested `.git` metadata, `.github/`, `docs/`, `parallel_hashmap/{benchmark,examples,html,tests}/`,
and `xDL/xdl_sample/` were removed so this repo can be committed and built cleanly without Git submodules.
