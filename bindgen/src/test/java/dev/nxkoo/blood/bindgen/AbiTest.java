package dev.nxkoo.blood.bindgen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static dev.nxkoo.blood.bindgen.Abi.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class AbiTest {
    @TempDir Path dir;

    @Test void stableAcrossDeclarationOrder() {
        var add = new Abi.Function("add", INT, List.of(INT, INT));
        var ping = new Abi.Function("ping", VOID, List.of());
        var a = new Abi(List.of(add, ping));
        var b = new Abi(List.of(ping, add));
        assertEquals("add(INT,INT)->INT;ping()->VOID", a.exports());
        assertEquals(a.hash(), b.hash());
        assertEquals(BindingGenerator.source(a, "math", "demo", "MathOps"),
            BindingGenerator.source(b, "math", "demo", "MathOps"));
        assertNotEquals(a.hash(), new Abi(List.of(add)).hash());
    }

    @Test void namesAndOverloads() {
        assertThrows(IllegalArgumentException.class, () -> new Abi.Function("class", VOID, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Abi(List.of(
            new Abi.Function("get_x", INT, List.of()), new Abi.Function("getX", LONG, List.of()))));
        var abi = new Abi(List.of(new Abi.Function("process_bytes", VOID, List.of(READ, WRITE))));
        String java = BindingGenerator.source(abi, "bytes", "demo", "Bytes");
        assertTrue(java.contains("processBytes(byte[] p0, byte[] p1)"));
        assertTrue(java.contains("processBytes(MemorySegment p0, MemorySegment p1)"));
        assertThrows(IllegalArgumentException.class, () -> BindingGenerator.source(abi, "bytes", "../demo", "X"));
        assertThrows(IllegalArgumentException.class, () -> BindingGenerator.source(abi, "bytes", "demo", "record"));
    }

    @Test void compilerIdentityFollowsVerifiedInput() throws Exception {
        var abi = new Abi(List.of(new Abi.Function("index", LONG, List.of(READ, READ))));
        Path bin = dir.resolve("sample.dll");
        Files.write(bin, new byte[] {1, 2});
        Path log = dir.resolve("toolchain.txt");
        Path out = dir.resolve("pack");
        assertThrows(java.io.IOException.class, () -> BindingGenerator.pack(abi, "sample", "windows-x86_64", bin, out, log));
        for (String wrong : List.of("blood 0.0.19 (#5e13f0cd, legacy)", "blood 0.0.23 (#00000000, wrong)",
            "blood 0.0.23 (#304e45c1, store vintage #00000000)", "")) {
            Files.writeString(log, wrong);
            assertThrows(IllegalArgumentException.class, () -> BindingGenerator.pack(abi, "sample", "windows-x86_64", bin, out, log));
            assertFalse(Files.exists(out));
        }
        Files.writeString(log, "blood 0.0.23 (#304e45c1, store vintage #ce5d0f30)\nclang version 18.1.3\n");
        BindingGenerator.pack(abi, "sample", "windows-x86_64", bin, out, log);
        String manifest = Files.readString(out.resolve("META-INF/blood4j/sample/windows-x86_64/manifest.properties"));
        assertTrue(manifest.contains("compiler=" + BindingGenerator.COMPILER + "\n"));
        String source = BindingGenerator.source(abi, "sample", "sample", "Bindings");
        assertTrue(source.contains("\"" + BindingGenerator.COMPILER + "\""));
        assertTrue(source.contains("index(MemorySegment p0, MemorySegment p1)"));
    }

    @Test void rejectsUnsupportedAbiBeforeCallingNativeCode() throws Exception {
        Path ast = dir.resolve("bad.json");
        for (String type : List.of("uint64_t", "void *", "uint8_t *", "SomeStruct")) {
            Files.writeString(ast, """
                {"inner":[{"kind":"FunctionDecl","loc":{},"name":"bad","storageClass":"extern",
                "type":{"qualType":"void (%s)"},"inner":[{"kind":"ParmVarDecl","name":"input","type":{"qualType":"%s"}}]}]}
                """.formatted(type, type));
            var e = assertThrows(IllegalArgumentException.class, () -> Abi.read(ast));
            assertTrue(e.getMessage().contains("bad") && e.getMessage().contains(type));
        }
    }

    @Test void comparesActualLinkerInput() throws Exception {
        var abi = new Abi(List.of(new Abi.Function("add", INT, List.of(INT, INT))));
        Path exports = dir.resolve("exports.txt");
        Files.writeString(exports, "define dllexport ccc i32 @add(i32 %p0, i32 %p1) #0 {");
        abi.verifyWindows(exports);
        Files.writeString(exports, "define dllexport ccc i64 @add(i32 %p0, i32 %p1) #0 {");
        assertThrows(IllegalArgumentException.class, () -> abi.verifyWindows(exports));
    }
}
