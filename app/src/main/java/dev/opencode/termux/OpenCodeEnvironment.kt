package dev.opencode.termux

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files

/**
 * Prepares the private OpenCode home and validates the native executable shipped in
 * applicationInfo.nativeLibraryDir.
 */
object OpenCodeEnvironment {
    const val BINARY_NAME = "libopencode.so"
    const val SHIM_NAME = "libopencode-crhandler.so"
    const val MIN_TESTED_API = Build.VERSION_CODES.P

    data class Prepared(
        val home: File,
        val projects: File,
        val tmp: File,
        val run: File,
        val bin: File,
        val usrBin: File,
        val nativeLibraryDir: File?,
        val binary: File?,
        val shim: File?,
        val fatalIssues: List<String>,
        val warnings: List<String>
    ) {
        val isReady: Boolean get() = fatalIssues.isEmpty()

        fun environment(context: Context): Array<String> {
            val nativeDir = nativeLibraryDir?.absolutePath ?: ""
            val filesDir = context.filesDir
            val cacheDir = context.cacheDir
            val rootfs = File(filesDir, "linux/rootfs")
            val proot = File(nativeLibraryDir, LinuxEnvironment.PROOT_NAME)
            val loader = File(nativeLibraryDir, LinuxEnvironment.LOADER_NAME)
            val tmpLinux = File(cacheDir, "linux-tmp")
            val storage = StorageAccess.storageRoot(context)
            val env = mutableListOf(
                "HOME=${home.absolutePath}",
                "TMPDIR=${tmp.absolutePath}",
                "XDG_CONFIG_HOME=${File(home, ".config").absolutePath}",
                "XDG_DATA_HOME=${File(home, ".local/share").absolutePath}",
                "OPENCODE_DB=${File(home, ".local/share/opencode/opencode.db").absolutePath}",
                "XDG_STATE_HOME=${File(home, ".local/state").absolutePath}",
                "XDG_CACHE_HOME=${File(home, ".cache").absolutePath}",
                "XDG_RUNTIME_DIR=${run.absolutePath}",
                "TERM=xterm-256color",
                "COLORTERM=truecolor",
                // BUG 6: shims live only in $filesDir/bin; $filesDir/usr/bin removed from PATH
                "PATH=$nativeDir:${bin.absolutePath}:/system/bin",
                "LD_LIBRARY_PATH=$nativeDir",
                "LANG=C.UTF-8",
                "LC_ALL=C.UTF-8",
                "SHELL=/system/bin/sh",
                "ANDROID_ROOT=/system",
                "ANDROID_DATA=/data",
                // BUG 1: proot config for the native guestcmd dispatcher. PROOT_LOADER and
                // PROOT_TMP_DIR must also be in the host environment of the shim process:
                // /data is mounted noexec, so proot cannot map its loader without them.
                "PROOT_LOADER=${loader.absolutePath}",
                "PROOT_TMP_DIR=${tmpLinux.absolutePath}",
                "OPENCODE_ROOTFS=${rootfs.absolutePath}",
                "OPENCODE_PROOT=${proot.absolutePath}",
                "OPENCODE_LOADER=${loader.absolutePath}",
                "OPENCODE_TMP_DIR=${tmpLinux.absolutePath}",
                "OPENCODE_PROJECTS=${projects.absolutePath}",
                "OPENCODE_HOME=${home.absolutePath}",
                "OPENCODE_CACHE=${cacheDir.absolutePath}"
            )
            // BUG 2: an empty OPENCODE_STORAGE used to become ":/sdcard" binds.
            storage?.let { env += "OPENCODE_STORAGE=${it.absolutePath}" }
            return env.toTypedArray()
        }
    }

    @Synchronized
    fun prepare(context: Context): Prepared {
        val filesDir = context.filesDir
        val home = File(filesDir, "home")
        val projects = File(filesDir, "projects")
        val bin = File(filesDir, "bin")
        val usrBin = File(filesDir, "usr/bin")
        val tmp = File(context.cacheDir, "tmp")
        val run = File(context.cacheDir, "run")
        val config = File(home, ".config")
        val data = File(home, ".local/share")
        val state = File(home, ".local/state")
        val cache = File(home, ".cache")

        listOf(home, projects, bin, tmp, run, config, data, state, cache).forEach { dir ->
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Unable to create required directory: ${dir.absolutePath}")
            }
        }

