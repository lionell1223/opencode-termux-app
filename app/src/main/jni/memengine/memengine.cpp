// language: C++, file: memengine.cpp, target: Android NDK arm64 / Linux, C++17
// Root backend: process_vm_readv/writev with /proc/<pid>/mem fallback.
// Pattern mirrors KittyMemoryEx (EK_MEM_OP_SYSCALL + IO). Full KittyMemoryEx
// is vendored under third_party/KittyMemoryEx for progressive replacement.
// Virtual mode: non-ptrace attach via process_vm_/proc/pid/mem (same-UID / visible PID).

#include "memengine.h"

#include <sys/uio.h>
#include <sys/ptrace.h>
#include <sys/wait.h>
#include <sys/stat.h>
#include <sys/file.h>
#include <unistd.h>
#include <fcntl.h>
#include <dirent.h>
#include <errno.h>
#include <signal.h>
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <cmath>
#include <cctype>
#include <ctime>
#include <limits>
#include <set>
#include <fstream>
#include <sstream>
#include <algorithm>
#include <chrono>
#include <memory>

namespace memengine {

namespace {

std::mutex g_mu;
int g_attached_pid = -1;
AttachMode g_mode = AttachMode::ROOT;
int g_next_scan_id = 1;
std::map<int, ScanSession> g_sessions;
std::map<uintptr_t, std::unique_ptr<FreezeEntry>> g_freezes;

// FreezeEntry owns a joinable thread. If the map is destroyed while a worker
// is still running, std::thread's destructor calls std::terminate. This
// destructor runs before the map (declared after it) and stops every worker.
struct FreezeReaper {
    ~FreezeReaper() {
        for (auto& kv : g_freezes) {
            kv.second->active = false;
            if (kv.second->worker.joinable()) kv.second->worker.join();
        }
    }
};
FreezeReaper g_reaper;

// --- persistent scan sessions --------------------------------------------
// The `mem` CLI is a fresh process per invocation, so scan ids and sessions
// cannot live only in process memory. Sessions are serialized under
// $MEM_STATE_DIR, $XDG_STATE_HOME/opencode-mem, or ~/.local/state/opencode-mem.

constexpr uint32_t kSessionMagic = 0x4D454D53; // "MEMS"
constexpr uint32_t kSessionVersion = 2;
constexpr uint32_t kMaxSessionResults = 200000;
constexpr uint32_t kMaxFieldBytes = 1024 * 1024;

struct SessionHeader {
    uint32_t magic;
    uint32_t version;
    int32_t id;
    int32_t pid;
    int32_t type;
    uint32_t count;
};

bool mkdir_p(const std::string& path) {
    if (path.empty()) return false;
    std::string current;
    for (size_t i = 0; i < path.size(); ++i) {
        current.push_back(path[i]);
        if (path[i] != '/' && i + 1 != path.size()) continue;
        if (current == "/" || current.empty()) continue;
        if (mkdir(current.c_str(), 0700) != 0 && errno != EEXIST) return false;
    }
    return true;
}

std::string pick_state_dir() {
    std::vector<std::string> candidates;
    if (const char* v = getenv("MEM_STATE_DIR")) {
        if (*v) candidates.emplace_back(v);
    }
    if (const char* v = getenv("XDG_STATE_HOME")) {
        if (*v) candidates.emplace_back(std::string(v) + "/opencode-mem");
    }
    if (const char* v = getenv("HOME")) {
        if (*v) candidates.emplace_back(std::string(v) + "/.local/state/opencode-mem");
    }
    if (const char* v = getenv("TMPDIR")) {
        if (*v) candidates.emplace_back(std::string(v) + "/opencode-mem");
    }
    candidates.emplace_back("./.opencode-mem");

    for (const auto& dir : candidates) {
        if (!mkdir_p(dir)) continue;
        if (access(dir.c_str(), W_OK) == 0) return dir;
    }
    return "./.opencode-mem";
}

std::string session_path(int scan_id) {
    return state_dir() + "/scan-" + std::to_string(scan_id) + ".bin";
}

std::string freeze_pid_path(uintptr_t address) {
    char buf[32];
    snprintf(buf, sizeof(buf), "%lx", (unsigned long)address);
    return state_dir() + "/freeze-" + buf + ".pid";
}

// --- persistent attach ----------------------------------------------------
// A CLI invocation is a new process, so g_attached_pid cannot survive between
// `mem attach` and `mem read`. The last verified target is stored on disk;
// read/write/freeze/dump fall back to it when --pid is omitted.

std::string attached_path() {
    return state_dir() + "/attached";
}

int load_attached_pid() {
    std::ifstream in(attached_path());
    long pid = -1;
    if (!(in >> pid) || pid <= 0) return -1;
    char path[32];
    snprintf(path, sizeof(path), "/proc/%ld", pid);
    if (access(path, F_OK) != 0) {
        unlink(attached_path().c_str());
        return -1;
    }
    return static_cast<int>(pid);
}

void save_attached_pid(int pid) {
    const std::string path = attached_path();
    const std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "w");
    if (!f) return;
    fprintf(f, "%d\n", pid);
    if (fclose(f) == 0) rename(tmp.c_str(), path.c_str());
    else unlink(tmp.c_str());
}

void clear_attached_pid() {
    unlink(attached_path().c_str());
}

int resolve_pid(int explicit_pid) {
    if (explicit_pid > 0) return explicit_pid;
    if (g_attached_pid > 0) return g_attached_pid;
    return load_attached_pid();
}

bool target_alive(int pid) {
    if (pid <= 0) return false;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/maps", pid);
    return access(path, R_OK) == 0;
}

bool save_session(const ScanSession& s) {
    const std::string path = session_path(s.id);
    const std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f) return false;

