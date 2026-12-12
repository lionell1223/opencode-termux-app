// language: C++, file: memengine.cpp, target: Android NDK arm64 / Linux, C++17
// Root backend: process_vm_readv/writev with /proc/<pid>/mem fallback.
// Pattern mirrors KittyMemoryEx (EK_MEM_OP_SYSCALL + IO). Full KittyMemoryEx
// is vendored under third_party/KittyMemoryEx for progressive replacement.
// Virtual mode: non-ptrace attach via process_vm_/proc/pid/mem (same-UID / visible PID).

#include "memengine.h"

#include <sys/uio.h>
#include <sys/ptrace.h>
#include <sys/wait.h>
#include <unistd.h>
#include <fcntl.h>
#include <dirent.h>
#include <errno.h>
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <cmath>
#include <fstream>
#include <sstream>
#include <algorithm>
#include <chrono>

namespace memengine {

namespace {

std::mutex g_mu;
int g_attached_pid = -1;
AttachMode g_mode = AttachMode::ROOT;
int g_next_scan_id = 1;
std::map<int, ScanSession> g_sessions;
std::map<uintptr_t, std::unique_ptr<FreezeEntry>> g_freezes;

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
    try {
        switch (t) {
            case ValueType::BYTE: {
                int v = std::stoi(s);
                uint8_t b = static_cast<uint8_t>(v);
                out.assign(&b, &b + 1);
                return true;
            }
            case ValueType::SHORT: {
                int v = std::stoi(s);
                int16_t w = static_cast<int16_t>(v);
                out.resize(2);
                memcpy(out.data(), &w, 2);
                return true;
            }
            case ValueType::DWORD: {
                long v = std::stol(s);
                int32_t d = static_cast<int32_t>(v);
                out.resize(4);
                memcpy(out.data(), &d, 4);
                return true;
            }
            case ValueType::QWORD: {
                long long v = std::stoll(s);
                int64_t q = static_cast<int64_t>(v);
                out.resize(8);
                memcpy(out.data(), &q, 8);
                return true;
            }
            case ValueType::FLOAT: {
                float f = std::stof(s);
                out.resize(4);
                memcpy(out.data(), &f, 4);
                return true;
            }
            case ValueType::DOUBLE: {
                double d = std::stod(s);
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
    } catch (...) {
        return false;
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
            snprintf(buf, sizeof(buf), "%g", v);
            return buf;
        }
        case ValueType::DOUBLE: {
            double v;
            memcpy(&v, data, 8);
            snprintf(buf, sizeof(buf), "%g", v);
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

// Chunked exact scan over readable maps
int do_exact_scan(int pid, ValueType type, const std::vector<uint8_t>& needle,
                  std::vector<ScanResult>& out, std::string& error) {
    if (needle.empty()) {
        error = "empty search value";
        return -1;
    }
    auto regions = parse_maps(pid);
    if (regions.empty()) {
        error = "no readable maps (SELinux denial, PID gone, or non-root)";
        return -1;
    }
    const size_t chunk = 1 * 1024 * 1024;
    std::vector<uint8_t> buf(chunk + needle.size());
    int hits = 0;
    const int max_hits = 20000; // hard cap like GG

    for (const auto& reg : regions) {
        uintptr_t addr = reg.start;
        while (addr < reg.end && hits < max_hits) {
            size_t to_read = std::min(chunk, static_cast<size_t>(reg.end - addr));
            if (!read_mem(pid, addr, buf.data(), to_read)) {
                addr += to_read;
                continue;
            }
            for (size_t off = 0; off + needle.size() <= to_read; ) {
                if (memcmp(buf.data() + off, needle.data(), needle.size()) == 0) {
                    ScanResult sr;
                    sr.address = addr + off;
                    sr.value = format_value(type, buf.data() + off, needle.size());
                    sr.region = reg.path;
                    out.push_back(sr);
                    hits++;
                    off += needle.size();
                } else {
                    off += 1;
                }
            }
            addr += to_read;
        }
    }
    return 0;
}

} // anon

// --- public API -----------------------------------------------------------

ValueType parse_type(const std::string& s) {
    std::string t = s;
    std::transform(t.begin(), t.end(), t.begin(), ::tolower);
    if (t == "byte" || t == "i8" || t == "u8") return ValueType::BYTE;
    if (t == "short" || t == "i16" || t == "u16" || t == "word") return ValueType::SHORT;
    if (t == "dword" || t == "int" || t == "i32" || t == "u32") return ValueType::DWORD;
    if (t == "qword" || t == "long" || t == "i64" || t == "u64") return ValueType::QWORD;
    if (t == "float" || t == "f32") return ValueType::FLOAT;
    if (t == "double" || t == "f64") return ValueType::DOUBLE;
    if (t == "string" || t == "str" || t == "utf8") return ValueType::STRING;
    return ValueType::DWORD;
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
    std::string t = s;
    std::transform(t.begin(), t.end(), t.begin(), ::tolower);
    if (t == "unknown") return ScanMode::FUZZY_UNKNOWN;
    if (t == "changed") return ScanMode::FUZZY_CHANGED;
    if (t == "unchanged") return ScanMode::FUZZY_UNCHANGED;
    if (t == "increased") return ScanMode::FUZZY_INCREASED;
    if (t == "decreased") return ScanMode::FUZZY_DECREASED;
    return ScanMode::FUZZY_UNKNOWN;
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
    error.clear();
    return true;
}

void detach() {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_attached_pid > 0) {
        ptrace(PTRACE_DETACH, g_attached_pid, nullptr, nullptr);
        g_attached_pid = -1;
    }
    for (auto& kv : g_freezes) {
        kv.second->active = false;
        if (kv.second->worker.joinable()) kv.second->worker.join();
    }
    g_freezes.clear();
}

int scan_exact(int pid, ValueType type, const std::string& value, std::string& error) {
    std::vector<uint8_t> needle;
    if (!parse_numeric(type, value, needle)) {
        error = "cannot parse value for type";
        return -1;
    }
    std::vector<ScanResult> results;
    if (do_exact_scan(pid, type, needle, results, error) != 0) return -1;
    std::lock_guard<std::mutex> lock(g_mu);
    int id = g_next_scan_id++;
    ScanSession s;
    s.id = id;
    s.pid = pid;
    s.type = type;
    s.results = std::move(results);
    g_sessions[id] = std::move(s);
    return id;
}

int scan_range(int pid, ValueType type, const std::string& min_v,
               const std::string& max_v, std::string& error) {
    // Simplified: only support numeric range via exact for now; full range
    // requires value comparison during scan. Documented limitation.
    error = "range scan not fully implemented in v1; use exact or fuzzy";
    (void)pid; (void)type; (void)min_v; (void)max_v;
    return -1;
}

int fuzzy(int pid, ValueType type, ScanMode state, std::string& error) {
    if (state != ScanMode::FUZZY_UNKNOWN) {
        error = "first fuzzy pass must be --state unknown; then refine";
        return -1;
    }
    // Unknown: collect all candidates of that size (capped)
    auto regions = parse_maps(pid);
    if (regions.empty()) {
        error = "no readable maps";
        return -1;
    }
    size_t sz = type_size(type);
    if (sz == 0) {
        error = "fuzzy not supported for string";
        return -1;
    }
    std::vector<ScanResult> results;
    const int max_hits = 50000;
    const size_t chunk = 1 * 1024 * 1024;
    std::vector<uint8_t> buf(chunk);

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
            for (size_t off = 0; off + sz <= to_read; off += sz) {
                ScanResult sr;
                sr.address = addr + off;
                sr.value = format_value(type, buf.data() + off, sz);
                sr.region = reg.path;
                results.push_back(sr);
                if ((int)results.size() >= max_hits) break;
            }
            addr += to_read;
        }
    }
    std::lock_guard<std::mutex> lock(g_mu);
    int id = g_next_scan_id++;
    ScanSession s;
    s.id = id;
    s.pid = pid;
    s.type = type;
    s.results = std::move(results);
    g_sessions[id] = std::move(s);
    return id;
}

int refine_value(int scan_id, const std::string& value, std::string& error) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_sessions.find(scan_id);
    if (it == g_sessions.end()) {
        error = "unknown scan-id";
        return -1;
    }
    auto& sess = it->second;
    std::vector<uint8_t> needle;
    if (!parse_numeric(sess.type, value, needle)) {
        error = "parse error";
        return -1;
    }
    std::vector<ScanResult> kept;
    size_t sz = needle.size();
    std::vector<uint8_t> buf(sz);
    for (const auto& r : sess.results) {
        if (!read_mem(sess.pid, r.address, buf.data(), sz)) continue;
        if (memcmp(buf.data(), needle.data(), sz) == 0) {
            ScanResult nr = r;
            nr.value = format_value(sess.type, buf.data(), sz);
            kept.push_back(nr);
        }
    }
    sess.results = std::move(kept);
    return scan_id;
}

