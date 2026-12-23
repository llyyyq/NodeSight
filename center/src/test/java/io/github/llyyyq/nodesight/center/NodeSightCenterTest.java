package io.github.llyyyq.nodesight.center;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NodeSightCenterTest {
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();

    @Test
    void versionFromClassesIdentifiesDevelopmentBuild() {
        assertEquals(0, run("--version"));
        assertEquals("NodeSight Center dev", output.toString(StandardCharsets.UTF_8).strip());
        assertEquals(0, errors.size());
    }

    @Test
    void noArgumentsExplainsTheAvailableCommand() {
        assertEquals(0, run());
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("--version"));
        assertEquals(0, errors.size());
    }

    @Test
    void unknownOptionFailsWithoutEchoingItsValue() {
        assertEquals(2, run("--unknown"));
        assertEquals(0, output.size());
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Usage:"));
        assertFalse(errors.toString(StandardCharsets.UTF_8).contains("--unknown"));
    }

    private int run(String... args) {
        try (var out = new PrintStream(output, true, StandardCharsets.UTF_8);
             var err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
            return NodeSightCenter.run(args, out, err);
        }
    }
}
