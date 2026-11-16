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
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;

/** Public admission history. Original reads never write, redispatch, or infer success from current keys. */
public final class GatewayKeyJournal {
    @FunctionalInterface public interface Writer { GwtGatewayKeyResult run() throws Exception; }
    @FunctionalInterface public interface OriginalReader { GwtGatewayKeyResult read(String id) throws Exception; }
    @FunctionalInterface interface Boundary { void at(String name) throws IOException; }
    private static final Map<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private static final int LIMIT = 64;
    private static final Set<String> FILES = Set.of("request.json", "request-complete", "submitted", "result.json", "result-complete");
    private final Path root;
    private final Boundary boundary;
    private final GatewayKeyPrivateArchive history;

    public GatewayKeyJournal(Path root) { this(root, ignored -> {}); }
    GatewayKeyJournal(Path root, Boundary boundary) { this(root,boundary,new GatewayKeyPrivateArchive(root.toAbsolutePath().normalize().getParent())); }
    GatewayKeyJournal(Path root,Boundary boundary,GatewayKeyPrivateArchive history) { this.root=root.toAbsolutePath().normalize();this.boundary=boundary;this.history=history; }

    public GwtGatewayKeyResult submit(String id, String action, String operator, String backupSha256,
            String expectedKeySha256, Writer writer, OriginalReader reader) throws Exception {
        GatewayKeyProtocol.id(id);
        JsonObject request = request(id, action, operator, backupSha256, expectedKeySha256);
        return locked(true, () -> {
            Path slot = this.root.resolve(id);
            // Even a torn prior request consumes its UUID forever. There is no resume path to writer.
            if (Files.exists(slot, LinkOption.NOFOLLOW_LINKS)) { return originalLocked(id, reader); }
            List<Path> previous = slots();
            if (active(previous) >= LIMIT) { throw new IOException("CAPACITY"); }
            Files.createDirectory(slot, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            sync(this.root); this.boundary.at("operation-created");
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8); String hash = hash(bytes);
            write(slot.resolve("request.json"), bytes); this.boundary.at("request");
            write(slot.resolve("request-complete"), ascii(hash + "\n")); this.boundary.at("request-complete");
            for (Path old : previous) {
                String originalId = old.getFileName().toString();
                  if(GatewayKeyWorkflowAdmission.closedOriginal(GatewayKeyWorkflowAdmission.Kind.LEGACY,originalId))continue;
                if(this.history.archived(GatewayKeyPrivateArchive.Kind.LEGACY,originalId))continue;
                if (!originalLocked(originalId, reader, true).isTerminal()) {
                    GwtGatewayKeyResult blocked = rejected(id, action, "SERVER_PREFLIGHT", "UNRESOLVED_OPERATION");
                    blocked.blockingOperationId = originalId; return finish(slot, hash, blocked);
                }
            }
            // A Root UUID predating this local inventory is authoritative as well.
            GwtGatewayKeyResult prior;
            try { prior = checkedOriginal(reader.read(id), id, request); }
            catch (Exception failure) { return unknown(id, action); }
            if (prior.isTerminal()) { return finish(slot, hash, prior); }
            if (!"NOT_FOUND".equals(prior.error)) { return unknown(id, action); }
            write(slot.resolve("submitted"), ascii(hash + "\n")); this.boundary.at("submitted");
            GwtGatewayKeyResult result;
            try { result = writer.run(); }
            catch (GatewayKeyClient.BeforeDispatch failure) {
                return finish(slot, hash, rejected(id, action, "SERVER_PREFLIGHT", failure.getReason()));
            } catch (Exception failure) { return unknown(id, action); }
            this.boundary.at("writer-returned");
            if (result != null && "SUCCEEDED".equals(result.state)) {
                return finish(slot, hash, checkedOriginal(result, id, request));
            }
            // A generic Root error and absence cannot establish non-admission.
            // Only a matching original result can settle a dispatched request.
            try {
                GwtGatewayKeyResult original = checkedOriginal(reader.read(id), id, request);
                if (original.isTerminal()) { return finish(slot, hash, original); }
            } catch (Exception failure) { /* Only original evidence can resolve a dispatched request. */ }
            return unknown(id, action);
        });
    }

