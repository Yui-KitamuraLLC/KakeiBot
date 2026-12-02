package pro.eng.yui.app.kakeibot.data.local;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class ReceiptChannel {
    private final Path file;
    private volatile String channelId;

    public ReceiptChannel(Path directory) throws IOException {
        file = directory.resolve("discord-receipt-channel");
        try {
            channelId = Files.readString(file).strip();
        } catch (NoSuchFileException missing) {
            channelId = "";
        }
    }

    public boolean matches(String id) {
        return !channelId.isEmpty() && channelId.equals(id);
    }

    public synchronized void save(String id) throws IOException {
        Files.createDirectories(file.getParent());
        Path pending = Files.createTempFile(file.getParent(), "receipt-channel-", ".tmp");
        try {
            Files.writeString(pending, id + "\n");
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            channelId = id;
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
