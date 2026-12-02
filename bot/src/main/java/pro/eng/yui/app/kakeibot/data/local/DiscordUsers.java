package pro.eng.yui.app.kakeibot.data.local;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Set;
import java.util.TreeSet;

public final class DiscordUsers extends AbstractSet<String> {
    private final Path file;
    private volatile Set<String> allowed;

    public DiscordUsers(Path directory, Set<String> initial) throws IOException {
        file = directory.resolve("discord-allowed-users");
        try {
            var saved = new TreeSet<>(Files.readAllLines(file));
            if (saved.stream().anyMatch(id -> !validId(id))) {
                throw new IOException("Invalid saved Discord user ID.");
            }
            allowed = Set.copyOf(saved);
        } catch (NoSuchFileException missing) {
            allowed = Set.copyOf(initial);
        }
    }

    @Override
    public Iterator<String> iterator() {
        return allowed.iterator();
    }

    @Override
    public int size() {
        return allowed.size();
    }

    @Override
    public boolean contains(Object id) {
        return allowed.contains(id);
    }

    public synchronized void update(String id, boolean permit) throws IOException {
        if (!validId(id)) {
            throw new IllegalArgumentException("Discord ユーザーIDを数字で指定してください。");
        }
        var updated = new TreeSet<>(allowed);
        if (!(permit ? updated.add(id) : updated.remove(id))) {
            return;
        }
        Files.createDirectories(file.getParent());
        Path pending = Files.createTempFile(file.getParent(), "discord-users-", ".tmp");
        try {
            Files.write(pending, updated);
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            allowed = Set.copyOf(updated);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static boolean validId(String id) {
        if (!id.matches("[1-9][0-9]{0,19}")) {
            return false;
        }
        try {
            Long.parseUnsignedLong(id);
            return true;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }
}