    public GwtGatewayKeyResult original(String id, OriginalReader reader) throws Exception {
        GatewayKeyProtocol.id(id);
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) { return checkedOriginal(reader.read(id), id, null); }
        return locked(false, () -> {
            if (!Files.exists(this.root.resolve(id), LinkOption.NOFOLLOW_LINKS)) { return checkedOriginal(reader.read(id), id, null); }
            return originalLocked(id, reader);
        });
    }

    /** Local public inventory only. Ciphertext is returned only by an explicit original-ID query. */
    public List<GwtGatewayKeyResult> list() throws Exception {
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) { return List.of(); }
        return locked(false, () -> {
            List<GwtGatewayKeyResult> result = new ArrayList<>();
            for (Path slot : slots()) {
                String id = slot.getFileName().toString(); GwtGatewayKeyResult row = originalLocked(id, null);
                row.backupJson = null;
                try { row.createdAt = Instant.ofEpochMilli(request(slot, id).get("createdAtUnixMs").getAsLong()).toString(); }
                catch (Exception ignored) { /* Damaged history remains visible as unresolved. */ }
                result.add(row);
            }
            return result;
        });
    }

    /** A cached success is history, not fresh authority to admit another sender. */
    public void requireSettled(OriginalReader reader) throws Exception {
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) { return; }
        locked(false, () -> {
            for (Path slot : slots()) {
                  String id = slot.getFileName().toString();
                  if(GatewayKeyWorkflowAdmission.closedOriginal(GatewayKeyWorkflowAdmission.Kind.LEGACY,id))continue;
                    if(this.history.archived(GatewayKeyPrivateArchive.Kind.LEGACY,id))continue;
                  GwtGatewayKeyResult current = originalLocked(id,reader,true);
                if ("REJECTED".equals(current.state) && "SERVER_PREFLIGHT".equals(current.resultSource)) { continue; }
                if (!"SUCCEEDED".equals(current.state) || !"ROOT_ORIGINAL".equals(current.resultSource)) { throw new IOException("UNRESOLVED_OPERATION"); }
            }
            return null;
        });
    }

    private GwtGatewayKeyResult originalLocked(String id, OriginalReader reader) {
        return originalLocked(id,reader,false);
    }

    /** Caller holds the common admission lock; never reopen this journal's POSIX lock. */
    JsonObject retainedMetadata(String id) throws Exception {
        Path slot=this.root.resolve(id);JsonObject original=request(slot,id);
        String digest=hash(read(slot.resolve("request.json"),4096));
        if(Files.exists(slot.resolve("submitted"),LinkOption.NOFOLLOW_LINKS)
                && !new String(read(slot.resolve("submitted"),65),StandardCharsets.US_ASCII).equals(digest+"\n")) { throw new IOException("UNSAFE_JOURNAL"); }
        if(Files.exists(slot.resolve("result.json"),LinkOption.NOFOLLOW_LINKS) || Files.exists(slot.resolve("result-complete"),LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=read(slot.resolve("result.json"),GatewayKeyProtocol.MAX_FRAME);
            if(!new String(read(slot.resolve("result-complete"),65),StandardCharsets.US_ASCII).equals(hash(bytes)+"\n")) { throw new IOException("UNSAFE_JOURNAL"); }
            JsonObject document=GatewayKeyProtocol.strict(new String(bytes,StandardCharsets.UTF_8),GatewayKeyProtocol.MAX_FRAME);
            GatewayKeyProtocol.keys(document,"schema","requestSha256","result");
            if(!"yofc.kura.gateway-key.result.v1".equals(GatewayKeyProtocol.string(document,"schema"))
                    || !digest.equals(GatewayKeyProtocol.string(document,"requestSha256"))
                    || "SUCCEEDED".equals(decodeResult(document.getAsJsonObject("result"),original).state)) { throw new IOException("UNRESOLVED_OPERATION"); }
        }
        JsonObject metadata=original.deepCopy();metadata.remove("createdAtUnixMs");metadata.addProperty("schema",1);
        GatewayKeyNoDispatchJournal.validate(GatewayKeyWorkflowAdmission.Kind.LEGACY,metadata);return metadata;
    }
    JsonObject archiveMetadata(String id) throws Exception {
        Path slot=this.root.resolve(id);JsonObject original=request(slot,id);String digest=hash(read(slot.resolve("request.json"),4096));
        if(Files.exists(slot.resolve("submitted"),LinkOption.NOFOLLOW_LINKS)
                && !new String(read(slot.resolve("submitted"),65),StandardCharsets.US_ASCII).equals(digest+"\n"))throw new IOException("UNSAFE_JOURNAL");
        if(Files.exists(slot.resolve("result.json"),LinkOption.NOFOLLOW_LINKS)||Files.exists(slot.resolve("result-complete"),LinkOption.NOFOLLOW_LINKS)){
            byte[] raw=read(slot.resolve("result.json"),GatewayKeyProtocol.MAX_FRAME);
            if(!new String(read(slot.resolve("result-complete"),65),StandardCharsets.US_ASCII).equals(hash(raw)+"\n"))throw new IOException("UNSAFE_JOURNAL");
            JsonObject document=GatewayKeyGenerationProtocol.strict(raw);GatewayKeyProtocol.keys(document,"schema","requestSha256","result");
            if(!"yofc.kura.gateway-key.result.v1".equals(GatewayKeyProtocol.string(document,"schema"))
                    || !digest.equals(GatewayKeyProtocol.string(document,"requestSha256")))throw new IOException("UNSAFE_JOURNAL");
            decodeResult(document.getAsJsonObject("result"),original);
        }
        JsonObject metadata=original.deepCopy();metadata.remove("createdAtUnixMs");metadata.addProperty("schema",1);
        GatewayKeyNoDispatchJournal.validate(GatewayKeyWorkflowAdmission.Kind.LEGACY,metadata);return metadata;
    }
    private GwtGatewayKeyResult originalLocked(String id, OriginalReader reader, boolean freshRoot) {
        String action = null;
        try {
            Path slot = this.root.resolve(id); JsonObject request = request(slot, id); action = GatewayKeyProtocol.string(request, "action");
            String requestHash = hash(read(slot.resolve("request.json"), 4096));
            if (Files.exists(slot.resolve("result.json"), LinkOption.NOFOLLOW_LINKS)
                    || Files.exists(slot.resolve("result-complete"), LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = read(slot.resolve("result.json"), GatewayKeyProtocol.MAX_FRAME);
                if (!new String(read(slot.resolve("result-complete"), 65), StandardCharsets.US_ASCII).equals(hash(bytes) + "\n")) { throw new IOException(); }
                JsonObject document = GatewayKeyProtocol.strict(new String(bytes, StandardCharsets.UTF_8), GatewayKeyProtocol.MAX_FRAME);
                GatewayKeyProtocol.keys(document, "schema", "requestSha256", "result");
                if (!"yofc.kura.gateway-key.result.v1".equals(GatewayKeyProtocol.string(document, "schema"))
                        || !requestHash.equals(GatewayKeyProtocol.string(document, "requestSha256"))) { throw new IOException(); }
                GwtGatewayKeyResult saved = decodeResult(document.getAsJsonObject("result"), request);
                if ("ROOT_PREFLIGHT".equals(saved.resultSource) || (freshRoot && "SUCCEEDED".equals(saved.state))) {
                    // Older code inferred rejection from a generic error plus NOT_FOUND.
                    // Preserve those files, but require the original Root outcome instead.
                    return reader == null ? unknown(id, action) : checkedOriginal(reader.read(id), id, request);
                }
                return saved;
            }
            if (reader == null) { return unknown(id, action); }
            if (Files.exists(slot.resolve("submitted"), LinkOption.NOFOLLOW_LINKS)
                    && !new String(read(slot.resolve("submitted"), 65), StandardCharsets.US_ASCII).equals(requestHash + "\n")) { throw new IOException(); }
            return checkedOriginal(reader.read(id), id, request);
        } catch (Exception failure) { return unknown(id, action); }
    }

    private static JsonObject request(String id, String action, String operator, String backupHash, String expectedHash) {
        if (!Set.of("backup-create", "restore").contains(action) || operator == null || operator.isBlank()
                || operator.getBytes(StandardCharsets.UTF_8).length > 128 || operator.chars().anyMatch(Character::isISOControl)) { throw new IllegalArgumentException(); }
        JsonObject value = new JsonObject(); value.addProperty("schema", "yofc.kura.gateway-key.request.v1");
        value.addProperty("operationId", id); value.addProperty("action", action); value.addProperty("operator", operator);
        value.addProperty("createdAtUnixMs", System.currentTimeMillis());
        if ("restore".equals(action)) {
            GatewayKeyProtocol.hash(backupHash); GatewayKeyProtocol.hash(expectedHash);
            value.addProperty("backupSha256", backupHash); value.addProperty("expectedKeySha256", expectedHash);
        } else if (backupHash != null || expectedHash != null) { throw new IllegalArgumentException(); }
        return value;
    }
    private JsonObject request(Path slot, String id) throws Exception {
        directory(slot);
        try (Stream<Path> files = Files.list(slot)) {
            if (files.anyMatch(file -> !FILES.contains(file.getFileName().toString()))) { throw new IOException(); }
        }
        byte[] bytes = read(slot.resolve("request.json"), 4096);
        if (!new String(read(slot.resolve("request-complete"), 65), StandardCharsets.US_ASCII).equals(hash(bytes) + "\n")) { throw new IOException(); }
        JsonObject value = GatewayKeyProtocol.strict(new String(bytes, StandardCharsets.UTF_8), 4096);
        String action = GatewayKeyProtocol.string(value, "action");
        if ("restore".equals(action)) { GatewayKeyProtocol.keys(value, "schema", "operationId", "action", "operator", "createdAtUnixMs", "backupSha256", "expectedKeySha256"); }
        else { GatewayKeyProtocol.keys(value, "schema", "operationId", "action", "operator", "createdAtUnixMs"); }
        if (!"yofc.kura.gateway-key.request.v1".equals(GatewayKeyProtocol.string(value, "schema"))
                || !id.equals(GatewayKeyProtocol.string(value, "operationId"))) { throw new IOException(); }
        GatewayKeyProtocol.id(id);
        if (!value.getAsJsonPrimitive("createdAtUnixMs").isNumber() || !value.get("createdAtUnixMs").getAsString().matches("[1-9][0-9]{0,18}")
                || value.get("createdAtUnixMs").getAsLong() <= 0) { throw new IOException(); }
        request(id, action, GatewayKeyProtocol.string(value, "operator"),
                "restore".equals(action) ? GatewayKeyProtocol.string(value, "backupSha256") : null,
                "restore".equals(action) ? GatewayKeyProtocol.string(value, "expectedKeySha256") : null);
        return value;
    }

    private static GwtGatewayKeyResult checkedOriginal(GwtGatewayKeyResult value, String id, JsonObject request) throws Exception {
        if (value == null || !id.equals(value.operationId)) { throw new IOException(); }
        String expectedAction = request == null ? value.action : GatewayKeyProtocol.string(request, "action");
        if (!"SUCCEEDED".equals(value.state)) {
            if (!"UNKNOWN".equals(value.state)) { throw new IOException(); }
            GwtGatewayKeyResult unknown = unknown(id, expectedAction);
            if ("NOT_FOUND".equals(value.error) && "ROOT_READ".equals(value.resultSource)) { unknown.error = "NOT_FOUND"; }
            return unknown;
        }
        if (!"ROOT_ORIGINAL".equals(value.resultSource) || !value.action.equals(expectedAction)) { throw new IOException(); }
        JsonObject rootResult = rootResult(value);
        JsonObject read = GatewayKeyProtocol.request("operation-read"); read.addProperty("operationId", id);
        GwtGatewayKeyResult result = GatewayKeyProtocol.project(read, rootResult.toString());
        if (request != null && "restore".equals(result.action)
                && !result.keySha256.equals(GatewayKeyProtocol.string(request, "expectedKeySha256"))) { throw new IOException(); }
        return result;
    }
    private static JsonObject rootResult(GwtGatewayKeyResult value) throws Exception {
        JsonObject result = new JsonObject(); result.addProperty("schema", 1); result.addProperty("operationId", value.operationId);
        result.addProperty("state", "SUCCEEDED"); result.addProperty("action", value.action);
        if ("backup-create".equals(value.action)) { result.add("backup", GatewayKeyProtocol.backup(value.backupJson)); }
        else if ("restore".equals(value.action)) {
            result.addProperty("keySha256", value.keySha256); result.addProperty("keyChanged", value.keyChanged); result.addProperty("existingReceiptPreserved", true);
        } else { throw new IOException(); }
        return result;
    }
    private GwtGatewayKeyResult finish(Path slot, String hash, GwtGatewayKeyResult result) throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("operationId", result.operationId); body.addProperty("action", result.action);
        body.addProperty("state", result.state); body.addProperty("resultSource", result.resultSource);
        if ("SUCCEEDED".equals(result.state)) { body.add("original", rootResult(result)); }
        else {
            body.addProperty("error", result.error);
            if (result.blockingOperationId != null) { body.addProperty("blockingOperationId", result.blockingOperationId); }
        }
        JsonObject document = new JsonObject(); document.addProperty("schema", "yofc.kura.gateway-key.result.v1");
        document.addProperty("requestSha256", hash); document.add("result", body);
        byte[] bytes = document.toString().getBytes(StandardCharsets.UTF_8);
        write(slot.resolve("result.json"), bytes); this.boundary.at("result");
        write(slot.resolve("result-complete"), ascii(hash(bytes) + "\n")); this.boundary.at("result-complete");
        return result;
    }
    private static GwtGatewayKeyResult decodeResult(JsonObject body, JsonObject request) throws Exception {
        String id = GatewayKeyProtocol.string(request, "operationId"), action = GatewayKeyProtocol.string(request, "action");
        if (!id.equals(GatewayKeyProtocol.string(body, "operationId")) || !action.equals(GatewayKeyProtocol.string(body, "action"))) { throw new IOException(); }
        String state = GatewayKeyProtocol.string(body, "state"), source = GatewayKeyProtocol.string(body, "resultSource");
        if ("SUCCEEDED".equals(state) && "ROOT_ORIGINAL".equals(source)) {
            GatewayKeyProtocol.keys(body, "operationId", "action", "state", "resultSource", "original");
            JsonObject read = GatewayKeyProtocol.request("operation-read"); read.addProperty("operationId", id);
            return checkedOriginal(GatewayKeyProtocol.project(read, body.getAsJsonObject("original").toString()), id, request);
        }
        if (!"REJECTED".equals(state) || !Set.of("SERVER_PREFLIGHT", "ROOT_PREFLIGHT").contains(source)) { throw new IOException(); }
        String reason = GatewayKeyProtocol.string(body, "error");
        if (!GatewayKeyProtocol.ERRORS.contains(reason) || "UNKNOWN".equals(reason)) { throw new IOException(); }
        GwtGatewayKeyResult result = rejected(id, action, source, reason);
        if (body.has("blockingOperationId")) {
            GatewayKeyProtocol.keys(body, "operationId", "action", "state", "resultSource", "error", "blockingOperationId");
            if (!"SERVER_PREFLIGHT".equals(source) || !"UNRESOLVED_OPERATION".equals(reason)) { throw new IOException(); }
            result.blockingOperationId = GatewayKeyProtocol.string(body, "blockingOperationId"); GatewayKeyProtocol.id(result.blockingOperationId);
        } else { GatewayKeyProtocol.keys(body, "operationId", "action", "state", "resultSource", "error"); }
        return result;
    }

    public static GwtGatewayKeyResult unknown(String id, String action) {
        GwtGatewayKeyResult value = new GwtGatewayKeyResult(); value.operationId = id; value.action = action;
        value.state = "UNKNOWN"; value.resultSource = "UNRESOLVED"; return value;
    }
    private static GwtGatewayKeyResult rejected(String id, String action, String source, String reason) {
        GwtGatewayKeyResult value = new GwtGatewayKeyResult(); value.operationId = id; value.action = action;
        value.state = "REJECTED"; value.resultSource = source; value.error = reason; return value;
    }
    public static String hash(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes); StringBuilder value = new StringBuilder(64);
        for (byte item : digest) { value.append(Character.forDigit((item >>> 4) & 15, 16)).append(Character.forDigit(item & 15, 16)); }
        return value.toString();
    }
    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private List<Path> slots() throws Exception {
        List<Path> result;
        try (Stream<Path> files = Files.list(this.root)) {
            result = files.filter(path -> !".key.lock".equals(path.getFileName().toString())).sorted().collect(Collectors.toList());
        }
        if (active(result) > LIMIT) { throw new IOException("CAPACITY"); }
        for (Path slot : result) { GatewayKeyProtocol.id(slot.getFileName().toString()); directory(slot); }
        return result;
    }
    private int active(List<Path> rows)throws Exception{int count=0;for(Path row:rows)if(!this.history.archived(GatewayKeyPrivateArchive.Kind.LEGACY,row.getFileName().toString()))count++;return count;}
    private <T> T locked(boolean create, Callable<T> action) throws Exception {
        Path key = this.root.getParent().toRealPath().resolve(this.root.getFileName());
        ReentrantLock local = LOCKS.computeIfAbsent(key, ignored -> new ReentrantLock());
        if (local.isHeldByCurrentThread()) { throw new IOException("BUSY"); }
        local.lock();
        try {
            directory(this.root, create); Path lock = this.root.resolve(".key.lock");
            Set<java.nio.file.OpenOption> options = new java.util.HashSet<>();
            options.add(StandardOpenOption.WRITE); options.add(LinkOption.NOFOLLOW_LINKS);
            if (create) { options.add(StandardOpenOption.CREATE); }
            try (FileChannel channel = FileChannel.open(lock, options, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                    FileLock guard = channel.tryLock()) {
                if (guard == null) { throw new IOException("BUSY"); }
                // Closing any other descriptor for this inode would release POSIX process locks.
                checkFile(lock, 0); return action.call();
            }
        } finally { local.unlock(); }
    }
    private void directory(Path path) throws IOException { directory(path, false); }
    private void directory(Path path, boolean create) throws IOException {
        if (Files.isSymbolicLink(path) || Files.isSymbolicLink(path.getParent())) { throw new IOException("UNSAFE_JOURNAL"); }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) && create && path.equals(this.root)) {
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); sync(path.getParent());
        }
        PosixFileAttributes info = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isDirectory() || !info.permissions().equals(PosixFilePermissions.fromString("rwx------"))
                || !info.owner().equals(Files.getOwner(this.root.getParent()))) { throw new IOException("UNSAFE_JOURNAL"); }
    }
    private PosixFileAttributes checkFile(Path path, int limit) throws IOException {
        PosixFileAttributes info = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isRegularFile() || info.size() > limit || !info.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                || !info.owner().equals(Files.getOwner(this.root))
                || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) { throw new IOException("UNSAFE_JOURNAL"); }
        return info;
    }
    private byte[] read(Path path, int limit) throws IOException {
        PosixFileAttributes info = checkFile(path, limit);
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer bytes = ByteBuffer.allocate((int) info.size());
            while (bytes.hasRemaining()) { if (file.read(bytes) < 0) { throw new IOException(); } }
            if (file.read(ByteBuffer.allocate(1)) != -1) { throw new IOException(); }
            return bytes.array();
        }
    }
    private static void write(Path path, byte[] bytes) throws IOException {
        try (FileChannel file = FileChannel.open(path, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) { file.write(buffer); } file.force(true);
        }
        sync(path.getParent());
    }
    private static void sync(Path path) throws IOException { try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ)) { file.force(true); } }
}