    SessionHeader h{kSessionMagic, kSessionVersion, s.id, s.pid,
                    static_cast<int32_t>(s.type),
                    static_cast<uint32_t>(s.results.size())};
    bool ok = fwrite(&h, sizeof(h), 1, f) == 1;
    for (const auto& r : s.results) {
        if (!ok) break;
        uint64_t address = static_cast<uint64_t>(r.address);
        uint32_t value_len = static_cast<uint32_t>(r.value.size());
        uint32_t region_len = static_cast<uint32_t>(r.region.size());
        uint32_t raw_len = static_cast<uint32_t>(r.raw.size());
        ok = fwrite(&address, sizeof(address), 1, f) == 1 &&
             fwrite(&value_len, sizeof(value_len), 1, f) == 1 &&
             (value_len == 0 || fwrite(r.value.data(), 1, value_len, f) == value_len) &&
             fwrite(&region_len, sizeof(region_len), 1, f) == 1 &&
             (region_len == 0 || fwrite(r.region.data(), 1, region_len, f) == region_len) &&
             fwrite(&raw_len, sizeof(raw_len), 1, f) == 1 &&
             (raw_len == 0 || fwrite(r.raw.data(), 1, raw_len, f) == raw_len);
    }
    if (fclose(f) != 0) ok = false;
    if (ok && rename(tmp.c_str(), path.c_str()) != 0) ok = false;
    if (!ok) unlink(tmp.c_str());
    return ok;
}

bool load_session(int scan_id, ScanSession& s) {
    const std::string path = session_path(scan_id);
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;

    SessionHeader h{};
    if (fread(&h, sizeof(h), 1, f) != 1 || h.magic != kSessionMagic ||
        h.version != kSessionVersion || h.id != scan_id ||
        h.count > kMaxSessionResults) {
        fclose(f);
        return false;
    }
    s.id = h.id;
    s.pid = h.pid;
    s.type = static_cast<ValueType>(h.type);
    s.results.clear();
    s.results.reserve(h.count);
    for (uint32_t i = 0; i < h.count; ++i) {
        ScanResult r;
        uint64_t address = 0;
        uint32_t value_len = 0, region_len = 0, raw_len = 0;
        if (fread(&address, sizeof(address), 1, f) != 1 ||
            fread(&value_len, sizeof(value_len), 1, f) != 1 ||
            value_len > kMaxFieldBytes) {
            fclose(f);
            return false;
        }
        r.address = static_cast<uintptr_t>(address);
        r.value.resize(value_len);
        if (fread(r.value.data(), 1, value_len, f) != value_len ||
            fread(&region_len, sizeof(region_len), 1, f) != 1 ||
            region_len > kMaxFieldBytes) {
            fclose(f);
            return false;
        }
        r.region.resize(region_len);
        if (fread(r.region.data(), 1, region_len, f) != region_len ||
            fread(&raw_len, sizeof(raw_len), 1, f) != 1 ||
            raw_len > kMaxFieldBytes) {
            fclose(f);
            return false;
        }
        r.raw.resize(raw_len);
        if (fread(r.raw.data(), 1, raw_len, f) != raw_len) {
            fclose(f);
            return false;
        }
        s.results.push_back(std::move(r));
    }
    fclose(f);
    return true;
}

// Caller must hold g_mu.
ScanSession* find_session_locked(int scan_id) {
    auto it = g_sessions.find(scan_id);
    if (it != g_sessions.end()) return &it->second;
    ScanSession loaded;
    if (!load_session(scan_id, loaded)) return nullptr;
    auto inserted = g_sessions.emplace(scan_id, std::move(loaded));
    return &inserted.first->second;
}

int alloc_scan_id() {
    const std::string path = state_dir() + "/next-id";
    int fd = open(path.c_str(), O_CREAT | O_RDWR, 0600);
    if (fd < 0) return g_next_scan_id++;
    if (flock(fd, LOCK_EX) != 0) {
        close(fd);
        return g_next_scan_id++;
    }
    char buf[32] = {};
    ssize_t n = pread(fd, buf, sizeof(buf) - 1, 0);
    long value = 1;
    if (n > 0) {
        char* end = nullptr;
        long parsed = strtol(buf, &end, 10);
        if (end != buf && parsed > 0) value = parsed;
    }
    long next = value + 1;
    if (ftruncate(fd, 0) == 0) {
        std::string text = std::to_string(next);
        pwrite(fd, text.data(), text.size(), 0);
    }
    flock(fd, LOCK_UN);
    close(fd);
    return static_cast<int>(value);
}

int alloc_fresh_scan_id() {
    // next-id can be lost while session files survive (state dir cleanup race),
    // so skip ids that already have a session file.
    for (int attempt = 0; attempt < 1000; ++attempt) {
        int id = alloc_scan_id();
        if (access(session_path(id).c_str(), F_OK) != 0) return id;
    }
    return alloc_scan_id();
}

