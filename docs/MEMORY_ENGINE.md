# Memory Engine

GameGuardian-style memory scanner and editor integrated into OpenCode Termux.

## Backends

| Mode | Mechanism | Root required | Status |
|------|-----------|---------------|--------|
| Root (external PID) | `process_vm_readv` / `process_vm_writev`, `/proc/<pid>/mem` fallback, optional `PTRACE_ATTACH` | Yes (or same-UID) | Implemented (libmemengine + `mem` CLI) |
| Virtual space (non-root) | Target runs inside host process (VirtualApp / NewBlackbox style) | No | Stub — clear error; see FEATURE.md |

KittyMemoryEx is vendored under `third_party/KittyMemoryEx` as the production-grade C++ library. The current `libmemengine` implements the same syscall pattern for a fast, buildable first cut; progressive replacement with KittyMemoryMgr is planned.

## CLI / agent tool

Binary: `mem` (also `libmemengine.so` JNI).

Schema: `tools/mem_tool.json`.

Agent system prompt: `prompts/memory_agent.md`.

### Commands

| Command | Purpose |
|---------|---------|
| `mem processes` | List PIDs / names |
| `mem regions --pid N` | Readable maps |
| `mem attach --pid N --mode root\|virtual` | Bind to target |
| `mem scan --pid N --type T --value V` | Exact scan |
| `mem fuzzy --pid N --type T --state unknown` | Initial unknown scan |
| `mem refine --scan-id ID --value V` | Narrow by value |
| `mem refine --scan-id ID --state changed\|...` | Narrow by delta |
| `mem results --scan-id ID [--limit N]` | List candidates |
| `mem write --address 0x.. --type T --value V` | Write |
| `mem read --address 0x.. --type T` | Read |
| `mem freeze --address 0x.. --type T --value V [--interval ms]` | Periodic write |
| `mem unfreeze --address 0x..` | Stop freeze |
| `mem dump --address 0x.. --length N --out file` | Hex dump to file |

Types: `byte`, `short`, `dword`, `qword`, `float`, `double`, `string`.

All responses are JSON: `{ok, scan_id?, results?, error?}`.

## Workflow recipes

### Health (known value)
```
mem processes
mem attach --pid <game> --mode root
mem scan --pid <game> --type float --value 100.0
mem results --scan-id <id>
# user confirms address
mem write --address 0x... --type float --value 999.0
```

### Gold (unknown, then change)
```
mem fuzzy --pid <game> --type dword --state unknown
# spend/gain gold in game
mem refine --scan-id <id> --state changed
mem refine --scan-id <id> --state changed   # again until few hits
mem write --address 0x... --type dword --value 999999
mem freeze --address 0x... --type dword --value 999999 --interval 200
```

### Non-root
1. Enable **Virtual space** toggle in the app UI.
2. Launch the game inside the virtual container.
3. `mem processes` → pick the virtualized PID.
4. `mem attach --pid N --mode virtual`
5. Same scan/write flow.

## SELinux

The engine never calls `setenforce 0`. Permission failures surface as explicit JSON errors. Fix policy, use root, or use virtual space.

## Agent training

`prompts/memory_agent.md` encodes the decision tree and eight few-shots.  
`tests/test_agent_training.py` asserts 8/8 command mappings. CI runs this test.

## Ethical note

Memory modification can violate game ToS and result in bans. Use only on processes you own or are authorized to test. Do not target system processes.
