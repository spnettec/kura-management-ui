/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.remote;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFileAttributes;

/** Package presence, independent of agent processes, identity or remote connectivity. */
public final class AgentInstallation {
    private AgentInstallation() { }
    public static boolean isInstalled() { return isInstalled(Path.of("/"), "root"); }

    static boolean isInstalled(Path root, String owner) {
        try {
            Path marker = root.resolve("usr/share/kura-management-agent/package-v1");
            Path binary = root.resolve("usr/bin/yofc-management-agent");
            for (Path path : new Path[] { marker, binary }) {
                PosixFileAttributes attrs = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile() || !attrs.owner().getName().equals(owner)
                        || attrs.permissions().contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE)
                        || attrs.permissions().contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)) { return false; }
            }
            return Files.size(marker) == 25 && Files.isExecutable(binary)
                    && Files.readString(marker).equals("kura-management-agent-v1\n");
        } catch (Exception e) { return false; }
    }
}
