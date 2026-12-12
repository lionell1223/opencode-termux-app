// OpenCode plugin that registers the `mem` GameGuardian-style tool.
//
// OpenCode V2 does not load external tool JSON from opencode.jsonc, so the
// CLI is exposed through the plugin tool API instead. One plugin instance is
// created per location; it keeps the attached PID, last scan id and freeze
// timers alive across tool calls in that location.
import { Plugin } from "@opencode/plugin"
import { execFile } from "node:child_process"
import { readFileSync } from "node:fs"
import path from "node:path"
import { promisify } from "node:util"

const execFileAsync = promisify(execFile)

const FLAGS: Record<string, string> = {
  pid: "--pid",
  mode: "--mode",
  type: "--type",
  value: "--value",
  state: "--state",
  scan_id: "--scan-id",
  address: "--address",
  length: "--length",
  interval: "--interval",
  out: "--out",
  limit: "--limit",
}

const COMMANDS = [
  "processes",
  "regions",
  "attach",
  "detach",
  "scan",
  "fuzzy",
  "refine",
  "results",
  "write",
  "read",
  "freeze",
  "unfreeze",
  "dump",
]

const TYPES = ["byte", "short", "dword", "qword", "float", "double", "string"]
const STATES = ["unknown", "changed", "unchanged", "increased", "decreased"]
const MODES = ["root", "virtual"]

// Processes that the engine must never write to or freeze. The prompt also
// says this, but prompt-only safety is not enough for destructive operations.
const PROTECTED = new Set([
  "init",
  "zygote",
  "zygote64",
  "system_server",
  "surfaceflinger",
  "servicemanager",
  "vold",
  "installd",
  "dex2oat",
  "debuggerd",
  "adbd",
])

const SCHEMA = {
  type: "object",
  properties: {
    command: { type: "string", enum: COMMANDS, description: "Subcommand to execute" },
    pid: { type: "integer", description: "Target process ID (remembered after attach)" },
    mode: { type: "string", enum: MODES, description: "Attach mode: root (external PID) or virtual (same-UID/visible PID)" },
    type: { type: "string", enum: TYPES, description: "Value type" },
    value: { type: "string", description: "Value to search or write (numeric string or text)" },
    state: { type: "string", enum: STATES, description: "Fuzzy scan / refine state" },
    scan_id: { type: "integer", description: "Scan session id returned by scan/fuzzy (remembered per location)" },
    address: { type: "string", description: "Hex address e.g. 0x7f12345678" },
    length: { type: "integer", description: "Byte length for read/dump" },
    interval: { type: "integer", description: "Freeze interval in ms (default 200)" },
    out: { type: "string", description: "Output file for dump, relative to the current project" },
    limit: { type: "integer", description: "Max results to return" },
  },
  required: ["command"],
  additionalProperties: false,
} as const

type Input = {
  command: string
  pid?: number
  mode?: string
  type?: string
  value?: string
  state?: string
  scan_id?: number
  address?: string
  length?: number
  interval?: number
  out?: string
  limit?: number
}

function memBinary(): string {
  return (
    process.env.OPENCODE_MEM_BIN ||
    path.resolve(process.env.HOME || "/", "..", "bin", "mem")
  )
}

async function runMem(args: string[], signal?: AbortSignal): Promise<string> {
  const binary = memBinary()
  try {
    const { stdout } = await execFileAsync(binary, args, {
      timeout: 300_000,
      maxBuffer: 16 * 1024 * 1024,
      signal,
    })
    return stdout.trim()
  } catch (error: any) {
    // The CLI prints JSON on both success and failure. Preserve it so the
    // model can read ok:false and recover instead of losing the reason.
    if (typeof error?.stdout === "string" && error.stdout.trim()) return error.stdout.trim()
    return JSON.stringify({ ok: false, error: error?.message || String(error) })
  }
}

function parseOk(out: string): any {
  try {
    return JSON.parse(out)
  } catch {
    return undefined
  }
}

function safeOutputPath(out: string | undefined, projectDir: string): string {
  const requested = out?.trim() || "mem-dump.bin"
  const absolute = path.isAbsolute(requested) ? requested : path.resolve(projectDir, requested)
  const roots = [projectDir, process.env.HOME, process.env.TMPDIR, "/storage/emulated/0"]
    .filter((root): root is string => Boolean(root))
    .map((root) => path.resolve(root))
  const allowed = roots.some((root) => absolute === root || absolute.startsWith(root + path.sep))
  if (!allowed) {
    throw new Error(`dump path must stay under the project, HOME, TMPDIR or shared storage: ${absolute}`)
  }
  return absolute
}

function commOf(pid: number): string | undefined {
  try {
    return readFileSync(`/proc/${pid}/comm`, "utf8").trim()
  } catch {
    return undefined
  }
}

function protectedTarget(pid: number): string | undefined {
  if (pid === process.pid) return "the OpenCode server process"
  const comm = commOf(pid)
  return comm && PROTECTED.has(comm) ? comm : undefined
}

