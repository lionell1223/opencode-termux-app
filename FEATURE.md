# Feature: Memory Engine (`feature/memory-engine`)

## Goal

Add a GameGuardian-style memory scanner/editor to OpenCode Termux, driven by the
OpenCode AI agent through a real registered `mem` tool.

## Architecture

```
┌──────────────────────────────────────────────────────────────┐
│  OpenCode V2                                                 │
│  agent:  ~/.config/opencode/agents/memory.md                 │
│  plugin: ~/.config/opencode/plugins/mem/index.ts             │
│       │ structured `mem` tool call                           │
│       ▼                                                      │
│  mem CLI  ──────────────►  libmemengine.so / JNI             │
│       │                                                      │
│       ├── Root backend (implemented)                         │
│       │     process_vm_readv/writev                          │
│       │     /proc/<pid>/mem fallback                         │
│       │     optional PTRACE_ATTACH                           │
│       │     KittyMemoryEx vendored for the upgrade path      │
│       │                                                      │
│       └── Virtual mode (implemented, permission-limited)     │
│             process_vm / /proc/pid/mem without ptrace        │
│             for same-UID / visible PIDs                      │
└──────────────────────────────────────────────────────────────┘
```

## Delivered

| Item | Path | Status |
|------|------|--------|
| KittyMemoryEx vendor | `third_party/KittyMemoryEx/` | Done (MIT) |
| Native engine | `app/src/main/jni/memengine/` | Exact scan, fuzzy unknown+refine, read/write/dump, JNI freeze |
| OpenCode tool | `app/src/main/assets/opencode-agent/plugins/mem/index.ts` | Done — registers `mem` via `ctx.tool.transform` |
| Agent prompt | `app/src/main/assets/opencode-agent/memory_agent.md` | Done — installed as `~/.config/opencode/agents/memory.md` |
| Installer | `OpenCodeEnvironment.installMemoryAgent()` | Installs Markdown agent + global plugin, removes stale V1 configs |
| Persistent scan sessions | `memengine.cpp` | Done — `scan-<id>.bin` under the state dir |
| Persistent attach target | `memengine.cpp` | Done — `read`/`write`/`dump` work without `--pid` after `attach` |
| CLI tests | `tests/test_mem_cli.py` | Done — host compile + black-box tests in CI |
| Docs | `docs/MEMORY_ENGINE.md` | Done |
| Full VirtualApp / NewBlackbox hosting | — | Not implemented |
| UI toggle Root vs Virtual | — | Not implemented (and not claimed by the prompt) |

## Fixed bugs

- `attach` no longer appears to succeed while later CLI calls lose the target:
  the target is persisted on disk, and `read`/`write`/`dump` accept `--pid`.
- Scan ids and results persist across CLI invocations; unknown scan ids return
  `ok:false` instead of an empty success.
- Refine no longer compares formatted float strings, so tiny changes are not
  lost; raw bytes are stored and compared.
- Exact scans detect matches that straddle 1 MiB chunk boundaries.
- Unknown types, malformed numbers, overflows, invalid modes, and `--range`
  are rejected instead of silently falling back.
- `processes` no longer prints a dead JSON object before the real one.
- `detach` no longer sends `PTRACE_DETACH` for virtual-mode targets.
- `freeze` teardown no longer risks `std::terminate` from joinable threads.
- V2 config/prompt/plugin wiring now actually loads (Markdown agent + plugin);
  the old top-level `tools` object and `agents.<id>.tools` list were ignored.
- The fake hardcoded "8/8 training" test was removed and replaced with a real
  CLI test suite.

## Honest limitations / blockers

1. **Virtual space**  
   `--mode virtual` skips ptrace but still uses `process_vm` / `/proc/pid/mem`.
   It only works when the target PID is visible to this app (same UID,
   container, or permissive SELinux). Full VirtualApp in-process hosting remains
   a future upgrade. There is no app UI toggle for it.

2. **KittyMemoryEx full link**  
   KittyMemoryEx pulls Keystone and a large set of translation units. The current
   engine reimplements the core syscall path so the NDK build stays simple.
   Progressive replacement is documented in `docs/MEMORY_ENGINE.md`.

3. **Range scans**  
   `mem scan --range` returns an explicit not-implemented error. Exact + fuzzy
   cover the common GameGuardian workflows.

4. **Freeze lifetime**  
   The stateless CLI cannot keep a freeze loop alive after exit, so it returns a
   clear error. The OpenCode plugin repeats the write on a timer while OpenCode
   runs; JNI hosts can use the engine freeze thread.

5. **On-device verification**  
   Rooted scan/write/freeze and game-process tests require a physical/emulated
   Android device with root or a virtualization stack. CI compiles the host CLI,
   runs black-box CLI tests, and cross-compiles the arm64 binary; it cannot attach
   to a real game process.

## SELinux / security

- Never calls `setenforce 0`.
- Permission failures are returned as JSON error strings.
- `attach`, `write`, and `freeze` refuse protected system processes.
- The agent prompt forbids anti-cheat/DRM/security modification and requires
  confirmation before writes or freezes.
- `.gitignore` excludes `.env`, keystores, tokens, and local properties.

## Acceptance mapping

| Criterion | Evidence |
|-----------|----------|
| Tool is actually available to the agent | Plugin registers `mem`; verified via OpenCode `ctx.tool.transform` |
| Agent prompt is actually loaded | Markdown agent in `~/.config/opencode/agents/memory.md` |
| Attach then read/write works across CLI calls | Persisted target + `--pid`; CLI tests check missing-attachment errors |
| Scan sessions survive CLI exits | `scan-<id>.bin`; CI test scans itself and reads results in a new process |
| Unknown scan id is an error | `tests/test_mem_cli.py` |
| Strict argument validation | `tests/test_mem_cli.py` |
| No secrets | Token never committed; `.gitignore` covers secrets |
| CI compiles native code | Host `g++` build + Android NDK build |

## Next steps (ordered)

1. Device-side smoke test on a rooted emulator and a same-UID virtual target.
2. CMake integration of KittyMemoryEx (`kNO_KEYSTONE` first).
3. Implement real range scans with aligned typed comparison.
4. Evaluate NewBlackbox / SpaceCore for true virtual-space hosting.
5. Optional UI toggle if virtual hosting is added (not before).
