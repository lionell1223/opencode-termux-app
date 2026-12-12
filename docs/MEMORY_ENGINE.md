# Memory Engine

GameGuardian-style memory scanner/editor for OpenCode Termux. The AI agent talks
to a structured `mem` tool; the tool runs the native `mem` CLI, which performs
the actual process-memory operations.

## Architecture

```
OpenCode V2
├── agent:  ~/.config/opencode/agents/memory.md      (Markdown system prompt)
└── plugin: ~/.config/opencode/plugins/mem/index.ts  (registers the `mem` tool)
        │
        ▼
   mem CLI (native) ──► libmemengine.so / JNI (long-lived host)
        │
        ├── Root backend: process_vm_readv/writev + /proc/<pid>/mem
        │                  optional PTRACE_ATTACH
        └── Virtual mode: same I/O without ptrace, for same-UID/visible PIDs
```

OpenCode V2 does not load external tool JSON or the legacy top-level `tools`
object. The tool is registered with `ctx.tool.transform(...)` in the plugin;
the app installs the plugin globally and the agent as a Markdown file.

The app's `installMemoryAgent()` copies:

- `app/src/main/assets/opencode-agent/memory_agent.md` →
  `~/.config/opencode/agents/memory.md` (frontmatter is prepended by the
  installer; the asset body is the prompt)
- `app/src/main/assets/opencode-agent/plugins/mem/index.ts` →
  `~/.config/opencode/plugins/mem/index.ts`

It also backs up and removes app-generated V1-era `opencode.jsonc` files that
would override the Markdown agent.

## Backends

| Mode | Mechanism | Root required | Status |
|------|-----------|---------------|--------|
| Root (external PID) | `process_vm_readv` / `process_vm_writev`, `/proc/<pid>/mem` fallback, optional `PTRACE_ATTACH` | Yes, unless same UID | Implemented |
| Virtual mode | Same process_vm `/proc/pid/mem` I/O, skips ptrace | No | Implemented for PIDs this app can see (same UID/container/permissive SELinux) |
| Full VirtualApp hosting | Target runs inside the host process | No | Not implemented; no UI toggle exists |

`--mode virtual` is not a bypass: it still needs read/write permission on the
target's maps and memory. If `attach` reports a permission error, that PID needs
root or a same-UID/virtualized target.

## CLI

Binary: `mem` (standalone) and `libmemengine.so` (JNI, long-lived host).

Responses are JSON: `{"ok":true,...}` or `{"ok":false,"error":"..."}`.

| Command | Purpose |
|---------|---------|
| `mem processes` | List PIDs / names |
| `mem regions --pid N` | Readable maps |
| `mem attach --pid N [--mode root\|virtual]` | Verify access and remember the target |
| `mem detach` | Forget target and stop in-process freezes |
| `mem scan --pid N --type T --value V` | Exact scan |
| `mem fuzzy --pid N --type T --state unknown` | Initial unknown scan |
| `mem refine --scan-id ID --value V` | Narrow by value |
| `mem refine --scan-id ID --state changed\|unchanged\|increased\|decreased` | Narrow by delta |
| `mem results --scan-id ID [--limit N]` | List candidates |
| `mem write [--pid N] --address 0x.. --type T --value V` | Write |
| `mem read [--pid N] --address 0x.. --type T [--length N]` | Read |
| `mem dump [--pid N] --address 0x.. --length N --out FILE` | Dump bytes |
| `mem freeze ...` / `mem unfreeze ...` | **Not supported by the stateless CLI**; use the plugin tool or JNI |

Types: `byte`, `short`, `dword`, `qword`, `float`, `double`, `string`.

`attach` remembers the target under `$MEM_STATE_DIR`,
`$XDG_STATE_HOME/opencode-mem`, or `~/.local/state/opencode-mem`, so
`read`/`write`/`dump` work in later CLI calls even without `--pid`. Scan
sessions are stored in the same directory as `scan-<id>.bin`, so `results` and
`refine` survive process restarts. An unknown scan id is an explicit
`ok:false`, not an empty success.

`scan` rejects `--range`; range comparison is not implemented. Unknown types,
malformed numbers, overflowing values, and invalid attach modes are rejected
instead of silently falling back to `dword`/root.

`freeze` and `unfreeze` exit with a clear error in the CLI because the freeze
loop cannot outlive the command process. The OpenCode plugin implements freeze
with its own timer (immediate write, then repeat while OpenCode runs), and
`libmemengine` supports it for long-lived JNI hosts.

## Agent tool

The agent calls the registered `mem` tool with structured fields:

```json
{ "command": "scan", "pid": 1234, "type": "dword", "value": "100" }
```

It should never run `mem` through the shell. The plugin validates the command,
remembers `attach`/`scan_id`, blocks protected system processes for writes and
freezes, confines `dump` paths, and reports CLI JSON errors back to the model.

## Workflows

### Known health value

```json
{ "command": "processes" }
{ "command": "attach", "pid": 1234, "mode": "root" }
{ "command": "scan", "pid": 1234, "type": "float", "value": "100" }
{ "command": "results", "scan_id": 7, "limit": 20 }
```

After the user confirms an address:

```json
{ "command": "write", "pid": 1234, "address": "0x7f...", "type": "float", "value": "999" }
```

### Unknown value that changes

```json
{ "command": "fuzzy", "pid": 1234, "type": "dword", "state": "unknown" }
{ "command": "refine", "scan_id": 7, "state": "changed" }
{ "command": "refine", "scan_id": 7, "state": "decreased" }
{ "command": "results", "scan_id": 7, "limit": 20 }
```

### Freeze (plugin-managed)

```json
{ "command": "freeze", "pid": 1234, "address": "0x7f...", "type": "dword", "value": "999999", "interval": 200 }
```

The plugin writes once immediately, then repeats every `interval` ms while
OpenCode runs. `unfreeze` stops that timer. A freeze does not survive an OpenCode
restart.

### Non-root / same-UID

1. `mem processes` → choose a PID this app can see.
2. `attach --pid N --mode virtual`.
3. Use the same scan/refine/read/write flow.

There is no "Virtual space" toggle in the app UI.

## SELinux and safety

- The engine never calls `setenforce 0`.
- Permission failures are returned as explicit JSON errors.
- `attach`, `write`, and `freeze` refuse protected processes (`init`, `zygote`,
  `system_server`, `surfaceflinger`, and similar).
- The agent prompt forbids anti-cheat, DRM, banking, and system-security
  modification, and requires confirmation before writes/freezes.
- Memory modification can violate game ToS and result in bans. Use it only on
  processes you own or are authorized to test.

## Tests

`tests/test_mem_cli.py` is a black-box CLI test. It checks:

- process listing,
- a real self-scan of the `mem` process,
- scan-session persistence across separate CLI invocations,
- `--limit`,
- unknown scan ids,
- strict type/value/address/mode/limit validation,
- the stateless-freeze error,
- missing-attachment errors.

CI compiles `memengine.cpp` + `mem_cli.cpp` for the host and runs this test
before building the Android arm64 binary. Device-side root/game testing is still
manual because CI has no Android target process.

## Limitations

- Full VirtualApp/NewBlackbox in-process hosting is not implemented.
- Range scans are rejected.
- Exact scans cap at 20,000 hits; fuzzy unknown scans cap at 50,000 candidates.
- Fuzzy scans skip Dalvik/ART maps for speed.
- Freeze persistence is limited to the plugin process or a long-lived JNI host.
