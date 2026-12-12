// language: C++, file: mem_cli.cpp, target: Android NDK / Linux host
// CLI front-end for the memory engine. Outputs JSON for the agent plugin.
// Usage: mem <subcommand> [args...]
// Built as standalone `mem` binary for the agent / shell, and also linked into
// libmemengine.so for JNI.

#include "memengine.h"
#include <cerrno>
#include <climits>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

using namespace memengine;

static void json_escape(const std::string& s, std::string& out) {
    out.push_back('"');
    for (char c : s) {
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out.push_back(c);
                }
        }
    }
    out.push_back('"');
}

static void emit_ok_results(int scan_id, const std::vector<ScanResult>& results) {
    std::string out = "{\"ok\":true";
    if (scan_id >= 0) {
        out += ",\"scan_id\":";
        out += std::to_string(scan_id);
    }
    out += ",\"count\":";
    out += std::to_string(results.size());
    out += ",\"results\":[";
    for (size_t i = 0; i < results.size(); i++) {
        if (i) out += ",";
        out += "{\"address\":\"0x";
        char hex[32];
        snprintf(hex, sizeof(hex), "%lx", (unsigned long)results[i].address);
        out += hex;
        out += "\",\"value\":";
        std::string v;
        json_escape(results[i].value, v);
        out += v;
        out += ",\"region\":";
        std::string r;
        json_escape(results[i].region, r);
        out += r;
        out += "}";
    }
    out += "]}";
    puts(out.c_str());
}

static void emit_ok() {
    puts("{\"ok\":true}");
}

static void emit_error(const std::string& e) {
    std::string out = "{\"ok\":false,\"error\":";
    std::string esc;
    json_escape(e, esc);
    out += esc;
    out += "}";
    puts(out.c_str());
}

static std::string arg(const std::vector<std::string>& args, const std::string& key) {
    for (size_t i = 0; i + 1 < args.size(); i++) {
        if (args[i] == key) return args[i + 1];
    }
    return "";
}

static bool has(const std::vector<std::string>& args, const std::string& key) {
    for (const auto& a : args) if (a == key) return true;
    return false;
}

// Strict parsing: reject "12abc", empty strings and overflow instead of
// silently using atoi()/strtoul() prefixes.
static bool parse_i64(const std::string& s, long long& out) {
    if (s.empty()) return false;
    errno = 0;
    char* end = nullptr;
    long long v = strtoll(s.c_str(), &end, 10);
    if (end == s.c_str() || errno == ERANGE || *end != '\0') return false;
    out = v;
    return true;
}

static bool parse_u64(const std::string& s, unsigned long long& out) {
    if (s.empty()) return false;
    errno = 0;
    char* end = nullptr;
    unsigned long long v = strtoull(s.c_str(), &end, 0);
    if (end == s.c_str() || errno == ERANGE || *end != '\0') return false;
    out = v;
    return true;
}

static bool parse_pid_arg(const std::vector<std::string>& args, int& pid) {
    const std::string s = arg(args, "--pid");
    if (s.empty()) return false;
    long long v = 0;
    if (!parse_i64(s, v) || v <= 0 || v > INT_MAX) return false;
    pid = static_cast<int>(v);
    return true;
}

static bool typed_value(const std::string& type_s, ValueType& t) {
    if (!parse_type_checked(type_s, t)) {
        emit_error("unknown --type '" + type_s +
                   "' (byte|short|dword|qword|float|double|string)");
        return false;
    }
    return true;
}

