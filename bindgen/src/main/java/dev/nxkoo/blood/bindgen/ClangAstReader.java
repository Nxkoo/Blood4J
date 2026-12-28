package dev.nxkoo.blood.bindgen;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static dev.nxkoo.blood.bindgen.Abi.Type;

/**
 * Reads only primary-unit function declarations and their direct parameters.
 * The full Clang AST includes compiler built-ins, included headers and body
 * trees; keeping those as Gson objects is unnecessary and potentially huge.
 */
final class ClangAstReader {
    private ClangAstReader() {}

    static Abi read(Path ast) throws IOException {
        var functions = new ArrayList<Abi.Function>();
        try (var in = new JsonReader(Files.newBufferedReader(ast))) {
            in.setStrictness(Strictness.STRICT);
            boolean rootInner = false;
            in.beginObject();
            while (in.hasNext()) {
                if (!in.nextName().equals("inner")) {
                    in.skipValue();
                    continue;
                }
                if (rootInner) throw malformed("duplicate translation unit inner");
                rootInner = true;
                in.beginArray();
                while (in.hasNext()) {
                    var declaration = declaration(in);
                    if (declaration != null) functions.add(declaration);
                }
                in.endArray();
            }
            in.endObject();
            if (!rootInner || in.peek() != JsonToken.END_DOCUMENT)
                throw malformed("expected one translation unit with declarations");
        } catch (IllegalStateException invalid) {
            throw new IOException("Malformed Clang AST", invalid);
        }
        return new Abi(functions);
    }

    private record Spelling(String qualified, String desugared) {}
    private record Parameter(String name, Spelling type) {}

    private static Abi.Function declaration(JsonReader in) throws IOException {
        String kind = null, symbol = null, storage = null;
        Spelling type = null;
        boolean implicit = false, variadic = false, location = false, included = false;
        List<Parameter> params = List.of();
        int seen = 0;
        in.beginObject();
        while (in.hasNext()) {
            String field = in.nextName();
            switch (field) {
                case "kind" -> { seen = once(seen, 1, field); kind = string(in); }
                case "name" -> { seen = once(seen, 2, field); symbol = string(in); }
                case "storageClass" -> { seen = once(seen, 4, field); storage = string(in); }
                case "type" -> {
                    seen = once(seen, 8, field);
                    if (kind != null && !kind.equals("FunctionDecl")) in.skipValue();
                    else type = spelling(in);
                }
                case "loc" -> {
                    seen = once(seen, 16, field);
                    included = includedLocation(in);
                    location = true;
                }
                case "isImplicit" -> { seen = once(seen, 32, field); implicit = true; in.skipValue(); }
                case "variadic" -> { seen = once(seen, 64, field); variadic = true; in.skipValue(); }
                case "inner" -> {
                    seen = once(seen, 128, field);
                    if (implicit || included || kind != null && !kind.equals("FunctionDecl")
                            || storage != null && !storage.equals("extern")) {
                        in.skipValue();
                    } else {
                        params = parameters(in);
                    }
                }
                default -> in.skipValue();
            }
        }
        in.endObject();
        if (!"FunctionDecl".equals(kind) || implicit || included || !"extern".equals(storage)) return null;
        if (!location || symbol == null || type == null || type.qualified() == null)
            throw malformed("incomplete external function declaration");
        if (Abi.HOOKS.contains(symbol)) return null;
        String signature = type.qualified();
        int resultEnd = signature.indexOf(" (");
        if (variadic || resultEnd < 1) throw Abi.unsupported(symbol, signature);
        Type result = Type.scalar(symbol, signature.substring(0, resultEnd));
        var args = new ArrayList<Type>(params.size());
        for (int i = 0; i < params.size(); i++) {
            var param = params.get(i);
            String c = qualified(symbol, param);
            if (c.equals("const uint8_t *") || c.equals("uint8_t *")) {
                if (++i >= params.size() || param.name() == null) throw Abi.unsupported(symbol, c);
                String name = param.name();
                var next = params.get(i);
                if (!name.endsWith("_ptr") || next.name() == null ||
                        !next.name().equals(name.substring(0, name.length() - 4) + "_len")
                        || !qualified(symbol, next).equals("size_t"))
                    throw Abi.unsupported(symbol, c + " without matching length");
                String width = next.type().desugared();
                if (!"unsigned long".equals(width) && !"unsigned long long".equals(width))
                    throw Abi.unsupported(symbol, String.valueOf(width));
                args.add(c.startsWith("const") ? Type.READ : Type.WRITE);
            } else {
                args.add(Type.scalar(symbol, c));
            }
        }
        return new Abi.Function(symbol, result, args);
    }

    private static String qualified(String symbol, Parameter p) throws IOException {
        if (p.type() == null || p.type().qualified() == null)
            throw malformed("missing parameter type: " + symbol);
        return p.type().qualified();
    }

    private static List<Parameter> parameters(JsonReader in) throws IOException {
        var params = new ArrayList<Parameter>();
        in.beginArray();
        while (in.hasNext()) {
            String kind = null, name = null;
            Spelling type = null;
            int seen = 0;
            in.beginObject();
            while (in.hasNext()) {
                String field = in.nextName();
                switch (field) {
                    case "kind" -> { seen = once(seen, 1, field); kind = string(in); }
                    case "name" -> { seen = once(seen, 2, field); name = string(in); }
                    case "type" -> {
                        seen = once(seen, 4, field);
                        if (kind != null && !kind.equals("ParmVarDecl")) in.skipValue();
                        else type = spelling(in);
                    }
                    default -> in.skipValue(); // including arbitrary nested AST bodies
                }
            }
            in.endObject();
            if ("ParmVarDecl".equals(kind)) params.add(new Parameter(name, type));
        }
        in.endArray();
        return params;
    }

    private static Spelling spelling(JsonReader in) throws IOException {
        String qualified = null, desugared = null;
        int seen = 0;
        in.beginObject();
        while (in.hasNext()) {
            String field = in.nextName();
            switch (field) {
                case "qualType" -> { seen = once(seen, 1, field); qualified = string(in); }
                case "desugaredQualType" -> { seen = once(seen, 2, field); desugared = string(in); }
                default -> in.skipValue();
            }
        }
        in.endObject();
        return new Spelling(qualified, desugared);
    }

    private static boolean includedLocation(JsonReader in) throws IOException {
        boolean included = false;
        in.beginObject();
        while (in.hasNext()) {
            if (in.nextName().equals("includedFrom")) {
                if (included) throw malformed("duplicate include location");
                included = true;
            }
            in.skipValue();
        }
        in.endObject();
        return included;
    }

    private static int once(int seen, int bit, String field) throws IOException {
        if ((seen & bit) != 0) throw malformed("duplicate declaration property: " + field);
        return seen | bit;
    }

    private static String string(JsonReader in) throws IOException {
        if (in.peek() != JsonToken.STRING) throw malformed("expected string: " + in.getPath());
        return in.nextString();
    }

    private static IOException malformed(String message) {
        return new IOException("Malformed Clang AST: " + message);
    }
}
