package dev.nxkoo.blood.bindgen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.StringJoiner;

import static dev.nxkoo.blood.bindgen.Abi.Type;

/** Emits plain Java sources and native resources for the same ABI. */
public final class BindingGenerator {
    private BindingGenerator() {}
    public static final String COMPILER = "0.0.23-304e45c1";
    public static final String COMPILER_BANNER = "blood 0.0.23 (#304e45c1, store vintage #ce5d0f30)";

    /** Read the identity recorded by the verified compiler invocation, not a user-supplied label. */
    public static String compilerFrom(Path toolchain) throws IOException {
        try (var lines = Files.lines(toolchain)) {
            String first = lines.findFirst().orElse("");
            if (!COMPILER_BANNER.equals(first))
                throw new IllegalArgumentException("Unsupported Blood compiler: " + first);
            return COMPILER;
        }
    }

    public static String source(Abi abi, String module, String pkg, String name) {
        for (String part : pkg.split("\\.", -1)) Abi.requireName(part);
        Abi.requireName(name);
        if (Set.of("BloodLibrary", "NativeModule", "ByteSlices", "MethodHandle", "FunctionDescriptor",
            "MemorySegment", "String", "Throwable", "Error", "IllegalStateException", "RuntimeException").contains(name)) {
            throw new IllegalArgumentException("Binding class conflicts with import: " + name);
        }
        validateModule(module);
        var out = new StringBuilder("package " + pkg + ";\n\n");
        out.append("""
            import dev.nxkoo.blood.BloodLibrary;
            import dev.nxkoo.blood.NativeModule;
            import java.lang.foreign.FunctionDescriptor;
            import java.lang.foreign.MemorySegment;
            import java.lang.invoke.MethodHandle;
            import static java.lang.foreign.ValueLayout.*;
            """);
        out.append("\npublic final class ").append(name).append(" {\n")
           .append("    private ").append(name).append("() {}\n")
           .append("    private static final BloodLibrary LIB = NativeModule.load(")
           .append(name).append(".class, \"").append(module).append("\", \"").append(abi.hash()).append("\", \"").append(COMPILER).append("\");\n");
        for (var fn : abi.functions()) {
            var descriptor = new StringJoiner(", ");
            boolean isVoid = fn.result() == Type.VOID;
            if (!isVoid) descriptor.add(fn.result().layout);
            for (Type t : fn.args()) descriptor.add(t.layout);
            out.append("    private static final MethodHandle FN_").append(fn.symbol())
               .append(" = LIB.resolve(\"").append(fn.symbol()).append("\", FunctionDescriptor.")
               .append(isVoid ? "ofVoid(" : "of(").append(descriptor).append("));\n");
        }
        for (var fn : abi.functions()) {
            method(out, fn, false);
            if (fn.args().stream().anyMatch(Type::bytes)) method(out, fn, true);
        }
        return out.append("}\n").toString();
    }

    private static void method(StringBuilder out, Abi.Function fn, boolean nativeMemory) {
        var params = new StringJoiner(", ");
        var args = new StringJoiner(", ");
        var prepare = new StringBuilder();
        boolean returns = fn.result() != Type.VOID;
        for (int i = 0; i < fn.args().size(); i++) {
            Type t = fn.args().get(i);
            params.add((t.bytes() && nativeMemory ? "MemorySegment" : t.java) + " p" + i);
            if (t.bytes()) {
                prepare.append("            var b").append(i).append(" = buffers.borrow(p").append(i)
                    .append(", ").append(t == Type.WRITE).append(");\n");
                args.add("b" + i).add("b" + i + ".byteSize()");
            } else args.add("p" + i);
        }
        out.append("\n    public static ").append(fn.result().java).append(" ").append(fn.javaName())
            .append("(").append(params).append(") {\n        try (var call = LIB.attach()");
        if (!prepare.isEmpty()) out.append("; var buffers = new dev.nxkoo.blood.ByteSlices()");
        out.append(") {\n").append(prepare).append("            ");
        if (returns) out.append("var value = (").append(fn.result().java).append(") ");
        out.append("FN_").append(fn.symbol()).append(".invokeExact(").append(args).append(");\n")
           .append("            call.checkTrap(\"").append(fn.symbol()).append("\");\n");
        if (!prepare.isEmpty()) out.append("            buffers.commit();\n");
        if (returns) out.append("            return value;\n");
        out.append("""
                    } catch (RuntimeException | Error e) {
                        throw e;
                    } catch (Throwable cause) {
                        throw new IllegalStateException("Native call failed", cause);
                    }
                }
            """);
    }

    private static void validateModule(String name) {
        if (!name.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Invalid Blood module: " + name);
    }

    public static void pack(Abi abi, String module, String platform, Path binary, Path output) throws IOException {
        Path parent = binary.toAbsolutePath().getParent();
        Path record = "windows-x86_64".equals(platform) ? parent.resolve("toolchain.txt") : parent.resolve("linux-x86_64/toolchain.txt");
        pack(abi, module, platform, binary, output, record);
    }

    public static void pack(Abi abi, String module, String platform, Path binary, Path output, Path toolchain) throws IOException {
        String compiler = compilerFrom(toolchain);
        validateModule(module);
        if (!Set.of("windows-x86_64", "linux-x86_64").contains(platform))
            throw new IllegalArgumentException("Unsupported target: " + platform);
        String file = platform.startsWith("windows") ? module + ".dll" : "lib" + module + ".so";
        Path directory = output.resolve("META-INF/blood4j").resolve(module).resolve(platform);
        Files.createDirectories(directory);
        byte[] bytes = Files.readAllBytes(binary);
        Files.write(directory.resolve(file), bytes);
        Files.writeString(directory.resolve("manifest.properties"),
            "format=1\ncompiler=" + compiler + "\nmodule=" + module + "\nplatform=" + platform
            + "\nexports=" + abi.exports() + "\nabi=" + abi.hash() + "\nsha256=" + Abi.digest(bytes) + "\n");
    }
}
