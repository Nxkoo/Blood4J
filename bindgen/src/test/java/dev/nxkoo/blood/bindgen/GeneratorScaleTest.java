package dev.nxkoo.blood.bindgen;

import dev.nxkoo.blood.BloodLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static dev.nxkoo.blood.bindgen.Abi.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class GeneratorScaleTest {
    @TempDir Path dir;

    @Test void streamingAstIsOrderIndependentAndSkipsIncludedAndNonParameterTrees() throws Exception {
        Path ast = dir.resolve("shuffled.json");
        Files.writeString(ast, """
            {"ignored":{"inner":[{"kind":"FunctionDecl","name":"skip"}]},
             "inner":[
               {"inner":[{"inner":[{"kind":"ParmVarDecl"}],"kind":"CompoundStmt"}],"kind":"RecordDecl"},
               {"kind":"FunctionDecl","loc":{"includedFrom":{"file":"header.h"}},"storageClass":"extern",
                "name":"notIncluded","type":{"qualType":"unhandled type"}},
               {"inner":[
                  {"type":{"qualType":"const uint8_t *"},"name":"buf_ptr","kind":"ParmVarDecl"},
                  {"name":"buf_len","type":{"desugaredQualType":"unsigned long long","qualType":"size_t"},"kind":"ParmVarDecl"},
                  {"kind":"CompoundStmt","inner":[{"kind":"ParmVarDecl","type":{"qualType":"bogus"}}]}
                ],"name":"inspect_bytes","type":{"qualType":"int64_t (const uint8_t *, size_t)"},
                "storageClass":"extern","loc":{},"kind":"FunctionDecl"},
               {"kind":"FunctionDecl","isImplicit":true,"name":"builtin","inner":[],"loc":{}}
              ]}
            """);
        var abi = Abi.read(ast);
        assertEquals("inspect_bytes(READ)->LONG", abi.exports());
        assertTrue(BindingGenerator.source(abi,"sample","demo","Sample").contains("inspectBytes(MemorySegment p0)"));
    }

    @Test void malformedAstAndInvalidCarrierWidthsFailClosed() throws Exception {
        Path ast = dir.resolve("malformed.json");
        for (String invalid : List.of(
                "{\"inner\":[],\"inner\":[]}", "{\"inner\":[]}{}", "{\"inner\":[],}",
                "{\"inner\":[{\"kind\":\"FunctionDecl\",\"kind\":\"RecordDecl\"}]}",
                "{\"inner\":[{\"kind\":\"FunctionDecl\",\"loc\":{},\"storageClass\":\"extern\",\"name\":\"x\"}]}")) {
            Files.writeString(ast, invalid);
            assertThrows(java.io.IOException.class, () -> Abi.read(ast), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> new Abi.Function("bad", READ, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Abi.Function("bad", INT, List.of(VOID)));
        assertThrows(IllegalArgumentException.class, () -> new Abi.Function("bad", INT, Collections.nCopies(85, READ)));
    }

    @Test void packagedDigestCoversExactlyTheCopiedNativeBytes() throws Exception {
        var abi = new Abi(List.of(new Abi.Function("value", INT, List.of())));
        Path binary = dir.resolve("source.dll"), toolchain = dir.resolve("toolchain.txt");
        byte[] content = new byte[1 << 20];
        new java.util.Random(417).nextBytes(content);
        Files.write(binary, content);
        Files.writeString(toolchain, BindingGenerator.COMPILER_BANNER);
        Path out = Files.createDirectory(dir.resolve("resources"));
        BindingGenerator.pack(abi, "sample", "windows-x86_64", binary, out, toolchain);
        Path packed = out.resolve("META-INF/blood4j/sample/windows-x86_64/sample.dll");
        assertEquals(-1, Files.mismatch(binary, packed));
        String manifest = Files.readString(packed.resolveSibling("manifest.properties"));
        assertTrue(manifest.contains("sha256=" + Abi.digest(content) + "\n"));
        assertTrue(manifest.contains("exports=" + abi.exports() + "\nabi=" + abi.hash() + "\n"));
        try (var children = Files.list(packed.getParent())) { assertEquals(2, children.count()); }
    }

    @Test void groupedAndStaticWrapperNamesAndGuardsStayDistinct() throws Exception {
        var abi = new Abi(List.of(new Abi.Function("close", VOID, List.of()),
                new Abi.Function("open_session", INT, List.of()),
                new Abi.Function("read_write", BOOLEAN, List.of(READ, WRITE))));
        String source = BindingGenerator.source(abi, "sample", "demo", "Session");
        assertTrue(source.contains("public static void close()"));
        assertTrue(source.contains("public void close$()"));
        assertTrue(source.contains("public static int openSession()"));
        assertTrue(source.contains("public static Session$ openSession$()"));
        assertTrue(source.contains("public boolean readWrite(byte[] p0, byte[] p1)"));
        assertTrue(source.contains("public boolean readWrite(MemorySegment p0, MemorySegment p1)"));
        assertTrue(source.contains("public static boolean readWrite(dev.nxkoo.blood.ByteSliceWorkspace workspace, byte[] p0, byte[] p1)"));
        assertTrue(source.contains("public boolean readWrite(dev.nxkoo.blood.ByteSliceWorkspace workspace, byte[] p0, byte[] p1)"));
        assertTrue(source.contains("try (var call = LIB.attach(); var buffers = workspace.open())"));
        assertTrue(source.contains("try (var buffers = workspace.open())"));
        assertFalse(BindingGenerator.source(abi, "sample", "demo", "Session", false, false).contains("ByteSliceWorkspace"));
        String grouped = source.substring(source.indexOf("public static final class Session$"));
        assertEquals(5, grouped.split("call.checkTrap\\(", -1).length - 1); // 1 close + 1 open + 3 slice overloads
        assertTrue(grouped.indexOf("call.requireActive();") < grouped.indexOf(".invokeExact("));
        assertFalse(BindingGenerator.source(abi, "sample", "demo", "Session", false).contains("public static final class Session$"));
        compile(source, "Session");
    }

    @Test void largeEagerModuleIsDeterministicAndCompilesBeyondMonolithicInitializerLimit() throws Exception {
        var functions = new ArrayList<Abi.Function>(1800);
        List<Abi.Type> args = List.of(INT, LONG, BOOLEAN, DOUBLE, INT, FLOAT, LONG, READ);
        for (int i = 0; i < 1800; i++) functions.add(new Abi.Function("function_" + i, LONG, args));
        var abi = new Abi(functions);
        Collections.reverse(functions);
        String source = BindingGenerator.source(abi, "wide", "demo", "Wide");
        assertEquals(source, BindingGenerator.source(new Abi(functions), "wide", "demo", "Wide"));
        assertTrue(source.contains("Handles$0.init();"));
        assertTrue(source.contains("Handles$7.init();"));
        assertTrue(source.contains("Handles$7.FN_function_"));
        compile(source, "Wide");
    }

    private void compile(String source, String name) throws Exception {
        Path java = dir.resolve(name + ".java");
        Files.writeString(java, source);
        Path classes = Files.createDirectory(dir.resolve(name + "-classes"));
        Path runtime = Path.of(BloodLibrary.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "A JDK is required for generated binding checks");
        var log = new ByteArrayOutputStream();
        int code = compiler.run(null, log, log, "--release", "22", "-proc:none", "-classpath",
                runtime.toString(), "-d", classes.toString(), java.toString());
        assertEquals(0, code, () -> log.toString(StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(classes.resolve("demo").resolve(name + ".class")));
    }
}
