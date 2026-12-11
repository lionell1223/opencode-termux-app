# Bundled Linux environment

The app ships an Alpine Linux 3.25.0 aarch64 minirootfs as:

`app/src/main/assets/linux-rootfs.tar.gz.bin`

The `.bin` suffix is intentional. Android Gradle Plugin automatically
decompresses assets whose names end in `.gz`, and the app needs the compressed
archive byte-for-byte. The file is a gzip-compressed tar archive.

## Rootfs provenance

| Item | Value |
| --- | --- |
| Distribution | Alpine Linux 3.25.0 |
| Architecture | aarch64 |
| Minirootfs URL | <https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz> |
| Minirootfs SHA-256 | `d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672` |
| Bundled archive SHA-256 | `171ddbaed7922f95cc79792de64289f77f77e08b4f8d76cc078f32ce3f2d88ea` |
| Bundled archive size | 31,679,063 bytes |
| Installed size | approximately 89 MB |
| Installed packages | 58; see `PACKAGES.txt` |

The rootfs was created by extracting the upstream minirootfs and running:

```sh
apk add --no-cache --no-scripts \
  python3 py3-pip bash nano ca-certificates curl git less coreutils
```

The following files were then added or adjusted for the app:

- `/home/opencode/.bashrc`
- `/home/opencode/.profile`
- `/home/opencode/.local/bin`
- `/etc/profile.d/opencode.sh`
- `/etc/pip.conf` with `break-system-packages = true`
- `/etc/resolv.conf` with public DNS fallback servers
- `/etc/hosts`
- `/sdcard` and `/mnt/sdcard` mount points

The archive is unpacked into the app's private files directory on first use.
Python packages installed by the user go to `/home/opencode/.local`.

## Reproducing the archive

```sh
curl -fLO https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz
mkdir rootfs
tar -xzf alpine-minirootfs-3.25.0-aarch64.tar.gz -C rootfs
proot -0 -r rootfs -b /dev -b /proc -b /sys -w / \
  /sbin/apk add --no-cache --no-scripts \
  python3 py3-pip bash nano ca-certificates curl git less coreutils
# Add the app-specific files listed above, remove caches, then:
tar --numeric-owner --owner=0 --group=0 --sort=name \
  --mtime='UTC 2026-12-11' -cf - -C rootfs . | gzip -9 -n \
  > app/src/main/assets/linux-rootfs.tar.gz.bin
```

Package versions are frozen in the checked-in `PACKAGES.txt`. Alpine package
repositories may serve newer builds, so regenerate and revalidate the asset if
the hash changes.

## Licenses and sources

Alpine packages carry a wide range of licenses, including GPL, LGPL, MIT,
BSD, Apache-2.0, MPL-2.0, PSF and Zlib terms. The package manifest records the
version, license expression, Alpine origin, and upstream URL for every
installed package. License texts for every identifier in the manifest are in
`../licenses/`, including GPL-2.0-only/or-later, GPL-3.0-only/or-later,
LGPL-2.1/3.0, Apache-2.0, MIT, BSD-2/3-Clause, MPL-2.0, PSF-2.0, ISC, X11,
0BSD, Zlib, bzip2-1.0.6, curl, the SQLite blessing, and a public-domain notice.
The same texts are packaged under the APK's `assets/licenses/` directory.

Alpine package sources are available from:

- <https://gitlab.alpinelinux.org/alpine/aports>
- <https://gitlab.alpinelinux.org/alpine/apk-tools>
- Each upstream URL in `PACKAGES.txt`

The bundled archive contains package metadata under `/lib/apk/db/installed`.
