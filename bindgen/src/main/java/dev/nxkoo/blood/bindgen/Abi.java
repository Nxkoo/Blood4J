package dev.nxkoo.blood.bindgen;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Public signatures in compiler order-independent form. */
public record Abi(List<Function> functions) {
    static final Set<String> HOOKS = Set.of("blood_thread_enter", "blood_thread_leave",
        "blood_last_trap_code", "blood_last_trap_msg", "blood_cdylib_last_trap");

    public Abi {
        functions = functions.stream().sorted(Comparator.comparing(Function::symbol)).toList();
        if (functions.isEmpty()) throw new IllegalArgumentException("No @export functions found");
        Set<String> methods = new HashSet<>();
        for (Function fn : functions) {
            requireName(fn.javaName());
            if (!methods.add(fn.javaName())) throw new IllegalArgumentException("Duplicate Java method: " + fn.javaName());
        }
    }

    public enum Type {
        INT("int", "JAVA_INT", "i32"), LONG("long", "JAVA_LONG", "i64"),
        FLOAT("float", "JAVA_FLOAT", "float"), DOUBLE("double", "JAVA_DOUBLE", "double"),
        VOID("void", "", "void"), READ("byte[]", "ADDRESS, JAVA_LONG", "ptr,i64"),
        WRITE("byte[]", "ADDRESS, JAVA_LONG", "ptr,i64");

        final String java, layout, llvm;
        Type(String java, String layout, String llvm) {
            this.java = java;
            this.layout = layout;
            this.llvm = llvm;
        }

        boolean bytes() { return this == READ || this == WRITE; }

        static Type scalar(String symbol, String spelling) {
            return switch (spelling) {
                case "void" -> VOID;
                case "int32_t" -> INT;
                case "int64_t" -> LONG;
                case "float" -> FLOAT;
                case "double" -> DOUBLE;
                default -> throw unsupported(symbol, spelling);
            };
        }
    }

    public record Function(String symbol, Type result, List<Type> args) {
        public Function {
            requireName(symbol);
            args = List.copyOf(args);
        }

        public String javaName() {
            return Pattern.compile("_([a-z])").matcher(symbol)
                .replaceAll(m -> m.group(1).toUpperCase(Locale.ROOT));
        }

        String signature() {
            return symbol + "(" + args.stream().map(Enum::name).collect(Collectors.joining(",")) + ")->" + result;
        }
    }

    static void requireName(String word) {
        if (!word.matches("[a-zA-Z_][a-zA-Z_0-9]*") || SourceVersion.isKeyword(word)
            || Set.of("record", "sealed", "permits", "var", "yield", "getClass", "wait", "notify",
                "notifyAll", "hashCode", "toString", "finalize", "clone").contains(word)) {
            throw new IllegalArgumentException("Rename invalid or reserved Java identifier: " + word);
        }
    }

    static IllegalArgumentException unsupported(String symbol, String spelling) {
        return new IllegalArgumentException(symbol + ": unsupported ABI type '" + spelling
            + "'. Export a signed scalar or a named [u8] slice.");
    }

    /** Read only external declarations in the primary translation unit. */
    public static Abi read(Path ast) throws IOException {
        List<Function> functions = new ArrayList<>();
        try (var reader = Files.newBufferedReader(ast)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            for (var node : root.getAsJsonArray("inner")) {
                var declaration = node.getAsJsonObject();
                if (!kind(declaration, "FunctionDecl") || declaration.has("isImplicit")
                    || declaration.getAsJsonObject("loc").has("includedFrom")
                    || !declaration.has("storageClass") || !"extern".equals(declaration.get("storageClass").getAsString())) continue;
                String symbol = declaration.get("name").getAsString();
                if (HOOKS.contains(symbol)) continue;
                String type = spelling(declaration);
                if (declaration.has("variadic") || !type.contains(" (")) throw unsupported(symbol, type);
                Type result = Type.scalar(symbol, type.substring(0, type.indexOf(" (")));
                var params = new ArrayList<JsonObject>();
                if (declaration.has("inner")) for (var arg : declaration.getAsJsonArray("inner")) {
                    if (kind(arg.getAsJsonObject(), "ParmVarDecl")) params.add(arg.getAsJsonObject());
                }
                var args = new ArrayList<Type>();
                for (int i = 0; i < params.size(); i++) {
                    var p = params.get(i);
                    String c = spelling(p);
                    if (c.equals("const uint8_t *") || c.equals("uint8_t *")) {
                        if (++i >= params.size() || !p.has("name")) throw unsupported(symbol, c);
                        String name = p.get("name").getAsString();
                        var next = params.get(i);
                        if (!name.endsWith("_ptr") || !next.has("name") ||
                            !next.get("name").getAsString().equals(name.substring(0, name.length()-4) + "_len") ||
                            !spelling(next).equals("size_t")) throw unsupported(symbol, c + " without matching length");
                        String width = next.getAsJsonObject("type").get("desugaredQualType").getAsString();
                        if (!Set.of("unsigned long", "unsigned long long").contains(width)) throw unsupported(symbol, width);
                        args.add(c.startsWith("const") ? Type.READ : Type.WRITE);
                    } else {
                        args.add(Type.scalar(symbol, c));
                    }
                }
                functions.add(new Function(symbol, result, args));
            }
        }
        return new Abi(functions);
    }

    private static boolean kind(JsonObject node, String kind) { return kind.equals(node.get("kind").getAsString()); }
    private static String spelling(JsonObject node) { return node.getAsJsonObject("type").get("qualType").getAsString(); }

    public void verifyWindows(Path definitions) throws IOException {
        Map<String, String> exports = new TreeMap<>();
        Pattern fn = Pattern.compile("^define dllexport ccc (\\w+) @(\\w+)\\(([^)]*)\\).*");
        for (String line : Files.readAllLines(definitions)) {
            var match = fn.matcher(line);
            if (!match.matches()) continue;
            String parameters = Arrays.stream(match.group(3).split(",")).map(x -> x.strip().split(" ")[0])
                .collect(Collectors.joining(","));
            exports.put(match.group(2), match.group(1) + "(" + parameters + ")");
        }
        for (Function f : functions) {
            String expected = f.result.llvm + "(" + f.args.stream().map(t -> t.llvm).collect(Collectors.joining(",")) + ")";
            String actual = exports.remove(f.symbol);
            if (!expected.equals(actual)) throw new IllegalArgumentException("Win64 ABI mismatch for " + f.symbol +
                ": expected " + expected + ", got " + actual);
        }
        if (!exports.isEmpty()) throw new IllegalArgumentException("Unexpected Win64 exports: " + exports.keySet());
    }

    public String exports() { return functions.stream().map(Function::signature).collect(Collectors.joining(";")); }
    public String hash() { return digest(exports().getBytes(StandardCharsets.UTF_8)); }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
