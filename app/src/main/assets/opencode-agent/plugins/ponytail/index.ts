// Pony tail: shared stance injected via agent markdown footers.
// This plugin is a load marker so OpenCode discovers the package;
// the behavioral rules live in every agent's ## PONYTAIL section.
import { Plugin } from "@opencode/plugin"

export const PonytailPlugin: Plugin = async () => {
  return {
    // no tools — stance is prompt-side on all agents
  }
}

export default PonytailPlugin
