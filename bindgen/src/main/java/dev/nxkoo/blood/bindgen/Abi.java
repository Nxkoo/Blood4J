package dev.nxkoo.blood.bindgen;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** Public signatures in compiler order-independent form. */
public record Abi(List<Function> functions) {
    static final Set<String> HOOKS = Set.of("blood_thread_enter", "blood_thread_leave",
        "blood_last_trap_code", "blood_last_trap_msg", "blood_cdylib_last_trap");

    private static final Set<String> RESERVED = Set.of("record", "sealed", "permits", "var", "yield",
        "getClass", "wait", "notify", "notifyAll", "hashCode", "toString", "finalize", "clone");
    private static final Pattern WINDOWS_FUNCTION = Pattern.compile("^define dllexport ccc ((?:zeroext )?\\w+) @(\\w+)\\(([^)]*)\\).*");
    private static final Pattern WINDOWS_HOOK = Pattern.compile("^define dllexport (?:i32 @(?:blood_thread_enter|blood_last_trap_code|blood_cdylib_last_trap)|void @blood_thread_leave|ptr @blood_last_trap_msg)\\(\\).*");

    public Abi {
        functions = functions.stream().sorted(Comparator.comparing(Function::symbol)).toList();
        if (functions.isEmpty()) throw new IllegalArgumentException("No @export functions found");
        Set<String> methods = new HashSet<>();
        for (Function fn : functions) {
            String name = fn.javaName();
            requireName(name);
            if (!methods.add(name)) throw new IllegalArgumentException("Duplicate Java method: " + name);
        }
    }

    public enum Type {
        INT("int", "JAVA_INT", "i32"), LONG("long", "JAVA_LONG", "i64"),
        BOOLEAN("boolean", "JAVA_BOOLEAN", "zeroext i1"),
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
                case "_Bool", "bool" -> BOOLEAN;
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
            Objects.requireNonNull(result, "result");
            if (result.bytes()) throw unsupported(symbol, result.name() + " return");
            args = List.copyOf(args);
            int nativeSlots = 0;
            for (Type type : args) {
                if (type == Type.VOID) throw unsupported(symbol, "void parameter");
                nativeSlots += type.bytes() ? 3 : type == Type.LONG || type == Type.DOUBLE ? 2 : 1;
            }
            // invokeExact uses a receiver slot in addition to the flattened native carriers.
            if (nativeSlots > 254) throw unsupported(symbol, "more than 254 native JVM parameter slots");
        }

        public String javaName() {
            // Reverse exports preserve the Java method spelling after the reserved
            // j2b_ prefix. Replacing every underscore would merge fooBar and foo_bar.
            // Uppercase/underscore suffixes keep the separator to preserve injectivity.
            if (symbol.startsWith("j2b_") && symbol.length() > 4) {
                char first = symbol.charAt(4);
                if (first >= 'a' && first <= 'z')
                    return "j2b" + Character.toUpperCase(first) + symbol.substring(5);
                return symbol;
            }
            int underscore = symbol.indexOf('_');
            if (underscore < 0) return symbol;
            var name = new StringBuilder(symbol.length());
            name.append(symbol, 0, underscore);
            for (int i = underscore; i < symbol.length(); i++) {
                char c = symbol.charAt(i);
                if (c == '_' && i + 1 < symbol.length()) {
                    char next = symbol.charAt(i + 1);
                    if (next >= 'a' && next <= 'z') {
                        name.append((char) (next - ('a' - 'A')));
                        i++;
                        continue;
                    }
                }
                name.append(c);
            }
            return name.toString();
        }

        String signature() {
            var text = new StringBuilder(symbol.length() + 8 + args.size() * 6);
            appendSignature(text);
            return text.toString();
        }

        void appendSignature(StringBuilder text) {
            text.append(symbol).append('(');
            for (int i = 0; i < args.size(); i++) {
                if (i != 0) text.append(',');
                text.append(args.get(i).name());
            }
            text.append(")->").append(result.name());
        }
    }

    static boolean identifier(String word) {
        if (word == null || word.isEmpty()) return false;
        char first = word.charAt(0);
        if (!asciiLetter(first) && first != '_') return false;
        for (int i = 1; i < word.length(); i++) {
            char c = word.charAt(i);
            if (!asciiLetter(c) && c != '_' && (c < '0' || c > '9')) return false;
        }
        return true;
    }

    private static boolean asciiLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    static void requireName(String word) {
        if (!identifier(word) || SourceVersion.isKeyword(word) || RESERVED.contains(word)) {
            throw new IllegalArgumentException("Rename invalid or reserved Java identifier: " + word);
        }
    }

    static IllegalArgumentException unsupported(String symbol, String spelling) {
        return new IllegalArgumentException(symbol + ": unsupported ABI type '" + spelling
            + "'. Export a supported scalar or a named [u8] slice.");
    }

    /** Read only external declarations in the primary translation unit. */
    public static Abi read(Path ast) throws IOException {
        return ClangAstReader.read(ast);
    }

    public void verifyWindows(Path definitions) throws IOException {
        Map<String, String> exports = new HashMap<>();
        try (var reader = Files.newBufferedReader(definitions)) {
            for (String line; (line = reader.readLine()) != null;) {
                if (WINDOWS_HOOK.matcher(line).matches()) continue;
                var match = WINDOWS_FUNCTION.matcher(line);
                if (!match.matches()) {
                    if (line.startsWith("define dllexport "))
                        throw new IllegalArgumentException("Unrecognized Win64 export definition: " + line);
                    continue;
                }
                String parameters = windowsParameters(match.group(3));
                if (exports.putIfAbsent(match.group(2), match.group(1) + "(" + parameters + ")") != null)
                    throw new IllegalArgumentException("Duplicate Win64 export: " + match.group(2));
            }
        }
        for (Function f : functions) {
            var expected = new StringBuilder(f.result.llvm).append('(');
            for (int i = 0; i < f.args.size(); i++) {
                if (i != 0) expected.append(',');
                expected.append(f.args.get(i).llvm);
            }
            expected.append(')');
            String actual = exports.remove(f.symbol);
            if (!expected.toString().equals(actual)) throw new IllegalArgumentException("Win64 ABI mismatch for " + f.symbol +
                ": expected " + expected + ", got " + actual);
        }
        if (!exports.isEmpty()) throw new IllegalArgumentException("Unexpected Win64 exports: " + new TreeSet<>(exports.keySet()));
    }

    private static String windowsParameters(String text) {
        if (text.isBlank()) return "";
        var parameters = new StringBuilder(text.length());
        for (int start = 0; start < text.length();) {
            int end = text.indexOf(',', start);
            if (end < 0) end = text.length();
            String arg = text.substring(start, end).strip();
            if (arg.isEmpty() || end + 1 == text.length() && end < text.length())
                throw new IllegalArgumentException("Malformed Win64 export arguments: " + text);
            if (parameters.length() > 0) parameters.append(',');
            // Return attributes precede the type; argument attributes follow it.
            if (arg.startsWith("i1 zeroext ")) parameters.append("zeroext i1");
            else {
                int space = arg.indexOf(' ');
                parameters.append(arg, 0, space < 0 ? arg.length() : space);
            }
            start = end + 1;
        }
        return parameters.toString();
    }

    public String exports() {
        var text = new StringBuilder();
        for (Function f : functions) {
            if (!text.isEmpty()) text.append(';');
            f.appendSignature(text);
        }
        return text.toString();
    }
    public String hash() { return digest(exports().getBytes(StandardCharsets.UTF_8)); }

    static String digest(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