bool protected_pid(pid_t pid) {
    if (pid <= 0) return true;
    char path[64], comm[128] = {};
    snprintf(path, sizeof(path), "/proc/%d/comm", pid);
    FILE* f = fopen(path, "r");
    if (!f) return false;
    if (fgets(comm, sizeof(comm), f)) {
        size_t n = strlen(comm);
        if (n && comm[n - 1] == '\n') comm[n - 1] = 0;
    }
    fclose(f);
    static const std::set<std::string> kProtected = {
        "init", "zygote", "zygote64", "system_server", "surfaceflinger",
        "servicemanager", "vold", "installd", "dex2oat", "debuggerd", "adbd"
    };
    return kProtected.count(comm) != 0;
}

// --- low-level read/write -------------------------------------------------

ssize_t process_vm_read(pid_t pid, uintptr_t addr, void* buf, size_t len) {
    struct iovec local{buf, len};
    struct iovec remote{reinterpret_cast<void*>(addr), len};
    return process_vm_readv(pid, &local, 1, &remote, 1, 0);
}

ssize_t process_vm_write(pid_t pid, uintptr_t addr, const void* buf, size_t len) {
    struct iovec local{const_cast<void*>(buf), len};
    struct iovec remote{reinterpret_cast<void*>(addr), len};
    return process_vm_writev(pid, &local, 1, &remote, 1, 0);
}

ssize_t mem_file_read(pid_t pid, uintptr_t addr, void* buf, size_t len) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    ssize_t n = pread(fd, buf, len, static_cast<off_t>(addr));
    close(fd);
    return n;
}

ssize_t mem_file_write(pid_t pid, uintptr_t addr, const void* buf, size_t len) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", pid);
    int fd = open(path, O_RDWR);
    if (fd < 0) return -1;
    ssize_t n = pwrite(fd, buf, len, static_cast<off_t>(addr));
    close(fd);
    return n;
}

bool read_mem(pid_t pid, uintptr_t addr, void* buf, size_t len) {
    if (process_vm_read(pid, addr, buf, len) == static_cast<ssize_t>(len))
        return true;
    return mem_file_read(pid, addr, buf, len) == static_cast<ssize_t>(len);
}

bool write_mem(pid_t pid, uintptr_t addr, const void* buf, size_t len) {
    if (process_vm_write(pid, addr, buf, len) == static_cast<ssize_t>(len))
        return true;
    return mem_file_write(pid, addr, buf, len) == static_cast<ssize_t>(len);
}

size_t type_size(ValueType t) {
    switch (t) {
        case ValueType::BYTE:   return 1;
        case ValueType::SHORT:  return 2;
        case ValueType::DWORD:  return 4;
        case ValueType::QWORD:  return 8;
        case ValueType::FLOAT:  return 4;
        case ValueType::DOUBLE: return 8;
        case ValueType::STRING: return 0; // variable
    }
    return 0;
}

bool parse_numeric(ValueType t, const std::string& s, std::vector<uint8_t>& out) {
    out.clear();
    if (s.empty()) return false;

    auto parse_signed = [&](long long& v) -> bool {
        errno = 0;
        char* end = nullptr;
        long long x = strtoll(s.c_str(), &end, 0);
        if (end == s.c_str() || errno == ERANGE) return false;
        while (*end == ' ' || *end == '\t' || *end == '\n' || *end == '\r') ++end;
        if (*end != '\0') return false;
        v = x;
        return true;
    };
    auto parse_unsigned = [&](unsigned long long& v) -> bool {
        errno = 0;
        char* end = nullptr;
        unsigned long long x = strtoull(s.c_str(), &end, 0);
        if (end == s.c_str() || errno == ERANGE) return false;
        while (*end == ' ' || *end == '\t' || *end == '\n' || *end == '\r') ++end;
        if (*end != '\0') return false;
        v = x;
        return true;
    };

    switch (t) {
        case ValueType::BYTE: {
            long long v = 0;
            if (!parse_signed(v) || v < -128 || v > 255) return false;
            uint8_t b = static_cast<uint8_t>(v);
            out.assign(&b, &b + 1);
            return true;
        }
        case ValueType::SHORT: {
            long long v = 0;
            if (!parse_signed(v) || v < -32768 || v > 65535) return false;
            int16_t w = static_cast<int16_t>(v);
            out.resize(2);
            memcpy(out.data(), &w, 2);
            return true;
        }
        case ValueType::DWORD: {
            long long v = 0;
            if (!parse_signed(v) || v < std::numeric_limits<int32_t>::min() ||
                v > static_cast<long long>(std::numeric_limits<uint32_t>::max())) {
                return false;
            }
            int32_t d = static_cast<int32_t>(v);
            out.resize(4);
            memcpy(out.data(), &d, 4);
            return true;
        }
        case ValueType::QWORD: {
            uint64_t q = 0;
            if (s[0] == '-') {
                long long v = 0;
                if (!parse_signed(v)) return false;
                q = static_cast<uint64_t>(v);
            } else {
                unsigned long long v = 0;
                if (!parse_unsigned(v)) return false;
                q = static_cast<uint64_t>(v);
            }
            out.resize(8);
            memcpy(out.data(), &q, 8);
            return true;
        }
        case ValueType::FLOAT: {
            errno = 0;
            char* end = nullptr;
            float f = strtof(s.c_str(), &end);
            if (end == s.c_str() || errno == ERANGE || !std::isfinite(f)) return false;
            while (*end == ' ' || *end == '\t' || *end == '\n' || *end == '\r') ++end;
            if (*end != '\0') return false;
            out.resize(4);
            memcpy(out.data(), &f, 4);
            return true;
        }
        case ValueType::DOUBLE: {
            errno = 0;
            char* end = nullptr;
            double d = strtod(s.c_str(), &end);
            if (end == s.c_str() || errno == ERANGE || !std::isfinite(d)) return false;
            while (*end == ' ' || *end == '\t' || *end == '\n' || *end == '\r') ++end;
            if (*end != '\0') return false;
            out.resize(8);
            memcpy(out.data(), &d, 8);
            return true;
        }
        case ValueType::STRING: {
            out.assign(s.begin(), s.end());
            out.push_back(0);
            return true;
        }
    }
    return false;
}

