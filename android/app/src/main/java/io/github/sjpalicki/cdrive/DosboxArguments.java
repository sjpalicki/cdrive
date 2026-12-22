// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import java.util.ArrayList;
import java.util.List;

// Builds DOSBox's command line
final class DosboxArguments {
    private static final String START_MAPPER = "--startmapper";
    private static final String SET = "--set";
    private static final String CONF = "--conf";

    private final List<String> arguments = new ArrayList<>();

    // Starts the keyboard mapper instead of DOS
    DosboxArguments startMapper() {
        arguments.add(START_MAPPER);
        return this;
    }

    // Mounts the folder as drive C:
    DosboxArguments mountAsDriveC(String path) {
        arguments.add(path);
        return this;
    }

    // Overrides a config setting
    DosboxArguments set(String setting, String value) {
        arguments.add(SET);
        arguments.add(setting + "=" + value);
        return this;
    }

    // Loads a config file after the default one
    DosboxArguments conf(String path) {
        arguments.add(CONF);
        arguments.add(path);
        return this;
    }

    String[] toArray() {
        return arguments.toArray(new String[0]);
    }
}
