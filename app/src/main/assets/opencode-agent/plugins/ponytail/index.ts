// Pony tail plugin — load marker. Stance lives in agent ## PONYTAIL footers.
import { Plugin } from "@opencode/plugin"

export default Plugin.define({
  id: "ponytail",
  async setup(_ctx) {
    // No tools. Agents already carry the less-talk / less-limit tail.
  },
})