std::string format_value(ValueType t, const uint8_t* data, size_t len) {
    char buf[64];
    switch (t) {
        case ValueType::BYTE:
            snprintf(buf, sizeof(buf), "%u", data[0]);
            return buf;
        case ValueType::SHORT: {
            int16_t v;
            memcpy(&v, data, 2);
            snprintf(buf, sizeof(buf), "%d", v);
            return buf;
        }
        case ValueType::DWORD: {
            int32_t v;
            memcpy(&v, data, 4);
            snprintf(buf, sizeof(buf), "%d", v);
            return buf;
        }
        case ValueType::QWORD: {
            int64_t v;
            memcpy(&v, data, 8);
            snprintf(buf, sizeof(buf), "%lld", (long long)v);
            return buf;
        }
        case ValueType::FLOAT: {
            float v;
            memcpy(&v, data, 4);
            // 9 significant digits round-trips a float; %g used to hide
            // changes below 1e-6 and broke refine changed/unchanged.
            snprintf(buf, sizeof(buf), "%.9g", v);
            return buf;
        }
        case ValueType::DOUBLE: {
            double v;
            memcpy(&v, data, 8);
            snprintf(buf, sizeof(buf), "%.17g", v);
            return buf;
        }
        case ValueType::STRING:
            return std::string(reinterpret_cast<const char*>(data),
                               strnlen(reinterpret_cast<const char*>(data), len));
    }
    return "";
}

std::vector<MemRegion> parse_maps(int pid) {
    std::vector<MemRegion> regions;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/maps", pid);
    std::ifstream in(path);
    if (!in) return regions;
    std::string line;
    while (std::getline(in, line)) {
        // addr-addr perms offset dev inode path
        uintptr_t start = 0, end = 0;
        char perms[8] = {};
        char rest[512] = {};
        if (sscanf(line.c_str(), "%lx-%lx %7s %*s %*s %*s %511[^\n]",
                   &start, &end, perms, rest) < 3)
            continue;
        // only readable
        if (perms[0] != 'r') continue;
        MemRegion r;
        r.start = start;
        r.end = end;
        r.perms = perms;
        // trim path
        std::string p(rest);
        size_t i = p.find_first_not_of(" \t");
        r.path = (i == std::string::npos) ? "[anon]" : p.substr(i);
        regions.push_back(r);
    }
    return regions;
}

// Chunked exact scan over readable maps. Reads overlap by needle.size()-1
// bytes so a value straddling a 1 MiB chunk boundary is still found.
int do_exact_scan(int pid, ValueType type, const std::vector<uint8_t>& needle,
                  std::vector<ScanResult>& out, std::string& error) {
    if (needle.empty()) {
        error = "empty search value";
        return -1;
    }
    if (needle.size() > 64 * 1024) {
        error = "search value too long (max 65536 bytes)";
        return -1;
    }
    auto regions = parse_maps(pid);
    if (regions.empty()) {
        error = "no readable maps (SELinux denial, PID gone, or non-root)";
        return -1;
    }
    const size_t chunk = 1 * 1024 * 1024;
    const size_t overlap = needle.size() - 1;
    std::vector<uint8_t> buf(chunk + overlap);
    int hits = 0;
    const int max_hits = 20000; // hard cap like GG
    bool read_any = false;

    for (const auto& reg : regions) {
        uintptr_t addr = reg.start;
        while (addr < reg.end && hits < max_hits) {
            const size_t remaining = static_cast<size_t>(reg.end - addr);
            const size_t to_read = std::min(chunk + overlap, remaining);
            if (!read_mem(pid, addr, buf.data(), to_read)) {
                addr += std::min(chunk, remaining);
                continue;
            }
            read_any = true;
            // Scan every start in the first `chunk` bytes; the overlap bytes
            // after it only complete a needle that straddles the boundary.
            // On the final chunk, scan every start that fits in the bytes read.
            const bool last = remaining <= chunk;
            const size_t start_limit = last ? to_read : chunk;
            for (size_t off = 0; off < start_limit && off + needle.size() <= to_read; ) {
                if (memcmp(buf.data() + off, needle.data(), needle.size()) == 0) {
                    ScanResult sr;
                    sr.address = addr + off;
                    sr.value = format_value(type, buf.data() + off, needle.size());
                    sr.region = reg.path;
                    sr.raw.assign(buf.begin() + off, buf.begin() + off + needle.size());
                    out.push_back(std::move(sr));
                    hits++;
                    off += needle.size();
                } else {
                    off += 1;
                }
            }
            addr += std::min(chunk, remaining);
        }
    }
    if (!read_any) {
        error = "memory read failed for every map (permission denied, SELinux, or PID gone)";
        return -1;
    }
    return 0;
}

