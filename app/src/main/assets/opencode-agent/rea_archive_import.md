# REA archive import notes

This document records how the five Markdown files supplied in `REA.zip` were
incorporated into the repository.

| Supplied file | Incorporated material |
|---|---|
| `README.md` | Document index, environment/reversing/target-analysis categories, and source-to-doc mapping |
| `CHEAT_LIB_TRAINING.md` | Generalized phased workflow: triage, entry points, function inventory, imports/strings, address mapping, metadata, protection observations, reporting, and re-verification |
| `GHIDRA_SETUP.md` | Optional Android/PRoot JDK compatibility notes, manual standalone Ghidra caveats, ARM64 decompiler build considerations, fonts, headless analysis, and troubleshooting |
| `libZAGl.md` | General lessons only: large stripped ARM64 ET_DYN analysis, function inventory cross-checking, image-base rebasing, and evidence-driven reporting |
| `maincodm_offsets.md` | Not copied: it is a target-specific game-modification offset catalogue |

## Deliberate exclusions

The source set contains target-specific game-cheat implementation details,
anti-cheat bypasses, hook/patch offsets, aimbot/wallhack feature mappings, and
license/token bypass material. Those operational details are not imported
into the app's agent prompts, REA training, examples, or automated workflows.

The target dossier is not copied verbatim. It includes specific offsets,
license-validation details, and operational hook/bypass information. Only
non-operational lessons about file format, architecture, evidence, and
address conventions are retained.

## Source fidelity

The supplied Ghidra notes report device-specific JDK behavior (JDK 11/17
started; JDK 21 failed in the tested PRoot). These are preserved as historical
observations, not guaranteed behavior for every device or future rootfs.
The current app's primary local decompiler remains native r2ghidra; remote
Ghidra remains the supported deep-analysis route.

## Where to start

- Training: [REA_TRAINING.md](REA_TRAINING.md)
- Optional standalone Ghidra notes: [REA_GHIDRA_ANDROID.md](REA_GHIDRA_ANDROID.md)
- Report template: [REA_REPORT_TEMPLATE.md](REA_REPORT_TEMPLATE.md)
- App integration: [REA_INTEGRATION.md](REA_INTEGRATION.md)
