package dev.apiblock;

import dev.apiblock.compat.ServerVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ServerVersionTest {

    @Test
    void parsesClassicAndYearBasedVersions() {
        ServerVersion v116 = ServerVersion.parse("1.16.5-R0.1-SNAPSHOT");
        assertEquals(1, v116.getMajor());
        assertEquals(16, v116.getMinor());
        assertEquals(5, v116.getPatch());
        assertFalse(v116.supportsDisplayEntities());
        assertFalse(v116.isYearBased());

        ServerVersion v1194 = ServerVersion.parse("1.19.4-R0.1-SNAPSHOT");
        assertTrue(v1194.supportsDisplayEntities());

        ServerVersion v121 = ServerVersion.parse("1.21.4-R0.1-SNAPSHOT");
        assertTrue(v121.supportsDisplayEntities());
        assertTrue(v121.isAtLeast(1, 20, 5));

        ServerVersion v26 = ServerVersion.parse("26.1-R0.1-SNAPSHOT");
        assertTrue(v26.isYearBased());
        assertTrue(v26.supportsDisplayEntities());
        assertTrue(v26.isAtLeast(1, 21, 11));
        assertTrue(v26.isAtLeast(26, 1, 0));
        assertFalse(v26.isAtLeast(27, 0, 0));

        ServerVersion v27 = ServerVersion.parse("27.2.1-R0.1-SNAPSHOT");
        assertTrue(v27.isYearBased());
        assertTrue(v27.supportsDisplayEntities());
        assertTrue(v27.isAtLeast(26, 1, 0));
    }
}
