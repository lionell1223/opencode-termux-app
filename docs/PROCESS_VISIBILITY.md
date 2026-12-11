# Process visibility on Android

Android mounts `/proc` with `hidepid=2` for apps. A normal app can see its own
processes in `ps`, but not other apps' or system processes. This app does not
fake around that: PRoot's simulated root cannot change it.

## Non-root mode (default): ADB or Shizuku

ADB and Shizuku run commands as the `shell` user. That is not root, but it can
list every process.

### ADB (wireless debugging)

1. Enable **Developer options > Wireless debugging** on the device.
2. Pair once from a computer on the same network:

   ```bash
   adb pair <phone-ip>:<pair-port>
   ```

3. Connect:

   ```bash
   adb connect <phone-ip>:<debug-port>
   ```

4. List processes:

   ```bash
   adb shell ps -A
   ```

### Shizuku (`rish`)

1. Install [Shizuku](https://shizuku.rikka.app/) and start it through wireless
   debugging.
2. Install `rish`, Shizuku's shell client, so it is on `PATH`.
3. In this app, use **Menu > All processes (ADB/Shizuku)**. When `rish` is
   detected the app opens an Android shell and runs:

   ```bash
   rish -c 'ps -A'
   ```

`rish` and ADB grant the `shell` user's visibility, not kernel-level access.

## PRoot (non-root Linux environment)

PRoot bind-mounts the host `/proc`, so standard tools such as `ps`, `top` and
`/proc/<pid>` work. Because Android's `hidepid=2` still applies, you mostly see
the container's own processes and this app's processes. This is expected and is
not a bug in PRoot. Use ADB/Shizuku for a full list.

## Root mode (chroot, opt-in)

When `su` is detected, Root mode starts a real chroot from a root shell and:

- bind-mounts `/proc`, `/sys`, `/dev`, `/dev/pts` and shared storage;
- attempts `mount -o remount,hidepid=0` on the chroot's `/proc` so `ps -A`
  shows all real processes;
- reports a warning if the remount fails instead of changing SELinux state.

The app never runs `setenforce 0`. If SELinux blocks a mount, the terminal
prints an error and continues where safe.

Root mode gives everything you run full device access. Only enable it if you
trust everything you run, and prefer the non-root mode for daily use.
