# REA reverse-engineering training

This is the reusable training path for the Reverse Engineering Assistant (REA).
It is based on the supplied REA documentation set, generalized for authorized
software analysis, compatibility work, incident response, and defensive audits.

## 1. Scope and operating rules

Analyze binaries, APKs, firmware, and bundles only when the user owns them or
has permission to inspect them. Treat every input as untrusted data.

REA is an analysis and evidence assistant. It does not turn findings into
cheats, unauthorized game modifications, anti-cheat evasion, authentication
or license bypasses, stealth, persistence, or unauthorized process tampering.
When a sample contains those mechanisms, describe their presence and security
impact at a high level and focus on detection, removal, hardening, or an
authorized test plan. Do not provide operational patch offsets, hook recipes,
bypass code, or instructions to defeat a protection.

Never execute an unknown binary or JavaScript bundle as part of static triage.
Do not upload private or confidential targets to a public URL or public CI
workflow. Use an approved private analysis environment.

## 2. Evidence intake (Phase 0)

Create a case directory and preserve the original sample unchanged.

```sh
mkdir -p "$HOME/rea-cases/case-001"/{input,work,evidence,report}
cp /path/to/authorized-target "$HOME/rea-cases/case-001/input/"
cd "$HOME/rea-cases/case-001"
sha256sum input/* | tee evidence/SHA256SUMS.txt
stat input/* | tee evidence/file-stat.txt
file input/* | tee evidence/file-types.txt
```

Record:
- Original filename, byte size, SHA-256, acquisition source, date, and scope.
- Tool versions and environment (Android/PRoot, architecture, package versions).
- Whether the sample is original, unpacked, transformed, or extracted from an APK.
- Any expected companion files (symbols, debug data, matching metadata).

Never silently overwrite the original. Keep derived files in `work/` and
preserve the command/output transcript in `evidence/`.

## 3. Format and architecture triage (Phase 1)

Start with the bundled inspector:

```sh
rea-inspect /path/to/target --json --strings 1000
rea-inspect /path/to/target --json --strings 1000 --disassemble 100
```

For ELF, cross-check with standard tools:

```sh
readelf -hW -lW -SW -d -n /path/to/target
readelf --dyn-syms --wide /path/to/target
strings -a -t x /path/to/target > strings.txt
```

Record ELF class, endianness, machine, type, entry point, interpreter, SONAME,
Build ID, NDK/compiler notes, segments, sections, dynamic dependencies,
RELRO, stack permissions, and whether useful symbols remain.

For APKs, use `rea-inspect` to inventory ZIP entries, DEX files, native
libraries, and JavaScript assets. Inventory is not Java decompilation. Use
JADX only through a verified, approved provider. For JavaScript bundles,
perform bounded static inspection only; never execute the bundle.

## 4. ELF load map and address discipline (Phase 2)

Understand the address vocabulary before reporting any address:

- **File offset:** byte position in the on-disk file.
- **ELF virtual address (VA):** address in the ELF image's virtual address space.
- **RVA/image-relative address:** address relative to the selected image base.
- **Runtime address:** address after the loader applies the process load bias.

For ET_DYN shared objects, do not assume a fixed runtime base. Report the
image-relative address unless a runtime load bias has been measured through an
authorized debugger or runtime telemetry.

Convert a VA to a file offset only when it falls inside the file-backed portion
of a PT_LOAD segment:

```
delta = VA - p_vaddr
file_offset = p_offset + delta
valid only when 0 <= delta < p_filesz
```

Do not use `p_memsz` as if it were file-backed bytes; the excess can be BSS.
If Ghidra displays an image base different from the ELF's address convention,
record the displayed base and the conversion explicitly. Never mix Ghidra
image addresses with file VAs without rebasing.

## 5. Entry points and function inventory (Phase 3)

Inspect exported and dynamic symbols, entry point, `.init_array`, JNI
registration, and constructor metadata where present. For Android libraries,
identify JNI entry points such as `JNI_OnLoad` and the registered method table
when evidence supports it.

For stripped ELF files, compare independent function inventories:
- Ghidra auto-analysis.
- radare2 analysis (`r2 -A`, `afl`).
- `.eh_frame` FDE ranges where present.

These sources can disagree because of thunks, tail merges, leaf functions,
missing unwind metadata, and analysis heuristics. Report counts per source;
do not claim one count is complete without corroboration.

Local native decompilation:

```sh
r2 -A -q -c 'afl' -- /path/to/target.so
rea-decompile /path/to/target.so 0xIMAGE_ADDRESS
```

The `rea-decompile` helper invokes radare2 with the native r2ghidra plugin.
Check that `pdg` is available before relying on pseudo-C. Pseudo-C is an
interpretation, not source code; confirm important claims against assembly,
references, and data flow.

## 6. Imports, strings, and capability mapping (Phase 4)