// Compare two raw values of the same type. Returns -1/0/1 for current vs
// previous. Signed for short/dword/qword to match format_value; unsigned for
// byte because format_value prints byte as %u.
int compare_typed(ValueType t, const uint8_t* cur, const uint8_t* prev) {
    switch (t) {
        case ValueType::BYTE: {
            uint8_t a = cur[0], b = prev[0];
            return (a > b) - (a < b);
        }
        case ValueType::SHORT: {
            int16_t a, b;
            memcpy(&a, cur, 2);
            memcpy(&b, prev, 2);
            return (a > b) - (a < b);
        }
        case ValueType::DWORD: {
            int32_t a, b;
            memcpy(&a, cur, 4);
            memcpy(&b, prev, 4);
            return (a > b) - (a < b);
        }
        case ValueType::QWORD: {
            int64_t a, b;
            memcpy(&a, cur, 8);
            memcpy(&b, prev, 8);
            return (a > b) - (a < b);
        }
        case ValueType::FLOAT: {
            float a, b;
            memcpy(&a, cur, 4);
            memcpy(&b, prev, 4);
            if (std::isnan(a) || std::isnan(b)) return 0;
            return (a > b) - (a < b);
        }
        case ValueType::DOUBLE: {
            double a, b;
            memcpy(&a, cur, 8);
            memcpy(&b, prev, 8);
            if (std::isnan(a) || std::isnan(b)) return 0;
            return (a > b) - (a < b);
        }
        case ValueType::STRING:
            break;
    }
    return 0;
}

} // anon

// --- public API -----------------------------------------------------------

ValueType parse_type(const std::string& s) {
    ValueType t = ValueType::DWORD;
    return parse_type_checked(s, t) ? t : ValueType::DWORD;
}

bool parse_type_checked(const std::string& s, ValueType& out) {
    std::string t = s;
    std::transform(t.begin(), t.end(), t.begin(), ::tolower);
    if (t == "byte" || t == "i8" || t == "u8") { out = ValueType::BYTE; return true; }
    if (t == "short" || t == "i16" || t == "u16" || t == "word") { out = ValueType::SHORT; return true; }
    if (t == "dword" || t == "int" || t == "i32" || t == "u32") { out = ValueType::DWORD; return true; }
    if (t == "qword" || t == "long" || t == "i64" || t == "u64") { out = ValueType::QWORD; return true; }
    if (t == "float" || t == "f32") { out = ValueType::FLOAT; return true; }
    if (t == "double" || t == "f64") { out = ValueType::DOUBLE; return true; }
    if (t == "string" || t == "str" || t == "utf8") { out = ValueType::STRING; return true; }
    return false;
}

std::string state_dir() {
    static const std::string dir = pick_state_dir();
    return dir;
}

std::string type_to_string(ValueType t) {
    switch (t) {
        case ValueType::BYTE: return "byte";
        case ValueType::SHORT: return "short";
        case ValueType::DWORD: return "dword";
        case ValueType::QWORD: return "qword";
        case ValueType::FLOAT: return "float";
        case ValueType::DOUBLE: return "double";
        case ValueType::STRING: return "string";
    }
    return "dword";
}

ScanMode parse_state(const std::string& s) {
    ScanMode st = ScanMode::FUZZY_UNKNOWN;
    return parse_state_checked(s, st) ? st : ScanMode::FUZZY_UNKNOWN;
}

bool parse_state_checked(const std::string& s, ScanMode& out) {
    std::string t = s;
    std::transform(t.begin(), t.end(), t.begin(), ::tolower);
    if (t == "unknown") { out = ScanMode::FUZZY_UNKNOWN; return true; }
    if (t == "changed") { out = ScanMode::FUZZY_CHANGED; return true; }
    if (t == "unchanged") { out = ScanMode::FUZZY_UNCHANGED; return true; }
    if (t == "increased") { out = ScanMode::FUZZY_INCREASED; return true; }
    if (t == "decreased") { out = ScanMode::FUZZY_DECREASED; return true; }
    return false;
}

std::vector<ProcessInfo> list_processes() {
    std::vector<ProcessInfo> out;
    DIR* d = opendir("/proc");
    if (!d) return out;
    struct dirent* ent;
    while ((ent = readdir(d)) != nullptr) {
        if (ent->d_type != DT_DIR) continue;
        char* end = nullptr;
        long pid = strtol(ent->d_name, &end, 10);
        if (!end || *end != '\0' || pid <= 0) continue;
        ProcessInfo pi;
        pi.pid = static_cast<int>(pid);
        char path[64], buf[256];
        snprintf(path, sizeof(path), "/proc/%d/comm", pi.pid);
        FILE* f = fopen(path, "r");
        if (f) {
            if (fgets(buf, sizeof(buf), f)) {
                size_t n = strlen(buf);
                if (n && buf[n - 1] == '\n') buf[n - 1] = 0;
                pi.name = buf;
            }
            fclose(f);
        }
        snprintf(path, sizeof(path), "/proc/%d/cmdline", pi.pid);
        f = fopen(path, "r");
        if (f) {
            size_t n = fread(buf, 1, sizeof(buf) - 1, f);
            buf[n] = 0;
            for (size_t i = 0; i < n; i++) if (buf[i] == 0) buf[i] = ' ';
            pi.cmdline = buf;
            fclose(f);
        }
        out.push_back(pi);
    }
    closedir(d);
    std::sort(out.begin(), out.end(),
              [](const ProcessInfo& a, const ProcessInfo& b) { return a.pid < b.pid; });
    return out;
}