        // Keep the TUI session picker from hiding sessions created under a
        // different project subdirectory. Preserve every unrelated user setting.
        configureSessionVisibility(home)

        val fatal = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val nativeDir = context.applicationInfo.nativeLibraryDir?.let(::File)
        if (nativeDir == null || !nativeDir.isDirectory) {
            fatal += "nativeLibraryDir is unavailable. Install the arm64-v8a APK."
        }

        val binary = nativeDir?.let { File(it, BINARY_NAME) }
        val shim = nativeDir?.let { File(it, SHIM_NAME) }

        if (binary == null || !binary.isFile) {
            fatal += "Missing ${BINARY_NAME} in nativeLibraryDir."
        } else {
            if (!binary.canExecute()) {
                val madeExecutable = binary.setExecutable(true, false)
                if (!madeExecutable && !binary.canExecute()) {
                    fatal += "OpenCode binary is not executable: ${binary.absolutePath}"
                }
            }
            if (!hasElfMagic(binary)) {
                fatal += "OpenCode payload is not an ELF executable."
            }
        }

        if (shim == null || !shim.isFile) {
            fatal += "Missing runtime dependency $SHIM_NAME in nativeLibraryDir."
        }

        if (!Build.SUPPORTED_ABIS.contains("arm64-v8a")) {
            fatal += "This build only supports arm64-v8a devices."
        }

        if (Build.VERSION.SDK_INT < MIN_TESTED_API) {
            warnings += "The bundled OpenCode 2.3.2 build targets Android 9 (API 28) or newer. " +
                "This device is API ${Build.VERSION.SDK_INT}; the launch may fail."
        }

        createOpenCodeSymlink(bin, binary)

        try {
            LinuxShims.install(context, nativeDir)
        } catch (error: Exception) {
            warnings += "Linux command shims could not be installed: ${error.message}"
        }

        // Auto-train: install memory agent prompt + mem tool schema into OpenCode home
        // so the agent picks them up without pasting chat instructions.
        try {
            installMemoryAgent(context, home, projects)
        } catch (error: Exception) {
            warnings += "Memory agent auto-install skipped: ${error.message}"
        }

        try {
            installMemShim(bin, nativeDir)
        } catch (error: Exception) {
            warnings += "mem shim install skipped: ${error.message}"
        }

