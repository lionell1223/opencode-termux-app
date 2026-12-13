# REA Integration — Reverse Engineer Anything MCP

## Architecture

```
┌─────────────────────┐     MCP (stdio)     ┌──────────────────────┐
│  OpenCode Agent     │ ──────────────────► │  rea-agents (Node)   │
│  (APK client)       │ ◄────────────────── │  MCP server          │
│  reverse_rea agent  │     tools/Evidence  │  toolset: core       │
└─────────────────────┘                     └──────────┬───────────┘
                                                       │
                         ┌─────────────────────────────┼─────────────────────────────┐
                         ▼                             ▼                             ▼
                  ┌──────────────┐            ┌──────────────┐              ┌──────────────┐
                  │   Ghidra     │            │    JADX      │              │ Hopper / IDA │
                  │ headless     │            │  (APK path)  │              │ (licensed)   │
                  │ GHIDRA_…_DIR │            │              │              │              │
                  └──────────────┘            └──────────────┘              └──────────────┘
```

- The **APK is the client**. It ships the agent prompts, the routing skill, and
  the `opencode.jsonc` MCP registration.
- The **PRoot Alpine rootfs is the host**. Node.js, Java 25, Ghidra (and
  optionally JADX) must be installed there. REA is **not** an Android native
  library and is **not** vendored into the Kotlin app.

## Prerequisites (PRoot rootfs)

| Component | Requirement |
|-----------|-------------|
| Node.js | `^22.23.4` **or** `^24.22.1` **or** `>=26.12.1` (Node 23 / 25 unsupported) |
| npm | Required (ships with Node) |
| procps | **Required for ADB / capture tools.** BusyBox `ps` rejects `ps -axo ...`, which disables REA's process-ownership provider (`capability_unavailable`). `apk add procps`, then ensure `/bin/ps` resolves to `/usr/bin/ps`. |
| Java | **25+** (`JAVA_HOME=/usr/lib/jvm/java-25-openjdk`) |
| Ghidra | Install under `/opt/ghidra12/ghidra_12.2_PUBLIC`; `support/analyzeHeadless` must exist |
| JADX | Optional; needed only for APK workflows |
| Env | `GHIDRA_INSTALL_DIR`, `JAVA_HOME`, `REA_ANALYSIS_PROVIDER=ghidra` |

## Bootstrap (one command)

From the Linux shell (proot):

```bash
# fast: procps + rea-agents + env
bash scripts/bootstrap-rea.sh --no-ghidra
# full: also OpenJDK 25 + Ghidra 12.2 (~600 MB)
bash scripts/bootstrap-rea.sh --with-ghidra
```

The app also runs a guest bootstrap on first use
(`/home/opencode/.opencode/bootstrap-rea.sh`: procps, rea-agents, env).
Set `REA_BOOTSTRAP_GHIDRA=1` to include Java + Ghidra in that run.
`scripts/setup-rea-proot.sh` wraps the bootstrap and installs the opencode skill.


Persist in `~/.bashrc`:

```bash
export GHIDRA_INSTALL_DIR=/opt/ghidra12/ghidra_12.2_PUBLIC
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk
export REA_ANALYSIS_PROVIDER=ghidra
```

Verify:

```bash
node --version
npm --version
java -version
ls "$GHIDRA_INSTALL_DIR/support/analyzeHeadless"
npx -y rea-agents@latest doctor --json
```

## opencode.jsonc registration

This repo uses **Shape A** (direct under `mcp`).

### Shape A

```jsonc
{
  "$schema": "https://opencode.ai/config.json",
  "mcp": {
    "rea": {
      "type": "local",
      "command": ["npx", "-y", "rea-agents@latest", "mcp"],
      "enabled": true,
      "environment": {
        "GHIDRA_INSTALL_DIR": "/opt/ghidra12/ghidra_12.2_PUBLIC",
        "JAVA_HOME": "/usr/lib/jvm/java-25-openjdk",
        "REA_MCP_CLIENT": "opencode",
        "REA_MCP_TOOLSET": "core",
        "REA_ANALYSIS_PROVIDER": "ghidra"
      }
    }
  }
}
```

### Shape B (if install already nests under mcp.servers)

Nest the same `rea` object under `"mcp": { "servers": { ... } }`.

Prefer `opencode.jsonc` when both `.json` and `.jsonc` exist.

## Routing skill

Installed from assets to `~/.config/opencode/skills/reverse-engineer-anything/skill.md`
and via:

```bash
npx rea-agents@latest setup --client opencode --mode hybrid --toolset core \
  --install-skill ~/.config/opencode/skills
```

## Verification

```bash
opencode mcp list
opencode mcp debug rea
npx -y rea-agents@latest --version
npx -y rea-agents@latest doctor --json
```

## Example workflows

### Native .so (ELF — offsets / RVA / ImGui)
1. `binary_overview` — arch, segments, preferred base
2. `list_strings` — pattern `ImGui|ESP|DrawList|AddLine` etc.
3. `list_procedures`
4. `analyze_function` / `procedure_pseudo_code` on hits
5. `procedure_references` / `find_xrefs_to_name`
6. Report VA, RVA (VA − base when known), file offset from Evidence only

### APK
1. `inspect-android-package`
2. `search-android-classes`
3. `inspect-android-method`

Cite Evidence on every claim.

## Core tools

`binary_overview`, `analyze_function`, `procedure_pseudo_code`,
`list_procedures`, `procedure_references`, `list_strings`, `open_binary`,
`batch_decompile`, `get_call_graph`, `find_xrefs_to_name`,
`inspect-android-package`, `search-android-classes`, `inspect-android-method`.

