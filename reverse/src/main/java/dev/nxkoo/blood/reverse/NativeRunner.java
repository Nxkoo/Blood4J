package dev.nxkoo.blood.reverse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Compiles translated kernels to a host executable, without loading native code into the JVM. */
public final class NativeRunner {
    public static final String COMPILER_VERSION = "0.0.23";

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final String COMPILER_NAME = WINDOWS ? "blood.exe" : "blood";
    private static final String GENERATED_NAME = WINDOWS ? "j2b-native.exe" : "j2b-native";
    private static final Pattern VERSION = Pattern.compile(
            "\\Ablood " + Pattern.quote(COMPILER_VERSION) + "(?:\\s|\\z)");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]{1,19}");
    private static final int MAX_ROWS = 65_536;
    private static final int MAX_ARGUMENT_CHARS = 12_000;
    private static final int MAX_STREAM_BYTES = 256 * 1024;
    private static final long MAX_INPUT_FILE_BYTES = 64L * 1024 * 1024;
    private static final Duration VERSION_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration BUILD_TIMEOUT = Duration.ofMinutes(3);
    private static final List<String> BUILD_ARGUMENTS = List.of("build", "--release", "--opt", "3");
    private static final Duration RUN_TIMEOUT = Duration.ofSeconds(20);

    private final Path compiler;
    private final Path cacheDirectory;
    private final String cacheToolchainPin;

    /** Uses BLOOD4J_BLOOD, the conventional user installation, or PATH, in that order. */
    public NativeRunner() {
        this(null);
    }

    /** An explicit compiler must be a native executable, not a shell or batch script on Windows. */
    public NativeRunner(Path compiler) {
        this(compiler, null, null);
    }

    /**
     * Opts into a trusted local AOT cache. The caller owns the directory and maintains the
     * SHA-256 pin of its external compiler/linker/SDK manifest. No cache is selected by default.
     */
    public NativeRunner(Path compiler, Path cacheDirectory, String cacheToolchainPin) {
        if ((cacheDirectory == null) != (cacheToolchainPin == null)) {
            throw new IllegalArgumentException("AOT cache directory and toolchain identity must be provided together");
        }
        this.compiler = compiler;
        this.cacheDirectory = cacheDirectory;
        this.cacheToolchainPin = cacheToolchainPin;
    }

    static Path requireNewOutput(Path destination) throws IOException {
        Path target = destination.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IOException("Output parent directory does not exist: " + parent);
        }
        requireMissing(target);
        return target;
    }

    static void exportSource(JavaToBlood.Translation program, Path output) throws IOException {
        Path target = requireNewOutput(output);
        Path staging = Files.createTempFile(target.getParent(), ".j2b-source-", ".tmp");
        try {
            Files.writeString(staging, program.source());
            Files.move(staging, target);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    /** Exports a new, self-contained library package with its exact C ABI allowlist. */
    public static void exportPackage(JavaToBlood.Translation program, Path directory) throws IOException {
        Path target = requireNewOutput(directory);
        Path staging = Files.createTempDirectory(target.getParent(), ".j2b-export-");
        try {
            Path src = Files.createDirectory(staging.resolve("src"));
            Files.writeString(src.resolve("j2b.blood"), program.source(), StandardOpenOption.CREATE_NEW);
            Files.writeString(staging.resolve("package.blood"), manifest(program, null),
                    StandardOpenOption.CREATE_NEW);
            Files.move(staging, target);
        } finally {
            deleteTree(staging);
        }
    }

    /** Builds one selected public method. Close the result to remove its build directory. */
    public Kernel compile(JavaToBlood.Translation program, String methodName) throws IOException {
        requireSupportedHost();
        var method = program.methods().stream().filter(m -> m.name().equals(methodName)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No exported Java method named " + methodName));
        checkedIdentifier(method.symbol());
        checkType(method.result());
        method.parameters().stream().filter(type -> !type.equals("byte[]"))
                .forEach(NativeRunner::checkType);
        Path command = findCompiler();
        var cache = cacheDirectory == null ? null : AotCache.open(cacheDirectory, cacheToolchainPin);
        if (cache != null) command = command.toRealPath();
        Path temporary = Files.createTempDirectory("blood4j-native-");
        try {
            byte[] compilerHash = cache == null ? null : AotCache.hashCompiler(command);
            ProcessResult version = process(List.of(command.toString(), "--version"), temporary, VERSION_TIMEOUT);
            if (version.exitCode() != 0 || !VERSION.matcher(version.stdout()).find()) {
                throw new IOException("Blood " + COMPILER_VERSION + " required; detected "
                        + summary(version.stdout() + version.stderr()));
            }
            if (cache != null && !Arrays.equals(compilerHash, AotCache.hashCompiler(command))) {
                throw new IOException("Blood compiler changed during version verification; refusing to use AOT cache");
            }
            String source = program.source() + "\n" + entry(method);
            String packageManifest = manifest(program, method);
            Path output = temporary.resolve(GENERATED_NAME);
            String key = null;
            if (cache != null) {
                key = cache.key(source, packageManifest, method, BUILD_ARGUMENTS, command, compilerHash,
                        version.stdout(), version.stderr(), effectiveEnvironment());
                if (cache.restore(key, output)) {
                    verifyNativeOutput(output);
                    return new Kernel(temporary, output, List.copyOf(method.parameters()), method.result(), true);
                }
            }
            Path src = Files.createDirectory(temporary.resolve("src"));
            Files.writeString(src.resolve("j2b.blood"), source, StandardOpenOption.CREATE_NEW);
            Files.writeString(temporary.resolve("package.blood"), packageManifest, StandardOpenOption.CREATE_NEW);
            var argv = new ArrayList<String>();
            argv.add(command.toString());
            argv.addAll(BUILD_ARGUMENTS);
            argv.add("-o");
            argv.add(output.toString());
            ProcessResult build = process(argv, temporary, BUILD_TIMEOUT);
            if (build.exitCode() != 0) {
                throw new IOException("Blood build failed (exit " + build.exitCode() + "):\n"
                        + details(build));
            }
            verifyNativeOutput(output);
            boolean hit = false;
            if (cache != null) {
                if (!Arrays.equals(compilerHash, AotCache.hashCompiler(command))) {
                    throw new IOException("Blood compiler changed during native build; refusing to cache");
                }
                Path selected = cache.publish(key, output);
                hit = !selected.equals(output);
                output = selected;
                verifyNativeOutput(output);
            }
            return new Kernel(temporary, output, List.copyOf(method.parameters()), method.result(), hit);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                deleteTree(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** A built native executable. Arguments and results are canonical decimal or boolean text. */
    public static final class Kernel implements AutoCloseable {
        private final Path directory;
        private final Path binary;
        private final List<String> parameters;
        private final String result;
        private final boolean cacheHit;
        private boolean closed;

        private Kernel(Path directory, Path binary, List<String> parameters, String result, boolean cacheHit) {
            this.directory = directory;
            this.binary = binary;
            this.parameters = parameters;
            this.result = result;
            this.cacheHit = cacheHit;
        }

        /** True only when this handle obtained the verified persisted AOT cache entry. */
        public synchronized boolean cacheHit() {
            ensureOpen();
            return cacheHit;
        }

        /** Path valid while the handle is open; run directly with positional scalar arguments. */
        public synchronized Path binary() {
            ensureOpen();
            return binary;
        }

        /** Copies the standalone binary to a new file without overwriting. */
        public synchronized void saveExecutable(Path destination) throws IOException {
            ensureOpen();
            Path target = requireNewOutput(destination);
            Path staging = Files.createTempFile(target.getParent(), ".j2b-exe-", ".tmp");
            try {
                Files.copy(binary, staging, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                if (!WINDOWS && !Files.isExecutable(staging)) {
                    throw new IOException("Cannot preserve executable permissions");
                }
                Files.move(staging, target);
            } finally {
                Files.deleteIfExists(staging);
            }
        }

        /** Invokes the already-built binary once. */
        public synchronized String run(List<String> arguments) throws IOException {
            return runBatch(List.of(arguments)).getFirst();
        }

        /** Invokes batches of dynamic inputs; a build is shared across all calls. */
        public synchronized List<String> runBatch(List<List<String>> arguments) throws IOException {
            ensureOpen();
            if (arguments.size() > MAX_ROWS) {
                throw new IllegalArgumentException("At most " + MAX_ROWS + " input rows per batch");
            }
            var rows = new ArrayList<List<String>>(arguments.size());
            for (List<String> input : arguments) {
                if (input.size() != parameters.size()) {
                    throw new IllegalArgumentException("Expected " + parameters.size()
                            + " arguments; got " + input.size());
                }
                var row = new ArrayList<String>(input.size());
                for (int i = 0; i < input.size(); i++) {
                    row.add(parameters.get(i).equals("byte[]")
                            ? bytesFile(input.get(i)) : canonical(input.get(i), parameters.get(i)));
                }
                rows.add(row);
            }
            if (rows.isEmpty()) {
                return List.of();
            }
            if (parameters.isEmpty()) {
                return Collections.nCopies(rows.size(), runCommand(List.of(), 1).getFirst());
            }
            var results = new ArrayList<String>(rows.size());
            var payload = new ArrayList<String>();
            int chars = 0;
            int lines = 0;
            for (List<String> row : rows) {
                int extra = row.stream().mapToInt(a -> a.length() + 3).sum();
                if (extra > MAX_ARGUMENT_CHARS) {
                    throw new IllegalArgumentException("Native argument row exceeds the command size limit");
                }
                if (chars + extra > MAX_ARGUMENT_CHARS) {
                    results.addAll(runCommand(payload, lines));
                    payload.clear();
                    chars = 0;
                    lines = 0;
                }
                payload.addAll(row);
                chars += extra;
                lines++;
            }
            results.addAll(runCommand(payload, lines));
            return List.copyOf(results);
        }

        private List<String> runCommand(List<String> payload, int lines) throws IOException {
            var command = new ArrayList<String>(payload.size() + 1);
            command.add(binary.toString());
            command.addAll(payload);
            ProcessResult process = process(command, directory, RUN_TIMEOUT);
            if (process.exitCode() != 0) {
                throw new IOException("Native Blood execution failed (exit " + process.exitCode() + "):\n"
                        + details(process));
            }
            if (!process.stderr().isBlank()) {
                throw new IOException("Unexpected native Blood diagnostic:\n" + process.stderr());
            }
            List<String> response = process.stdout().lines().toList();
            if (response.size() != lines) {
                throw new IOException("Expected " + lines + " native results; got " + response.size());
            }
            try {
                for (String item : response) {
                    if (!item.equals(canonical(item, result))) {
                        throw new IllegalArgumentException("Non-canonical result");
                    }
                }
            } catch (IllegalArgumentException malformed) {
                throw new IOException("Malformed native Blood result", malformed);
            }
            return response;
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("Native kernel is closed");
            }
        }

        @Override
        public synchronized void close() throws IOException {
            if (!closed) {
                deleteTree(directory);
                closed = true;
            }
        }
    }

    private static String bytesFile(String value) throws IOException {
        if (value == null || !value.startsWith("@") || value.length() == 1) {
            throw new IllegalArgumentException("Expected @FILE for a byte-array argument");
        }
        Path input = Path.of(value.substring(1)).toAbsolutePath().normalize();
        if (!Files.isRegularFile(input, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Byte-array argument is not a regular file: " + input);
        }
        if (Files.size(input) > MAX_INPUT_FILE_BYTES) {
            throw new IOException("Byte-array input exceeds the native runner limit of 64 MiB");
        }
        return input.toString();
    }

    private static String canonical(String value, String type) {
        if (value == null) {
            throw new IllegalArgumentException("Null is not a " + type + " argument");
        }
        if (type.equals("boolean")) {
            if (value.equals("true") || value.equals("false")) {
                return value;
            }
            throw new IllegalArgumentException("Expected boolean value true or false");
        }
        if (!DECIMAL.matcher(value).matches()) {
            throw new IllegalArgumentException("Expected a decimal " + type + " value");
        }
        try {
            return switch (type) {
                case "int" -> Integer.toString(Integer.parseInt(value));
                case "long" -> Long.toString(Long.parseLong(value));
                default -> throw new IllegalArgumentException("Unsupported scalar type: " + type);
            };
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Value outside Java " + type + " range", invalid);
        }
    }

    private static void checkType(String type) {
        if (!type.equals("int") && !type.equals("long") && !type.equals("boolean")) {
            throw new IllegalArgumentException("Unsupported scalar type: " + type);
        }
    }

    private static String checkedIdentifier(String value) {
        if (!IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid Blood identifier: " + value);
        }
        return value;
    }

    private static String manifest(JavaToBlood.Translation program, JavaToBlood.Method executable) {
        var seen = new HashSet<String>();
        String symbols = program.methods().stream().map(m -> checkedIdentifier(m.symbol())).map(s -> {
            if (!seen.add(s)) {
                throw new IllegalArgumentException("Duplicate export symbol: " + s);
            }
            return "\"" + s + "\"";
        }).collect(Collectors.joining(", "));
        return "Package {\n    name: \"j2b\"\n    version: \"0.1.0\"\n    src: \"src\"\n"
                + (executable == null ? "" : "    entry: \"j2b.main\"\n")
                + "    caps: [" + (executable == null ? "" : executable.parameters().contains("byte[]")
                        ? ".Env, .Stdio, .Fs" : ".Env, .Stdio")
                + "]\n    ffi: Ffi { symbols: [" + symbols + "] }\n}\n";
    }

    private static String entry(JavaToBlood.Method method) {
        StringBuilder source = new StringBuilder();
        if (method.parameters().contains("int")) {
            source.append("""
                    fn b4j_cli_i32(value: str) -> i32 fails {std.Malformed, std.Overflow} {
                        let n = std.num.parse_i64(value)?;
                        if n < -2147483648 || n > 2147483647 { fail std.Overflow {}; }
                        n.to_i32()
                    }
                    """);
        }
        if (method.parameters().contains("boolean")) {
            source.append("""
                    fn b4j_cli_bool(value: str) -> bool fails {std.Malformed} {
                        if value == "true" { true }
                        else if value == "false" { false }
                        else { fail std.Malformed { at: 0 }; }
                    }
                    """);
        }
        if (method.parameters().contains("byte[]")) {
            source.append("""
                    fn b4j_cli_bytes(path: str) -> std.bytes.Bytes
                        needs { std.sys.Fs } fails {std.sys.IoError, std.Malformed, std.Overflow} {
                        let fd = std.sys.Fs.open(path, .ReadNonBlockNoFollow)?;
                        defer { std.sys.Fs.close_quiet(move fd); }
                        let stat = std.sys.Fs.stat_fd(fd)?;
                        if stat.kind != .File { fail std.Malformed { at: 0 }; }
                        if stat.len > %d { fail std.Overflow {}; }
                        let bytes = std.bytes.Bytes.with_capacity(stat.len);
                        let count = std.sys.Fs.read_at(fd, 0, stat.len, mut bytes)?;
                        if count != stat.len || std.sys.Fs.size(fd)? != stat.len {
                            fail std.Malformed { at: count };
                        }
                        bytes
                    }
                    """.formatted(MAX_INPUT_FILE_BYTES));
        }
        source.append("""
                pub fn main() fails {std.sys.IoError, std.Malformed, std.Overflow} {
                    provide { std.sys.Host } {
                        let args = std.os.args();
                """);
        int arity = method.parameters().size();
        if (arity == 0) {
            source.append("        if args.len() != 0 { fail std.Malformed { at: 0 }; }\n")
                    .append("        let value = ").append(method.symbol()).append("();\n")
                    .append("        std.sys.Stdio.write_out(\"$value\\n\")?;\n");
        } else {
            source.append("        if args.len() == 0 || args.len() % ").append(arity)
                    .append(" != 0 { fail std.Malformed { at: 0 }; }\n")
                    .append("        let i: u64 = 0;\n        while i < args.len() {\n");
            for (int j = 0; j < arity; j++) {
                String parser = switch (method.parameters().get(j)) {
                    case "int" -> "b4j_cli_i32";
                    case "long" -> "std.num.parse_i64";
                    case "boolean" -> "b4j_cli_bool";
                    case "byte[]" -> "b4j_cli_bytes";
                    default -> throw new IllegalStateException("Unknown translated scalar");
                };
                source.append("            let p").append(j).append(" = ").append(parser)
                        .append("(args[i + ").append(j).append("])?;\n");
            }
            source.append("            let value = ").append(method.symbol()).append('(');
            for (int j = 0; j < arity; j++) {
                if (j != 0) {
                    source.append(", ");
                }
                source.append('p').append(j);
                if (method.parameters().get(j).equals("byte[]")) {
                    source.append(".view_of()");
                }
            }
            source.append(");\n            std.sys.Stdio.write_out(\"$value\\n\")?;\n")
                    .append("            i = i + ").append(arity).append(";\n        }\n");
        }
        return source.append("    }\n}\n").toString();
    }

    private Path findCompiler() throws IOException {
        if (compiler != null) {
            return checkCompilerPath(compiler);
        }
        String override = System.getenv("BLOOD4J_BLOOD");
        if (override != null && !override.isBlank()) {
            return checkCompilerPath(Path.of(override));
        }
        String home = System.getProperty("user.home");
        if (home != null) {
            Path conventional = Path.of(home, ".blood", "bin", COMPILER_NAME);
            if (isCallable(conventional)) {
                return conventional.toAbsolutePath().normalize();
            }
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String directory : path.split(Pattern.quote(java.io.File.pathSeparator))) {
                if (!directory.isBlank()) {
                    Path candidate = Path.of(directory.replace("\"", ""), COMPILER_NAME);
                    if (isCallable(candidate)) {
                        return candidate.toAbsolutePath().normalize();
                    }
                }
            }
        }
        throw new IOException("Blood compiler not found; set BLOOD4J_BLOOD to the native executable");
    }

    private static boolean isCallable(Path path) {
        // The Windows JDK's access probe can return false for valid Win32 executables.
        return Files.isRegularFile(path) && (WINDOWS || Files.isExecutable(path));
    }
    private static Path checkCompilerPath(Path candidate) throws IOException {
        Path resolved = candidate.toAbsolutePath().normalize();
        if (!isCallable(resolved)
                || WINDOWS && !resolved.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe")) {
            throw new IOException("Expected an executable Blood compiler file: " + resolved);
        }
        return resolved;
    }

    private static void requireSupportedHost() throws IOException {
        String arch = System.getProperty("os.arch");
        if (!(WINDOWS || System.getProperty("os.name").equals("Linux"))
                || !("amd64".equals(arch) || "x86_64".equals(arch))) {
            throw new IOException("Native execution supports Windows x64 and Linux x86-64");
        }
    }

    private static void verifyNativeOutput(Path path) throws IOException {
        if (!isCallable(path)) {
            throw new IOException("Blood did not produce a runnable native executable");
        }
        try (InputStream stream = Files.newInputStream(path)) {
            byte[] magic = stream.readNBytes(4);
            boolean valid = magic.length == 4 && (WINDOWS
                    ? magic[0] == 'M' && magic[1] == 'Z'
                    : magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F');
            if (!valid) {
                throw new IOException("Blood did not produce a native executable for this host");
            }
        }
    }

    private static Map<String, String> effectiveEnvironment() {
        var environment = new ProcessBuilder().environment();
        configureEnvironment(environment);
        return Map.copyOf(environment);
    }

    static void configureEnvironment(Map<String, String> env) {
        String llvmKey=environmentKey(env,"BLOOD4J_LLVM_BIN");
        String llvm=env.get(llvmKey);
        if (llvm != null && !llvm.isBlank()) {
            // Windows environment variable names are case insensitive, but the ProcessBuilder
            // map need not be. Preserve an existing Path key instead of inserting a second PATH.
            String pathKey=environmentKey(env,"PATH");
            String inheritedPath=env.get(pathKey);
            env.put(pathKey,llvm+(inheritedPath==null||inheritedPath.isEmpty()
                    ? "" : java.io.File.pathSeparator+inheritedPath));
        }
    }

    private static String environmentKey(Map<String,String> env,String name) {
        if(!WINDOWS || env.containsKey(name))return name;
        return env.keySet().stream().filter(k->k.equalsIgnoreCase(name)).findFirst().orElse(name);
    }

    private record ProcessResult(int exitCode, String stdout, String stderr) {}

    private static ProcessResult process(List<String> command, Path directory, Duration timeout)
            throws IOException {
        if (WINDOWS) {
            var result=WindowsJobProcess.run(command,directory,effectiveEnvironment(),timeout,MAX_STREAM_BYTES);
            return new ProcessResult(result.exitCode(),result.stdout(),result.stderr());
        }
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile());
        configureEnvironment(builder.environment());
        Process child = builder.start();
        var stdout = new Collector(child.getInputStream());
        var stderr = new Collector(child.getErrorStream());
        Thread outReader = Thread.ofVirtual().name("blood4j-native-stdout").start(stdout);
        Thread errReader = Thread.ofVirtual().name("blood4j-native-stderr").start(stderr);
        var descendants = new HashSet<ProcessHandle>();
        boolean success = false;
        try {
            child.getOutputStream().close();
            long start = System.nanoTime();
            long timeoutNanos = timeout.toNanos();
            while (child.isAlive()) {
                child.descendants().forEach(descendants::add);
                long remaining = timeoutNanos - (System.nanoTime() - start);
                if (remaining <= 0) {
                    throw new IOException("Timed out after " + timeout.toSeconds() + " seconds: "
                            + Path.of(command.getFirst()).getFileName());
                }
                child.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
            }
            if (!outReader.join(Duration.ofSeconds(2)) || !errReader.join(Duration.ofSeconds(2))) {
                throw new IOException("Native child process left an output stream open");
            }
            String liveDescendants = liveDescendants(descendants);
            if (!liveDescendants.isEmpty()) {
                throw new IOException("Native child process left a descendant running: " + liveDescendants);
            }
            ProcessResult result = new ProcessResult(child.exitValue(), stdout.text(), stderr.text());
            success = true;
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for Blood", interrupted);
        } finally {
            if (!success) {
                child.descendants().forEach(descendants::add);
                descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                if (child.isAlive()) {
                    child.destroyForcibly();
                }
                // Recheck descendants captured before the parent could exit and reparent them.
                descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                outReader.interrupt();
                errReader.interrupt();
            }
        }
    }

    private static String liveDescendants(HashSet<ProcessHandle> descendants) throws InterruptedException {
        long start = System.nanoTime();
        long grace = TimeUnit.MILLISECONDS.toNanos(1_500);
        List<ProcessHandle> live;
        do {
            live = descendants.stream().filter(ProcessHandle::isAlive).toList();
            if (live.isEmpty()) {
                return "";
            }
            Thread.sleep(15);
        } while (System.nanoTime() - start < grace);
        return live.stream().map(handle -> handle.info().command()
                .map(command -> Path.of(command).getFileName().toString()).orElse("pid " + handle.pid()))
                .sorted().collect(Collectors.joining(", "));
    }

    private static final class Collector implements Runnable {
        private final InputStream input;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final AtomicReference<IOException> failure = new AtomicReference<>();
        private boolean exceeded;

        private Collector(InputStream input) {
            this.input = input;
        }

        @Override
        public void run() {
            try (input) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    int available = Math.min(read, MAX_STREAM_BYTES - bytes.size());
                    bytes.write(buffer, 0, available);
                    exceeded |= available < read;
                }
            } catch (IOException e) {
                failure.set(e);
            }
        }

        private String text() throws IOException {
            if (failure.get() != null) {
                throw new IOException("Could not read native process output", failure.get());
            }
            if (exceeded) {
                throw new IOException("Native process exceeded its " + MAX_STREAM_BYTES + "-byte output limit");
            }
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }

    private static String details(ProcessResult result) {
        String output = (result.stderr() + result.stdout()).strip();
        return output.length() <= 8_192 ? output : output.substring(0, 8_192) + "\n[output truncated]";
    }

    private static String summary(String output) {
        return output.lines().findFirst().filter(s -> !s.isBlank())
                .map(s -> s.substring(0, Math.min(160, s.length()))).orElse("no version output");
    }

    private static void requireMissing(Path path) throws IOException {
        if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new java.nio.file.FileAlreadyExistsException(
                    path.toString(), null, "Output already exists; refusing to overwrite");
        }
    }

    private static void deleteTree(Path directory) throws IOException {
        if (!Files.exists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> paths;
        try (var tree = Files.walk(directory)) {
            paths = tree.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }
}