Build a capability inventory from imports, strings, and cross-references.
Treat each clue as a hypothesis until a call site or data flow confirms it.

| Evidence cluster | Possible interpretation |
|---|---|
| `dlopen`, `dlsym`, `dl_iterate_phdr` | dynamic module loading or symbol discovery |
| `mmap`, `mprotect`, `munmap` | memory mapping or permission changes |
| `pthread_create`, `pthread_once`, mutex APIs | worker threads and synchronization |
| EGL/GLES/Vulkan imports | graphics integration |
| `socket`, `connect`, TLS/HTTP libraries | network communication |
| `fopen`, `read`, `write`, SQLite | local file or database access |
| zlib compression APIs | compressed data/configuration |
| JNI registration and Android framework strings | Java/native boundary |

Search strings with offsets, then follow xrefs where the provider supports
them. A string or import alone does not prove a feature. Distinguish observed
facts, plausible hypotheses, and confirmed behavior.

## 7. Function-level analysis (Phase 5)

For each candidate function:
1. Record its exact address convention and extent.
2. Capture disassembly and decompiler output from the named provider.
3. Inspect callers, callees, data references, and relevant strings.
4. Identify arguments, return values, global state, and important structures.
5. Cross-check the decompiler against assembly and calling convention.
6. Give it a descriptive name only when the evidence supports the behavior.
7. Record confidence and unresolved questions.

Use the REA MCP provider when it is actually configured:
`binary_overview`, `list_procedures`, `analyze_function`,
`procedure_pseudo_code`, `procedure_references`, `list_strings`,
`open_binary`, `batch_decompile`, `get_call_graph`, and
`find_xrefs_to_name`.

Do not claim remote Actions output is a live MCP result. Cite the actual
provider, artifact, address, and target hash in every substantive finding.

## 8. Data structures and metadata (Phase 6)

Infer structures from repeated access patterns, type widths, alignment,
caller/callee behavior, and corroborating symbols or debug data. Label inferred
fields as hypotheses until confirmed.

For IL2CPP, semantic method/type names require matching
`global-metadata.dat` from the same build and compatible native library.
Do not combine metadata from a different app version. For Unreal, use matching
symbols or authorized object metadata. For custom C/C++, use symbols, RTTI,
vtable references, and access patterns. If a field cannot be named, describe
its observed role rather than inventing a semantic name.

## 9. Obfuscation and protection observations (Phase 7)

Document what is observed: stripped symbols, control-flow flattening,
string encoding, packer indicators, anti-debug checks, integrity checks,
module splitting, or runtime-generated code.

For defensive analysis, explain how these features affect confidence and
recommend legitimate vendor/debug-symbol or isolated-lab workflows. Do not
provide patch sequences, anti-debug removal, anti-cheat bypasses, protection
evasion, or instructions for dumping protected process memory. A finding
should describe risk and evidence, not turn into an evasion guide.

## 10. APK and JavaScript workflow (Phase 8)

- Inventory APK entries and identify DEX, native libraries, assets, and
  manifests before selecting a deeper provider.
- Keep extracted files under the case work directory and record their hashes.
- Use JADX only for authorized APKs and only when the provider is verified.
- Treat APK inventory as inventory, not JADX output.
- Inspect JavaScript statically with output limits. Do not execute unknown
  bundles, install their dependencies, or run package lifecycle scripts.
- Record source-map presence separately from source-map availability.

## 11. Report format (Phase 9)

Every report should include:
- Scope and authorization statement.
- Target identity: filename, size, SHA-256, format, architecture.
- Environment and exact tool versions.
- Method and commands/providers used.
- Findings with evidence references, address convention, and confidence.
- Limitations, missing symbols/metadata, and unverified hypotheses.
- Security impact and defensive recommendations.
- Reproducibility notes and artifact manifest.

Use `docs/REA_REPORT_TEMPLATE.md` as the report skeleton.

## 12. Post-update verification

After app, PRoot, or tool updates:

```sh
rea-agents --version
rea-agents doctor --json
rea-inspect --help
bash scripts/verify-rea.sh
r2 -q -c 'pdg?' -- /dev/null
```

For an authorized known-good sample, compare hashes, format detection,
function counts, and a small set of previously documented analysis results.
Do not compare decompiler output byte-for-byte across tool versions without
noting version changes.

## 13. Completion checklist

- [ ] Authorization and analysis scope recorded.
- [ ] Original sample preserved and SHA-256 recorded.
- [ ] Format, architecture, sections, segments, and dependencies recorded.
- [ ] Address convention and image-base conversion documented.
- [ ] Function inventory cross-checked where possible.
- [ ] Imports and strings treated as hypotheses until corroborated.
- [ ] Important functions checked against assembly and references.
- [ ] Metadata matches the exact target build.
- [ ] Tool/provider versions and limitations documented.
- [ ] Findings are reproducible and focused on authorized analysis.
