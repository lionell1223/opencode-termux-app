// language: C++, file: memengine.h, target: Android NDK arm64, C++17
// GameGuardian-style memory engine facade. Root backend uses process_vm_* /
// /proc/pid/mem (KittyMemoryEx pattern). Virtual backend is a stub for in-process
// ActivityThread host (VirtualApp-style) — see FEATURE.md.
#pragma once

#include <cstdint>
#include <string>
#include <vector>
#include <map>
#include <mutex>
#include <atomic>
#include <thread>
#include <optional>

namespace memengine {

enum class ValueType {
    BYTE, SHORT, DWORD, QWORD, FLOAT, DOUBLE, STRING
};

enum class ScanMode {
    EXACT, RANGE, FUZZY_UNKNOWN, FUZZY_CHANGED, FUZZY_UNCHANGED,
    FUZZY_INCREASED, FUZZY_DECREASED
};

enum class AttachMode {
    ROOT,   // external PID via ptrace / process_vm
    VIRTUAL // in-process virtual space (stub)
};

struct ProcessInfo {
    int pid;
    std::string name;
    std::string cmdline;
};

struct MemRegion {
    uintptr_t start;
    uintptr_t end;
    std::string perms;
    std::string path;
};

struct ScanResult {
    uintptr_t address;
    std::string value;   // string form of current value
    std::string region;  // path or [anon]
};

struct ScanSession {
    int id;
    int pid;
    ValueType type;
    std::vector<ScanResult> results;
    std::vector<uint8_t> prev_snapshot; // for fuzzy compare (simplified)
};

struct FreezeEntry {
    uintptr_t address;
    ValueType type;
    std::string value;
    int interval_ms;
    std::atomic<bool> active{true};
    std::thread worker;
};

// --- Public API (also exposed via JNI / CLI) ---

std::vector<ProcessInfo> list_processes();
std::vector<MemRegion> list_regions(int pid);
bool attach(int pid, AttachMode mode, std::string& error);
void detach();

// Returns scan_id (>=0) or -1 on error. error filled on failure.
int scan_exact(int pid, ValueType type, const std::string& value,
               std::string& error);
int scan_range(int pid, ValueType type, const std::string& min_v,
               const std::string& max_v, std::string& error);
int fuzzy(int pid, ValueType type, ScanMode state, std::string& error);
int refine_value(int scan_id, const std::string& value, std::string& error);
int refine_state(int scan_id, ScanMode state, std::string& error);

std::vector<ScanResult> get_results(int scan_id, int limit = 50);
bool write_value(uintptr_t address, ValueType type, const std::string& value,
                 std::string& error);
bool read_value(uintptr_t address, ValueType type, size_t length,
                std::string& out, std::string& error);
bool freeze(uintptr_t address, ValueType type, const std::string& value,
            int interval_ms, std::string& error);
bool unfreeze(uintptr_t address, std::string& error);
bool dump(uintptr_t address, size_t length, const std::string& out_path,
          std::string& error);

// Helpers
ValueType parse_type(const std::string& s);
std::string type_to_string(ValueType t);
ScanMode parse_state(const std::string& s);

} // namespace memengine
