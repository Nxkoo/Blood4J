package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.Abi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AbiSnapshotTest {
    @TempDir Path temp;

    @Test void canonicalSnapshotPreservesSignatureAndDoesNotRewriteUnchangedContent() throws IOException {
        var abi = new Abi(List.of(new Abi.Function("copy_bytes", Abi.Type.VOID, List.of(Abi.Type.READ, Abi.Type.WRITE)),
            new Abi.Function("add", Abi.Type.INT, List.of(Abi.Type.INT, Abi.Type.INT)),
            new Abi.Function("flag", Abi.Type.BOOLEAN, List.of())));
        Path snapshot = temp.resolve("nested/signatures.txt");
        AbiSnapshot.write(snapshot, abi);
        assertEquals(abi, AbiSnapshot.read(snapshot));
        byte[] original = Files.readAllBytes(snapshot);
        FileTime before = FileTime.fromMillis(1350000000000L);
        Files.setLastModifiedTime(snapshot, before);
        AbiSnapshot.write(snapshot, abi);
        assertArrayEquals(original, Files.readAllBytes(snapshot));
        assertEquals(before, Files.getLastModifiedTime(snapshot));
        Files.write(snapshot, new byte[]{(byte)0xff, 2, 3});
        AbiSnapshot.write(snapshot, abi);
        assertEquals(abi, AbiSnapshot.read(snapshot));
    }

    @Test void rejectsTamperedOrNonCanonicalSnapshot() throws IOException {
        var abi = new Abi(List.of(new Abi.Function("a", Abi.Type.INT, List.of(Abi.Type.INT))));
        Path snapshot = temp.resolve("signatures.txt");
        String valid = AbiSnapshot.encode(abi);
        for (String change : List.of(valid.replace("->INT", "->LONG"), valid + "\n",
                valid.replace("(INT)", "(VOID)"), valid.replace("ABI", "other"),
                valid.replace("blood4j-abi-v1", "blood4j-abi-v2"))) {
            if (valid.equals(change)) continue;
            Files.writeString(snapshot, change);
            assertThrows(IOException.class, () -> AbiSnapshot.read(snapshot));
        }
    }
}
