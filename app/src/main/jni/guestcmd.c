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

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <libgen.h>
#include <limits.h>

#define MAX_ARGS 256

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
    {NULL,        NULL}
};

static const char *lookup_command(const char *basename) {
    for (int i = 0; COMMANDS[i].name != NULL; i++) {
        if (strcmp(COMMANDS[i].name, basename) == 0)
            return COMMANDS[i].cmd;
    }
    return NULL;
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

int main(int argc, char *argv[]) {
    if (argc < 1) {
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

    /* Guest executable (first word of guestCmd) must exist in rootfs. */
    char guestPath[PATH_MAX];
    const char *sp = strchr(guestCmd, ' ');
    size_t glen = sp ? (size_t)(sp - guestCmd) : strlen(guestCmd);
    if (glen >= PATH_MAX) glen = PATH_MAX - 1;
    memcpy(guestPath, guestCmd, glen);
    guestPath[glen] = '\0';

    char guestFull[PATH_MAX];
    snprintf(guestFull, sizeof(guestFull), "%s%s", rootfs, guestPath);
    if (access(guestFull, F_OK) != 0) {
        fprintf(stderr, "OpenCode Termux: %s is not in the Linux rootfs.\n", guestPath);
        return 127;
    }

    /* Build proot argument vector. */
    char *args[MAX_ARGS];
    int ai = 0;
    args[ai++] = (char *)proot;
    args[ai++] = "--kill-on-exit";
    args[ai++] = "--link2symlink";
    args[ai++] = "-0";
    args[ai++] = "-r";
    args[ai++] = (char *)rootfs;

    /* Working directory: prefer $PWD if inside a bound host dir. */
    const char *pwd = getenv("PWD");
    int use_pwd = 0;
    if (pwd) {
        const char *bases[] = {projects, homedir, cachedir};
        for (int i = 0; i < 3; i++) {
            if (bases[i] && (strncmp(pwd, bases[i], strlen(bases[i])) == 0) &&
                (pwd[strlen(bases[i])] == '/' || pwd[strlen(bases[i])] == '\0')) {
                use_pwd = 1;
                break;
            }
        }
    }
    args[ai++] = "-w";
    args[ai++] = use_pwd ? (char *)pwd : (char *)"/home/opencode";

    /* Standard binds. */
    args[ai++] = "-b"; args[ai++] = "/dev";
    args[ai++] = "-b"; args[ai++] = "/proc";
    args[ai++] = "-b"; args[ai++] = "/sys";
    if (projects) { args[ai++] = "-b";
        char b[PATH_MAX]; snprintf(b, sizeof(b), "%s:%s", projects, projects);
        args[ai++] = strdup(b); }
    if (homedir) { args[ai++] = "-b";
        char b[PATH_MAX]; snprintf(b, sizeof(b), "%s:%s", homedir, homedir);
        args[ai++] = strdup(b); }
    if (cachedir) { args[ai++] = "-b";
        char b[PATH_MAX]; snprintf(b, sizeof(b), "%s:%s", cachedir, cachedir);
        args[ai++] = strdup(b); }
    if (storage) {
        args[ai++] = "-b";
        char b1[PATH_MAX]; snprintf(b1, sizeof(b1), "%s:/sdcard", storage);
        args[ai++] = strdup(b1);
        args[ai++] = "-b";
        char b2[PATH_MAX]; snprintf(b2, sizeof(b2), "%s:/mnt/sdcard", storage);
        args[ai++] = strdup(b2);
        args[ai++] = "-b";
        char b3[PATH_MAX]; snprintf(b3, sizeof(b3), "%s:/storage/emulated/0", storage);
        args[ai++] = strdup(b3);
    }

    /* /usr/bin/env -i with clean environment, then guest command. */
    args[ai++] = "/usr/bin/env";
    args[ai++] = "-i";
    args[ai++] = "HOME=/home/opencode";
    args[ai++] = "PATH=/home/opencode/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    args[ai++] = "TERM=xterm-256color";
    args[ai++] = "LANG=C.UTF-8";
    args[ai++] = "LC_ALL=C.UTF-8";
    args[ai++] = "PIP_BREAK_SYSTEM_PACKAGES=1";
    args[ai++] = "SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt";
    if (tmpdir) {
        char t[PATH_MAX]; snprintf(t, sizeof(t), "TMPDIR=%s", tmpdir);
        args[ai++] = strdup(t);
    }
    if (loader) {
        char l[PATH_MAX]; snprintf(l, sizeof(l), "PROOT_LOADER=%s", loader);
        args[ai++] = strdup(l);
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
