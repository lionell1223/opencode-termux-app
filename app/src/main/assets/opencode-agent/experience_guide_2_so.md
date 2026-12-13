# Experience guide: reversing two Android cheat .so files

Field notes from a full reverse engineering of two arm64 Android shared
libraries on a phone (aarch64, inside a PRoot Linux rootfs). Everything here
was learned the hard way on those two files - the pitfalls are listed with the
fix that actually worked.

Targets:

| Library | SHA-256 (first 16) | Size | What it turned out to be |
|---|---|---|---|
| libZAGl.so ("maincodm GLOBAL") | be3be4004ca5691e | 3.7 MB | CODM cheat: ShadowHook, license panel, ImGui overlay, ESP/aimbot |
| libRoxy.so ("Migurdia Owl / Roxy") | 0d9c94391125d6f0 | 9.4 MB | CODM cheat: Dobby + xhook, 20 hooks, skin unlocker, license panel, Telegram feedback |

Both: ELF64 arm64 ET_DYN, stripped, NDK r17, Android API 21,
Obfuscator-LLVM 9.0.1, full RELRO.

---

## 1. Toolchain that worked

| Tool | Version | Role |
|---|---|---|
| Ghidra | 10.4 (needs JDK 17) | analysis + decompiler |
| OpenJDK | 17.0.21 (Alpine) | runs Ghidra; JDK 21 crashes here |
| radare2 | 6.2.6 + r2ghidra | fast decompilation before Ghidra was available |
| capstone | 5.0.7 (python) | targeted disassembly |
| pyelftools | installed | `.eh_frame`, sections, relocations |
| readelf/file/strings | busybox/binutils-ish | triage |

Memory: the phone has 7.6 GB RAM but only ~300 MB free at times; Ghidra
headless with `MAXMEM=2G` completed fine for a 9.4 MB library (page cache is
reclaimable - do not panic at low free memory).

---

## 2. Workflow that produced the results

1. **Triage**: `file`, `readelf -hSWldn`, `strings -a -t x > strings.txt`, sha256.
2. **Function inventory without symbols**: parse `.eh_frame` FDEs
   (`ehframe.py`) -> start+size for most functions (2415 for libZAGl,
   3260 for libRoxy), then Ghidra for full recovery (6993 / 12066).
3. **Entry points**: exported `JNI_OnLoad`, `.init_array`.
4. **Import clustering**: map PLT stubs -> imported names via `.rela.plt` +
   `.dynsym`, then annotate disassembly. Reveals maps scanning, dlopen/dlsym,
   hook engines, GL, networking, process control.
5. **String xref scan**: find ADRP+ADD references to interesting strings
   (`/proc/self/maps`, `libunity.so`, panel URLs, feature names).
6. **Decompile the containing functions** and read the logic.
7. **Extract the offset table**: the function that resolves a module base and
   then stores `global = base + constant` for many entries.
8. **Cross-check** every claim between strings, disassembly, and decompiler.
9. **Write down limitations** honestly.

---

## 3. Pitfalls and fixes (all of them)

