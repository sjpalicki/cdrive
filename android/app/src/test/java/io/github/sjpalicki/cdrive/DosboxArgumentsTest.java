// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

package io.github.sjpalicki.cdrive;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public class DosboxArgumentsTest {

    @Test
    public void emptyByDefault() {
        assertArrayEquals(new String[0], new DosboxArguments().toArray());
    }

    @Test
    public void argumentsKeepTheirOrder() {
        final String[] arguments = new DosboxArguments()
                .startMapper()
                .mountAsDriveC("/saf/0")
                .set("capture_dir", "/saf/1/Captures")
                .set("joysticktype", "disabled")
                .conf("/cache/run/00-game.conf")
                .toArray();
        assertArrayEquals(new String[] {
            "--startmapper",
            "/saf/0",
            "--set", "capture_dir=/saf/1/Captures",
            "--set", "joysticktype=disabled",
            "--conf", "/cache/run/00-game.conf",
        }, arguments);
    }
}
