package pro.eng.yui.app.kakeibot.data.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class DiscordUsersTest {
    @TempDir
    Path state;

    @Test
    void startsWithConfiguredUsersAndPersistsBothPermissionChanges() throws Exception {
        var users = new DiscordUsers(state, Set.of("12345"));
        assertEquals(Set.of("12345"), users);
        users.update("23456", true);
        users.update("12345", false);
        assertThrows(IllegalArgumentException.class, () -> users.update("18446744073709551616", true));
        assertEquals(Set.of("23456"), new DiscordUsers(state, Set.of("12345")));
        users.update("23456", false);
        assertEquals(Set.of(), new DiscordUsers(state, Set.of("12345")));
    }
}
