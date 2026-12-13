// Ghidra headless post-script: export bounded function/decompilation evidence.
import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileResults;
import ghidra.program.model.listing.Function;
import ghidra.program.model.listing.FunctionIterator;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;

public class ExportRea extends ghidra.app.script.GhidraScript {
    private String quote(String value) {
        if (value == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) out.append(String.format("\\u%04x", (int)c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }

    @Override
    public void run() throws Exception {
        String output = getScriptArgs().length > 0 ? getScriptArgs()[0] : "ghidra.json";
        int limit = getScriptArgs().length > 1 ? Integer.parseInt(getScriptArgs()[1]) : 250;
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("limit must be 1..1000");
        DecompInterface decompiler = new DecompInterface();
        decompiler.openProgram(currentProgram);
        int count = 0;
        int totalBodyChars = 0;
        final int maxBodyChars = 8 * 1024 * 1024;
        try (PrintWriter out = new PrintWriter(new FileWriter(new File(output)))) {
            out.println("{\"schema\":\"rea-ghidra/v1\",\"program\":" + quote(currentProgram.getName())
                + ",\"language\":" + quote(currentProgram.getLanguageID().toString())
                + ",\"functions\":[");
            FunctionIterator functions = currentProgram.getFunctionManager().getFunctions(true);
            while (functions.hasNext() && count < limit && !monitor.isCancelled()) {
                Function fn = functions.next();
                if (fn.isExternal()) continue;
                if (count > 0) out.println(",");
                String pseudo = "";
                DecompileResults result = decompiler.decompileFunction(fn, 60, monitor);
                if (result != null && result.decompileCompleted() && result.getDecompiledFunction() != null) {
                    pseudo = result.getDecompiledFunction().getC();
                }
                int remaining = maxBodyChars - totalBodyChars;
                if (pseudo.length() > remaining) pseudo = pseudo.substring(0, Math.max(0, remaining)) + "\n/* body truncated: evidence size cap */";
                totalBodyChars += pseudo.length();
                out.print("{\"name\":" + quote(fn.getName()) + ",\"entry\":" + quote(fn.getEntryPoint().toString())
                    + ",\"body\":" + quote(pseudo) + "}");
                count++;
                if (totalBodyChars >= maxBodyChars) break;
            }
            out.println("],\"exported_functions\":" + count + ",\"truncated\":"
                + (currentProgram.getFunctionManager().getFunctionCount() > count) + "}");
        } finally {
            decompiler.dispose();
        }
    }
}