| # | Problem | Cause | Fix |
|---|---|---|---|
| 1 | JVM: `Failed to mark memory page as executable` | JDK 21 HotSpot requests RWX memory; PRoot returns EACCES for that mprotect | Use **JDK 17 or 11** (both start). JDK 21 is broken in this PRoot |
| 2 | Confusing misleading clue: a C probe *can* mprotect RWX | the denial is JVM-address-space specific, not a global execmem ban | Test the actual program, not just a probe; compare strace output |
| 3 | Ghidra: `Unable to prompt user for JDK path, no TTY detected` | LaunchSupport can't find an installed JDK | Patch `support/launch.sh` to hardcode `JAVA_HOME` |
| 4 | Ghidra: `UnsupportedClassVersionError ... 61.0` | Ghidra 10.4 needs JDK 17, not 11 | Match Ghidra version to JDK (10.4 -> 17) |
| 5 | Decompile impossible: no pseudocode | official release has no `linux_arm_64` decompiler binary | Build it from Ghidra's C++ sources: `make -j4 ARCH_TYPE= ghidra_opt`, copy to `os/linux_arm_64/decompile` |
| 6 | Headless aborts: `Fontconfig head is null` | no fonts in rootfs, eh_frame analyzer uses font metrics | `apk add fontconfig ttf-dejavu` |
| 7 | Script fails: `DecompInterface.getVersion()` missing | API differs across Ghidra versions | Read the compile error, remove/adapt the call |
| 8 | Script finds `no function found` for valid addresses | Ghidra rebases ET_DYN ELF (image base `0x100000` here) | Use `currentProgram.getImageBase().getOffset() + fileVA` |
| 9 | Wrong functions decompiled | `FUN_00XXXXXX` names are **Ghidra addresses**, not file VAs | file VA = Ghidra address - image base (`0x100000`) |
| 10 | Python: `FileNotFoundError` on an existing absolute path | PRoot path translation quirk with `/data/data/...` | Use relative paths or paths that the guest sees |
| 11 | `TARGET=... python3 script.py` has no effect | environment variables do not propagate through the command wrapper | Pass values as command-line arguments |
| 12 | pyelftools: iterating `.eh_frame` section raises `KeyError: 0` | section iteration API is version-specific | Use `CallFrameInfo(io.BytesIO(sec.data()), sec['sh_size'], sec['sh_addr'], DWARFStructs(...), for_eh_frame=True)` and `get_entries()` |
| 13 | `readelf --debug-dump=frames` unknown option | minimal readelf build | Parse `.eh_frame` in Python instead |
| 14 | awk: `strtonum` undefined | busybox awk | Use python for hex filtering |
| 15 | Shell output truncated to last lines | some "strings" are huge binary blobs with newlines | Filter with `cut -c1-140` and targeted greps |
| 16 | xref scanner false positives | simple adrp tracking ignores register clobbering | Invalidate tracked adrp values when a register is written (`insn.regs_access()`) |
| 17 | Wrong hook-table analysis (my mistake) | forgot image base when converting FUN_ names; decompiled wrong functions | Re-derive with base subtraction; verify by instruction-level disassembly at the hook call site |

---

## 4. Case study A - libZAGl.so (maincodm GLOBAL)

- JNI surface: `JNI_OnLoad (0x5F0E0)` registers exactly one native method,
  `Check(Context, String) -> String` at `0x54218`.
- License: POST to `https://eclipse-client-panel--shreyashcoder92.replit.app/connect`
  with `game=CODM&user_key=%s&serial=%s`; `serial = UUID(user_key + android_id + MODEL)`;
  accepted if `time() < rng + 30` and `token == "CODM-<user_key>-<serial>-Vm8Lk7Uj2JmsjCPVPVjrLa7zgfx3uz9E"`;
  sets global `0x39E3E0` (license OK).
- Hook thread `0x5BCD0`: waits <= 11 s for the license flag, resolves
  `libunity.so` base from `/proc/self/maps`, calls `0x5BE64` (offset table),
  then ShadowHook-installs `eglSwapBuffers -> 0x581F8` (trampoline `0x39E508`).
  If unlicensed the overlay never installs.
- Offset table (`0x5BE64`): 18 `libunity_base + offset` function pointers and
  14 class field offsets. Named exactly by the matching source
  (`CLASS.h`): MatchGame `0xC47D6CC`, LocalPawn `0xC47E5C4`,
  HeadPosition `0x4FE9B40`, `m_IsAlive=0x548`, `m_IsBot=0x5B9`,
  `m_Health=0x34`, `EnemyPawns=0x178`, `m_VestValue=0x5E8`, ...
- Hook engine: ShadowHook 1.0.9 (statically linked, `hook_sym_name`).
- Features: ESP (`0x50EE4`), aimbot (`0x53290`), speed hack
  (`0x4E9D8`/`0x4EAE0`), config I/O (`0x56A1C`), UI (`0x581F8`).

