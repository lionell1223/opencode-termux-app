# OpenCode Termux memory agent - fixed source

This is the fixed source tree (commit `99df05c`, branch `fix/memory-agent-wiring`).
It contains the native memory engine, the `mem` CLI, the OpenCode V2 plugin that
registers the `mem` tool, the agent prompt, and the installer.

## What was fixed

- `mem attach` now actually persists the target: `read`, `write`, `dump`,
  `refine` and `results` work in later CLI calls instead of saying "not attached".
- Scan sessions persist on disk (`scan-<id>.bin`), so `results`/`refine`
  survive process restarts. Unknown scan ids return `ok:false` instead of an
  empty success.
- `refine` compares raw bytes, so small float changes are not lost.
- Exact scans no longer miss values that straddle 1 MiB chunk boundaries.
- Unknown `--type`, `--state`, `--mode`, malformed numbers, overflows and
  `--range` are rejected instead of silently becoming `dword`/root.
- `processes` no longer prints a dead JSON object before the real one.
- `detach` only ptrace-detaches in root mode.
- Freeze worker threads are joined safely at teardown.
- The agent is installed as a V2 Markdown agent and the tool as a V2 plugin
  (`ctx.tool.transform`); the old V1 `tools` object / tool JSON is gone.
- The fake hardcoded "8/8 training" test was replaced by a black-box CLI test.

## Install (manual)

Copy the two runtime files into your OpenCode config:

```sh
# 1. Agent (frontmatter + prompt body)
mkdir -p ~/.config/opencode/agents
{ printf -- '---\ndescription: GameGuardian-style memory analysis and editing through the mem tool\nmode: primary\n---\n\n'; cat app/src/main/assets/opencode-agent/memory_agent.md; } \
  > ~/.config/opencode/agents/memory.md

# 2. Plugin that registers the `mem` tool
mkdir -p ~/.config/opencode/plugins/mem
cp app/src/main/assets/opencode-agent/plugins/mem/index.ts ~/.config/opencode/plugins/mem/index.ts
```

The app itself does this automatically in
`OpenCodeEnvironment.installMemoryAgent()` and writes
`~/.config/opencode/MEMORY_AGENT_READY` (`v3`).

The plugin expects the CLI at `$HOME/../bin/mem` (the app installs a shim there),
or set `OPENCODE_MEM_BIN=/path/to/mem`.

Then start OpenCode and pick the `memory` agent, or run:

```sh
opencode run --agent memory "find the health value 100 in process 1234"
```

## CLI usage

```sh
mem processes
mem regions --pid 1234
mem attach --pid 1234 --mode root      # or --mode virtual
mem detach

mem scan  --pid 1234 --type dword --value 100
mem fuzzy --pid 1234 --type dword --state unknown
mem refine --scan-id 7 --state changed
mem refine --scan-id 7 --value 100
mem results --scan-id 7 --limit 20

mem read  --address 0x7f12345678 --type dword          # uses last attach
mem read  --pid 1234 --address 0x7f12345678 --type string --length 32
mem write --address 0x7f12345678 --type dword --value 999
mem dump  --address 0x7f12345678 --length 256 --out dump.bin
```

Types: `byte`, `short`, `dword`, `qword`, `float`, `double`, `string`.
Every command prints JSON: `{"ok":true,...}` or `{"ok":false,"error":"..."}`.

`mem freeze` / `mem unfreeze` are intentionally unsupported in the stateless
CLI (the loop cannot outlive the command). The OpenCode plugin implements
freeze with a timer while OpenCode runs, and the JNI engine supports it for
long-lived hosts.

## Reading/writing "virtual space"

`--mode virtual` is for non-root / same-UID targets. It does the same memory
I/O (`process_vm_readv/writev`, `/proc/<pid>/mem`) but skips `ptrace`, which
many containers and Yama policies block.

```sh
mem processes
mem attach --pid <pid> --mode virtual
mem scan --pid <pid> --type dword --value 100
mem write --address 0x... --type dword --value 999
```

Requirements and limits:

- The target PID must be visible to this app: same UID, a virtualized/container
  target, or permissive SELinux. Otherwise you get a permission error and the
  target needs root.
- This is **not** a bypass and there is **no "Virtual space" toggle in the app
  UI**. It never disables SELinux.
- Full VirtualApp/NewBlackbox in-process hosting is not implemented.
- `attach`, `write` and `freeze` refuse protected system processes (`init`,
  `zygote`, `system_server`, `surfaceflinger`, ...).
- Only use it on processes you own or are authorized to test.

## Build

CI (`.github/workflows/android.yml`) builds everything on push/PR:

- host `g++` build of `mem` + black-box CLI tests,
- Android arm64 `libmem.so` and `libguestcmd.so` with the NDK,
- debug APK.

Locally:

```sh
./gradlew assembleDebug
python3 tests/test_mem_cli.py        # needs MEM_BIN=/path/to/mem
```

## Tests

`tests/test_mem_cli.py` checks process listing, a real self-scan, session
persistence across separate CLI invocations, `--limit`, unknown scan ids,
strict validation, stateless-freeze errors and missing-attachment errors.
