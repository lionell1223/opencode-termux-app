// Ghidra headless post-script: export bounded function/decompilation evidence.
import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileResults;
import ghidra.program.model.listing.Function;
import ghidra.program.model.listing.FunctionIterator;
import ghidra.util.task.ConsoleTaskMonitor;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;

public class ExportRea extends ghidra.app.script.GhidraScript {
    private String quote(String value) {
        if (value == null) return "null";
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    @Override
    public void run() throws Exception {
        String output = getScriptArgs().length > 0 ? getScriptArgs()[0] : "ghidra.json";
        int limit = getScriptArgs().length > 1 ? Integer.parseInt(getScriptArgs()[1]) : 250;
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("limit must be 1..1000");
        DecompInterface decompiler = new DecompInterface();
        decompiler.openProgram(currentProgram);
        int count = 0;
        try (PrintWriter out = new PrintWriter(new FileWriter(new File(output)))) {
            out.println("{\"schema\":\"rea-ghidra/v1\",\"program\":" + quote(currentProgram.getName())
                + ",\"language\":" + quote(currentProgram.getLanguageID().toString())
                + ",\"functions\":[");
            FunctionIterator functions = currentProgram.getFunctionManager().getFunctions(true);
            while (functions.hasNext() && count < limit && !monitor.isCancelled()) {
                Function fn = functions.next();
                if (count > 0) out.println(",");
                String name = fn.getName();
                String address = fn.getEntryPoint().toString();
                String pseudo = "";
                DecompileResults result = decompiler.decompileFunction(fn, 60, monitor);
                if (result != null && result.decompileCompleted() && result.getDecompiledFunction() != null) {
                    pseudo = result.getDecompiledFunction().getC();
                }
                out.print("{\"name\":" + quote(name) + ",\"entry\":" + quote(address)
                    + ",\"body\":" + quote(pseudo) + "}");
                count++;
            }
            out.println("],\"exported_functions\":" + count + ",\"truncated\":"
                + (currentProgram.getFunctionManager().getFunctionCount() > count) + "}");
        } finally {
            decompiler.dispose();
        }
    }
}
