# REA documentation set - index

All documents for the libZAGl.so / maincodm GLOBAL analysis and the reusable
reverse-engineering method. Cleaned set - only canonical documents remain.

## Environment

| File | Contents |
|---|---|
| `GHIDRA_SETUP.md` | Installing and running Ghidra on this aarch64 Android + PRoot device: JDK version matrix (21 crashes, 17/11 work), `launch.sh` patch, building the arm64 decompiler from source, fonts, headless usage, troubleshooting, post-update re-verification |

## Reversing method

| File | Contents |
|---|---|
| `CHEAT_LIB_TRAINING.md` | Full training: phases from triage to feature mapping, offset-table discovery, hook/bypass detection, auth analysis, naming offsets for Unity/IL2CPP/UE/Cocos/native, protection adaptation matrix, tool recipes, checklist, post-update re-verification. Includes the worked libZAGl walkthrough. |
| `EXPERIENCE_GUIDE_2_SO.md` | Field notes from reversing both libZAGl.so and libRoxy.so: toolchain, workflow, **17 pitfalls with fixes**, both case studies, comparison table, portable commands, next-target checklist |

## Target analysis

| File | Contents |
|---|---|
| `libZAGl.md` | Complete dossier of libZAGl.so: identity, segments/sections, imports/exports, JNI + license bypass, ShadowHook, libunity offset table, feature functions, and all 6993 Ghidra functions |
| `maincodm_offsets.md` | Named offsets from the matching source tree (hooks.h / CLASS.h): ANogs bypasses, libunity hooks, class fields |

The analyzed binary is at `/storage/emulated/0/libZAGl.so`
(SHA-256 `be3be4004ca5691e6cedbbb48803411dc6dbcbff8b105b8733188ddda9fb32da`).

## Quick facts

- libZAGl.so is the compiled "maincodm GLOBAL" cheat (all source offsets match).
- Hooks: `eglSwapBuffers` -> `0x581F8` via ShadowHook 1.0.9; ANogs hooks at
  `libanogs+0x204100/0x497E64/0x41BA40`.
- License gate: panel `https://eclipse-client-panel--shreyashcoder92.replit.app/connect`,
  token must equal `CODM-<user_key>-<serial>-Vm8Lk7Uj2JmsjCPVPVjrLa7zgfx3uz9E`.