int refine_state(int scan_id, ScanMode state, std::string& error) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_sessions.find(scan_id);
    if (it == g_sessions.end()) {
        error = "unknown scan-id";
        return -1;
    }
    auto& sess = it->second;
    size_t sz = type_size(sess.type);
    if (sz == 0) {
        error = "refine state not for string";
        return -1;
    }
    std::vector<ScanResult> kept;
    std::vector<uint8_t> buf(sz);
    for (const auto& r : sess.results) {
        if (!read_mem(sess.pid, r.address, buf.data(), sz)) continue;
        std::string cur = format_value(sess.type, buf.data(), sz);
        bool keep = false;
        try {
            if (state == ScanMode::FUZZY_CHANGED)
                keep = (cur != r.value);
            else if (state == ScanMode::FUZZY_UNCHANGED)
                keep = (cur == r.value);
            else if (state == ScanMode::FUZZY_INCREASED) {
                if (sess.type == ValueType::FLOAT || sess.type == ValueType::DOUBLE)
                    keep = std::stod(cur) > std::stod(r.value);
                else
                    keep = std::stoll(cur) > std::stoll(r.value);
            } else if (state == ScanMode::FUZZY_DECREASED) {
                if (sess.type == ValueType::FLOAT || sess.type == ValueType::DOUBLE)
                    keep = std::stod(cur) < std::stod(r.value);
                else
                    keep = std::stoll(cur) < std::stoll(r.value);
            }
        } catch (...) {
            keep = false;
        }
        if (keep) {
            ScanResult nr = r;
            nr.value = cur;
            kept.push_back(nr);
        }
    }
    sess.results = std::move(kept);
    return scan_id;
}

