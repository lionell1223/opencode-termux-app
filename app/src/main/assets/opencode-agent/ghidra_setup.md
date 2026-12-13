# Installing and running Ghidra in this environment (aarch64 Android + PRoot)

Verified working setup: **Ghidra 10.4 + OpenJDK 17** inside the Alpine PRoot rootfs
(`/data/user/0/dev.opencode.termux/files/linux/rootfs`), with the **aarch64 decompiler
built from source**.

This guide is written so it still applies after an environment update:
check the version matrix first, then follow the same steps.

## 0. Version matrix (check this FIRST)

| JDK available | Usable Ghidra | Notes |
|---|---|---|
| JDK 21 | Ghidra 11.3 - 12.x | best; needs JDK 21 to actually start |
| JDK 17 | Ghidra 10.3 - 11.2.x | what works here today |
| JDK 11 | Ghidra 10.0 - 10.2 | oldest option |

How we know:
- `openjdk21` **cannot start in this PRoot** - HotSpot aborts with
  `Failed to mark memory page as executable` because Android's W^X policy denies
  its writable+executable code-cache mapping (strace: `mprotect(..., RWX) = -1 EACCES`).
- `openjdk11` and `openjdk17` **do start**. Ghidra 10.4 needs class file v61 = JDK 17.

Decide with:

    bash -c 'for j in /usr/lib/jvm/java-*-openjdk/bin/java; do echo "== $j"; $j -version 2>&1 | head -2; done'

Pick the newest JDK that prints a version, then choose Ghidra accordingly.

## 1. Install the JDK

    pkg install -y openjdk17        # or openjdk21 / openjdk11

(Commands run inside the PRoot rootfs; `pkg` is the wrapper.)

## 2. Download Ghidra

Get the release matching the JDK (see matrix). Example for JDK 17:

    cd /data/user/0/dev.opencode.termux/files/projects/<dir>
    curl -L -o ghidra.zip \
      https://github.com/NationalSecurityAgency/ghidra/releases/download/Ghidra_10.4_build/ghidra_10.4_PUBLIC_20230928.zip
    unzip -q ghidra.zip

Find newer release URLs:

    curl -sL "https://api.github.com/repos/NationalSecurityAgency/ghidra/releases?per_page=60" \
      | python3 -c 'import json,sys; [print(r["tag_name"], a["browser_download_url"]) for r in json.load(sys.stdin) for a in r["assets"] if a["name"].endswith(".zip")]'

## 3. Point Ghidra at the JDK (patch launch.sh)

Ghidra's launcher searches for a JDK and, with no TTY, aborts with
`Unable to prompt user for JDK path, no TTY detected`.

Patch `support/launch.sh`: replace the block starting at
`# Get the JDK that will be used to launch Ghidra` up to
`JAVA_CMD="${JAVA_HOME}/bin/java"` with:

    JAVA_HOME=/usr/lib/jvm/java-17-openjdk
    export PATH="$JAVA_HOME/bin:$PATH"
    JAVA_CMD="${JAVA_HOME}/bin/java"

A one-liner:

    python3 - <<'EOF'
    p="support/launch.sh"; s=open(p).read()
    a=s.index("# Get the JDK that will be used to launch Ghidra")
    b=s.index('JAVA_CMD="${JAVA_HOME}/bin/java"')
    s=s[:a]+'JAVA_HOME=/usr/lib/jvm/java-17-openjdk\nexport PATH="$JAVA_HOME/bin:$PATH"\n'+s[b:]
    open(p,"w").write(s)
    EOF

Smoke test:

    ./support/analyzeHeadless          # prints usage

## 4. Build the aarch64 decompiler (required for pseudocode)

Official Ghidra zips ship the decompiler for linux_x86_64 / win_x86_64 / mac only -
**not linux_arm64**. Without it, analysis works but `Decompile` fails.
Build it from Ghidra's own sources:

    cd Ghidra/Features/Decompiler/src/decompile/cpp
    make -j4 ARCH_TYPE= ghidra_opt

(`ARCH_TYPE=` forces no `-m32`/`-m64`; the Makefile otherwise assumes x86.)
Requires: `g++ make bison flex`.

Install it:

    mkdir -p ../../os/linux_arm_64
    cp ghidra_opt ../../os/linux_arm_64/decompile
    chmod +x ../../os/linux_arm_64/decompile

Sanity check: `ls Ghidra/Features/Decompiler/os/` should now contain `linux_arm_64`.

## 5. Fix the font abort

Headless analysis can abort in the eh_frame analyzer with
`Fontconfig head is null`:

    apk add fontconfig ttf-dejavu

## 6. Run headless analysis

    ./support/analyzeHeadless <project_dir> <project_name> -import <target.so> -overwrite \
      -scriptPath <scripts_dir> -postScript MyScript.java <args...>

For a stripped ET_DYN ELF note: **Ghidra rebases the image** (for libZAGl.so it used
image base `0x100000`). Addresses inside scripts are `imageBase + fileVA`. In a
script use:

    Address addr = toAddr(currentProgram.getImageBase().getOffset() + fileVA);

Heap: `MAXMEM=2G` in `support/analyzeHeadless` (edit if you have RAM to spare).

## 7. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `Failed to mark memory page as executable` | JDK 21 HotSpot under PRoot (W^X) | use JDK 17 or 11 |
| `Unable to prompt user for JDK path` | LaunchSupport found no JDK | patch launch.sh (step 3) |
| `UnsupportedClassVersionError ... class file version 61.0` | Ghidra needs newer JDK | install JDK 17+ or use an older Ghidra |
| `Fontconfig head is null` | no fonts | `apk add fontconfig ttf-dejavu` |
| Decompile fails / no pseudocode | missing native decompiler | step 4 |
| `no function found` for valid address | image-base mismatch | add `imageBase` to the address |
| JVM killed during analysis | low RAM | lower MAXMEM, close other apps |

## 8. What we verified on this device

- openjdk11 + openjdk17 start; openjdk21 aborts.
- Ghidra 10.4 headless: 6993 functions on libZAGl.so, decompiled 23/23 selected functions.
- The decompiler built from source works (pseudocode produced).
