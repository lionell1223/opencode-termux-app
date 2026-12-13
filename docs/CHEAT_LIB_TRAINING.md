# Cheat library reversing - full training (all libs, all protections)

Master training document. Supersedes `REA_TRAIN_cheat_lib_offsets.md`.
Written from a real case study (libZAGl.so / maincodm GLOBAL) but the method is
behaviour-driven so it transfers to other cheat .so libraries with different
protections and logic.

---

## 0. Mindset

Cheat libraries differ in *implementation*, not in *purpose*. Every cheat must:
1. get loaded into a game process,
2. find the game's code/data,
3. read or hook it,
4. show a UI / enforce a license.

Anchor on those behaviours and on API/string evidence, never on byte patterns
that only exist in one build.

---

## 1. Tools in this environment

| Tool | How |
|---|---|
| Ghidra 10.4 (headless + GUI-less decompiler) | see `GHIDRA_SETUP.md` |
| radare2 6.2.6 + r2ghidra | `r2 -q -i script.r2 target.so` |
| capstone + pyelftools | python3 scripts (`disas.py`, `ehframe.py`) |
| readelf/file/strings | available |
| REA MCP (optional) | `open_binary`, `binary_overview`, `list_procedures`, ... |

---

## 2. Phase 0 - Triage

    file target.so
    readelf -hSWldn target.so
    strings -a -t x target.so > strings.txt
    sha256sum target.so

Record: ELF class/machine, type (DYN = PIE), sections, notes (NDK/API),
`.comment` compiler fingerprints (reveal OLLVM, packers), hardening
(RELRO/NX/PIE), and size.

`strings.txt` is the single most valuable artifact - grep it for everything.

---

## 3. Phase 1 - Entry points

- Exported symbols: `JNI_OnLoad`, `Java_*`, `JNI_OnUnload`, `*_init`.
- `.init_array`: constructors that spawn threads or set up hooks.
- For Android loaders also check exported names like `RegisterNatives` usage.

In Ghidra: Symbol Tree -> Functions; sort by name.

---

## 4. Phase 2 - Function inventory (stripped libs)

- `.eh_frame` FDE parse -> start + size of most functions
  (see `ehframe.py`; gives ~2400 on a 3.7 MB lib).
- Ghidra auto-analysis -> typically 2-3x more.
- r2 `aa` + `afl` -> another cross-check.
Keep all three; they disagree because of tail merges, thunks and no-unwind funcs.

---

## 5. Phase 3 - Imports -> capabilities

Build PLT -> import-name map from `.rela.plt` + `.dynsym`, then annotate
disassembly. Capability clusters:

| Imports | Capability |
|---|---|
| `fopen` + `/proc/self/maps`, `dl_iterate_phdr`, `dlopen`, `dlsym` | module base discovery |
| `mprotect`, `mmap`, `syscall`, `prctl` | inline hooking / patching |
| EGL/GLES, shader strings, `Dear ImGui` | overlay UI |
| `socket`, `bind`, `connect`, `getaddrinfo`, curl/OpenSSL strings | license panel / networking |
| `fork`, `execl`, `system`, `kill`, `waitpid`, `dup2` | anti-cheat kills, file ops |
| `pthread_create`, `pthread_once` | worker threads |
| zlib (`inflate*`) | compressed assets/config |

---

## 6. Phase 4 - Offset tables (core of "getting offsets")

Cheats store the game's function/field offsets in one place. Typical shape:

    base = resolve("libunity.so" | "libUE4.so" | "libil2cpp.so")
    table[i] = base + 0xOFFSET          // function pointers
    field[i] = 0xNN                    // struct field offsets

Finding it:
1. xref the game module name string (ADRP+ADD scan with register invalidation).
2. Find the function that also touches `/proc/self/maps` (fopen/strstr/strtoul).
3. Decompile its callees: the table init is a straight-line block of
   `global = base + const` stores.
4. Collect every pair. Bare constants nearby are field offsets.
5. Classify each global later by usage (called vs indexed vs scalar).

Cross-check constants against: the cheat's own source if available, IL2CPP
`global-metadata.dat`, or a matching game `libunity.so` symbol list.

---

## 7. Phase 5 - Hooks and bypasses

Fingerprint hook engines from strings:

| Engine | Strings |
|---|---|
| ShadowHook | `shadowhook_tag`, `shadowhook version`, `hook_sym_name` |
| Dobby | `Dobby`, `dobby_hook` |
| Substrate | `MSHookFunction`, `MSImageRef` |
| Frida/gum | `gum-js-loop`, `frida_agent_main` |
| Raw patch | `mov x0,#0; ret` = `00 00 80 D2 C0 03 5F D6` |

Find hook sites: trampolines in `.bss`/`.data.rel.ro`, calls shaped like
`(lib, symbol, replacement, trampoline)`, or `mprotect` call sites.
Anti-cheat bypasses usually hook the anti-cheat module (Tencent AC:
`libanogs.so` / `libanort.so` / `libtprt.so`; others: `libGameSec`,
`libUE4Security`). Offsets are module-relative.

---

## 8. Phase 6 - Auth / license

