/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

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
            Path legacy = root.resolve("usr/share/kura-management-agent/package-v1");
            Path nativeProfile = root.resolve("usr/share/kura-management-agent/package-v2");
            boolean v1=Files.exists(legacy,LinkOption.NOFOLLOW_LINKS),v2=Files.exists(nativeProfile,LinkOption.NOFOLLOW_LINKS);
            if (v1==v2) { return false; }
            Path marker = v1?legacy:nativeProfile;
            Path binary = root.resolve("usr/bin/yofc-management-agent");
            for (Path path : new Path[] { marker, binary }) {
                PosixFileAttributes attrs = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile() || !attrs.owner().getName().equals(owner)
                        || attrs.permissions().contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE)
                        || attrs.permissions().contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)
                        || ((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1) { return false; }
            }
            return Files.size(marker) == 25 && Files.isExecutable(binary)
                    && Files.readString(marker).equals(v1?"kura-management-agent-v1\n":"kura-management-agent-v2\n");
        } catch (Exception e) { return false; }
    }
}