int mem_main(int argc, char** argv) {
    if (argc < 2) {
        emit_error("usage: mem <processes|regions|attach|detach|scan|fuzzy|refine|results|write|read|dump> ...");
        return 1;
    }
    std::string cmd = argv[1];
    std::vector<std::string> args;
    for (int i = 2; i < argc; i++) args.emplace_back(argv[i]);

    std::string error;

    if (cmd == "processes") {
        auto list = list_processes();
        printf("{\"ok\":true,\"count\":%zu,\"processes\":[", list.size());
        for (size_t i = 0; i < list.size(); i++) {
            if (i) printf(",");
            std::string n, c;
            json_escape(list[i].name, n);
            json_escape(list[i].cmdline, c);
            printf("{\"pid\":%d,\"name\":%s,\"cmdline\":%s}",
                   list[i].pid, n.c_str(), c.c_str());
        }
        printf("]}\n");
        return 0;
    }

    if (cmd == "regions") {
        int pid = 0;
        if (!parse_pid_arg(args, pid)) { emit_error("--pid required (positive integer)"); return 1; }
        auto regs = list_regions(pid);
        if (regs.empty()) { emit_error("no readable memory maps for pid " + std::to_string(pid)); return 1; }
        printf("{\"ok\":true,\"count\":%zu,\"regions\":[", regs.size());
        for (size_t i = 0; i < regs.size(); i++) {
            if (i) printf(",");
            std::string p;
            json_escape(regs[i].path, p);
            printf("{\"start\":\"0x%lx\",\"end\":\"0x%lx\",\"perms\":\"%s\",\"path\":%s}",
                   (unsigned long)regs[i].start, (unsigned long)regs[i].end,
                   regs[i].perms.c_str(), p.c_str());
        }
        printf("]}\n");
        return 0;
    }

    if (cmd == "attach") {
        int pid = 0;
        if (!parse_pid_arg(args, pid)) { emit_error("--pid required (positive integer)"); return 1; }
        std::string mode_s = arg(args, "--mode");
        if (mode_s.empty()) mode_s = "root";
        AttachMode mode;
        if (mode_s == "root") mode = AttachMode::ROOT;
        else if (mode_s == "virtual") mode = AttachMode::VIRTUAL;
        else {
            emit_error("unknown --mode '" + mode_s + "' (root|virtual)");
            return 1;
        }
        if (!attach(pid, mode, error)) { emit_error(error); return 1; }
        printf("{\"ok\":true,\"pid\":%d,\"mode\":\"%s\",\"persistent\":true,"
               "\"state_dir\":", pid, mode_s.c_str());
        std::string esc;
        json_escape(state_dir(), esc);
        printf("%s}\n", esc.c_str());
        return 0;
    }

    if (cmd == "detach") {
        detach();
        emit_ok();
        return 0;
    }

    if (cmd == "scan") {
        if (has(args, "--range")) {
            emit_error("--range scans are not implemented; use scan with --value or fuzzy --state unknown");
            return 1;
        }
        int pid = 0;
        std::string type_s = arg(args, "--type");
        std::string value = arg(args, "--value");
        if (!parse_pid_arg(args, pid) || type_s.empty() || value.empty()) {
            emit_error("--pid --type --value required");
            return 1;
        }
        ValueType t;
        if (!typed_value(type_s, t)) return 1;
        int id = scan_exact(pid, t, value, error);
        if (id < 0) { emit_error(error); return 1; }
        std::vector<ScanResult> results;
        find_results(id, 50, results);
        emit_ok_results(id, results);
        return 0;
    }

    if (cmd == "fuzzy") {
        int pid = 0;
        std::string type_s = arg(args, "--type");
        std::string state_s = arg(args, "--state");
        if (!parse_pid_arg(args, pid) || type_s.empty() || state_s.empty()) {
            emit_error("--pid --type --state required");
            return 1;
        }
        ValueType t;
        if (!typed_value(type_s, t)) return 1;
        ScanMode st;
        if (!parse_state_checked(state_s, st)) {
            emit_error("unknown --state '" + state_s +
                       "' (unknown|changed|unchanged|increased|decreased)");
            return 1;
        }
        int id = fuzzy(pid, t, st, error);
        if (id < 0) { emit_error(error); return 1; }
        std::vector<ScanResult> results;
        find_results(id, 20, results);
        emit_ok_results(id, results);
        return 0;
    }

    if (cmd == "refine") {
        long long sid_ll = 0;
        if (!parse_i64(arg(args, "--scan-id"), sid_ll) || sid_ll <= 0 || sid_ll > INT_MAX) {
            emit_error("--scan-id required (positive integer)");
            return 1;
        }
        int sid = static_cast<int>(sid_ll);
        std::string value = arg(args, "--value");
        std::string state_s = arg(args, "--state");
        if (!value.empty() && !state_s.empty()) {
            emit_error("use either --value or --state, not both");
            return 1;
        }
        int id = -1;
        if (!value.empty()) {
            id = refine_value(sid, value, error);
        } else if (!state_s.empty()) {
            ScanMode st;
            if (!parse_state_checked(state_s, st)) {
                emit_error("unknown --state '" + state_s +
                           "' (changed|unchanged|increased|decreased)");
                return 1;
            }
            id = refine_state(sid, st, error);
        } else {
            emit_error("--value or --state required");
            return 1;
        }
        if (id < 0) { emit_error(error); return 1; }
        std::vector<ScanResult> results;
        find_results(id, 50, results);
        emit_ok_results(id, results);
        return 0;
    }

    if (cmd == "results") {
        long long sid_ll = 0;
        if (!parse_i64(arg(args, "--scan-id"), sid_ll) || sid_ll <= 0 || sid_ll > INT_MAX) {
            emit_error("--scan-id required (positive integer)");
            return 1;
        }
        int sid = static_cast<int>(sid_ll);
        int limit = 50;
        std::string lim = arg(args, "--limit");
        if (!lim.empty()) {
            long long v = 0;
            if (!parse_i64(lim, v) || v <= 0 || v > 20000) {
                emit_error("--limit must be between 1 and 20000");
                return 1;
            }
            limit = static_cast<int>(v);
        }
        std::vector<ScanResult> results;
        if (!find_results(sid, limit, results)) {
            emit_error("unknown scan-id " + std::to_string(sid) +
                       " (sessions are stored under " + state_dir() + ")");
            return 1;
        }
        emit_ok_results(sid, results);
        return 0;
    }

    if (cmd == "write") {
        std::string addr_s = arg(args, "--address");
        std::string type_s = arg(args, "--type");
        std::string value = arg(args, "--value");
        if (addr_s.empty() || type_s.empty() || value.empty()) {
            emit_error("--address --type --value required (optional --pid)");
            return 1;
        }
        unsigned long long addr = 0;
        if (!parse_u64(addr_s, addr)) { emit_error("invalid --address '" + addr_s + "'"); return 1; }
        ValueType t;
        if (!typed_value(type_s, t)) return 1;
        int pid = 0;
        if (has(args, "--pid") && !parse_pid_arg(args, pid)) {
            emit_error("invalid --pid (positive integer)");
            return 1;
        }
        if (!write_value(pid, static_cast<uintptr_t>(addr), t, value, error)) {
            emit_error(error);
            return 1;
        }
        printf("{\"ok\":true,\"address\":\"0x%llx\"}\n", addr);
        return 0;
    }

    if (cmd == "read") {
        std::string addr_s = arg(args, "--address");
        std::string type_s = arg(args, "--type");
        std::string len_s = arg(args, "--length");
        if (addr_s.empty() || type_s.empty()) {
            emit_error("--address --type required (optional --length for string, --pid)");
            return 1;
        }
        unsigned long long read_addr = 0;
        if (!parse_u64(addr_s, read_addr)) { emit_error("invalid --address '" + addr_s + "'"); return 1; }
        ValueType t;
        if (!typed_value(type_s, t)) return 1;
        size_t length = 0;
        if (!len_s.empty()) {
            unsigned long long length_ll = 0;
            if (!parse_u64(len_s, length_ll) || length_ll == 0 || length_ll > 64ULL * 1024 * 1024) {
                emit_error("invalid --length (1..67108864)");
                return 1;
            }
            length = static_cast<size_t>(length_ll);
        }
        int pid = 0;
        if (has(args, "--pid") && !parse_pid_arg(args, pid)) {
            emit_error("invalid --pid (positive integer)");
            return 1;
        }
        std::string out;
        if (!read_value(pid, static_cast<uintptr_t>(read_addr), t, length, out, error)) {
            emit_error(error);
            return 1;
        }
        std::string esc;
        json_escape(out, esc);
        printf("{\"ok\":true,\"address\":\"0x%llx\",\"type\":\"%s\",\"value\":%s}\n",
               read_addr, type_to_string(t).c_str(), esc.c_str());
        return 0;
    }

    if (cmd == "freeze") {
        // A freeze loop only lives as long as the process that started it.
        // The CLI exits immediately, so reporting success here was a lie.
        emit_error("freeze cannot persist across stateless mem CLI calls; "
                   "use the OpenCode mem tool (plugin-managed freeze) or "
                   "libmemengine in a long-lived process. Use `mem write` for a one-shot write.");
        return 1;
    }

    if (cmd == "unfreeze") {
        emit_error("no persistent freeze exists for stateless mem CLI calls; "
                   "use the OpenCode mem tool to stop a plugin-managed freeze.");
        return 1;
    }

    if (cmd == "dump") {
        std::string addr_s = arg(args, "--address");
        std::string len_s = arg(args, "--length");
        std::string out_s = arg(args, "--out");
        if (addr_s.empty() || len_s.empty() || out_s.empty()) {
            emit_error("--address --length --out required (optional --pid)");
            return 1;
        }
        unsigned long long addr = 0, length_ll = 0;
        if (!parse_u64(addr_s, addr)) { emit_error("invalid --address '" + addr_s + "'"); return 1; }
        if (!parse_u64(len_s, length_ll) || length_ll == 0 || length_ll > 64ULL * 1024 * 1024) {
            emit_error("invalid --length (1..67108864)");
            return 1;
        }
        int pid = 0;
        if (has(args, "--pid") && !parse_pid_arg(args, pid)) {
            emit_error("invalid --pid (positive integer)");
            return 1;
        }
        if (!dump(pid, static_cast<uintptr_t>(addr), static_cast<size_t>(length_ll), out_s, error)) {
            emit_error(error);
            return 1;
        }
        printf("{\"ok\":true,\"address\":\"0x%llx\",\"length\":%llu,\"path\":",
               addr, length_ll);
        std::string esc;
        json_escape(out_s, esc);
        printf("%s}\n", esc.c_str());
        return 0;
    }

    emit_error("unknown command: " + cmd);
    return 1;
}

// Standalone entry when built as `mem` binary
#ifndef MEMENGINE_JNI_ONLY
int main(int argc, char** argv) {
    return mem_main(argc, argv);
}
#endif
