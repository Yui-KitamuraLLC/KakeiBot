package pro.eng.yui.app.kakeibot.data.local;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import pro.eng.yui.app.kakeibot.domain.model.SpreadsheetId;

public final class SpreadsheetConfig {
    private final Path directory;
    private final Path file;

    public SpreadsheetConfig(Path directory) {
        this.directory = directory;
        this.file = directory.resolve("spreadsheet-id");
    }

    public String currentId() throws IOException {
        String value;
        try {
            value = Files.readString(file).strip();
        } catch (NoSuchFileException missing) {
            return "";
        }
        if (!SpreadsheetId.isValid(value)) {
            throw new IOException("Invalid saved spreadsheet ID.");
        }
        return value;
    }

    public void save(String id) throws IOException {
        Files.createDirectories(directory);
        Path pending = Files.createTempFile(directory, "spreadsheet-", ".tmp");
        try {
            Files.writeString(pending, id + "\n");
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