## 5. Case study B - libRoxy.so (Migurdia Owl / Roxy)

- Statically embeds OpenSSL (fully exported from `.dynsym`), libc++, curl,
  ImGui 1.90, nlohmann/json, Dobby and xhook.
- `JNI_OnLoad 0x1433D8` caches the JavaVM and calls init.
- Module wait `0x12DB54`: waits for `libanogs.so`, `libunity.so`, `libanort.so`;
  resolves IL2CPP classes by name (WeaponConf, MythicArmor, CharacterModel,
  RoleSkin ...) and hooks weapon effect getters. No ANogs patching observed -
  the anti-cheat modules are only load-wait targets.
- Hook tables: `0x13E7B8`, `0x13F038`, `0x13F280` - 20 Dobby hooks on libunity
  offsets, 3 code patches (`0x59BE2E0`, `0xAFB9F44` with `mov x0,#0; ret`;
  `0x55655CC` with `nop; mov x19,x0`), 2 raw Dobby hooks (`0xD5319D4`,
  `0xD53DA64`), and one data pointer `0x5302EA4`.
- `eglSwapBuffers` is hooked through `xhook_register`.
- License: `https://roxymigurd.x10.mx/connect`, `game=MLBB&user_key=%s&serial=%s`,
  key suffix `Vm8Lk7Uj2JmsjCPVPVjrLa7zgfx3uz9E` (same family as libZAGl).
- Telegram feedback: `sendPhoto` to `api.telegram.org` with an embedded bot
  token, chat id `5703295166`, caption with playtime/device/region/version.
- Config: `com.garena.game.codm/files` + `codm.ini`, `codmconfig.ini`,
  `configs/*.json`.

## 6. Comparison table

| Aspect | libZAGl.so | libRoxy.so |
|---|---|---|
| Size / functions (FDE/Ghidra) | 3.7 MB / 2415 / 6993 | 9.4 MB / 3260 / 12066 |
| Hook engine | ShadowHook 1.0.9 | Dobby + xhook |
| Game offsets | hardcoded table, 18 fn + 14 fields | 20 Dobby hooks + 3 patches + 1 data pointer |
| Anti-cheat modules | not referenced in lib | libanogs/libanort (load-wait only) |
| Auth endpoint | eclipse-client-panel...replit.app | roxymigurd.x10.mx |
| Shared key suffix | Vm8Lk7Uj2JmsjCPVPVjrLa7zgfx3uz9E | same |
| Extras | - | music player, Telegram exfil, SurfaceControl overlay |

## 7. Portable commands

    # triage
    file t.so; readelf -hSWldn t.so; strings -a -t x t.so > strings.txt; sha256sum t.so

    # function inventory from .eh_frame
    python3 ehframe.py t.so funcs.txt

    # disassemble at file VA (with import annotation)
    python3 disas.py d 0x54218 0x100 --target t.so

    # find string xrefs
    python3 disas.py x 0x28dab7 --target t.so

    # Ghidra headless (JDK 17)
    ./support/analyzeHeadless <proj> <name> -import t.so -overwrite \
        -scriptPath <scripts> -postScript DecompileSelected.java out.txt addrlist.txt

    # r2ghidra
    r2 -q -2 -i script.r2 t.so    # script: s addr / af / afs size / pdg

## 8. Checklist for the next target

- [ ] sha256 + file/readelf/strings
- [ ] .comment fingerprints (obfuscator?)
- [ ] JNI_OnLoad / init_array
- [ ] FDE inventory + Ghidra inventory
- [ ] PLT -> import map, capability clusters
- [ ] string xrefs on: /proc/self/maps, game libs, hook engines, URLs, "CODM"/"MLBB"
- [ ] base resolution + offset tables (all base+const stores)
- [ ] hooks/patches (bytes 00 00 80 D2 C0 03 5F D6 etc.)
- [ ] license flow + gate globals
- [ ] feature map from menu strings
- [ ] cross-check each claim; write limitations