std::vector<MemRegion> list_regions(int pid) {
    return parse_maps(pid);
}

bool attach(int pid, AttachMode mode, std::string& error) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (pid <= 0) {
        error = "invalid pid";
        return false;
    }
    if (protected_pid(pid)) {
        error = "refusing to attach to a protected system process (pid " +
                std::to_string(pid) + ")";
        return false;
    }
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/maps", pid);
    if (access(path, R_OK) != 0) {
        error = "cannot open /proc/" + std::to_string(pid) +
                "/maps (permission denied — need root, same-UID virtual container, "
                "or a process visible to this app). Do not use setenforce 0.";
        return false;
    }

    // Probe one readable byte from first r-- map so we know process_vm / mem works.
    auto regions = parse_maps(pid);
    bool io_ok = false;
    if (!regions.empty()) {
        uint8_t probe = 0;
        io_ok = read_mem(pid, regions[0].start, &probe, 1);
    }
    if (!io_ok) {
        // Try /proc/pid/mem open alone
        snprintf(path, sizeof(path), "/proc/%d/mem", pid);
        int fd = open(path, O_RDONLY);
        if (fd >= 0) {
            close(fd);
            io_ok = true;
        }
    }
    if (!io_ok) {
        error = "maps visible but memory read failed for pid " + std::to_string(pid) +
                ". On non-root, the target must share UID with this app (true virtual "
                "space / same-app process) or the device must allow process_vm_readv.";
        return false;
    }

    // Root mode: best-effort PTRACE_ATTACH for consistency. Virtual mode skips ptrace
    // (many containers and Yama policies block it; process_vm is enough for scan/write).
    if (mode == AttachMode::ROOT) {
        if (ptrace(PTRACE_ATTACH, pid, nullptr, nullptr) == 0) {
            int status = 0;
            waitpid(pid, &status, 0);
            ptrace(PTRACE_CONT, pid, nullptr, nullptr);
        }
    }

    g_attached_pid = pid;
    g_mode = mode;
    save_attached_pid(pid);
    error.clear();
    return true;
}

void detach() {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_attached_pid > 0) {
        // VIRTUAL mode never used ptrace; detaching would target an
        // unrelated process that happens to have the same pid later.
        if (g_mode == AttachMode::ROOT) {
            ptrace(PTRACE_DETACH, g_attached_pid, nullptr, nullptr);
        }
        g_attached_pid = -1;
    }
    clear_attached_pid();
    for (auto& kv : g_freezes) {
        kv.second->active = false;
        if (kv.second->worker.joinable()) kv.second->worker.join();
    }
    g_freezes.clear();
}

int scan_exact(int pid, ValueType type, const std::string& value, std::string& error) {
    if (pid <= 0) {
        error = "invalid pid";
        return -1;
    }
    std::vector<uint8_t> needle;
    if (!parse_numeric(type, value, needle)) {
        error = "cannot parse value for type " + type_to_string(type);
        return -1;
    }
    std::vector<ScanResult> results;
    if (do_exact_scan(pid, type, needle, results, error) != 0) return -1;

    int id = alloc_fresh_scan_id();
    ScanSession s;
    s.id = id;
    s.pid = pid;
    s.type = type;
    s.results = std::move(results);

    std::lock_guard<std::mutex> lock(g_mu);
    if (!save_session(s)) {
        error = "cannot save scan session under " + state_dir();
        return -1;
    }
    g_sessions[id] = std::move(s);
    return id;
}

int scan_range(int pid, ValueType type, const std::string& min_v,
               const std::string& max_v, std::string& error) {
    // Full range comparison is not implemented yet. Report it instead of
    // silently running an exact scan with the wrong semantics.
    error = "range scan not implemented; use exact scan or fuzzy unknown+refine";
    (void)pid; (void)type; (void)min_v; (void)max_v;
    return -1;
}

