/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;

/** Immutable sender INTENT files, not Root operation receipts. No bearer is stored.
 * Once a file exists, only original reads are allowed, including after NOT_RECORDED.
 */
public final class GatewayKeyHandoffJournal {
    private static final int LIMIT = 32;
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    @FunctionalInterface public interface Caller { GwtGatewayKeyHandoff call(JsonObject request) throws Exception; }
    @FunctionalInterface interface Boundary { void at(String point) throws Exception; }
    private final Path root;
    private final Boundary boundary;
    private final GatewayKeyPrivateArchive history;
    public GatewayKeyHandoffJournal(Path root) { this(root, point -> {}); }
    GatewayKeyHandoffJournal(Path root, Boundary boundary) {
        this(root,boundary,null);
    }
    GatewayKeyHandoffJournal(Path root,Boundary boundary,GatewayKeyPrivateArchive history) {
        if (!root.isAbsolute()) { throw new IllegalArgumentException(); }
        this.root = root.normalize(); this.boundary = boundary;
        this.history=history==null?new GatewayKeyPrivateArchive(root.getParent()==null?root:root.getParent()):history;
    }

    public GwtGatewayKeyHandoff submit(JsonObject request, Caller caller) throws Exception {
        GatewayKeyHandoffProtocol.validate(request);
        if (!"generation-handoff-create".equals(text(request, "action"))) { throw new IllegalArgumentException(); }
        JsonObject intent = request.deepCopy(); String id = text(intent, "handoffId");
        return locked(() -> {
            Path path = path(id);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                JsonObject original = load(path);
                if (!original.equals(intent)) { throw new IOException("CONFLICT"); }
                return original(original, false, caller);
            }
            List<JsonObject> prior = intents();
            if (active(prior) >= LIMIT) { throw new IOException("CAPACITY"); }
            for (JsonObject previous : prior) {
                  if(GatewayKeyWorkflowAdmission.closedOriginal(GatewayKeyWorkflowAdmission.Kind.HANDOFF,text(previous,"handoffId"))){
                      Set<String> old=Set.of(text(previous,"handoffId"),text(previous,"preparationId"),text(previous,"verificationId"),text(previous,"publicationId"),text(previous,"startOperationId"));
                      if(old.contains(text(intent,"handoffId")) || old.contains(text(intent,"publicationId")) || old.contains(text(intent,"startOperationId")))throw new IOException("HANDOFF_EXISTS");
                      continue;
                  }
                  if (Set.of(text(previous,"handoffId"), text(previous,"preparationId"), text(previous,"verificationId"),
                          text(previous,"publicationId"), text(previous,"startOperationId")).stream().anyMatch(value ->
                              value.equals(text(intent,"handoffId")) || value.equals(text(intent,"publicationId")) || value.equals(text(intent,"startOperationId")))) {
                    throw new IOException("HANDOFF_EXISTS");
                }
                if(this.history.archived(GatewayKeyPrivateArchive.Kind.HANDOFF,text(previous,"handoffId"))){
                    String outcome=this.history.outcome(GatewayKeyPrivateArchive.Kind.HANDOFF,text(previous,"handoffId"));
                    if(text(previous,"preparationId").equals(text(intent,"preparationId")) && !"NOT_ADMITTED".equals(outcome)){
                        if(!"REVOKED".equals(outcome))throw new IOException("HANDOFF_EXISTS");
                        for(String field:new String[]{"verificationId","operator","expectedRingSha256","expectedCohortSha256"})
                            if(!text(previous,field).equals(text(intent,field)))throw new IOException("CONFLICT");
                    }
                    continue;
                }
                GwtGatewayKeyHandoff current = original(previous,false,caller);
                  if (!Set.of("GRANT_RECORDED","GRANT_REVOKED").contains(current.state)
                          || !"ROOT_ORIGINAL".equals(current.resultSource)) { throw new IOException("UNRESOLVED_OPERATION"); }
                  if (text(previous,"preparationId").equals(text(intent,"preparationId"))) {
                      if (!"GRANT_REVOKED".equals(current.state)) { throw new IOException("HANDOFF_EXISTS"); }
                      for (String field: new String[]{"verificationId","operator","expectedRingSha256","expectedCohortSha256"}) {
                          if (!text(previous,field).equals(text(intent,field))) { throw new IOException("CONFLICT"); }
                      }
                  }
            }
            byte[] bytes = intent.toString().getBytes(StandardCharsets.UTF_8);
            try (FileChannel file = FileChannel.open(path, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                ByteBuffer value = ByteBuffer.wrap(bytes); while (value.hasRemaining()) { file.write(value); } file.force(true);
            }
            this.boundary.at("intent-forced"); sync(this.root); this.boundary.at("intent-synced");
            try {
                GwtGatewayKeyHandoff result = caller.call(intent.deepCopy()); GatewayKeyHandoffProtocol.binding(intent, result);
                return result;
            } catch (Exception failure) { return local(intent, "UNAVAILABLE"); }
        });
    }

    public GwtGatewayKeyHandoff original(String id, Caller caller) throws Exception {
        GatewayKeyProtocol.id(id);
        return locked(() -> original(load(path(id)), false, caller));
    }

    /** Explicit token read is limited to the original authenticated operator. */
    public GwtGatewayKeyHandoff token(String id, String operator, Caller caller) throws Exception {
        GatewayKeyProtocol.id(id);
        return locked(() -> {
            JsonObject intent = load(path(id));
            if (!text(intent, "operator").equals(operator)) { throw new IOException("FORBIDDEN"); }
            return original(intent, true, caller);
        });
    }

