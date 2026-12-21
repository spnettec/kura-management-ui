/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentInstallationTest {
    @TempDir Path root;
    @Test void onlyCompleteProtectedPackageEnablesTheMenuWithoutAnyProcess() throws Exception {
        String owner = Files.getOwner(root).getName();
        assertFalse(AgentInstallation.isInstalled(root, owner));
        Path marker = root.resolve("usr/share/kura-management-agent/package-v1");
        Path binary = root.resolve("usr/bin/yofc-management-agent");
        Files.createDirectories(marker.getParent()); Files.createDirectories(binary.getParent());
        Files.writeString(marker, "kura-management-agent-v1\n");
        assertFalse(AgentInstallation.isInstalled(root, owner));
        Files.writeString(binary, "not-executed"); Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwxr-xr-x"));
        assertTrue(AgentInstallation.isInstalled(root, owner));
        assertFalse(AgentInstallation.isInstalled(root, "wrong-owner"));
        Files.writeString(marker, "unrecognized-package\n"); assertFalse(AgentInstallation.isInstalled(root, owner));
        Files.writeString(marker, "kura-management-agent-v1\n");
        Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwxrwxr-x"));
        assertFalse(AgentInstallation.isInstalled(root, owner));
    }
    @Test void symlinkIsNotPackageEvidence() throws Exception {
        String owner = Files.getOwner(root).getName(); Path real = root.resolve("real"); Files.writeString(real, "kura-management-agent-v1\n");
        Path marker = root.resolve("usr/share/kura-management-agent/package-v1"); Files.createDirectories(marker.getParent());
        Files.createSymbolicLink(marker, real); assertFalse(AgentInstallation.isInstalled(root, owner));
    }
    @Test void protectedNativePackageIsDetectedWithoutInitializationOrAnyProcess() throws Exception {
        String owner=Files.getOwner(root).getName();Path marker=root.resolve("usr/share/kura-management-agent/package-v2"),binary=root.resolve("usr/bin/yofc-management-agent");
        Files.createDirectories(marker.getParent());Files.createDirectories(binary.getParent());Files.writeString(marker,"kura-management-agent-v2\n");
        Files.writeString(binary,"native-package-code-not-executed");Files.setPosixFilePermissions(binary,PosixFilePermissions.fromString("rwxr-xr-x"));
        assertTrue(AgentInstallation.isInstalled(root,owner));
        Files.writeString(marker.resolveSibling("package-v1"),"kura-management-agent-v1\n");assertFalse(AgentInstallation.isInstalled(root,owner));
        Files.delete(marker.resolveSibling("package-v1"));Files.createSymbolicLink(marker.resolveSibling("package-v1"),Path.of("missing"));
        assertFalse(AgentInstallation.isInstalled(root,owner));
    }
    @Test void nativeMarkerAndBinaryMustRemainProtectedSingleLinkCode() throws Exception {
        String owner=Files.getOwner(root).getName();Path marker=root.resolve("usr/share/kura-management-agent/package-v2"),binary=root.resolve("usr/bin/yofc-management-agent");
        Files.createDirectories(marker.getParent());Files.createDirectories(binary.getParent());Files.writeString(marker,"kura-management-agent-v2\n");
        Files.writeString(binary,"code-not-executed");Files.setPosixFilePermissions(binary,PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.createLink(binary.resolveSibling("alias"),binary);assertFalse(AgentInstallation.isInstalled(root,owner));Files.delete(binary.resolveSibling("alias"));
        Files.setPosixFilePermissions(marker,PosixFilePermissions.fromString("rw-rw-r--"));assertFalse(AgentInstallation.isInstalled(root,owner));
        Files.setPosixFilePermissions(marker,PosixFilePermissions.fromString("rw-r--r--"));Files.writeString(marker,"kura-management-agent-v1\n");assertFalse(AgentInstallation.isInstalled(root,owner));
    }
}
