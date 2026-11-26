/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;

/** Immutable metadata-only sender intentions. Even NOT_FOUND never permits a second dispatch. */
public final class GatewayKeyGenerationJournal {
    private static final int LIMIT = 64;
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    @FunctionalInterface public interface Caller { GwtGatewayKeyGeneration call(JsonObject request) throws Exception; }
    @FunctionalInterface interface Boundary { void at(String point) throws Exception; }
    private final Path root;
    private final Boundary boundary;
    private final GatewayKeyPrivateArchive history;
    public GatewayKeyGenerationJournal(Path root) { this(root, point -> {}); }
    GatewayKeyGenerationJournal(Path root, Boundary boundary) {
        this(root,boundary,null);
    }
    GatewayKeyGenerationJournal(Path root,Boundary boundary,GatewayKeyPrivateArchive history) {
        if (!root.isAbsolute()) { throw new IllegalArgumentException(); } this.root = root.normalize(); this.boundary = boundary;
        this.history=history==null?new GatewayKeyPrivateArchive(root.getParent()==null?root:root.getParent()):history;
    }
    public GwtGatewayKeyGeneration submit(JsonObject request, String user, Caller caller) throws Exception {
        GatewayKeyGenerationProtocol.validate(request); operator(user);
        String action = text(request, "action");
        if (!Set.of("generation-prepare", "generation-backup-verify").contains(action)) { throw new IllegalArgumentException(); }
        JsonObject intent = request.deepCopy(); intent.remove("passphrase"); intent.addProperty("operator", user);
        if (intent.has("backup")) {
            intent.addProperty("backupSha256", GatewayKeyGenerationProtocol.sha(GatewayKeyGenerationProtocol.object(intent, "backup"))); intent.remove("backup");
        }
        validateIntent(intent); String id = text(intent, "operationId");
        return locked(() -> {
            if (Files.exists(path(id), LinkOption.NOFOLLOW_LINKS)) {
                JsonObject previous = load(path(id));
                if (!previous.equals(intent)) { throw new IOException("CONFLICT"); }
                return original(previous, caller);
            }
            List<JsonObject> prior = intents(); if (active(prior) >= LIMIT) { throw new IOException("CAPACITY"); }
            // A new ID cannot sidestep a lost prepare/verification response, even if Root reports absence.
            for (JsonObject previous : prior) {
                if(GatewayKeyWorkflowAdmission.closedOriginal(GatewayKeyWorkflowAdmission.Kind.GENERATION,text(previous,"operationId")))continue;
                if (!this.history.archived(GatewayKeyPrivateArchive.Kind.GENERATION,text(previous,"operationId"))
                        && !"SUCCEEDED".equals(original(previous, caller).state)) { throw new IOException("UNRESOLVED_OPERATION"); }
                if ("generation-backup-verify".equals(action) && "generation-backup-verify".equals(text(previous, "action"))
                        && text(previous, "preparationId").equals(text(intent, "preparationId"))) { throw new IOException("ALREADY_VERIFIED"); }
            }
            if ("generation-backup-verify".equals(action)) {
                GwtGatewayKeyGeneration prepared = owned(text(intent, "preparationId"), user, caller);
                if (!"generation-prepare".equals(prepared.action) || !"SUCCEEDED".equals(prepared.state)
                        || !text(intent, "expectedRingSha256").equals(prepared.ringSha256)
                        || !text(intent, "backupSha256").equals(prepared.backupSha256)) { throw new IOException("BACKUP_REJECTED"); }
            }
            byte[] bytes = intent.toString().getBytes(StandardCharsets.UTF_8);
            try (FileChannel file = FileChannel.open(path(id), Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                ByteBuffer value = ByteBuffer.wrap(bytes); while (value.hasRemaining()) { file.write(value); } file.force(true);
            }
            this.boundary.at("intent-forced"); sync(this.root); this.boundary.at("intent-synced");
            try { GwtGatewayKeyGeneration result = caller.call(request); binding(intent, result); return result; }
            catch (Exception failure) { return local(intent, "UNAVAILABLE"); }
        });
    }
    public GwtGatewayKeyGeneration original(String id, String user, Caller caller) throws Exception {
        GatewayKeyGenerationProtocol.id(id); operator(user); return locked(() -> owned(id, user, caller));
    }
    public List<GwtGatewayKeyGeneration> list(String user) throws Exception {
        operator(user); return locked(() -> {
            List<GwtGatewayKeyGeneration> result = new ArrayList<>();
            for (JsonObject intent : intents()) { if (user.equals(text(intent, "operator"))) { result.add(local(intent, null)); } }
            return result;
        });
    }
    /** Includes every operator. A different ADMIN cannot bypass another sender's uncertainty. */
    public void requireSettled(Caller caller) throws Exception {
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) { return; }
        locked(() -> {
            for (JsonObject intent : intents()) {
                if(GatewayKeyWorkflowAdmission.closedOriginal(GatewayKeyWorkflowAdmission.Kind.GENERATION,text(intent,"operationId")))continue;
                  if(this.history.archived(GatewayKeyPrivateArchive.Kind.GENERATION,text(intent,"operationId")))continue;
                GwtGatewayKeyGeneration result = original(intent,caller);
                if (!"SUCCEEDED".equals(result.state) || !"ROOT_ORIGINAL".equals(result.resultSource)) { throw new IOException("UNRESOLVED_OPERATION"); }
            }
            return null;
        });
    }
    public GwtGatewayKeyGeneration plan(String prepare, String verify, String ring, String user, Caller caller) throws Exception {
        GatewayKeyGenerationProtocol.id(prepare); GatewayKeyGenerationProtocol.id(verify); GatewayKeyGenerationProtocol.hash(ring); operator(user);
        return locked(() -> {
            GwtGatewayKeyGeneration p = owned(prepare, user, caller), v = owned(verify, user, caller);
            if (!"SUCCEEDED".equals(p.state) || !"SUCCEEDED".equals(v.state) || !"generation-prepare".equals(p.action)
                    || !"generation-backup-verify".equals(v.action) || !prepare.equals(v.preparationId)
                    || !ring.equals(p.ringSha256) || !ring.equals(v.ringSha256) || !p.backupSha256.equals(v.backupSha256)) { throw new IOException("CONFLICT"); }
            JsonObject request = GatewayKeyProtocol.request("generation-publication-plan"); request.addProperty("preparationId", prepare);
            request.addProperty("verificationId", verify); request.addProperty("expectedRingSha256", ring); return caller.call(request);
        });
    }
    private GwtGatewayKeyGeneration owned(String id, String user, Caller caller) throws Exception {
        JsonObject intent = load(path(id)); if (!user.equals(text(intent, "operator"))) { throw new IOException("FORBIDDEN"); }
        return original(intent, caller);
    }
    private GwtGatewayKeyGeneration original(JsonObject intent, Caller caller) {
        try {
            GwtGatewayKeyGeneration result = caller.call(GatewayKeyGenerationProtocol.read(text(intent, "operationId"))); binding(intent, result);
            return "SUCCEEDED".equals(result.state) ? result : local(intent, result.error);
        } catch (Exception failure) { return local(intent, "UNAVAILABLE"); }
    }
    private static void binding(JsonObject intent, GwtGatewayKeyGeneration result) throws IOException {
        if (result == null || !text(intent, "operationId").equals(result.operationId)) { throw new IOException("CONFLICT"); }
        if (!"SUCCEEDED".equals(result.state)) { return; }
        if (!"ROOT_ORIGINAL".equals(result.resultSource) || !text(intent, "action").equals(result.action)) { throw new IOException("CONFLICT"); }
        if ("generation-prepare".equals(result.action)) {
            JsonObject source = GatewayKeyGenerationProtocol.object(intent, "expectedSource");
            if (!text(source, "keySha256").equals(result.sourceKeySha256)
                    || !Objects.equals(GatewayKeyGenerationProtocol.nullableHash(source, "ringSha256"), result.sourceRingSha256)) { throw new IOException("CONFLICT"); }
        } else if (!text(intent, "preparationId").equals(result.preparationId) || !text(intent, "expectedRingSha256").equals(result.ringSha256)
                || !text(intent, "backupSha256").equals(result.backupSha256)) { throw new IOException("CONFLICT"); }
    }
    private static GwtGatewayKeyGeneration local(JsonObject intent, String error) {
        GwtGatewayKeyGeneration result = GatewayKeyGenerationProtocol.unknown(text(intent, "operationId"), text(intent, "action"), error);
        if (intent.has("preparationId")) { result.preparationId = text(intent, "preparationId"); }
        return result;
    }
    static void validateIntent(JsonObject value) {
        String action = text(value, "action");
        if (!value.has("schema") || !value.get("schema").isJsonPrimitive() || !value.getAsJsonPrimitive("schema").isNumber()
                || !"1".equals(value.get("schema").getAsString())) { throw new IllegalArgumentException(); }
        GatewayKeyGenerationProtocol.id(text(value, "operationId")); operator(text(value, "operator"));
        if ("generation-prepare".equals(action)) {
            GatewayKeyGenerationProtocol.keys(value, "schema", "action", "operationId", "operator", "expectedSource");
            GatewayKeyGenerationProtocol.source(GatewayKeyGenerationProtocol.object(value, "expectedSource"));
        } else if ("generation-backup-verify".equals(action)) {
            GatewayKeyGenerationProtocol.keys(value, "schema", "action", "operationId", "operator", "preparationId", "expectedRingSha256", "backupSha256");
            GatewayKeyGenerationProtocol.id(text(value, "preparationId"));
            if (text(value, "operationId").equals(text(value, "preparationId"))) { throw new IllegalArgumentException(); }
            GatewayKeyGenerationProtocol.hash(text(value, "expectedRingSha256")); GatewayKeyGenerationProtocol.hash(text(value, "backupSha256"));
        } else { throw new IllegalArgumentException(); }
    }
    private static void operator(String user) {
        if (user == null || user.isBlank() || user.chars().anyMatch(Character::isISOControl)) { throw new IllegalArgumentException(); }
        try {
            if (StandardCharsets.UTF_8.newEncoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(user)).remaining() > 128) { throw new IllegalArgumentException(); }
        } catch (java.nio.charset.CharacterCodingException failure) { throw new IllegalArgumentException(); }
    }
    private Path path(String id) { GatewayKeyGenerationProtocol.id(id); return this.root.resolve(id + ".json"); }
    private List<JsonObject> intents() throws Exception {
        List<Path> paths;
        try (Stream<Path> files = Files.list(this.root)) { paths = files.filter(p -> !".generation.lock".equals(p.getFileName().toString())).sorted().collect(Collectors.toList()); }
        List<JsonObject> result = new ArrayList<>(); for (Path path : paths) { result.add(load(path)); }
        if(active(result)>LIMIT)throw new IOException("CAPACITY");return result;
    }
    private int active(List<JsonObject> rows)throws Exception{int count=0;for(JsonObject row:rows)if(!this.history.archived(GatewayKeyPrivateArchive.Kind.GENERATION,text(row,"operationId")))count++;return count;}
    private JsonObject load(Path path) throws Exception {
        String name = path.getFileName().toString(); if (!name.endsWith(".json")) { throw new IOException("UNSAFE_JOURNAL"); }
        String id = name.substring(0, name.length() - 5); GatewayKeyGenerationProtocol.id(id);
        JsonObject value = GatewayKeyGenerationProtocol.strict(read(path, 4096)); validateIntent(value);
        if (!id.equals(text(value, "operationId"))) { throw new IOException("UNSAFE_JOURNAL"); } return value;
    }
    private <T> T locked(Callable<T> action) throws Exception {
        Path key = this.root.getParent().toRealPath().resolve(this.root.getFileName());
        ReentrantLock local = LOCKS.computeIfAbsent(key, ignored -> new ReentrantLock());
        if (local.isHeldByCurrentThread() || !local.tryLock()) { throw new IOException("BUSY"); }
        try {
            directory(); Path lock = this.root.resolve(".generation.lock");
            try (FileChannel file = FileChannel.open(lock, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); FileLock guard = file.tryLock()) {
                if (guard == null) { throw new IOException("BUSY"); }
                // Validate with stat only; opening/closing another FD would drop this POSIX lock.
                checkFile(lock, 0); return action.call();
            }
        } finally { local.unlock(); }
    }
    private void directory() throws Exception {
        if (Files.isSymbolicLink(this.root) || Files.isSymbolicLink(this.root.getParent())) { throw new IOException("UNSAFE_JOURNAL"); }
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(this.root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); sync(this.root.getParent());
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
            ByteBuffer data = ByteBuffer.allocate((int) info.size()); while (data.hasRemaining()) { if (file.read(data) < 0) { throw new IOException(); } }
            if (file.read(ByteBuffer.allocate(1)) != -1) { throw new IOException(); } return data.array();
        }
    }
    private static String text(JsonObject v, String key) { return GatewayKeyGenerationProtocol.text(v, key); }
    private static void sync(Path path) throws IOException { try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ)) { file.force(true); } }
}
