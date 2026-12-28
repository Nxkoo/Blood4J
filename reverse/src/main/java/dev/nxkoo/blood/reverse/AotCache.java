package dev.nxkoo.blood.reverse;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/** Local trusted AOT cache. A cache entry is never executed in place. */
final class AotCache {
    private static final byte[] MAGIC = "B4JAOT01".getBytes(StandardCharsets.US_ASCII);
    private static final int SHA_BYTES = 32;
    private static final int HEADER_SIZE = MAGIC.length + 2 * SHA_BYTES + Long.BYTES;
    private static final long MAX_BINARY = 64L * 1024 * 1024;
    private static final long MAX_STORED = 1024L * 1024 * 1024;
    private static final int MAX_ENTRIES = 256;
    private static final Duration LOCK_TIMEOUT = Duration.ofSeconds(30);
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern ENTRY = Pattern.compile("[0-9a-f]{64}\\.b4j");
    private static final Pattern STAGING = Pattern.compile("\\.b4j-aot-[0-9]+\\.tmp");
    private static final String LOCK_FILE = ".b4j-aot.lock";
    private static final String PAYLOAD = "artifact.bin";
    private static final LinkOption NO_LINK = LinkOption.NOFOLLOW_LINKS;
    private static final HexFormat HEX = HexFormat.of();

    private final Path root;
    private final String toolchainPin;

    static AotCache open(Path directory, String pin) throws IOException {
        if (pin == null || !KEY.matcher(pin).matches()) {
            throw new IllegalArgumentException("AOT cache requires a lowercase 64-digit SHA-256 toolchain manifest pin");
        }
        var cache = new AotCache(directory.toAbsolutePath().normalize(), pin);
        cache.verifyRoot();
        return cache;
    }

    private AotCache(Path root, String toolchainPin) {
        this.root = root;
        this.toolchainPin = toolchainPin;
    }

    /**
     * The caller's content pin covers external linker, standard library and SDK files whose
     * resolution belongs to Blood and the platform. It must be rotated when they change.
     * Actual compiler bytes/banner and the effective child environment are always fingerprinted.
     */
    String key(String source, String manifest, JavaToBlood.Method method, List<String> buildArguments,
               Path compiler, byte[] compilerHash, String compilerStdout, String compilerStderr,
               Map<String, String> environment) throws IOException {
        if (compilerHash.length != SHA_BYTES) throw new IllegalArgumentException("Invalid compiler SHA-256");
        var hash = digest();
        try (var data = new DataOutputStream(new DigestOutputStream(java.io.OutputStream.nullOutputStream(), hash))) {
            frame(data, "blood4j-trusted-aot-v1");
            frame(data, toolchainPin);
            frame(data, System.getProperty("os.name"));
            frame(data, System.getProperty("os.arch"));
            frame(data, System.getProperty("os.version"));
            frame(data, compiler.toString());
            data.write(compilerHash);
            frame(data, compilerStdout);
            frame(data, compilerStderr);
            frame(data, source);
            frame(data, manifest);
            frame(data, method.name());
            frame(data, method.symbol());
            frame(data, method.result());
            data.writeInt(method.parameters().size());
            for (String parameter : method.parameters()) frame(data, parameter);
            data.writeInt(buildArguments.size());
            for (String argument : buildArguments) frame(data, argument);
            var sorted = new TreeMap<>(environment);
            data.writeInt(sorted.size());
            for (var entry : sorted.entrySet()) {
                frame(data, entry.getKey());
                frame(data, entry.getValue());
            }
        }
        return HEX.formatHex(hash.digest());
    }

    private static void frame(DataOutputStream data, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        data.writeInt(bytes.length);
        data.write(bytes);
    }

    static byte[] hashCompiler(Path actualCompiler) throws IOException {
        regular(actualCompiler);
        return hashFile(actualCompiler);
    }

    /** On a hit, copy the exact validated bytes to a new private path. No cached file is loaded. */
    boolean restore(String key, Path privateOutput) throws IOException {
        verifyRoot();
        if (!Files.exists(entry(key), NO_LINK)) return false;
        // Serialize with publication: a crash may leave a reserved key without its payload;
        // a healthy publisher completes before the reader inspects its address.
        try (var channel = lockChannel(); var lock = acquire(channel)) {
            verifyRoot();
            return restoreLocked(key, privateOutput);
        }
    }

