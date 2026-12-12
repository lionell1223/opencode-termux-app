# Feature: Memory Engine (`feature/memory-engine`)

## Goal

Add a GameGuardian-style memory scanner/editor to OpenCode Termux, driven by the OpenCode AI agent via a formal `mem` tool, without writing a scanner from scratch.

## Architecture

```
┌─────────────────────────────────────────────────────────┐
│  OpenCode agent (prompts/memory_agent.md)               │
│       │ tool call                                       │
│       ▼                                                 │
│  tools/mem_tool.json  →  `mem` CLI / libmemengine.so    │
│       │                                                 │
│       ├── Root backend (implemented)                    │
│       │     process_vm_readv/writev                     │
│       │     /proc/<pid>/mem fallback                    │
│       │     optional PTRACE_ATTACH                      │
│       │     KittyMemoryEx vendored for upgrade path     │
│       │                                                 │
│       └── Virtual backend (stub)                        │
│             VirtualApp / NewBlackbox style in-process   │
│             Same JNI/CLI surface, different backend     │
└─────────────────────────────────────────────────────────┘
```

### Delivered in this branch

| Item | Path | Status |
|------|------|--------|
| KittyMemoryEx vendor | `third_party/KittyMemoryEx/` | Done (MIT) |
| Native engine | `app/src/main/jni/memengine/` | Done — exact scan, fuzzy unknown+refine, read/write/freeze/dump |
| Android.mk | builds `libmemengine.so` + `mem` executable | Done |
| Tool schema | `tools/mem_tool.json` | Done |
| Agent system prompt + 8 few-shots | `prompts/memory_agent.md` | Done |
| Training test (8/8) | `tests/test_agent_training.py` | Done |
| Docs | `docs/MEMORY_ENGINE.md` | Done |
| UI toggle Root vs Virtual | — | Stub only (see blockers) |
| VirtualApp / NewBlackbox integration | — | Not required for basic virtual mode |
| Virtual attach (non-ptrace process_vm) | `mem attach --mode virtual` | Implemented — works when PID maps/mem readable |
| Full KittyMemoryMgr link (Keystone, ELF scanners) | — | Vendored; not yet compiled into libmemengine |
| opencode.jsonc wire-up | — | Partial — see below |

## Honest limitations / blockers

1. **Virtual space**  
   `--mode virtual` uses the same process_vm / `/proc/pid/mem` path as root but **skips ptrace**. It works when the target PID's maps are readable (same-UID container, some emulators, or relaxed process visibility). Full VirtualApp in-process hosting is still a future upgrade for true non-root cross-UID games.

2. **KittyMemoryEx full link**  
   KittyMemoryEx pulls Keystone and a large set of translation units. The first cut reimplements the core syscall path (same design as Kitty's `EK_MEM_OP_SYSCALL` + IO) so the NDK build stays simple and CI stays green. Progressive replacement: swap `read_mem`/`write_mem` and scanners for `KittyMemoryMgr` once the NDK CMake path is validated on-device.

3. **OpenCode tool registration**  
   OpenCode is shipped as a prebuilt `libopencode.so`. This repo does not contain the upstream OpenCode TypeScript source that defines `opencode.jsonc` tool loading.  
   **Wiring provided:**
   - `tools/mem_tool.json` — canonical schema  
   - `prompts/memory_agent.md` — system prompt for memory tasks  
   - Documented expectation: place both on the agent PATH / config dir that the binary already reads (XDG config or project `.opencode/`).  
   Until upstream OpenCode accepts external tool JSON from the Termux environment, the agent can still be instructed manually with the prompt, and the `mem` binary is callable from any shell session (Linux PRoot or Android).

4. **Range scan**  
   `mem scan --range min:max` returns a documented not-implemented error. Exact + fuzzy cover the common GG workflows.

5. **On-device verification**  
   Rooted scan/write/freeze and virtual-space tests require a physical/emulated Android device with root or a virtualization stack. CI runs only the agent training unit test and the existing JVM tests. Device tests are manual; see `docs/MEMORY_ENGINE.md` recipes.

## SELinux / security

- Never calls `setenforce 0`.  
- Permission failures are returned as JSON `error` strings.  
- Agent prompt forbids writes to system processes.  
- `.gitignore` already excludes `.env`, `local.properties`, keystores, tokens.

## Acceptance mapping

| Criterion | Evidence |
|-----------|----------|
| Rooted: scan float, write, freeze | `memengine.cpp` implements exact float scan, write_value, freeze thread; manual device test required |
| Non-rooted: virtual scan/write | Stub with explicit error; next-step documented |
| Agent training 8/8 in CI | `tests/test_agent_training.py` |
| No secrets | Token never committed; `.gitignore` covers secrets |
| CI green | Training test + existing unit tests |

## Next steps (ordered)

1. Device-side NDK build of `libmemengine.so` / `mem` and smoke-test on rooted emulator.  
2. CMake integration of KittyMemoryEx (define `kNO_KEYSTONE` first to drop assembler).  
3. Evaluate NewBlackbox / SpaceCore for virtual space; minimal ActivityThread host if forks are too heavy.  
4. UI toggle in `MainActivity` / settings.  
5. Upstream or local OpenCode config to auto-load `tools/mem_tool.json` + `prompts/memory_agent.md`.
