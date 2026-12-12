# Bootstrap on emulators / VMs

## Requirements

| Requirement | Why |
|-------------|-----|
| **arm64 system image** | APK ships `arm64-v8a` only. x86_64 AVDs without ARM translation cannot load native libs → "Bootstrap failed". |
| **≥ 200 MB free** in app storage | Linux rootfs extract ~89 MB + headroom. |
| **Google APIs ARM 64** (or equivalent) | Recommended AVD ABI. |

## Create a compatible AVD (Android Studio)

1. Device Manager → Create Device  
2. System Image → **ARM 64** / `arm64-v8a` (API 26+; 34 preferred)  
3. Cold boot once before installing the APK  

Do **not** use `x86_64` images unless the host provides transparent ARM translation (rare on desktop).

## If bootstrap still fails

1. Settings → Apps → OpenCode Termux → **Clear storage**  
2. Reinstall `app-debug.apk`  
3. Grant file access if you need `/sdcard`  
4. Open **Linux shell** first (triggers rootfs extract), then Bootstrap Python  

Error strings from this build start with `Bootstrap failed:` and name the cause (ABI, disk, missing proot, rootfs extract).

## Not supported on VMs

- 16 KB page-size devices (unvalidated)  
- Root/chroot path without real `su`  
- Full VirtualApp non-root memory backend (stub)