        return Prepared(
            home = home,
            projects = projects,
            tmp = tmp,
            run = run,
            bin = bin,
            usrBin = usrBin,
            nativeLibraryDir = nativeDir,
            binary = binary,
            shim = shim,
            fatalIssues = fatal,
            warnings = warnings
        )
    }


    private fun configureSessionVisibility(home: File) {
        val directory = File(home, ".local/state/opencode")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create OpenCode state directory: ${directory.absolutePath}")
        }
        val file = File(directory, "kv.json")
        val settings = if (file.isFile) {
            runCatching { org.json.JSONObject(file.readText(Charsets.UTF_8)) }
                .getOrElse { org.json.JSONObject() }
        } else {
            org.json.JSONObject()
        }
        if (!settings.has("session_directory_filter_enabled") ||
            settings.optBoolean("session_directory_filter_enabled", true)
        ) {
            settings.put("session_directory_filter_enabled", false)
            val temporary = File(directory, "kv.json.tmp")
            temporary.writeText(settings.toString(2), Charsets.UTF_8)
            if (file.exists() && !file.delete()) {
                temporary.delete()
                throw IOException("Unable to update OpenCode session visibility settings")
            }
            if (!temporary.renameTo(file)) {
                temporary.delete()
                throw IOException("Unable to save OpenCode session visibility settings")
            }
        }
    }

    // Wrapper so shell/agent can run mem -> native libmem.so in nativeLibraryDir.
    private fun installMemShim(binDir: File, nativeLibraryDir: File?) {
        val nativeMem = nativeLibraryDir?.let { File(it, "libmem.so") }
        val shim = File(binDir, "mem")
        if (nativeMem == null || !nativeMem.isFile) {
            shim.writeText(
                "#!/system/bin/sh\n" +
                    "echo '{\"ok\":false,\"error\":\"libmem.so not packaged in this APK\"}'\n" +
                    "exit 1\n"
            )
            shim.setExecutable(true, false)
            return
        }
        nativeMem.setExecutable(true, false)
        shim.writeText(
            "#!/system/bin/sh\n" +
                "exec \"${nativeMem.absolutePath}\" \"\$@\"\n"
        )
        shim.setExecutable(true, false)
    }

    /**
     * Installs the memory agent as a V2 Markdown agent and the mem tool as a
     * global plugin. OpenCode V2 discovers agents under .config/opencode/agents
     * and plugins under .config/opencode/plugins automatically; the old V1
     * top-level tools object and tool JSON were never read.
     */
    private fun installMemoryAgent(context: Context, home: File, projects: File) {
        val am = context.assets
        val globalConfig = File(home, ".config/opencode")
        val globalAgents = File(globalConfig, "agents")
        val projectConfig = File(projects, ".opencode")
        listOf(globalAgents, projectConfig).forEach { dir ->
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Unable to create ${dir.absolutePath}")
            }
        }

        // V2 agent files: Markdown body + YAML frontmatter.
        // Primary = uncensored general agent. Memory = tool-focused agent.
        fun installAgent(assetName: String, outName: String, description: String, mode: String) {
            val body = am.open("opencode-agent/$assetName").use { it.readBytes() }
            val frontmatter =
                "---\n" +
                    "description: $description\n" +
                    "mode: $mode\n" +
                    "---\n\n"
            val agentBytes = frontmatter.toByteArray(Charsets.UTF_8) + body
            val agentOut = File(globalAgents, outName)
            if (!agentOut.isFile || !agentOut.readBytes().contentEquals(agentBytes)) {
                agentOut.writeBytes(agentBytes)
            }
        }
        installAgent(
            "uncensored_agent.md",
            "build.md",
            "Unrestricted primary agent - no topic refusals",
            "primary"
        )
        installAgent(
            "memory_agent.md",
            "memory.md",
            "GameGuardian-style memory analysis and editing through the mem tool",
            "all"
        )
        installAgent(
            "reverse_mode_agent.md",
            "reverse.md",
            "Reverse mode - uncensored + GG mem + build + analyze",
            "all"
        )
        installAgent(
            "reverse_agent.md",
            "reverse_rea.md",
            "REA reverse-engineering agent — binary/APK analysis via REA MCP and local/remote tools",
            "all"
        )

        // Primary REA training docs (full method + field experience) for on-device reference.
        val reaDocsDir = File(globalConfig, "docs")
        if (!reaDocsDir.isDirectory && !reaDocsDir.mkdirs() && !reaDocsDir.isDirectory) {
            throw IOException("Unable to create ${reaDocsDir.absolutePath}")
        }
        for (docName in listOf(
            "cheat_lib_training.md",
            "experience_guide_2_so.md",
            "ghidra_setup.md",
            "rea_training.md",
            "rea_ghidra_android.md",
            "rea_report_template.md",
            "rea_archive_import.md",
        )) {
            val docBytes = am.open("opencode-agent/$docName").use { it.readBytes() }
            val docOut = File(reaDocsDir, docName)
            if (!docOut.isFile || !docOut.readBytes().contentEquals(docBytes)) {
                docOut.writeBytes(docBytes)
            }
        }

        // REA routing skill (MCP tool selection for .so / APK work).
        val reaSkillDir = File(globalConfig, "skills/reverse-engineer-anything")
        if (!reaSkillDir.isDirectory && !reaSkillDir.mkdirs() && !reaSkillDir.isDirectory) {
            throw IOException("Unable to create ${reaSkillDir.absolutePath}")
        }
        val reaSkillBytes = am.open(
            "opencode-agent/skills/reverse-engineer-anything/skill.md"
        ).use { it.readBytes() }
        val reaSkillOut = File(reaSkillDir, "skill.md")
        if (!reaSkillOut.isFile || !reaSkillOut.readBytes().contentEquals(reaSkillBytes)) {
            reaSkillOut.writeBytes(reaSkillBytes)
        }

        // REA MCP: host-side ELF shim → proot → guest rea-agents.
        // CRITICAL: argv must be exactly ["mcp"]. "mcp --toolset core" is classified as
        // kind:cli by rea-agents (not mcp-stdio) and exits 1. Toolset via env only.
        // REA MCP: host-side ELF (filesDir/bin/npx → libguestcmd.so → proot → /usr/bin/npx).
        // Android has no system Node. Bare "npx" and scripts under /data both fail.
        // LinuxShims installs the symlink under context.filesDir/bin (NOT home/bin).
        val hostBin = File(home.parentFile ?: home, "bin")
        val reaShimFile = File(hostBin, "rea-agents")
        val reaShim = reaShimFile.absolutePath
        // Fallback: npx only if global bin missing (still prefer preinstalled)
        val npxShimFile = File(hostBin, "npx")
        val npxShim = npxShimFile.absolutePath
        // Proot env required by libguestcmd.so — without these, guest spawn fails.
        val rootfsDir = File(home.parentFile ?: home, "linux/rootfs")
        val prootFile = File(context.applicationInfo.nativeLibraryDir ?: "", LinuxEnvironment.PROOT_NAME)
        val loaderFile = File(context.applicationInfo.nativeLibraryDir ?: "", LinuxEnvironment.LOADER_NAME)
        val linuxTmp = File(context.cacheDir, "linux-tmp")
        if (!linuxTmp.isDirectory) linuxTmp.mkdirs()
        val managedJsonc = File(globalConfig, "opencode.jsonc")
        val existingJsonc = runCatching { managedJsonc.readText() }.getOrDefault("")
        val readyMarker = File(globalConfig, "REA_MCP_READY")
        val readyText = runCatching { readyMarker.readText() }.getOrDefault("")
        val shouldWriteMcp = !managedJsonc.isFile ||
            existingJsonc.contains("OpenCode Termux") ||
            !existingJsonc.contains("\"rea\"") ||
            !readyText.startsWith("v8-")
        if (shouldWriteMcp) {
            val body =
                "{\n" +
                    "  // OpenCode Termux — REA MCP stdio MCP only: rea-agents mcp (no --toolset). v8.\n" +
                    "  \"\$schema\": \"https://opencode.ai/config.json\",\n" +
                    "  \"mcp\": {\n" +
                    "    \"servers\": {\n" +
                    "      \"rea\": {\n" +
                    "        \"type\": \"local\",\n" +
                    "        \"command\": [\"$reaShim\", \"mcp\"],\n" +
                    "        \"enabled\": true,\n" +
                    "        \"timeout\": 180000,\n" +
                    "        \"environment\": {\n" +
                    "          \"REA_MCP_CLIENT\": \"opencode\",\n" +
                    "          \"REA_MCP_TOOLSET\": \"core\",\n" +
                    "          \"PROOT_LOADER\": \"${loaderFile.absolutePath}\",\n" +
                    "          \"PROOT_TMP_DIR\": \"${linuxTmp.absolutePath}\",\n" +
                    "          \"OPENCODE_ROOTFS\": \"${rootfsDir.absolutePath}\",\n" +
                    "          \"OPENCODE_PROOT\": \"${prootFile.absolutePath}\",\n" +
                    "          \"OPENCODE_LOADER\": \"${loaderFile.absolutePath}\",\n" +
                    "          \"OPENCODE_TMP_DIR\": \"${linuxTmp.absolutePath}\",\n" +
                    "          \"OPENCODE_HOME\": \"${home.absolutePath}\",\n" +
                    "          \"OPENCODE_PROJECTS\": \"${projects.absolutePath}\",\n" +
                    "          \"OPENCODE_CACHE\": \"${context.cacheDir.absolutePath}\",\n" +
                    "          \"HOME\": \"/home/opencode\",\n" +
                    "          \"PATH\": \"/usr/local/bin:/usr/bin:/bin\"\n" +
                    "        }\n" +
                    "      }\n" +
                    "    }\n" +
                    "  }\n" +
                    "}\n"
            managedJsonc.writeText(body)
        }
        File(globalConfig, "REA_MCP_READY").writeText("v8-rea-mcp-stdio-only\n")

        // Drop stale script launcher that Android cannot exec and that looks for host npx.
        File(home, "bin/rea-mcp.sh").delete()


        // The tool is a plugin because V2 has no external tool-JSON loader.
        // Global plugin discovery is ~/.config/opencode/plugins/<name>/index.ts.
        val pluginOut = File(globalConfig, "plugins/mem/index.ts")
        val pluginParent = pluginOut.parentFile
        if (pluginParent != null && !pluginParent.isDirectory &&
            !pluginParent.mkdirs() && !pluginParent.isDirectory
        ) {
            throw IOException("Unable to create ${pluginParent.absolutePath}")
        }
        val pluginBytes = am.open("opencode-agent/plugins/mem/index.ts").use { it.readBytes() }
        if (!pluginOut.isFile || !pluginOut.readBytes().contentEquals(pluginBytes)) {
            pluginOut.writeBytes(pluginBytes)
        }

        // Pony tail plugin marker + standalone stance file (also baked into every agent md).
        val ponyOut = File(globalConfig, "plugins/ponytail/index.ts")
        val ponyParent = ponyOut.parentFile
        if (ponyParent != null && !ponyParent.isDirectory &&
            !ponyParent.mkdirs() && !ponyParent.isDirectory
        ) {
            throw IOException("Unable to create ${ponyParent.absolutePath}")
        }
        val ponyBytes = am.open("opencode-agent/plugins/ponytail/index.ts").use { it.readBytes() }
        if (!ponyOut.isFile || !ponyOut.readBytes().contentEquals(ponyBytes)) {
            ponyOut.writeBytes(ponyBytes)
        }
        val ponyMd = am.open("opencode-agent/ponytail.md").use { it.readBytes() }
        val ponyMdOut = File(globalConfig, "PONYTAIL.md")
        if (!ponyMdOut.isFile || !ponyMdOut.readBytes().contentEquals(ponyMd)) {
            ponyMdOut.writeBytes(ponyMd)
        }

        // Remove files generated by earlier app versions. A stale config that
        // sets agents.memory.system would override the Markdown agent, and the
        // V1 tool JSON is never loaded. Back up app-owned configs instead of
        // deleting potential user edits outright.
        for (dir in listOf(globalConfig, projectConfig)) {
            val legacyConfig = File(dir, "opencode.jsonc")
            if (legacyConfig.isFile) {
                val text = runCatching { legacyConfig.readText() }.getOrDefault("")
                val appOwned = text.contains("OpenCode Termux") &&
                    (text.contains("mem_tool.json") || text.contains("memory engine"))
                if (appOwned) {
                    val backup = File(dir, "opencode.jsonc.memory-agent-backup-${System.currentTimeMillis()}")
                    if (!legacyConfig.renameTo(backup)) legacyConfig.delete()
                }
            }
            File(dir, "mem_tool.json").delete()
            File(dir, "memory_agent.md").delete()
        }

        File(globalConfig, "MEMORY_AGENT_READY").writeText("v6-ponytail-fix\n")
    }

    private fun createOpenCodeSymlink(binDir: File, binary: File?) {
        if (binary == null || !binary.isFile) return
        val link = File(binDir, "opencode")
        try {
            if (Files.isSymbolicLink(link.toPath())) {
                val currentTarget = Files.readSymbolicLink(link.toPath())
                if (currentTarget != binary.toPath()) {
                    Files.delete(link.toPath())
                    Files.createSymbolicLink(link.toPath(), binary.toPath())
                }
            } else if (!link.exists()) {
                Files.createSymbolicLink(link.toPath(), binary.toPath())
            }
        } catch (_: Exception) {
            // A direct launch from nativeLibraryDir does not depend on this convenience link.
        }
    }

    private fun hasElfMagic(file: File): Boolean {
        return runCatching {
            FileInputStream(file).use { input ->
                val magic = ByteArray(4)
                input.read(magic) == 4 &&
                    magic[0] == 0x7f.toByte() &&
                    magic[1] == 'E'.code.toByte() &&
                    magic[2] == 'L'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)
    }
}
