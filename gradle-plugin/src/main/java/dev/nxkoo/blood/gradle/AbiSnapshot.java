package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.Abi;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Stable semantic output of the raw Clang/Win64 validation task. */
final class AbiSnapshot {
    private static final String FORMAT = "blood4j-abi-v1";
    private static final Pattern FUNCTION = Pattern.compile("([a-zA-Z_][a-zA-Z_0-9]*)\\(([A-Z,]*)\\)->([A-Z]+)");

    private AbiSnapshot() {}

    static String encode(Abi abi) {
        return FORMAT + "\n" + abi.exports() + "\n" + abi.hash() + "\n";
    }

    static void write(Path path, Abi abi) throws IOException {
        byte[] bytes = encode(abi).getBytes(StandardCharsets.UTF_8);
        if (Files.isRegularFile(path) && Arrays.equals(Files.readAllBytes(path), bytes)) return;
        Files.createDirectories(path.toAbsolutePath().getParent());
        Files.write(path, bytes);
    }

    static Abi read(Path path) throws IOException {
        String text = Files.readString(path);
        String[] lines = text.split("\n", -1);
        if (lines.length != 4 || !FORMAT.equals(lines[0]) || !lines[3].isEmpty()) {
            throw new IOException("Invalid Blood4J ABI snapshot: " + path);
        }
        try {
            List<Abi.Function> functions = new ArrayList<>();
            for (String entry : lines[1].split(";", -1)) {
                var match = FUNCTION.matcher(entry);
                if (!match.matches()) throw new IllegalArgumentException("Malformed signature");
                var result = Abi.Type.valueOf(match.group(3));
                if (result == Abi.Type.READ || result == Abi.Type.WRITE) throw new IllegalArgumentException("Slice return");
                List<Abi.Type> parameters = new ArrayList<>();
                if (!match.group(2).isEmpty()) {
                    for (String arg : match.group(2).split(",", -1)) {
                        var type = Abi.Type.valueOf(arg);
                        if (type == Abi.Type.VOID) throw new IllegalArgumentException("Void parameter");
                        parameters.add(type);
                    }
                }
                functions.add(new Abi.Function(match.group(1), result, parameters));
            }
            Abi abi = new Abi(functions);
            if (!encode(abi).equals(text)) throw new IllegalArgumentException("Non-canonical signature or digest mismatch");
            return abi;
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid Blood4J ABI snapshot: " + path, e);
        }
    }
}
