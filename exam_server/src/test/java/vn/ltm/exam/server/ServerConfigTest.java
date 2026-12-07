package vn.ltm.exam.server;

import org.junit.jupiter.api.Test;
import vn.ltm.exam.common.model.Enums.Role;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConfigTest {
    @Test
    void defaultsUseThreeRolePorts() {
        ServerConfig c = ServerConfig.fromSources(new String[0], Map.of());
        assertEquals(2203, c.portOf(Role.ADMIN));
        assertEquals(1702, c.portOf(Role.PROCTOR));
        assertEquals(2009, c.portOf(Role.STUDENT));
        assertFalse(c.tls());
        assertTrue(c.seedDemo());
    }

    @Test
    void environmentOverridesDefaults() {
        ServerConfig c = ServerConfig.fromSources(new String[0],
                Map.of("STUDENT_PORT", "3000", "ADMIN_PASSWORD", "s3cret", "SEED_DEMO", "false", "DB_PASSWORD", "x"));
        assertEquals(3000, c.studentPort());
        assertEquals("s3cret", c.adminPassword());
        assertFalse(c.seedDemo());
        assertEquals("x", c.dbPassword());
    }

    @Test
    void commandLineOverridesEnvironment() {
        ServerConfig c = ServerConfig.fromSources(new String[]{"--admin-port", "4000"}, Map.of("ADMIN_PORT", "3000"));
        assertEquals(4000, c.adminPort());
    }

    @Test
    void duplicatePortsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ServerConfig.fromSources(new String[]{"--admin-port", "1702"}, Map.of()));
    }

    @Test
    void webPortDefaultsTo8080CanBeDisabledAndMustNotClash() {
        assertEquals(8080, ServerConfig.fromSources(new String[0], Map.of()).webPort());
        assertEquals(0, ServerConfig.fromSources(new String[]{"--web-port", "0"}, Map.of()).webPort());
        assertEquals(9000, ServerConfig.fromSources(new String[0], Map.of("WEB_PORT", "9000")).webPort());
        assertThrows(IllegalArgumentException.class,
                () -> ServerConfig.fromSources(new String[]{"--web-port", "2009"}, Map.of()));
    }
}