int fuzzy(int pid, ValueType type, ScanMode state, std::string& error) {
    if (pid <= 0) {
        error = "invalid pid";
        return -1;
    }
    if (state != ScanMode::FUZZY_UNKNOWN) {
        error = "first fuzzy pass must be --state unknown; then refine";
        return -1;
    }
    size_t sz = type_size(type);
    if (sz == 0) {
        error = "fuzzy not supported for string";
        return -1;
    }
    // Unknown: collect all candidates of that size (capped)
    auto regions = parse_maps(pid);
    if (regions.empty()) {
        error = "no readable maps";
        return -1;
    }
    std::vector<ScanResult> results;
    const int max_hits = 50000;
    const size_t chunk = 1 * 1024 * 1024;
    std::vector<uint8_t> buf(chunk);
    bool read_any = false;

    for (const auto& reg : regions) {
        if ((int)results.size() >= max_hits) break;
        // Prefer anonymous / heap-like regions for speed
        if (reg.path.find("dalvik") != std::string::npos) continue;
        uintptr_t addr = reg.start;
        while (addr + sz <= reg.end && (int)results.size() < max_hits) {
            size_t to_read = std::min(chunk, static_cast<size_t>(reg.end - addr));
            to_read = (to_read / sz) * sz;
            if (to_read < sz) break;
            if (!read_mem(pid, addr, buf.data(), to_read)) {
                addr += to_read;
                continue;
            }
            read_any = true;
            for (size_t off = 0; off + sz <= to_read; off += sz) {
                ScanResult sr;
                sr.address = addr + off;
                sr.value = format_value(type, buf.data() + off, sz);
                sr.region = reg.path;
                sr.raw.assign(buf.begin() + off, buf.begin() + off + sz);
                results.push_back(std::move(sr));
                if ((int)results.size() >= max_hits) break;
            }
            addr += to_read;
        }
    }
    if (!read_any) {
        error = "memory read failed for every map (permission denied, SELinux, or PID gone)";
        return -1;
    }

    int id = alloc_fresh_scan_id();
    ScanSession s;
    s.id = id;
    s.pid = pid;
    s.type = type;
    s.results = std::move(results);

    std::lock_guard<std::mutex> lock(g_mu);
    if (!save_session(s)) {
        error = "cannot save scan session under " + state_dir();
        return -1;
    }
    g_sessions[id] = std::move(s);
    return id;
}

int refine_value(int scan_id, const std::string& value, std::string& error) {
    std::lock_guard<std::mutex> lock(g_mu);
    ScanSession* sess = find_session_locked(scan_id);
    if (!sess) {
        error = "unknown scan-id " + std::to_string(scan_id);
        return -1;
    }
    if (!target_alive(sess->pid)) {
        error = "target pid " + std::to_string(sess->pid) +
                " is no longer running; start a new scan";
        return -1;
    }
    std::vector<uint8_t> needle;
    if (!parse_numeric(sess->type, value, needle)) {
        error = "cannot parse value for type " + type_to_string(sess->type);
        return -1;
    }
    std::vector<ScanResult> kept;
    size_t sz = needle.size();
    std::vector<uint8_t> buf(sz);
    for (const auto& r : sess->results) {
        if (!read_mem(sess->pid, r.address, buf.data(), sz)) continue;
        if (memcmp(buf.data(), needle.data(), sz) == 0) {
            ScanResult nr = r;
            nr.value = format_value(sess->type, buf.data(), sz);
            nr.raw.assign(buf.begin(), buf.end());
            kept.push_back(std::move(nr));
        }
    }

    ScanSession updated = *sess;
    updated.results = kept;
    if (!save_session(updated)) {
        error = "cannot save refined scan session under " + state_dir();
        return -1;
    }
    sess->results = std::move(kept);
    return scan_id;
}

int refine_state(int scan_id, ScanMode state, std::string& error) {
    std::lock_guard<std::mutex> lock(g_mu);
    ScanSession* sess = find_session_locked(scan_id);
    if (!sess) {
        error = "unknown scan-id " + std::to_string(scan_id);
        return -1;
    }
    if (!target_alive(sess->pid)) {
        error = "target pid " + std::to_string(sess->pid) +
                " is no longer running; start a new scan";
        return -1;
    }
    size_t sz = type_size(sess->type);
    if (sz == 0) {
        error = "refine state not for string";
        return -1;
    }
    if (state != ScanMode::FUZZY_CHANGED && state != ScanMode::FUZZY_UNCHANGED &&
        state != ScanMode::FUZZY_INCREASED && state != ScanMode::FUZZY_DECREASED) {
        error = "refine --state must be changed, unchanged, increased or decreased";
        return -1;
    }

    std::vector<ScanResult> kept;
    std::vector<uint8_t> cur(sz);
    for (const auto& r : sess->results) {
        if (!read_mem(sess->pid, r.address, cur.data(), sz)) continue;

        // Previous raw bytes give lossless comparisons. Older sessions or
        // missing raw fall back to parsing the stored formatted value.
        std::vector<uint8_t> prev;
        if (r.raw.size() == sz) {
            prev = r.raw;
        } else if (!parse_numeric(sess->type, r.value, prev) || prev.size() != sz) {
            continue;
        }

        bool keep = false;
        if (state == ScanMode::FUZZY_CHANGED) {
            keep = memcmp(cur.data(), prev.data(), sz) != 0;
        } else if (state == ScanMode::FUZZY_UNCHANGED) {
            keep = memcmp(cur.data(), prev.data(), sz) == 0;
        } else {
            int cmp = compare_typed(sess->type, cur.data(), prev.data());
            if (state == ScanMode::FUZZY_INCREASED) keep = cmp > 0;
            else keep = cmp < 0;
        }

        if (keep) {
            ScanResult nr = r;
            nr.value = format_value(sess->type, cur.data(), sz);
            nr.raw.assign(cur.begin(), cur.end());
            kept.push_back(std::move(nr));
        }
    }

    ScanSession updated = *sess;
    updated.results = kept;
    if (!save_session(updated)) {
        error = "cannot save refined scan session under " + state_dir();
        return -1;
    }
    sess->results = std::move(kept);
    return scan_id;
}