## Limitations

- REA is a Node.js MCP server, not an embedded Android library.
- Ghidra/JADX/Java must already exist in the PRoot rootfs.
- Analysis is local; IDA/Hopper need their own licenses.
- Node version gates are strict (23/25 unsupported).

## App install path

`OpenCodeEnvironment.installMemoryAgent` installs `reverse_rea.md`, the REA
skill, and the Shape A MCP block into the OpenCode home on prepare.


## Troubleshooting: `NotFound: ChildProcess.spawn (npx ...)`

OpenCode spawns MCP servers with a **minimal PATH**. A config that uses bare
`npx` fails even when `npx` works in an interactive shell.

**Fix (already in current `opencode.jsonc`):**
1. Prefer Shape B (`mcp.servers.rea`) — matches the UI label.
2. Set `command` to `["/bin/sh", "-c", "...command -v npx..."]` and put common
   Node paths in `environment.PATH`.
3. Or set absolute override: `"REA_NPX": "/usr/bin/npx"` (or Termux
   `/data/data/com.termux/files/usr/bin/npx`) in the server `environment`.
4. Confirm Node lives in the **same environment OpenCode uses to spawn MCP**
   (often the Android/host side, not only an interactive PRoot session).

```bash
command -v npx node
# then either fix PATH for the OpenCode process, or:
export REA_NPX="$(command -v npx)"
# and put REA_NPX into mcp.servers.rea.environment
```


## Troubleshooting: `rea-mcp.sh: Permission denied`

Android app-private storage often refuses **direct execute** of a script
(`exec $HOME/bin/rea-mcp.sh`) even when the file is readable. Symptom:

```
/bin/sh: .../home/bin/rea-mcp.sh: Permission denied
```

**Fix:** invoke with the interpreter, never as argv0:

```sh
/bin/sh "$HOME/bin/rea-mcp.sh"
```

Current managed config does that. Force a rewrite by deleting
`~/.config/opencode/REA_MCP_READY` and reopening OpenCode, or replace the
`command` `-c` string so it uses `exec /bin/sh "$HOME/bin/rea-mcp.sh"` (or
drops the script and runs `npx` inline).


## Node.js on Android (required for MCP)

OpenCode spawns MCP **outside** an interactive PRoot prompt. Bare `npx` is not
on that PATH. This app exposes `node` / `npm` / `npx` as **host shims** under
`$filesDir/bin/` that enter the Linux rootfs via `libguestcmd.so` (same pattern
as `python`).

1. Open **Linux shell** once so the rootfs exists.
2. Run bootstrap (or install packages):
   ```bash
   bash /home/opencode/.opencode/bootstrap-node.sh
   # or:  apk add nodejs npm
   ```
3. Confirm from the **OpenCode / Android side** (not only inside Linux):
   ```bash
   $filesDir/bin/npx --version
   # or the app-private path:
   # /data/user/0/dev.opencode.termux/files/bin/npx --version
   ```
4. Managed config (`REA_MCP_READY` v4) sets:
   ```json
   "command": ["<filesDir>/bin/rea-agents", "mcp"]
   ```
5. Restart OpenCode → `opencode mcp debug rea`.

If `npx` shim exits 127 with “not in the Linux rootfs”, Node is still missing
in Alpine — run the bootstrap above.


## Host Node vs PRoot Node (v5)

OpenCode on Android **does not** have a system Node. REA MCP must run through:

`filesDir/bin/npx` → `libguestcmd.so` → `proot` → Alpine `/usr/bin/npx`

Managed `opencode.jsonc` (marker `REA_MCP_READY=v5-rea-proot-npx`) sets:
- `command`: absolute path to the host ELF npx shim
- `environment`: `PROOT_LOADER`, `OPENCODE_ROOTFS`, `OPENCODE_PROOT`, …

**One-time guest setup** (Linux shell inside the app):

```bash
bash /home/opencode/.opencode/bootstrap-node.sh
# or: apk add nodejs npm
node --version && npx --version
```

Then restart OpenCode / MCP. `opencode mcp debug rea` should connect.


## Troubleshooting: `Request timed out`

OpenCode’s MCP client gives up if the server does not finish the stdio handshake
in time. On device the usual cause is **cold `npx -y rea-agents@latest`**: proot
start + npm download + package boot exceeds the timeout.

**Fix (Linux shell, once):**

```bash
npm install -g rea-agents@latest
command -v rea-agents
ln -sf "$(command -v rea-agents)" /usr/bin/rea-agents 2>/dev/null || true
rea-agents --version
# optional warm:
time rea-agents mcp
# (stdio server: no banner is normal — Ctrl+C after ~2s if it stays quiet)
```

v6 managed config runs host `filesDir/bin/rea-agents` → proot → `/usr/bin/rea-agents`
(no `npx -y` on every connect) and sets `timeout: 180000` (3 minutes).


## Root cause: exit code 1 — `mcp --toolset core` is wrong

`rea-agents` classifies CLI entrypoints as:

| argv | kind |
|------|------|
| `mcp` | **mcp-stdio** (correct) |
| `mcp --toolset core` | **cli** (wrong — process exits 1) |
| `mcp --http` | mcp-http |

OpenCode must launch:

```json
"command": ["<filesDir>/bin/rea-agents", "mcp"]
```

Do **not** pass `--toolset`. Provider/toolset is selected by environment and
defaults, not that flag. After changing config, delete
`~/.config/opencode/REA_MCP_READY` or install an APK that writes `v7-…`, then
fully restart the app.

Verify in Linux:

```bash
rea-agents mcp
# stdio server — quiet is success; Ctrl+C after 2s
```
