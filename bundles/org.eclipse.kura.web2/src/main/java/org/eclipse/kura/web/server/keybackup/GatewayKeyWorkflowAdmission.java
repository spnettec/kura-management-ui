/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/** Admission shared by the three Core-owned GWT senders. Cross-UID recovery is a separate gate. */
public final class GatewayKeyWorkflowAdmission {
    public enum Kind { LEGACY, GENERATION, HANDOFF }
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private final Path data;
    private final GatewayKeyJournal.OriginalReader legacy;
    private final GatewayKeyGenerationJournal.Caller generation;
    private final GatewayKeyHandoffJournal.Caller handoff;

    public GatewayKeyWorkflowAdmission(Path data, GatewayKeyJournal.OriginalReader legacy,
            GatewayKeyGenerationJournal.Caller generation, GatewayKeyHandoffJournal.Caller handoff) {
        if (!data.isAbsolute()) { throw new IllegalArgumentException(); }
        this.data = data.normalize(); this.legacy = legacy; this.generation = generation; this.handoff = handoff;
    }

    /** Existing IDs reach only their journal's original-read branch, even while another sender is unresolved. */
    public <T> T submit(Kind kind, String id, Callable<T> originalOrFirstWriter) throws Exception {
        GatewayKeyProtocol.id(id);
        Path canonical = this.data.toRealPath();
        ReentrantLock local = LOCKS.computeIfAbsent(canonical, ignored -> new ReentrantLock());
        // Do not open a second FD in this JVM: closing it could release the first POSIX lock.
        if (local.isHeldByCurrentThread() || !local.tryLock()) { throw new IOException("BUSY"); }
        try {
            PosixFileAttributes directory = Files.readAttributes(this.data, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!directory.isDirectory()) { throw new IOException("UNSAFE_JOURNAL"); }
            Path lock = this.data.resolve(".gateway-key-admission.lock");
            try (FileChannel file = FileChannel.open(lock, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); FileLock guard = file.tryLock()) {
                if (guard == null) { throw new IOException("BUSY"); }
                PosixFileAttributes info = Files.readAttributes(lock, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!info.isRegularFile() || info.size() != 0 || !info.owner().equals(directory.owner())
                        || !info.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                        || ((Number)Files.getAttribute(lock,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue() != 1) { throw new IOException("UNSAFE_JOURNAL"); }
                if (!Files.exists(intent(kind,id), LinkOption.NOFOLLOW_LINKS)) { requireOtherSendersSettled(kind); }
                return originalOrFirstWriter.call();
            }
        } finally { local.unlock(); }
    }

    private Path intent(Kind kind, String id) {
        switch (kind) {
            case LEGACY: return this.data.resolve("gateway-key-operations").resolve(id);
            case GENERATION: return this.data.resolve("gateway-key-generations").resolve(id+".json");
            case HANDOFF: return this.data.resolve("gateway-key-handoffs").resolve(id+".json");
            default: throw new IllegalArgumentException();
        }
    }
    private void requireOtherSendersSettled(Kind kind) throws Exception {
        // Each journal checks its own history inside its first-dispatch branch. Preserve that branch's
        // durable local preflight rejection, rather than replacing it with an unrecorded UNKNOWN.
        if (kind != Kind.LEGACY) { new GatewayKeyJournal(this.data.resolve("gateway-key-operations")).requireSettled(this.legacy); }
        if (kind != Kind.GENERATION) { new GatewayKeyGenerationJournal(this.data.resolve("gateway-key-generations")).requireSettled(this.generation); }
        if (kind != Kind.HANDOFF) { new GatewayKeyHandoffJournal(this.data.resolve("gateway-key-handoffs")).requireSettled(this.handoff); }
    }
}