std::vector<ScanResult> get_results(int scan_id, int limit) {
    std::vector<ScanResult> out;
    find_results(scan_id, limit, out);
    return out;
}

bool find_results(int scan_id, int limit, std::vector<ScanResult>& out) {
    std::lock_guard<std::mutex> lock(g_mu);
    ScanSession* sess = find_session_locked(scan_id);
    if (!sess) return false;
    const auto& r = sess->results;
    if (limit <= 0 || limit >= static_cast<int>(r.size())) {
        out = r;
    } else {
        out.assign(r.begin(), r.begin() + limit);
    }
    return true;
}

bool write_value(int pid, uintptr_t address, ValueType type, const std::string& value,
                 std::string& error) {
    pid = resolve_pid(pid);
    if (pid <= 0) {
        error = "not attached: pass --pid or run mem attach --pid <pid> first";
        return false;
    }
    if (protected_pid(pid)) {
        error = "refusing to write to a protected system process (pid " +
                std::to_string(pid) + ")";
        return false;
    }
    std::vector<uint8_t> bytes;
    if (!parse_numeric(type, value, bytes)) {
        error = "cannot parse value for type " + type_to_string(type);
        return false;
    }
    if (!write_mem(pid, address, bytes.data(), bytes.size())) {
        error = "write failed (SELinux, non-writable page, or PID gone)";
        return false;
    }
    return true;
}

bool read_value(int pid, uintptr_t address, ValueType type, size_t length,
                std::string& out, std::string& error) {
    pid = resolve_pid(pid);
    if (pid <= 0) {
        error = "not attached: pass --pid or run mem attach --pid <pid> first";
        return false;
    }
    size_t sz = type == ValueType::STRING ? length : type_size(type);
    if (sz == 0) {
        error = "length is required for string reads";
        return false;
    }
    if (sz > 64 * 1024 * 1024) {
        error = "read length too large (max 64 MiB)";
        return false;
    }
    std::vector<uint8_t> buf(sz);
    if (!read_mem(pid, address, buf.data(), sz)) {
        error = "read failed at 0x" + [&] {
            char hex[32];
            snprintf(hex, sizeof(hex), "%lx", (unsigned long)address);
            return std::string(hex);
        }() + " (SELinux, unmapped page, or PID gone)";
        return false;
    }
    out = format_value(type, buf.data(), sz);
    return true;
}

bool freeze(int pid, uintptr_t address, ValueType type, const std::string& value,
            int interval_ms, std::string& error) {
    pid = resolve_pid(pid);
    if (pid <= 0) {
        error = "not attached: pass --pid or run mem attach --pid <pid> first";
        return false;
    }
    if (protected_pid(pid)) {
        error = "refusing to freeze a protected system process (pid " +
                std::to_string(pid) + ")";
        return false;
    }
    std::vector<uint8_t> bytes;
    if (!parse_numeric(type, value, bytes)) {
        error = "cannot parse value for type " + type_to_string(type);
        return false;
    }
    if (interval_ms < 20) interval_ms = 20;
    std::lock_guard<std::mutex> lock(g_mu);
    // stop existing
    auto it = g_freezes.find(address);
    if (it != g_freezes.end()) {
        it->second->active = false;
        if (it->second->worker.joinable()) it->second->worker.join();
        g_freezes.erase(it);
    }
    auto entry = std::make_unique<FreezeEntry>();
    entry->address = address;
    entry->type = type;
    entry->value = value;
    entry->interval_ms = interval_ms;
    entry->active = true;
    int capt_pid = pid;
    uintptr_t capt_addr = address;
    int capt_iv = interval_ms;
    entry->worker = std::thread([capt_pid, capt_addr, capt_iv, bytes = std::move(bytes),
                                 e = entry.get()]() {
        while (e->active.load()) {
            write_mem(capt_pid, capt_addr, bytes.data(), bytes.size());
            std::this_thread::sleep_for(std::chrono::milliseconds(capt_iv));
        }
    });
    g_freezes[address] = std::move(entry);
    return true;
}

bool unfreeze(uintptr_t address, std::string& error) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_freezes.find(address);
    if (it == g_freezes.end()) {
        error = "no freeze at address";
        return false;
    }
    it->second->active = false;
    if (it->second->worker.joinable()) it->second->worker.join();
    g_freezes.erase(it);
    return true;
}

bool dump(int pid, uintptr_t address, size_t length, const std::string& out_path,
          std::string& error) {
    pid = resolve_pid(pid);
    if (pid <= 0) {
        error = "not attached: pass --pid or run mem attach --pid <pid> first";
        return false;
    }
    if (length == 0 || length > 64 * 1024 * 1024) {
        error = "invalid length (1..67108864 bytes)";
        return false;
    }
    std::vector<uint8_t> buf(length);
    if (!read_mem(pid, address, buf.data(), length)) {
        error = "read failed";
        return false;
    }
    FILE* f = fopen(out_path.c_str(), "wb");
    if (!f) {
        error = "cannot open output file " + out_path;
        return false;
    }
    size_t written = fwrite(buf.data(), 1, length, f);
    int closed = fclose(f);
    if (written != length || closed != 0) {
        error = "short write to " + out_path;
        return false;
    }
    return true;
}

} // namespace memengine
