/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyKernelLockTest {
    @TempDir Path temporary;
    static void assertOtherProcessIsBlocked(Path lock) throws Exception {
        String script = "import os,fcntl,sys\nfd=os.open(sys.argv[1],os.O_RDWR|os.O_NOFOLLOW)\n"
                + "try:\n fcntl.lockf(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)\nexcept BlockingIOError:\n sys.exit(0)\n"
                + "sys.exit(9)\n";
        Process child = new ProcessBuilder("python3", "-B", "-c", script, lock.toString()).start();
        try {
            assertTrue(child.waitFor(5, TimeUnit.SECONDS), "owned read-only lock observer did not exit");
            assertEquals(0, child.exitValue(), "a second process acquired the writer's kernel lock");
        } finally { if (child.isAlive()) { child.destroyForcibly(); } }
    }
    @Test void legacyLockRemainsHeldDuringTheWriterCall() throws Exception {
        Path root = temporary.toRealPath().resolve("legacy"); String id = GatewayKeyProtocolTest.id();
        new GatewayKeyJournal(root).submit(id, "backup-create", "admin", null, null, () -> {
            assertOtherProcessIsBlocked(root.resolve(".key.lock")); return GatewayKeyJournalTest.success(id);
        }, GatewayKeyJournalTest::absent);
    }
    @Test void generationLockRemainsHeldDuringTheWriterCall() throws Exception {
        Path root = temporary.toRealPath().resolve("generations"); var request = GatewayKeyGenerationProtocolTest.prepare();
        new GatewayKeyGenerationJournal(root).submit(request, "admin", value -> {
            assertOtherProcessIsBlocked(root.resolve(".generation.lock"));
            return GatewayKeyGenerationProtocol.project(value, GatewayKeyGenerationProtocolTest.bytes(GatewayKeyGenerationProtocolTest.prepared(value)));
        });
    }
    @Test void handoffLockRemainsHeldDuringTheWriterCall() throws Exception {
        Path root = temporary.toRealPath().resolve("handoffs"); var request = GatewayKeyHandoffProtocolTest.intent();
        new GatewayKeyHandoffJournal(root).submit(request, value -> {
            assertOtherProcessIsBlocked(root.resolve(".handoff.lock")); return GatewayKeyHandoffProtocolTest.reply(request, value);
        });
    }
    @Test void nestedCallsNeverOpenASecondDescriptorForTheHeldLock() throws Exception { nested(false); }
    @Test void ancestorAliasesShareTheSameInJvmLockBeforeOpeningAFile() throws Exception { nested(true); }
    @Test void sharedAdmissionAlsoRetainsItsKernelLockAfterAnAliasedNestedAttempt() throws Exception {
        Path data = temporary.toRealPath().resolve("shared"); Files.createDirectory(data);
        Path alias = temporary.toRealPath().resolve("shared-alias"); Files.createSymbolicLink(alias,data);
        var reader = (GatewayKeyJournal.OriginalReader)GatewayKeyJournalTest::absent;
        var gate = new GatewayKeyWorkflowAdmission(data,reader,request -> { throw new AssertionError(); },request -> { throw new AssertionError(); });
        gate.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyProtocolTest.id(),() -> {
            var other = new GatewayKeyWorkflowAdmission(alias,reader,request -> { throw new AssertionError(); },request -> { throw new AssertionError(); });
            assertThrows(IOException.class,() -> other.submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,GatewayKeyProtocolTest.id(),() -> null));
            assertOtherProcessIsBlocked(data.resolve(".gateway-key-admission.lock")); return null;
        });
    }
    private void nested(boolean alias) throws Exception {
        for (String kind : new String[] {"legacy", "generation", "handoff"}) {
            Path base = temporary.toRealPath().resolve(kind+"-"+alias); Files.createDirectories(base.resolve("parent"));
            Path root = base.resolve("parent/journal"), alternative = root;
            if (alias) {
                Path link = temporary.toRealPath().resolve("alias-"+kind); Files.createSymbolicLink(link, base); alternative = link.resolve("parent/journal");
            }
            final Path other = alternative;
            if (kind.equals("legacy")) {
                String id = GatewayKeyProtocolTest.id();
                new GatewayKeyJournal(root).submit(id,"backup-create","admin",null,null,() -> {
                    assertThrows(IOException.class, () -> new GatewayKeyJournal(other).list());
                    assertOtherProcessIsBlocked(root.resolve(".key.lock")); return GatewayKeyJournalTest.success(id);
                }, GatewayKeyJournalTest::absent);
            } else if (kind.equals("generation")) {
                var request = GatewayKeyGenerationProtocolTest.prepare();
                new GatewayKeyGenerationJournal(root).submit(request,"admin",value -> {
                    assertThrows(IOException.class, () -> new GatewayKeyGenerationJournal(other).list("admin"));
                    assertOtherProcessIsBlocked(root.resolve(".generation.lock"));
                    return GatewayKeyGenerationProtocol.project(value,GatewayKeyGenerationProtocolTest.bytes(GatewayKeyGenerationProtocolTest.prepared(value)));
                });
            } else {
                var request = GatewayKeyHandoffProtocolTest.intent();
                new GatewayKeyHandoffJournal(root).submit(request,value -> {
                    assertThrows(IOException.class, () -> new GatewayKeyHandoffJournal(other).list());
                    assertOtherProcessIsBlocked(root.resolve(".handoff.lock")); return GatewayKeyHandoffProtocolTest.reply(request,value);
                });
            }
        }
    }
    /** Also run under an isolated Linux/JDK21 UID without a Maven process or native key operations. */
    public static void main(String[] args) throws Exception {
        var test = new GatewayKeyKernelLockTest(); test.temporary = Files.createTempDirectory("gwt-kernel-lock-");
        try {
            test.legacyLockRemainsHeldDuringTheWriterCall(); test.generationLockRemainsHeldDuringTheWriterCall();
            test.handoffLockRemainsHeldDuringTheWriterCall(); test.nestedCallsNeverOpenASecondDescriptorForTheHeldLock();
            test.ancestorAliasesShareTheSameInJvmLockBeforeOpeningAFile();
            test.sharedAdmissionAlsoRetainsItsKernelLockAfterAnAliasedNestedAttempt();
            System.out.println("GWT_KERNEL_LOCK_NATIVE_OK tests=6 nativeKeyOperations=0");
        } finally {
            try (var paths = Files.walk(test.temporary)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
    }
}