std::vector<ScanResult> get_results(int scan_id, int limit) {
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_sessions.find(scan_id);
    if (it == g_sessions.end()) return {};
    auto& r = it->second.results;
    if (limit <= 0 || limit >= (int)r.size()) return r;
    return std::vector<ScanResult>(r.begin(), r.begin() + limit);
}

bool write_value(uintptr_t address, ValueType type, const std::string& value,
                 std::string& error) {
    int pid = g_attached_pid;
    if (pid <= 0) {
        error = "not attached";
        return false;
    }
    std::vector<uint8_t> bytes;
    if (!parse_numeric(type, value, bytes)) {
        error = "parse error";
        return false;
    }
    if (!write_mem(pid, address, bytes.data(), bytes.size())) {
        error = "write failed (SELinux, non-writable, or PID gone)";
        return false;
    }
    return true;
}

bool read_value(uintptr_t address, ValueType type, size_t length,
                std::string& out, std::string& error) {
    int pid = g_attached_pid;
    if (pid <= 0) {
        error = "not attached";
        return false;
    }
    size_t sz = type == ValueType::STRING ? length : type_size(type);
    if (sz == 0) sz = length;
    std::vector<uint8_t> buf(sz);
    if (!read_mem(pid, address, buf.data(), sz)) {
        error = "read failed";
        return false;
    }
    out = format_value(type, buf.data(), sz);
    return true;
}

bool freeze(uintptr_t address, ValueType type, const std::string& value,
            int interval_ms, std::string& error) {
    int pid = g_attached_pid;
    if (pid <= 0) {
        error = "not attached";
        return false;
    }
    if (interval_ms < 20) interval_ms = 100;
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
    ValueType capt_type = type;
    std::string capt_val = value;
    int capt_iv = interval_ms;
    uintptr_t capt_addr = address;
    entry->worker = std::thread([capt_pid, capt_addr, capt_type, capt_val, capt_iv, e = entry.get()]() {
        while (e->active.load()) {
            std::string err;
            // best-effort write without global lock
            std::vector<uint8_t> bytes;
            if (parse_numeric(capt_type, capt_val, bytes)) {
                write_mem(capt_pid, capt_addr, bytes.data(), bytes.size());
            }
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

bool dump(uintptr_t address, size_t length, const std::string& out_path,
          std::string& error) {
    int pid = g_attached_pid;
    if (pid <= 0) {
        error = "not attached";
        return false;
    }
    if (length == 0 || length > 64 * 1024 * 1024) {
        error = "invalid length";
        return false;
    }
    std::vector<uint8_t> buf(length);
    if (!read_mem(pid, address, buf.data(), length)) {
        error = "read failed";
        return false;
    }
    FILE* f = fopen(out_path.c_str(), "wb");
    if (!f) {
        error = "cannot open output file";
        return false;
    }
    fwrite(buf.data(), 1, length, f);
    fclose(f);
    return true;
}

} // namespace memengine
