/*
 * guestcmd.c - Native ELF dispatcher for OpenCode Termux Linux shims.
 *
 * Each PATH shim ($filesDir/bin/<name>) is a symlink to this executable
 * living in nativeLibraryDir (W^X-safe).  On execve(), the kernel resolves
 * the symlink and runs this binary with argv[0] pointing at the symlink path.
 * We extract argv[0]'s basename, look up the guest command in the same table
 * as LinuxShims.COMMANDS, read proot configuration from OPENCODE_* environment
 * variables, and execve() libproot.so with the full argument vector.
 *
 * Built for aarch64 (arm64-v8a) and shipped in app/src/main/jniLibs/arm64-v8a/.
 *
 * Compile:
 *   aarch64-linux-android-gcc -static -o libguestcmd.so guestcmd.c
 *
 * Note: despite the .so suffix this is a PIE executable, not a shared library.
 * The suffix matches the existing naming convention for native payloads in
 * jniLibs/ (libproot.so, libtermux.so, ...).  It is execve()'d directly.
 */

#include <errno.h>
#include <libgen.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define MAX_ARGS 512
#define MAX_SYMLINKS 40

/* Command table mirrors LinuxShims.COMMANDS exactly. */
static const struct { const char *name; const char *cmd; } COMMANDS[] = {
    {"python",    "/usr/bin/python3"},
    {"python3",   "/usr/bin/python3"},
    {"pip",       "/usr/bin/python3 -m pip"},
    {"pip3",      "/usr/bin/python3 -m pip"},
    {"pkg",       "/home/opencode/.local/bin/pkg"},
    {"bash",      "/bin/bash"},
    {"git",       "/usr/bin/git"},
    {"nano",      "/usr/bin/nano"},
    {"curl",      "/usr/bin/curl"},
    {"wget",      "/usr/bin/wget"},
    {"tar",       "/bin/tar"},
    {"unzip",     "/usr/bin/unzip"},
    {"vi",        "/usr/bin/vi"},
    {"gcc",       "/usr/bin/gcc"},
    {"make",      "/usr/bin/make"},
    {"cmake",     "/usr/bin/cmake"},
    {"node",      "/usr/bin/node"},
    {"nodejs",    "/usr/bin/node"},
    {"npm",       "/usr/bin/npm"},
    {"npx",       "/usr/bin/npx"},
    {"rea-agents", "/usr/bin/rea-agents"},
    {NULL,        NULL}
};

static const char *lookup_command(const char *basename) {
    for (int i = 0; COMMANDS[i].name != NULL; i++) {
        if (strcmp(COMMANDS[i].name, basename) == 0)
            return COMMANDS[i].cmd;
    }
    return NULL;
}

/* Append a strdup'ed argument, keeping room for the final NULL. */
static int push_arg(char *args[], int *ai, const char *value) {
    if (*ai >= MAX_ARGS - 1) return -1;
    char *copy = strdup(value);
    if (!copy) return -1;
    args[(*ai)++] = copy;
    return 0;
}

/* Split a command string into whitespace-separated tokens, appending to args. */
static int split_append(char *args[], int ai, const char *cmd) {
    char buf[4096];
    strncpy(buf, cmd, sizeof(buf) - 1);
    buf[sizeof(buf) - 1] = '\0';
    char *saveptr = NULL;
    char *tok = strtok_r(buf, " \t", &saveptr);
    while (tok != NULL) {
        if (ai >= MAX_ARGS - 1) return ai;
        args[ai++] = strdup(tok);
        tok = strtok_r(NULL, " \t", &saveptr);
    }
    return ai;
}

/* Collapse //, . and .. in an absolute guest path. Result always starts with '/'. */
static void normalize_abs(const char *in, char *out, size_t outsz) {
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s", in);
    char *comps[PATH_MAX / 2];
    int n = 0;
    char *save = NULL;
    for (char *tok = strtok_r(tmp, "/", &save); tok != NULL;
         tok = strtok_r(NULL, "/", &save)) {
        if (strcmp(tok, ".") == 0) continue;
        if (strcmp(tok, "..") == 0) { if (n > 0) n--; continue; }
        comps[n++] = tok;
    }
    size_t off = 0;
    out[0] = '\0';
    for (int i = 0; i < n; i++) {
        int written = snprintf(out + off, outsz - off, "/%s", comps[i]);
        if (written < 0 || (size_t)written >= outsz - off) break;
        off += (size_t)written;
    }
    if (out[0] == '\0') snprintf(out, outsz, "/");
}

/*
 * Resolve a guest path inside the rootfs, following symlinks where absolute
 * targets are rooted at the rootfs (e.g. /usr/bin/wget -> /bin/busybox must
 * resolve to <rootfs>/bin/busybox, not the host's /bin/busybox).
 *
 * Returns 0 when the resolved host path passes access(host, mode).
 */