export default Plugin.define({
  id: "mem",
  async setup(ctx) {
    let attachedPid: number | undefined
    let lastScanId: number | undefined
    const freezes = new Map<string, ReturnType<typeof setInterval>>()

    const stopFreeze = (address: string) => {
      const key = address.toLowerCase()
      const timer = freezes.get(key)
      if (timer) {
        clearInterval(timer)
        freezes.delete(key)
      }
    }

    const buildArgs = (input: Input): string[] => {
      const args = [input.command]
      for (const [field, flag] of Object.entries(FLAGS)) {
        if (input.command === "freeze" || input.command === "unfreeze") continue
        let value = (input as any)[field]
        if ((value === undefined || value === null) && field === "scan_id") value = lastScanId
        if (value === undefined || value === null || value === "") continue
        args.push(flag, String(value))
      }
      return args
    }

    await ctx.tool.transform((editor) => {
      editor.add({
        name: "mem",
        description:
          "GameGuardian-style memory analysis and editing. List processes, attach (root or virtual), " +
          "scan/refine values, read/write/freeze memory. Confirm with the user before any write or freeze.",
        input: SCHEMA as any,
        execute: async (raw: unknown, context: any) => {
          const input = raw as Input
          if (!COMMANDS.includes(input.command)) {
            return { content: JSON.stringify({ ok: false, error: `unknown command: ${input.command}` }) }
          }

          const pid = input.pid ?? attachedPid
          const needsPid = ["regions", "scan", "fuzzy", "read", "write", "freeze", "dump"].includes(
            input.command,
          )
          if (needsPid && !pid) {
            return {
              content: JSON.stringify({
                ok: false,
                error: "No target process. Run mem processes, then mem attach --pid <pid> --mode root.",
              }),
            }
          }
          const effective: Input = needsPid ? { ...input, pid } : input

          if (input.command === "attach") {
            if (!pid) return { content: JSON.stringify({ ok: false, error: "--pid required" }) }
            const out = await runMem(buildArgs({ ...input, pid }), context?.signal)
            const parsed = parseOk(out)
            if (parsed?.ok) {
              attachedPid = pid
            }
            return { content: out }
          }

          if (input.command === "detach") {
            for (const address of [...freezes.keys()]) stopFreeze(address)
            const out = await runMem(buildArgs(input), context?.signal)
            if (parseOk(out)?.ok) {
              attachedPid = undefined
            }
            return { content: out }
          }

          if (input.command === "freeze") {
            if (!pid || !input.address || !input.type || input.value === undefined) {
              return { content: JSON.stringify({ ok: false, error: "--address --type --value required" }) }
            }
            const blocked = protectedTarget(pid)
            if (blocked) {
              return { content: JSON.stringify({ ok: false, error: `refusing to freeze ${blocked} (pid ${pid})` }) }
            }
            const interval = Math.max(20, input.interval || 200)
            const writeInput: Input = {
              command: "write",
              pid,
              address: input.address,
              type: input.type,
              value: input.value,
            }
            // Immediate write, then a plugin-side loop. The `mem freeze` CLI
            // command cannot outlive its own process, so the loop lives here.
            const writeOut = await runMem(buildArgs(writeInput), context?.signal)
            const parsed = parseOk(writeOut)
            if (!parsed?.ok) return { content: writeOut }
            stopFreeze(input.address)
            const timer = setInterval(() => {
              void runMem(buildArgs(writeInput))
            }, interval)
            ;(timer as any).unref?.()
            freezes.set(input.address.toLowerCase(), timer)
            return {
              content: JSON.stringify({
                ok: true,
                message: `freeze active in OpenCode while it runs (${interval} ms); use unfreeze to stop`,
                address: input.address,
                pid,
                interval,
              }),
            }
          }

          if (input.command === "unfreeze") {
            if (!input.address) {
              return { content: JSON.stringify({ ok: false, error: "--address required" }) }
            }
            stopFreeze(input.address)
            return {
              content: JSON.stringify({
                ok: true,
                message: "plugin-managed freeze stopped (if one was active)",
                address: input.address,
              }),
            }
          }

          if (input.command === "write") {
            const blocked = pid ? protectedTarget(pid) : undefined
            if (blocked) {
              return { content: JSON.stringify({ ok: false, error: `refusing to write to ${blocked} (pid ${pid})` }) }
            }
          }

          if (input.command === "dump") {
            let outPath: string
            try {
              outPath = safeOutputPath(input.out, ctx.location.directory)
            } catch (error: any) {
              return { content: JSON.stringify({ ok: false, error: error.message }) }
            }
            const out = await runMem(buildArgs({ ...effective, out: outPath }), context?.signal)
            const parsed = parseOk(out)
            if (parsed?.ok) return { content: JSON.stringify({ ...parsed, path: outPath }) }
            return { content: out }
          }

          const out = await runMem(buildArgs(effective), context?.signal)
          const parsed = parseOk(out)
          if ((input.command === "scan" || input.command === "fuzzy" || input.command === "refine") && parsed?.scan_id) {
            lastScanId = parsed.scan_id
          }
          return { content: out }
        },
      })
    })
  },
})
