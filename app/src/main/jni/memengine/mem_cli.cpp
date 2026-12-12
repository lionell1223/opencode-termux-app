// language: C++, file: mem_cli.cpp, target: Android NDK / Linux host
// CLI front-end for the memory engine. Outputs JSON matching tools/mem_tool.json.
// Usage: mem <subcommand> [args...]
// Built as standalone `mem` binary for the agent / shell, and also linked into
// libmemengine.so for JNI.

#include "memengine.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <sstream>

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

int mem_main(int argc, char** argv) {
    if (argc < 2) {
        emit_error("usage: mem <processes|regions|attach|scan|fuzzy|refine|results|write|read|freeze|unfreeze|dump> ...");
        return 1;
    }
    std::string cmd = argv[1];
    std::vector<std::string> args;
    for (int i = 2; i < argc; i++) args.emplace_back(argv[i]);

    std::string error;

    if (cmd == "processes") {
        auto list = list_processes();
        std::string out = "{\"ok\":true,\"results\":[";
        for (size_t i = 0; i < list.size(); i++) {
            if (i) out += ",";
            out += "{\"address\":\""; // reuse schema field loosely
            out += std::to_string(list[i].pid);
            out += "\",\"value\":";
            std::string n;
            json_escape(list[i].name, n);
            out += n;
            out += ",\"region\":";
            std::string c;
            json_escape(list[i].cmdline, c);
            out += c;
            out += "}";
        }
        out += "]}";
        // Better shape for processes:
        printf("{\"ok\":true,\"processes\":[");
        for (size_t i = 0; i < list.size(); i++) {
            if (i) printf(",");
            std::string n, c;
            json_escape(list[i].name, n);
            json_escape(list[i].cmdline, c);
            printf("{\"pid\":%d,\"name\":%s,\"cmdline\":%s}", list[i].pid, n.c_str(), c.c_str());
        }
        printf("]}\n");
        return 0;
    }

    if (cmd == "regions") {
        int pid = atoi(arg(args, "--pid").c_str());
        if (pid <= 0) { emit_error("--pid required"); return 1; }
        auto regs = list_regions(pid);
        printf("{\"ok\":true,\"regions\":[");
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
        int pid = atoi(arg(args, "--pid").c_str());
        std::string mode_s = arg(args, "--mode");
        if (pid <= 0) { emit_error("--pid required"); return 1; }
        AttachMode mode = (mode_s == "virtual") ? AttachMode::VIRTUAL : AttachMode::ROOT;
        if (!attach(pid, mode, error)) { emit_error(error); return 1; }
        emit_ok();
        return 0;
    }

    if (cmd == "scan") {
        int pid = atoi(arg(args, "--pid").c_str());
        std::string type_s = arg(args, "--type");
        std::string value = arg(args, "--value");
        if (pid <= 0 || type_s.empty() || value.empty()) {
            emit_error("--pid --type --value required");
            return 1;
        }
        ValueType t = parse_type(type_s);
        // ensure attached
        if (!attach(pid, AttachMode::ROOT, error)) {
            // may already be attached
        }
        int id = scan_exact(pid, t, value, error);
        if (id < 0) { emit_error(error); return 1; }
        auto results = get_results(id, 50);
        emit_ok_results(id, results);
        return 0;
    }

    if (cmd == "fuzzy") {
        int pid = atoi(arg(args, "--pid").c_str());
        std::string type_s = arg(args, "--type");
        std::string state_s = arg(args, "--state");
        if (pid <= 0 || type_s.empty() || state_s.empty()) {
            emit_error("--pid --type --state required");
            return 1;
        }
        ValueType t = parse_type(type_s);
        ScanMode st = parse_state(state_s);
        attach(pid, AttachMode::ROOT, error);
        int id = fuzzy(pid, t, st, error);
        if (id < 0) { emit_error(error); return 1; }
        auto results = get_results(id, 20);
        emit_ok_results(id, results);
        return 0;
    }

    if (cmd == "refine") {
        int sid = atoi(arg(args, "--scan-id").c_str());
        std::string value = arg(args, "--value");
        std::string state_s = arg(args, "--state");
        if (sid <= 0) { emit_error("--scan-id required"); return 1; }
        int id = -1;
        if (!value.empty()) {
            id = refine_value(sid, value, error);
        } else if (!state_s.empty()) {
            id = refine_state(sid, parse_state(state_s), error);
        } else {
            emit_error("--value or --state required");
            return 1;
        }
        if (id < 0) { emit_error(error); return 1; }
        auto results = get_results(id, 50);
        emit_ok_results(id, results);
        return 0;
    }

    if (cmd == "results") {
        int sid = atoi(arg(args, "--scan-id").c_str());
        int limit = 50;
        std::string lim = arg(args, "--limit");
        if (!lim.empty()) limit = atoi(lim.c_str());
        if (sid <= 0) { emit_error("--scan-id required"); return 1; }
        auto results = get_results(sid, limit);
        emit_ok_results(sid, results);
        return 0;
    }

    if (cmd == "write") {
        std::string addr_s = arg(args, "--address");
        std::string type_s = arg(args, "--type");
        std::string value = arg(args, "--value");
        if (addr_s.empty() || type_s.empty() || value.empty()) {
            emit_error("--address --type --value required");
            return 1;
        }
        uintptr_t addr = strtoull(addr_s.c_str(), nullptr, 0);
        if (!write_value(addr, parse_type(type_s), value, error)) {
            emit_error(error);
            return 1;
        }
        emit_ok();
        return 0;
    }

    if (cmd == "read") {
        std::string addr_s = arg(args, "--address");
        std::string type_s = arg(args, "--type");
        std::string len_s = arg(args, "--length");
        if (addr_s.empty() || type_s.empty()) {
            emit_error("--address --type required");
            return 1;
        }
        uintptr_t addr = strtoull(addr_s.c_str(), nullptr, 0);
        size_t length = len_s.empty() ? 0 : strtoul(len_s.c_str(), nullptr, 0);
        std::string out;
        if (!read_value(addr, parse_type(type_s), length, out, error)) {
            emit_error(error);
            return 1;
        }
        std::string esc;
        json_escape(out, esc);
        printf("{\"ok\":true,\"value\":%s}\n", esc.c_str());
        return 0;
    }

    if (cmd == "freeze") {
        std::string addr_s = arg(args, "--address");
        std::string type_s = arg(args, "--type");
        std::string value = arg(args, "--value");
        std::string iv_s = arg(args, "--interval");
        if (addr_s.empty() || type_s.empty() || value.empty()) {
            emit_error("--address --type --value required");
            return 1;
        }
        int iv = iv_s.empty() ? 200 : atoi(iv_s.c_str());
        uintptr_t addr = strtoull(addr_s.c_str(), nullptr, 0);
        if (!freeze(addr, parse_type(type_s), value, iv, error)) {
            emit_error(error);
            return 1;
        }
        emit_ok();
        return 0;
    }

    if (cmd == "unfreeze") {
        std::string addr_s = arg(args, "--address");
        if (addr_s.empty()) { emit_error("--address required"); return 1; }
        uintptr_t addr = strtoull(addr_s.c_str(), nullptr, 0);
        if (!unfreeze(addr, error)) { emit_error(error); return 1; }
        emit_ok();
        return 0;
    }

    if (cmd == "dump") {
        std::string addr_s = arg(args, "--address");
        std::string len_s = arg(args, "--length");
        std::string out_s = arg(args, "--out");
        if (addr_s.empty() || len_s.empty() || out_s.empty()) {
            emit_error("--address --length --out required");
            return 1;
        }
        uintptr_t addr = strtoull(addr_s.c_str(), nullptr, 0);
        size_t length = strtoul(len_s.c_str(), nullptr, 0);
        if (!dump(addr, length, out_s, error)) { emit_error(error); return 1; }
        emit_ok();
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