Look for: URL strings, `user_key`, `serial`, `token`, `hwid`, `license`,
`android_id`, `Build.MODEL`, `UUID.nameUUIDFromBytes`, JSON keys
(`status`, `reason`, `token`, `rng`), curl option codes (`0x2712`=URL,
`0x271f`=POSTFIELDS, `0x2727`=HTTPHEADER, `0x40`/`0x51`=disable TLS verify).
The accept branch sets a global flag; xref that flag to find the gate
(e.g. overlay thread waits for it).

---

## 9. Phase 7 - Feature mapping

Menu strings are the feature index. For every feature string xref the
containing function and note which table entries it touches within a window.
Group: ESP, aimbot, memory tweaks, speed, config, graphics.

---

## 10. Phase 8 - Naming offsets per engine

| Engine | Source of names |
|---|---|
| Unity / IL2CPP | `global-metadata.dat` + Il2CppDumper; `libil2cpp.so`/`libunity.so` symbols |
| Unreal (UE4/UE5) | `libUE4.so` symbols, UE object dumps, GNames/GObjects patterns |
| Cocos / custom C++ | debug symbols, RTTI, vtable analysis |
| Native game | use your own struct inference from access patterns |

If you cannot name a field, describe it: "array indexed by player id",
"float compared to [min,max] window", "state enum compared to 4".

---

## 11. Protection adaptation matrix

| Protection | Observable | Strategy |
|---|---|---|
| OLLVM (flattening, bogus flow, substitution) | huge switch dispatchers, state vars | ignore control flow; match called APIs, string xrefs; decompile and rename |
| String encryption (oxorany, DOS, custom) | strings absent | emulate decrypt routine (unicorn) or dump at runtime; xref encrypted blobs |
| Stripped | no symtab | `.eh_frame` + Ghidra |
| Packer / section encryption | invalid sections, custom loader | dump from memory (`/proc/pid/mem`) or emulate init |
| Anti-debug / anti-Frida | `ptrace`, `TracerPid`, `frida` | static analysis; patch checks in sandbox |
| Split modules | cheat lib + anti-cheat lib | analyze each; correlate bases |
| IL2CPP metadata | `global-metadata.dat` | Il2CppDumper |
| JNI bridge | `RegisterNatives` | decode JNINativeMethod table in `.data.rel.ro` |
| ImGui overlay | `imgui.ini`, `Dear ImGui` | UI strings = feature map |

---

## 12. Worked example - how libZAGl.so offsets were obtained

1. Triage: ELF64 arm64, stripped, OLLVM 9.0.1, NDK r17, full RELRO.
2. `.eh_frame`: 2415 functions; `JNI_OnLoad` FDE = 0xCC (matches body).
3. Disassembled `JNI_OnLoad` (0x5F0E0): `RegisterNatives(MainActivity, JNINativeMethod*)`.
   Read `JNINativeMethod` at `0x380BD8`: `"Check"`, `(Context,String)->String`, `0x54218`.
4. Decompiled `Check`: panel URL, `serial=UUID(user_key+android_id+MODEL)`,
   POST `game=CODM&...`, token compare sets license flag `0x39E3E0`.
5. Xref "/proc/self/maps" + "libunity.so" -> thread `0x5BCD0`; it waits for the
   license flag, resolves base, calls `0x5BE64`, then ShadowHook-installs
   `eglSwapBuffers -> 0x581F8` (trampoline `0x39E508`).
6. Decompiled `0x5BE64`: the offset table - 18 `base+offset` function pointers
   (`0xC47D6CC` MatchGame, `0xC47E5C4` LocalPawn, `0x4FE9B40` HeadPosition, ...)
   and 14 bare field offsets (`0x404`, `0x548`, `0x5B9`, `0x628`, `0x980`, ...).
7. Cross-checked with source (`CLASS.h`): all matched -> the .so is that project.
8. Classified usage in ESP/aimbot/speed/UI functions: table entries are called
   functions or indexed data; no game-memory writes.

---

## 13. Tool recipes

Ghidra headless:

    ./support/analyzeHeadless <proj> <name> -import target.so -overwrite \
      -scriptPath <scripts> -postScript Dump.java

r2ghidra:

    r2 -q -2 -i script.r2 target.so
    # script.r2: e scr.color=false / s 0xADDR / af / afs 0xSIZE / pdg / q

capstone xref scan: `python3 disas.py x 0xSTRING_VA`
FDE inventory: `python3 ehframe.py`

---

## 14. Checklist

- [ ] Hash + fingerprints recorded
- [ ] Entry points (JNI/init_array)
- [ ] Function inventory (3 sources)
- [ ] Import capability map
- [ ] Offset table extracted and classified
- [ ] Hook engine + bypass offsets
- [ ] Auth flow + gate flag
- [ ] Feature map
- [ ] Offsets named or described
- [ ] Limitations written down

---

## 15. After an environment update - re-verify

1. Run the JDK matrix test (`GHIDRA_SETUP.md` section 0).
2. If JDK 21 works now, switch to the latest Ghidra and rebuild its arm64 decompiler.
3. Re-check `pkg install g++ make bison flex fontconfig ttf-dejavu`.
4. Re-run `analyzeHeadless` on a known binary and compare function counts.
5. Keep all evidence files; append new findings instead of overwriting.
