# PRoot runtime

The app bundles the following Android/aarch64 PRoot runtime components as
Android native libraries:

| File | Original source | SHA-256 |
| --- | --- | --- |
| `libproot.so` | Termux `proot` 5.1.107.105 | `b99d6ced96aecf15783a30f4be73bf28addc7973757f280fb9c04507d8325b3d` |
| `libproot-loader.so` | Termux `proot` loader | `1da54355333cca3fb6ee10e3b82a24df24fb230c99241ce83809bf9e240609b5` |
| `libtalloc.so` | Samba talloc 2.5.0 | `742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309` |
| `libandroid-shmem.so` | Termux `libandroid-shmem` | `84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731` |

PRoot is executed from `applicationInfo.nativeLibraryDir`; the loader is passed
through `PROOT_LOADER`. This is why the guest userland is not executed from
writable app data under Android's W^X policy.

## Modifications

- `proot` was renamed to `libproot.so`.
- Its `DT_NEEDED` entry `libtalloc.so.2` was changed to `libtalloc.so`.
- Its `DT_RUNPATH` was set to `$ORIGIN` so the adjacent bundled libraries are
  found without relying on the build host's paths.
- The loader and libraries were renamed to `lib*.so` so Android packages and
  extracts them as native libraries.
- No source code was changed.

The loader and libraries otherwise retain their upstream binaries.

## Sources and licenses

- PRoot: <https://github.com/termux/proot>
  GNU GPL, version 2 or later. See `../licenses/GPL-2.0-or-later.txt`.
- talloc: <https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz>
  GNU LGPL, version 3 or later. See `../licenses/LGPL-3.0-or-later.txt`.
- libandroid-shmem: <https://github.com/termux/libandroid-shmem>
  BSD 3-Clause. See `../licenses/BSD-3-Clause-libandroid-shmem.txt`.

The corresponding source code is available from the upstream repositories
above. The app's own source is at
<https://github.com/lionell1223/opencode-termux-app> under GPL-3.0-only.
