package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import org.junit.Test;

/** Команды мыши Ugoos: m dx dy / mc left / w steps. */
public class UgoosMouseTest {
    @Test
    public void formatsMouseCommands() {
        assertEquals("m 100 -50", RemoteTvUgoos.mouseMoveCommand(0.1f, -0.05f));
        assertNull(RemoteTvUgoos.mouseMoveCommand(0.0001f, -0.0001f));
        assertEquals("mc left", RemoteTvUgoos.mouseClickCommand());
        assertEquals("w 2", RemoteTvUgoos.mouseWheelCommand(2));
    }
}