    private boolean restoreLocked(String key, Path privateOutput) throws IOException {
        Path address = entry(key);
        if (!Files.exists(address, NO_LINK)) return false;
        Path entry = payload(address);
        long fileSize = regular(entry).size();
        if (fileSize < HEADER_SIZE + 4 || fileSize > HEADER_SIZE + MAX_BINARY) throw corrupt(key);
        boolean created = false;
        var actualHash = digest();
        try (var in = new DataInputStream(Files.newInputStream(entry, StandardOpenOption.READ, NO_LINK))) {
            if (!Arrays.equals(in.readNBytes(MAGIC.length), MAGIC)
                    || !Arrays.equals(in.readNBytes(SHA_BYTES), HEX.parseHex(key))) throw corrupt(key);
            long length = in.readLong();
            if (length < 4 || length > MAX_BINARY || fileSize != HEADER_SIZE + length) throw corrupt(key);
            byte[] expectedHash = in.readNBytes(SHA_BYTES);
            if (expectedHash.length != SHA_BYTES) throw corrupt(key);
            try (var out = new DigestOutputStream(Files.newOutputStream(privateOutput, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE), actualHash)) {
                created = true;
                copyExactly(in, out, length);
            }
            if (in.read() != -1 || !MessageDigest.isEqual(expectedHash, actualHash.digest())) throw corrupt(key);
            var posix = Files.getFileAttributeView(privateOutput, PosixFileAttributeView.class, NO_LINK);
            if (posix != null) posix.setPermissions(Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
            return true;
        } catch (IOException | RuntimeException failure) {
            if (created) {
                try { Files.deleteIfExists(privateOutput); }
                catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    /**
     * Atomically admit one complete container. Concurrent compilers may both compile; only
     * the first valid container wins. The loser returns a verified private copy of the winner,
     * so all callers using this key receive the same persisted bytes.
     */
    Path publish(String key, Path privateBinary) throws IOException {
        verifyRoot();
        Path destination = entry(key);
        try (var channel = lockChannel(); var lock = acquire(channel)) {
            verifyRoot();
            if (Files.exists(destination, NO_LINK)) return winner(key, privateBinary);
            long size = regular(privateBinary).size();
            if (size < 4 || size > MAX_BINARY) throw new IOException("Native binary exceeds AOT cache artifact limit");
            var capacity = capacity();
            if (capacity.entries() >= MAX_ENTRIES || capacity.bytes() + HEADER_SIZE + size > MAX_STORED) {
                throw new IOException("AOT cache is full; select a new trusted directory or clear old entries manually");
            }
            byte[] binaryHash = hashFile(privateBinary);
            Path stage = Files.createTempFile(root, ".b4j-aot-", ".tmp");
            try {
                var stagedHash = digest();
                try (var out = new DataOutputStream(Files.newOutputStream(stage, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING, NO_LINK));
                     var in = new DigestInputStream(Files.newInputStream(privateBinary, StandardOpenOption.READ, NO_LINK),
                             stagedHash)) {
                    out.write(MAGIC);
                    out.write(HEX.parseHex(key));
                    out.writeLong(size);
                    out.write(binaryHash);
                    copyExactly(in, out, size);
                    if (in.read() != -1 || !MessageDigest.isEqual(binaryHash, stagedHash.digest())) {
                        throw new IOException("Native binary changed during cache publication");
                    }
                }
                try (var durable = FileChannel.open(stage, StandardOpenOption.WRITE, NO_LINK)) {
                    durable.force(true);
                }
                // A new address directory is an atomic, never-replacing reservation. Under
                // the cache lock, its payload path is fresh and private to this publisher.
                // Readers acquire the lock; interruption leaves an incomplete address that
                // is refused, never a partially written executable or a replaced entry.
                try {
                    Files.createDirectory(destination);
                } catch (FileAlreadyExistsException competing) {
                    return winner(key, privateBinary);
                }
                try {
                    Files.move(stage, destination.resolve(PAYLOAD), StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException | RuntimeException failure) {
                    try { Files.deleteIfExists(destination); }
                    catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
                return privateBinary;
            } finally {
                Files.deleteIfExists(stage);
            }
        }
    }

    private Path winner(String key, Path privateBinary) throws IOException {
        Path copy = privateBinary.resolveSibling("b4j-cache-winner-" + UUID.randomUUID() +
                (System.getProperty("os.name").startsWith("Windows") ? ".exe" : ""));
        if (!restoreLocked(key, copy)) throw new IOException("AOT cache winner disappeared");
        return copy;
    }

    private FileChannel lockChannel() throws IOException {
        Path lockPath = root.resolve(LOCK_FILE);
        if (Files.exists(lockPath, NO_LINK)) regular(lockPath);
        return FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, NO_LINK);
    }

    private static Path payload(Path address) throws IOException {
        var attrs = Files.readAttributes(address, BasicFileAttributes.class, NO_LINK);
        if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther()) {
            throw new IOException("Invalid AOT cache address directory");
        }
        Path entry = address.resolve(PAYLOAD);
        if (!Files.exists(entry, NO_LINK)) throw new IOException("Incomplete AOT cache address; remove it manually");
        try (var contents = Files.newDirectoryStream(address)) {
            for (Path child : contents) {
                if (!child.equals(entry)) throw new IOException("Unexpected file in AOT cache address");
            }
        }
        regular(entry);
        return entry;
    }

    private static FileLock acquire(FileChannel channel) throws IOException {
        long deadline = System.nanoTime() + LOCK_TIMEOUT.toNanos();
        for (;;) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException competingThread) {
                // The same lock also serializes threads in this JVM.
            }
            if (System.nanoTime() - deadline >= 0) throw new IOException("Timed out waiting for AOT cache publication lock");
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for AOT cache publication lock", interrupted);
            }
        }
    }

    private record Capacity(int entries, long bytes) {}

    private Capacity capacity() throws IOException {
        int count = 0;
        long bytes = 0;
        try (var files = Files.newDirectoryStream(root)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.equals(LOCK_FILE)) {
                    if (regular(file).size() != 0) throw new IOException("Invalid AOT cache lock file");
                    continue;
                }
                if (!ENTRY.matcher(name).matches() && !STAGING.matcher(name).matches()) {
                    throw new IOException("AOT cache directory must be dedicated (unexpected entry: " + name + ")");
                }
                long size = regular(ENTRY.matcher(name).matches() ? payload(file) : file).size();
                if (size > HEADER_SIZE + MAX_BINARY) throw new IOException("Invalid file size in AOT cache");
                count++;
                if (count > MAX_ENTRIES || bytes > MAX_STORED - size) {
                    throw new IOException("AOT cache exceeds its capacity; clear it manually");
                }
                bytes += size;
            }
        }
        return new Capacity(count, bytes);
    }

    private Path entry(String key) {
        if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("Invalid AOT cache key");
        return root.resolve(key + ".b4j");
    }

    private void verifyRoot() throws IOException {
        for (Path p = root; p != null; p = p.getParent()) {
            var attrs = Files.readAttributes(p, BasicFileAttributes.class, NO_LINK);
            if (!attrs.isDirectory() || attrs.isOther() || attrs.isSymbolicLink()) {
                throw new IOException("AOT cache must be an existing local directory without linked path components");
            }
        }
        if (!root.toRealPath().equals(root)) throw new IOException("AOT cache path resolves through a link");
        var owner = Files.getOwner(root, NO_LINK);
        var user = root.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName(System.getProperty("user.name"));
        if (!owner.equals(user)) throw new IOException("AOT cache directory must be owned by the current user");
        var posix = Files.getFileAttributeView(root, PosixFileAttributeView.class, NO_LINK);
        if (posix != null) {
            var permissions = posix.readAttributes().permissions();
            if (permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
                throw new IOException("AOT cache directory must not be writable by other users or groups");
            }
        }
    }

    private static BasicFileAttributes regular(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NO_LINK);
        if (!attrs.isRegularFile() || attrs.isOther() || attrs.isSymbolicLink()) {
            throw new IOException("Expected an ordinary, non-linked AOT cache file: " + path.getFileName());
        }
        return attrs;
    }

    private static void copyExactly(InputStream in, java.io.OutputStream out, long length) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        while (length > 0) {
            int read = in.read(buffer, 0, (int) Math.min(length, buffer.length));
            if (read < 0) throw new IOException("Truncated AOT cache artifact");
            if (read == 0) continue;
            out.write(buffer, 0, read);
            length -= read;
        }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static byte[] hashFile(Path file) throws IOException {
        var hash = digest();
        try (var in = new DigestInputStream(Files.newInputStream(file, StandardOpenOption.READ, NO_LINK), hash)) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return hash.digest();
    }

    private static IOException corrupt(String key) {
        return new IOException("AOT cache integrity check failed for " + key + "; remove the invalid entry manually");
    }
}