    /** Local intentions only. No inferred grant, Root result, expiry or bearer. */
    public List<GwtGatewayKeyHandoff> list() throws Exception {
        return locked(() -> {
            List<GwtGatewayKeyHandoff> results = new ArrayList<>();
            for (JsonObject intent : intents()) { results.add(local(intent, null)); } return results;
        });
    }
    public void requireSettled(Caller caller) throws Exception {
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) { return; }
        locked(() -> {
            for (JsonObject intent : intents()) {
                  if(GatewayKeyWorkflowAdmission.closedOriginal(GatewayKeyWorkflowAdmission.Kind.HANDOFF,text(intent,"handoffId")))continue;
                if(this.history.archived(GatewayKeyPrivateArchive.Kind.HANDOFF,text(intent,"handoffId")))continue;
                GwtGatewayKeyHandoff result = original(intent,false,caller);
                  if (!Set.of("GRANT_RECORDED","GRANT_REVOKED").contains(result.state)
                          || !"ROOT_ORIGINAL".equals(result.resultSource)) { throw new IOException("UNRESOLVED_OPERATION"); }
            }
            return null;
        });
    }

    private GwtGatewayKeyHandoff original(JsonObject intent, boolean token, Caller caller) {
        try {
            GwtGatewayKeyHandoff result = caller.call(GatewayKeyHandoffProtocol.read(text(intent, "handoffId"), token));
            GatewayKeyHandoffProtocol.binding(intent, result);
            if (!token && result.token != null) { throw new IOException(); }
            return result;
        } catch (Exception failure) { return local(intent, "UNAVAILABLE"); }
    }
    private static GwtGatewayKeyHandoff local(JsonObject intent, String error) {
        GwtGatewayKeyHandoff result = GatewayKeyHandoffProtocol.unknown(text(intent, "handoffId"), error);
        result.operator = text(intent, "operator"); result.preparationId = text(intent, "preparationId");
        result.verificationId = text(intent, "verificationId"); result.publicationId = text(intent, "publicationId");
        result.startOperationId = text(intent, "startOperationId"); result.ringSha256 = text(intent, "expectedRingSha256");
        result.cohortSha256 = text(intent, "expectedCohortSha256"); return result;
    }
    private Path path(String id) { GatewayKeyProtocol.id(id); return this.root.resolve(id + ".json"); }
    private List<JsonObject> intents() throws Exception {
        List<Path> paths;
        try (Stream<Path> files = Files.list(this.root)) {
            paths = files.filter(path -> !".handoff.lock".equals(path.getFileName().toString())).sorted().collect(Collectors.toList());
        }
        List<JsonObject> result = new ArrayList<>();
        for (Path path : paths) { result.add(load(path)); }
        if(active(result)>LIMIT)throw new IOException("CAPACITY");return result;
    }
    private int active(List<JsonObject> rows)throws Exception{int count=0;for(JsonObject row:rows)if(!this.history.archived(GatewayKeyPrivateArchive.Kind.HANDOFF,text(row,"handoffId")))count++;return count;}
    private JsonObject load(Path path) throws Exception {
        String name = path.getFileName().toString();
        if (!name.endsWith(".json")) { throw new IOException("UNSAFE_JOURNAL"); }
        String id = name.substring(0, name.length() - 5); GatewayKeyProtocol.id(id);
        JsonObject value = GatewayKeyHandoffProtocol.strict(read(path, 8192)); GatewayKeyHandoffProtocol.validate(value);
        if (!"generation-handoff-create".equals(text(value, "action")) || !id.equals(text(value, "handoffId"))) { throw new IOException("UNSAFE_JOURNAL"); }
        return value;
    }
    private <T> T locked(Callable<T> action) throws Exception {
        Path key = this.root.getParent().toRealPath().resolve(this.root.getFileName());
        ReentrantLock local = LOCKS.computeIfAbsent(key, ignored -> new ReentrantLock());
        if (local.isHeldByCurrentThread() || !local.tryLock()) { throw new IOException("BUSY"); }
        try {
            directory(); Path path = this.root.resolve(".handoff.lock");
            try (FileChannel file = FileChannel.open(path, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                    FileLock guard = file.tryLock()) {
                if (guard == null) { throw new IOException("BUSY"); }
                // Do not open/close a second FD for the inode while its POSIX lock is held.
                checkFile(path, 0); return action.call();
            }
        } finally { local.unlock(); }
    }
    private void directory() throws Exception {
        if (Files.isSymbolicLink(this.root) || Files.isSymbolicLink(this.root.getParent())) { throw new IOException("UNSAFE_JOURNAL"); }
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(this.root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            sync(this.root.getParent());
        }
        PosixFileAttributes info = Files.readAttributes(this.root, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isDirectory() || !info.permissions().equals(PosixFilePermissions.fromString("rwx------"))
                || !info.owner().equals(Files.getOwner(this.root.getParent(), LinkOption.NOFOLLOW_LINKS))) { throw new IOException("UNSAFE_JOURNAL"); }
    }
    private PosixFileAttributes checkFile(Path path, int limit) throws IOException {
        PosixFileAttributes info = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isRegularFile() || info.size() > limit || !info.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                || !info.owner().equals(Files.getOwner(this.root, LinkOption.NOFOLLOW_LINKS))
                || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) { throw new IOException("UNSAFE_JOURNAL"); }
        return info;
    }
    private byte[] read(Path path, int limit) throws IOException {
        PosixFileAttributes info = checkFile(path, limit);
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer bytes = ByteBuffer.allocate((int) info.size());
            while (bytes.hasRemaining()) { if (file.read(bytes) < 0) { throw new IOException(); } }
            if (file.read(ByteBuffer.allocate(1)) != -1) { throw new IOException(); } return bytes.array();
        }
    }
    private static String text(JsonObject value, String key) { return GatewayKeyProtocol.string(value, key); }
    private static void sync(Path path) throws IOException { try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ)) { file.force(true); } }
}
