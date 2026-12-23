import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

class WriteInput {
    public static void main(String[] args) throws Exception {
        byte[] bytes = new byte[1 << 20];
        new Random(417).nextBytes(bytes);
        Files.write(Path.of(args[0]), bytes);
    }
}
