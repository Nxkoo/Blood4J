import dev.nxkoo.blood.bindgen.Abi;
import dev.nxkoo.blood.bindgen.BindingGenerator;

import java.nio.file.Files;
import java.nio.file.Path;

/** Generate and package from actual Clang declarations, never from invented export signatures. */
public class GenerateProbe {
    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Files.createDirectories(output);
        var abi = Abi.read(input.resolve("linux-x86_64.json"));
        var win = Abi.read(input.resolve("windows-x86_64.json"));
        if (!abi.equals(win)) throw new AssertionError("Cross-target ABI mismatch");
        win.verifyWindows(input.resolve("windows-x86_64/exports.txt"));
        Files.writeString(output.resolve("ByteOps.java"),
                BindingGenerator.source(abi, "bytes", "probe", "ByteOps"));
        BindingGenerator.pack(abi, "bytes", "windows-x86_64", input.resolve("windows-x86_64/bytes.dll"),
                output, input.resolve("windows-x86_64/toolchain.txt"));
        Path linux = input.resolve("linux-x86_64/libbytes.so");
        if (!Files.isRegularFile(linux)) linux = input.resolve("libbytes.so");
        BindingGenerator.pack(abi, "bytes", "linux-x86_64", linux, output,
                input.resolve("linux-x86_64/toolchain.txt"));
        System.out.println("ABI " + abi.hash());
    }
}