static int rootfs_resolve(const char *rootfs, const char *guest_path, int mode,
                          char *out, size_t outsz) {
    char current[PATH_MAX];
    snprintf(current, sizeof(current), "%s", guest_path);
    for (int hop = 0; hop <= MAX_SYMLINKS; hop++) {
        char host[PATH_MAX];
        int n = snprintf(host, sizeof(host), "%s%s", rootfs, current);
        if (n < 0 || (size_t)n >= sizeof(host)) return -1;

        struct stat st;
        if (lstat(host, &st) != 0) return -1;
        if (!S_ISLNK(st.st_mode)) {
            if (access(host, mode) != 0) return -1;
            if (out && outsz) snprintf(out, outsz, "%s", host);
            return 0;
        }

        char target[PATH_MAX];
        ssize_t len = readlink(host, target, sizeof(target) - 1);
        if (len < 0) return -1;
        target[len] = '\0';

        char next[PATH_MAX];
        if (target[0] == '/') {
            snprintf(next, sizeof(next), "%s", target);
        } else {
            char dir[PATH_MAX];
            snprintf(dir, sizeof(dir), "%s", current);
            char *slash = strrchr(dir, '/');
            if (slash) *slash = '\0';
            else snprintf(dir, sizeof(dir), "/");
            snprintf(next, sizeof(next), "%s/%s", dir, target);
        }
        normalize_abs(next, current, sizeof(current));
    }
    return -1; /* too many symlinks */
}

static void ensure_dir(const char *path) {
    if (!path || !path[0]) return;
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s", path);
    for (char *p = tmp + 1; *p; p++) {
        if (*p != '/') continue;
        *p = '\0';
        mkdir(tmp, 0700);
        *p = '/';
    }
    mkdir(tmp, 0700);
}

static int is_under(const char *path, const char *base, size_t *prefix_len) {
    size_t n = strlen(base);
    if (n == 0) return 0;
    if (strncmp(path, base, n) != 0) return 0;
    if (path[n] != '/' && path[n] != '\0') return 0;
    *prefix_len = n;
    return 1;
}

/*
 * Map the real host working directory to the guest path used by `proot -w`.
 * The Android shell does not export PWD, and /data/user/0 is a symlink to
 * /data/data, so getcwd() + realpath() of the bind sources is authoritative.
 */
static void guest_cwd(const char *projects, const char *homedir,
                      const char *cachedir, const char *storage,
                      char *out, size_t outsz) {
    char cwd[PATH_MAX];
    if (!getcwd(cwd, sizeof(cwd))) {
        snprintf(out, outsz, "/home/opencode");
        return;
    }

    const char *bases[] = { projects, homedir, cachedir };
    for (int i = 0; i < 3; i++) {
        if (!bases[i] || !bases[i][0]) continue;
        char real[PATH_MAX];
        if (!realpath(bases[i], real)) continue;
        size_t prefix;
        if (is_under(cwd, real, &prefix)) {
            snprintf(out, outsz, "%s%s", bases[i], cwd + prefix);
            return;
        }
    }
    if (storage && storage[0]) {
        char real[PATH_MAX];
        size_t prefix;
        if (realpath(storage, real) && is_under(cwd, real, &prefix)) {
            snprintf(out, outsz, "/sdcard%s", cwd + prefix);
            return;
        }
    }
    snprintf(out, outsz, "/home/opencode");
}

