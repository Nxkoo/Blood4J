package dev.nxkoo.blood.bindgen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import java.util.Set;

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

    /** Existing static bindings plus an explicit typed session for repeated calls. */
    public static String source(Abi abi, String module, String pkg, String name) {
        return source(abi, module, pkg, name, true, true);
    }

    /** Session generation may be disabled when only one-shot static bindings are needed. */
    public static String source(Abi abi, String module, String pkg, String name, boolean typedSessions) {
        return source(abi, module, pkg, name, typedSessions, true);
    }

    /** Disable either opt-in API when targeting an older runtime or reducing generated source size. */
    public static String source(Abi abi, String module, String pkg, String name,
                                boolean typedSessions, boolean workspaces) {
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
        if (typedSessions && name.equals("java")) out.append("import java.lang.AutoCloseable;\n");
        out.append("\npublic final class ").append(name).append(" {\n")
           .append("    private ").append(name).append("() {}\n")
           .append("    private static final BloodLibrary LIB = NativeModule.load(")
           .append(name).append(".class, \"").append(module).append("\", \"").append(abi.hash()).append("\", \"").append(COMPILER).append("\");\n");
        // Keep eager symbol verification even for very large ABIs. Private holder
        // classes avoid the 64KiB JVM bytecode limit for a monolithic <clinit>.
        int size = abi.functions().size();
        boolean sharded = size > HANDLE_SHARD_SIZE;
        int shardCount = (size + HANDLE_SHARD_SIZE - 1) / HANDLE_SHARD_SIZE;
        for (int i = 0; i < size; i++) {
            if (sharded && i % HANDLE_SHARD_SIZE == 0)
                out.append("    private static final class Handles$").append(i / HANDLE_SHARD_SIZE).append(" {\n");
            descriptor(out, abi.functions().get(i), sharded ? "        " : "    ");
            if (sharded && (i % HANDLE_SHARD_SIZE == HANDLE_SHARD_SIZE - 1 || i + 1 == size))
                out.append("        private static void init() {}\n    }\n");
        }
        if (sharded) {
            out.append("    static {\n");
            for (int i = 0; i < shardCount; i++) out.append("        Handles$").append(i).append(".init();\n");
            out.append("    }\n");
        }

        // Precompute each wrapper shape once; all typed signatures and layouts
        // are fixed from the verified ABI, with no runtime reflection or boxing.
        var names = new String[size];
        var slices = new boolean[size];
        boolean openSessionCollision = false;
        for (int i = 0; i < size; i++) {
            var fn = abi.functions().get(i);
            names[i] = fn.javaName();
            if (names[i].equals("openSession") && fn.args().isEmpty()) openSessionCollision = true;
            for (var t : fn.args()) if (t.bytes()) { slices[i] = true; break; }
            String holder = sharded ? "Handles$" + i / HANDLE_SHARD_SIZE + "." : "";
            method(out, fn, names[i], holder, false, false, false);
            if (slices[i]) {
                method(out, fn, names[i], holder, true, false, false);
                if (workspaces) method(out, fn, names[i], holder, false, false, true);
            }
        }
        if (typedSessions) {
            String sessionType = name.equals("Session") ? "Session$" : "Session";
            String factory = openSessionCollision ? "openSession$" : "openSession";
            String closable = name.equals("java") ? "AutoCloseable" : "java.lang.AutoCloseable";
            out.append("\n    /** Reuse one native-thread attachment; close on the same platform thread. */\n")
               .append("    public static ").append(sessionType).append(' ').append(factory)
               .append("() { return new ").append(sessionType).append("(); }\n")
               .append("\n    public static final class ").append(sessionType).append(" implements ").append(closable).append(" {\n")
               .append("        private final BloodLibrary.Session call;\n")
               .append("        private ").append(sessionType).append("() { call = LIB.attach(); }\n")
               .append("        @Override public void close() { call.close(); }\n");
            for (int i = 0; i < size; i++) {
                var fn = abi.functions().get(i);
                // A native close() remains unchanged on the outer static class;
                // the grouped spelling cannot collide with AutoCloseable.close.
                String groupedName = names[i].equals("close") && fn.args().isEmpty() ? "close$" : names[i];
                String holder = sharded ? "Handles$" + i / HANDLE_SHARD_SIZE + "." : "";
                method(out, fn, groupedName, holder, false, true, false);
                if (slices[i]) {
                    method(out, fn, groupedName, holder, true, true, false);
                    if (workspaces) method(out, fn, groupedName, holder, false, true, true);
                }
            }
            out.append("    }\n");
        }
        return out.append("}\n").toString();
    }

    private static final int HANDLE_SHARD_SIZE = 256;

    private static void descriptor(StringBuilder out, Abi.Function fn, String indent) {
        boolean isVoid = fn.result() == Type.VOID;
        out.append(indent).append("private static final MethodHandle FN_").append(fn.symbol())
           .append(" = LIB.resolve(\"").append(fn.symbol()).append("\", FunctionDescriptor.")
           .append(isVoid ? "ofVoid(" : "of(");
        boolean comma = false;
        if (!isVoid) {
            out.append(fn.result().layout);
            comma = true;
        }
        for (Type t : fn.args()) {
            if (comma) out.append(", ");
            out.append(t.layout);
            comma = true;
        }
        out.append("));\n");
    }

    private static void method(StringBuilder out, Abi.Function fn, String javaName, String holder,
                               boolean nativeMemory, boolean grouped, boolean workspace) {
        var params = new StringBuilder();
        var args = new StringBuilder();
        var prepare = new StringBuilder();
        if (workspace) params.append("dev.nxkoo.blood.ByteSliceWorkspace workspace, ");
        String borrow = workspace ? "workspace.open()" : "new dev.nxkoo.blood.ByteSlices()";
        boolean returns = fn.result() != Type.VOID;
        String base = grouped ? "        " : "    ";
        String body = base + "        ";
        for (int i = 0; i < fn.args().size(); i++) {
            Type t = fn.args().get(i);
            if (i != 0) { params.append(", "); args.append(", "); }
            params.append(t.bytes() && nativeMemory ? "MemorySegment" : t.java).append(" p").append(i);
            if (t.bytes()) {
                prepare.append(body).append("var b").append(i).append(" = buffers.borrow(p").append(i)
                    .append(", ").append(t == Type.WRITE).append(");\n");
                args.append('b').append(i).append(", b").append(i).append(".byteSize()");
            } else args.append('p').append(i);
        }
        out.append('\n').append(base).append(grouped ? "public " : "public static ")
           .append(fn.result().java).append(' ').append(javaName)
           .append("(").append(params).append(") {\n").append(base).append("    ");
        if (grouped) {
            // Fail before borrowing/mutating slices on a closed or foreign-thread session.
            out.append("call.requireActive();\n").append(base).append("    try");
            if (!prepare.isEmpty()) out.append(" (var buffers = ").append(borrow).append(')');
        } else {
            out.append("try (var call = LIB.attach()");
            if (!prepare.isEmpty()) out.append("; var buffers = ").append(borrow);
            out.append(')');
        }
        out.append(" {\n").append(prepare);
        if (grouped && !prepare.isEmpty()) out.append(body).append("call.requireActive();\n");
        out.append(body);
        if (returns) out.append("var value = (").append(fn.result().java).append(") ");
        out.append(holder).append("FN_").append(fn.symbol()).append(".invokeExact(").append(args).append(");\n")
           .append(body).append("call.checkTrap(\"").append(fn.symbol()).append("\");\n");
        if (!prepare.isEmpty()) out.append(body).append("buffers.commit();\n");
        if (returns) out.append(body).append("return value;\n");
        out.append(base).append("    } catch (RuntimeException | Error e) {\n")
           .append(body).append("throw e;\n")
           .append(base).append("    } catch (Throwable cause) {\n")
           .append(body).append("throw new IllegalStateException(\"Native call failed\", cause);\n")
           .append(base).append("    }\n")
           .append(base).append("}\n");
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
        String exports = abi.exports();
        String contract = Abi.digest(exports.getBytes(StandardCharsets.UTF_8));
        // Hash the exact bytes being packaged, without materializing an entire
        // potentially large shared library in the generator's Java heap.
        var hash = Abi.sha256();
        Path stage = Files.createTempFile(directory, ".blood4j-", ".native");
        try {
            try (var in = new DigestInputStream(Files.newInputStream(binary), hash);
                 var nativeOut = Files.newOutputStream(stage)) {
                in.transferTo(nativeOut);
            }
            Files.move(stage, directory.resolve(file), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(stage);
        }
        Files.writeString(directory.resolve("manifest.properties"),
            "format=1\ncompiler=" + compiler + "\nmodule=" + module + "\nplatform=" + platform
            + "\nexports=" + exports + "\nabi=" + contract + "\nsha256=" + HexFormat.of().formatHex(hash.digest()) + "\n");
    }
}
