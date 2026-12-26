package dev.nxkoo.blood;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Properties;

/** Resolves the native resources carried by a generated binding. */
public final class NativeModule {
    /** Portable Linux-host compiler used for newly generated libraries on both targets. */
    public static final String CURRENT_COMPILER = "0.0.23-304e45c1";
    private NativeModule() {}

    public static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) {
            if (os.startsWith("windows")) return "windows-x86_64";
            if (os.equals("linux")) return "linux-x86_64";
        }
        throw new UnsupportedOperationException("Unsupported Blood platform: " + os + " " + arch);
    }

    public static BloodLibrary load(Class<?> owner, String module, String contract) {
        // Generated classes from 1.0.x link to this descriptor and remain pinned to their compiler.
        return load(owner, module, contract, "0.0.19-5e13f0cd");
    }

    public static BloodLibrary load(Class<?> owner, String module, String contract, String compiler) {
        if (!CURRENT_COMPILER.equals(compiler) && !"0.0.19-5e13f0cd".equals(compiler))
            throw new IllegalArgumentException("Unsupported Blood compiler: " + compiler);
        String platform = platform();
        if (!module.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Invalid module: " + module);
        String root = "/META-INF/blood4j/" + module + "/" + platform + "/";
        String name = System.mapLibraryName(module);
        Properties meta = new Properties();
        try {
            try (InputStream in = resource(owner, root + "manifest.properties")) {
                meta.load(in);
            }
            require(meta, "format", "1");
            require(meta, "module", module);
            require(meta, "platform", platform);
            require(meta, "compiler", compiler);
            require(meta, "abi", contract);
            require(meta, "abi", digest(meta.getProperty("exports", "").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            try (InputStream in = resource(owner, root + name)) {
                return BloodLibrary.load(extract(name, in.readAllBytes(), meta.getProperty("sha256")));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot extract " + root + name +
                ". Check write access to java.io.tmpdir and the native binary dependencies.", e);
        }
    }

    private static InputStream resource(Class<?> owner, String path) {
        InputStream in = owner.getResourceAsStream(path);
        if (in == null) throw new IllegalStateException("Missing native resource " + path + ". Rebuild for " + platform());
        return in;
    }

    private static void require(Properties p, String key, String expected) {
        if (!expected.equals(p.getProperty(key))) {
            throw new IllegalStateException("Incompatible Blood " + key + ": expected " + expected +
                ", found " + p.getProperty(key) + ". Rebuild the binding and native library together.");
        }
    }

    private static Path directory;

    static synchronized Path extract(String name, byte[] binary, String expected) throws IOException {
        String hash = digest(binary);
        if (!hash.equals(expected)) throw new IllegalStateException("SHA-256 mismatch for " + name);
        if (directory == null) {
            directory = Files.createTempDirectory("blood4j-v1-");
            directory.toFile().deleteOnExit();
        }
        Path target = directory.resolve(hash + "-" + name);
        if (!Files.exists(target)) {
            Files.write(target, binary, java.nio.file.StandardOpenOption.CREATE_NEW);
            target.toFile().deleteOnExit();
        }
        if (!hash.equals(digest(Files.readAllBytes(target)))) {
            throw new IllegalStateException("Corrupt native file " + target);
        }
        return target;
    }

    private static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
