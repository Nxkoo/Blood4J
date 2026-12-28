package dev.nxkoo.blood.reverse;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Command line entry point for source export, native builds and native execution. */
public final class ReverseCli {
    private static final String HELP = """
            Blood4J Java-to-Blood
              export --source FILE --class CLASS (--output FILE | --package-dir DIR) [--profile PROFILE]
              build  --source FILE --class CLASS --method NAME --output EXE [--blood PATH] [--profile PROFILE]
              run    --source FILE --class CLASS --method NAME [--blood PATH] [--profile PROFILE] [--arg VALUE]...
              run    --source FILE --class CLASS --method NAME [--blood PATH] [--profile PROFILE] --args VALUE...
            Profiles: scalar-v1 (default), scalar-branchless-v1 (opt-in), read-only-bytes-v1, mismatch-simd-v1, mismatch-simd-tail-v1, equals-simd-v1 (experimental; @FILE for bytes).
            Optional for run/build: --cache-dir EXISTING_TRUSTED_DIR --cache-toolchain-id LOWERCASE_SHA256.
            Outputs are never overwritten. Native builds require Blood 0.0.23 and a host linker.
            """;

    private ReverseCli() {}

    public static void main(String[] args) {
        int exit = execute(args, System.out, System.err);
        if (exit != 0) {
            System.exit(exit);
        }
    }

    /** Returns the command status without terminating the calling JVM. */
    public static int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || args.length == 1 && args[0].equals("--help")) {
            (args.length == 0 ? err : out).print(HELP);
            return args.length == 0 ? 2 : 0;
        }
        try {
            String command = args[0];
            Set<String> allowed = switch (command) {
                case "export" -> Set.of("--source", "--class", "--output", "--package-dir", "--profile");
                case "build" -> Set.of("--source", "--class", "--method", "--output", "--blood", "--profile", "--cache-dir", "--cache-toolchain-id");
                case "run" -> Set.of("--source", "--class", "--method", "--blood", "--arg", "--args", "--profile", "--cache-dir", "--cache-toolchain-id");
                default -> throw new IllegalArgumentException("Unknown command: " + command);
            };
            var options = readOptions(args, allowed);
            Path source = Path.of(options.require("--source"));
            String type = options.require("--class");
            var profile = switch (options.values().getOrDefault("--profile", "scalar-v1")) {
                case "scalar-v1" -> JavaToBlood.Profile.SCALAR_V1;
                case "scalar-branchless-v1" -> JavaToBlood.Profile.SCALAR_BRANCHLESS_V1;
                case "read-only-bytes-v1" -> JavaToBlood.Profile.READ_ONLY_BYTES_V1;
                case "mismatch-simd-v1" -> JavaToBlood.Profile.MISMATCH_SIMD_V1;
                case "mismatch-simd-tail-v1" -> JavaToBlood.Profile.MISMATCH_SIMD_TAIL_V1;
                case "equals-simd-v1" -> JavaToBlood.Profile.EQUALS_SIMD_V1;
                default -> throw new IllegalArgumentException("Unknown Java-to-Blood profile");
            };
            if (command.equals("export")) {
                String output = options.values().get("--output");
                String directory = options.values().get("--package-dir");
                if ((output == null) == (directory == null)) {
                    throw new IllegalArgumentException("Choose exactly one of --output and --package-dir");
                }
                Path target = NativeRunner.requireNewOutput(Path.of(output == null ? directory : output));
                var program = compile(source, type, profile);
                if (output == null) {
                    NativeRunner.exportPackage(program, target);
                } else {
                    NativeRunner.exportSource(program, target);
                }
                return 0;
            }
            String method = options.require("--method");
            Path destination = command.equals("build")
                    ? NativeRunner.requireNewOutput(Path.of(options.require("--output"))) : null;
            String compiler = options.values().get("--blood");
            String cache = options.values().get("--cache-dir");
            String pin = options.values().get("--cache-toolchain-id");
            var runner = new NativeRunner(compiler == null ? null : Path.of(compiler),
                    cache == null ? null : Path.of(cache), pin);
            var program = compile(source, type, profile);
            try (var kernel = runner.compile(program, method)) {
                if (destination != null) {
                    kernel.saveExecutable(destination);
                } else {
                    out.println(kernel.run(options.arguments()));
                }
            }
            return 0;
        } catch (IllegalArgumentException invalid) {
            err.println("blood4j reverse: " + invalid.getMessage());
            return 2;
        } catch (IOException failed) {
            err.println("blood4j reverse: " + failed.getMessage());
            return 1;
        }
    }

    private static JavaToBlood.Translation compile(Path source, String type, JavaToBlood.Profile profile)
            throws IOException {
        if (javax.tools.ToolProvider.getSystemJavaCompiler() == null) {
            throw new IOException("A full JDK is required to translate Java");
        }
        return JavaToBlood.compile(source, type, profile);
    }

    private record Options(Map<String, String> values, List<String> arguments) {
        private String require(String name) {
            String value = values.get(name);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Missing " + name);
            }
            return value;
        }
    }

    private static Options readOptions(String[] args, Set<String> allowed) {
        var values = new HashMap<String, String>();
        var inputs = new ArrayList<String>();
        for (int i = 1; i < args.length; i++) {
            String option = args[i];
            if (!allowed.contains(option)) {
                throw new IllegalArgumentException("Unexpected option: " + option);
            }
            if (option.equals("--args")) {
                if (!inputs.isEmpty()) {
                    throw new IllegalArgumentException("Use repeated --arg or trailing --args, not both");
                }
                while (++i < args.length) {
                    inputs.add(args[i]);
                }
                break;
            }
            if (++i >= args.length || args[i].startsWith("--")) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            if (option.equals("--arg")) {
                inputs.add(args[i]);
            } else if (values.putIfAbsent(option, args[i]) != null) {
                throw new IllegalArgumentException("Repeated option: " + option);
            }
        }
        return new Options(Map.copyOf(values), List.copyOf(inputs));
    }
}