int main(int argc, char *argv[]) {
    if (argc < 1 || !argv[0]) {
        fprintf(stderr, "opencode-termux: no argv[0]\n");
        return 127;
    }

    /* Basename of argv[0] (the symlink path) identifies the command. */
    char pathbuf[PATH_MAX];
    strncpy(pathbuf, argv[0], PATH_MAX - 1);
    pathbuf[PATH_MAX - 1] = '\0';
    char *base = basename(pathbuf);

    const char *guestCmd = lookup_command(base);
    if (!guestCmd) {
        fprintf(stderr, "opencode-termux: unknown command '%s'\n", base);
        return 127;
    }

    /* Configuration from OPENCODE_* environment (set by OpenCodeEnvironment). */
    const char *rootfs = getenv("OPENCODE_ROOTFS");
    const char *proot = getenv("OPENCODE_PROOT");
    const char *loader = getenv("OPENCODE_LOADER");
    const char *tmpdir = getenv("OPENCODE_TMP_DIR");
    const char *storage = getenv("OPENCODE_STORAGE");
    const char *projects = getenv("OPENCODE_PROJECTS");
    const char *homedir = getenv("OPENCODE_HOME");
    const char *cachedir = getenv("OPENCODE_CACHE");

    if (!rootfs || !proot || !loader) {
        fprintf(stderr, "opencode-termux: missing proot configuration\n");
        return 127;
    }

    /* Rootfs must be installed. */
    char marker[PATH_MAX];
    snprintf(marker, sizeof(marker), "%s/.opencode-rootfs-version", rootfs);
    if (access(marker, F_OK) != 0) {
        fprintf(stderr, "Linux environment is not installed yet. "
                "Open the Linux shell in OpenCode Termux once.\n");
        return 127;
    }

    /* Guest executable (first word of guestCmd) must exist in the rootfs. */
    char guestPath[PATH_MAX];
    const char *sp = strchr(guestCmd, ' ');
    size_t glen = sp ? (size_t)(sp - guestCmd) : strlen(guestCmd);
    if (glen >= PATH_MAX) glen = PATH_MAX - 1;
    memcpy(guestPath, guestCmd, glen);
    guestPath[glen] = '\0';

    if (rootfs_resolve(rootfs, guestPath, X_OK, NULL, 0) != 0) {
        fprintf(stderr, "OpenCode Termux: %s is not in the Linux rootfs.\n", guestPath);
        return 127;
    }

    /* proot itself needs its loader and a writable tmp dir on the host side. */
    setenv("PROOT_LOADER", loader, 1);
    if (tmpdir && tmpdir[0]) {
        ensure_dir(tmpdir);
        setenv("PROOT_TMP_DIR", tmpdir, 1);
    }

    /* Build proot argument vector. */
    char *args[MAX_ARGS];
    int ai = 0;
    push_arg(args, &ai, proot);
    push_arg(args, &ai, "--kill-on-exit");
    push_arg(args, &ai, "--link2symlink");
    push_arg(args, &ai, "-0");
    push_arg(args, &ai, "-r");
    push_arg(args, &ai, rootfs);

    /* Working directory: map the real cwd into the mounted guest tree. */
    char workdir[PATH_MAX];
    guest_cwd(projects, homedir, cachedir, storage, workdir, sizeof(workdir));
    push_arg(args, &ai, "-w");
    push_arg(args, &ai, workdir);

    /* Standard binds. */
    push_arg(args, &ai, "-b"); push_arg(args, &ai, "/dev");
    push_arg(args, &ai, "-b"); push_arg(args, &ai, "/proc");
    push_arg(args, &ai, "-b"); push_arg(args, &ai, "/sys");

    const char *same_path[] = { projects, homedir, cachedir };
    for (int i = 0; i < 3; i++) {
        if (!same_path[i] || !same_path[i][0]) continue;
        char binding[PATH_MAX * 2];
        snprintf(binding, sizeof(binding), "%s:%s", same_path[i], same_path[i]);
        push_arg(args, &ai, "-b");
        push_arg(args, &ai, binding);
    }

    if (storage && storage[0]) {
        const char *targets[] = { "/sdcard", "/mnt/sdcard", "/storage/emulated/0" };
        for (int i = 0; i < 3; i++) {
            char binding[PATH_MAX * 2];
            snprintf(binding, sizeof(binding), "%s:%s", storage, targets[i]);
            push_arg(args, &ai, "-b");
            push_arg(args, &ai, binding);
        }
    }

    /* /usr/bin/env -i with a clean guest environment, then the guest command. */
    push_arg(args, &ai, "/usr/bin/env");
    push_arg(args, &ai, "-i");
    push_arg(args, &ai, "HOME=/home/opencode");
    push_arg(args, &ai, "PATH=/home/opencode/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
    push_arg(args, &ai, "TERM=xterm-256color");
    push_arg(args, &ai, "LANG=C.UTF-8");
    push_arg(args, &ai, "LC_ALL=C.UTF-8");
    push_arg(args, &ai, "PIP_BREAK_SYSTEM_PACKAGES=1");
    push_arg(args, &ai, "SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt");
    push_arg(args, &ai, "TMPDIR=/tmp");
    /* Forward REA / analysis env from the host (OpenCode MCP environment block). */
    {
        static const char *forward[] = {
            "GHIDRA_INSTALL_DIR", "JAVA_HOME", "REA_ANALYSIS_PROVIDER",
            "REA_MCP_CLIENT", "REA_MCP_TOOLSET", "REA_PACKAGE_VERSION",
            "ANDROID_SDK_ROOT", "ANDROID_HOME", NULL
        };
        for (int fi = 0; forward[fi]; fi++) {
            const char *val = getenv(forward[fi]);
            if (!val || !val[0]) continue;
            char kv[PATH_MAX];
            if ((size_t)snprintf(kv, sizeof(kv), "%s=%s", forward[fi], val) >= sizeof(kv))
                continue;
            push_arg(args, &ai, kv);
        }
    }

    if (loader && loader[0]) {
        char l[PATH_MAX];
        snprintf(l, sizeof(l), "PROOT_LOADER=%s", loader);
        push_arg(args, &ai, l);
    }

    ai = split_append(args, ai, guestCmd);

    /* Forward original arguments (argv[1..]). */
    for (int i = 1; i < argc; i++) {
        if (ai >= MAX_ARGS - 1) break;
        args[ai++] = argv[i];
    }
    args[ai] = NULL;

    execv(proot, args);
    perror("opencode-termux: execv proot failed");
    return 127;
}
