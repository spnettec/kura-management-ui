/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.gson.JsonObject;

/** Immutable local non-dispatch receipts. Every access holds GatewayKeyWorkflowAdmission's lock. */
final class GatewayKeyNoDispatchJournal {
    private static final String SCHEMA = "yofc.kura.gateway-key.no-dispatch.v1";
    private static final int LIMIT = 64;
    static final class Capacity extends IOException {
        private static final long serialVersionUID = 1L;

        Capacity() { super("CAPACITY"); }
    }

    private final Path data, root;
    private final GatewayKeyNoDispatchArchive archive;
    private final GatewayKeyPrivateArchive history;
    GatewayKeyNoDispatchJournal(Path data) { this(data,new GatewayKeyNoDispatchArchive(data)); }
    GatewayKeyNoDispatchJournal(Path data,GatewayKeyNoDispatchArchive archive) { this(data,archive,new GatewayKeyPrivateArchive(data)); }
    GatewayKeyNoDispatchJournal(Path data,GatewayKeyNoDispatchArchive archive,GatewayKeyPrivateArchive history) { this.data=data;this.root=data.resolve("gateway-key-not-dispatched");this.archive=archive;this.history=history; }

    static JsonObject metadata(GatewayKeyWorkflowAdmission.Kind kind, JsonObject request, String user) throws Exception {
        JsonObject result = request.deepCopy();
        switch (kind) {
            case LEGACY: GatewayKeyProtocol.validateRequest(request); break;
            case GENERATION: GatewayKeyGenerationProtocol.validate(request); break;
            case HANDOFF: GatewayKeyHandoffProtocol.validate(request); break;
            default: throw new IllegalArgumentException();
        }
        result.remove("passphrase");
        if (result.has("backup")) {
            result.addProperty("backupSha256", GatewayKeyGenerationProtocol.sha(GatewayKeyGenerationProtocol.object(result,"backup")));
            result.remove("backup");
        }
        if (kind != GatewayKeyWorkflowAdmission.Kind.HANDOFF) { result.addProperty("operator", user); }
        validate(kind,result); return result;
    }
    private static String id(GatewayKeyWorkflowAdmission.Kind kind, JsonObject value) {
        return text(value,kind == GatewayKeyWorkflowAdmission.Kind.HANDOFF ? "handoffId" : "operationId");
    }
    static void validate(GatewayKeyWorkflowAdmission.Kind kind, JsonObject value) {
        String user=text(value,"operator");
        if (user.isBlank() || user.getBytes(StandardCharsets.UTF_8).length>128 || user.chars().anyMatch(Character::isISOControl)) { throw new IllegalArgumentException(); }
        GatewayKeyProtocol.id(id(kind,value));
        if (kind == GatewayKeyWorkflowAdmission.Kind.GENERATION) { GatewayKeyGenerationJournal.validateIntent(value); return; }
        if (kind == GatewayKeyWorkflowAdmission.Kind.HANDOFF) {
            GatewayKeyHandoffProtocol.validate(value);
            if (!"generation-handoff-create".equals(text(value,"action"))) { throw new IllegalArgumentException(); }
            return;
        }
        String action=text(value,"action");
        if (!value.has("schema") || !value.get("schema").isJsonPrimitive() || !value.getAsJsonPrimitive("schema").isNumber()
                || !"1".equals(value.get("schema").getAsString())) { throw new IllegalArgumentException(); }
        if ("backup-create".equals(action)) { GatewayKeyProtocol.keys(value,"schema","action","operationId","operator"); }
        else if ("restore".equals(action)) {
            GatewayKeyProtocol.keys(value,"schema","action","operationId","operator","backupSha256","expectedKeySha256");
            GatewayKeyProtocol.hash(text(value,"backupSha256")); GatewayKeyProtocol.hash(text(value,"expectedKeySha256"));
        } else { throw new IllegalArgumentException(); }
    }

    GatewayKeyWorkflowAdmission.NotDispatched read(String id) throws Exception {
        GatewayKeyProtocol.id(id);
        if (!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { return null; }
        directory(this.root); Path slot=this.root.resolve(id);
        if (!Files.exists(slot,LinkOption.NOFOLLOW_LINKS)) { return null; }
        directory(slot);
        try (Stream<Path> files=Files.list(slot)) {
            Set<String> names=files.map(p->p.getFileName().toString()).collect(Collectors.toSet());
            if (!names.equals(Set.of("receipt.json","complete")) && !names.equals(Set.of("receipt.json","complete","archive.json"))) { throw new IOException("UNSAFE_JOURNAL"); }
        }
        byte[] bytes=readFile(slot.resolve("receipt.json"),12288);
        if (!new String(readFile(slot.resolve("complete"),65),StandardCharsets.US_ASCII).equals(GatewayKeyJournal.hash(bytes)+"\n")) { throw new IOException("UNSAFE_JOURNAL"); }
        JsonObject receipt=GatewayKeyGenerationProtocol.strict(bytes);
        GatewayKeyProtocol.keys(receipt,"schema","kind","dataDirectory","dataDevice","dataInode","request");
        if (!SCHEMA.equals(text(receipt,"schema")) || !this.data.toString().equals(text(receipt,"dataDirectory"))
                || !attribute("unix:dev").equals(text(receipt,"dataDevice")) || !attribute("unix:ino").equals(text(receipt,"dataInode"))) { throw new IOException("UNSAFE_JOURNAL"); }
        GatewayKeyWorkflowAdmission.Kind kind=GatewayKeyWorkflowAdmission.Kind.valueOf(text(receipt,"kind"));
        JsonObject request=GatewayKeyGenerationProtocol.object(receipt,"request"); validate(kind,request);
        if (!id.equals(id(kind,request))) { throw new IOException("UNSAFE_JOURNAL"); }
        this.archive.intent(id,bytes);
        return new GatewayKeyWorkflowAdmission.NotDispatched(kind,request);
    }
    List<GatewayKeyWorkflowAdmission.NotDispatched> list() throws Exception {
        List<GatewayKeyWorkflowAdmission.NotDispatched> result=new ArrayList<>();
        if (!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { return result; }
        directory(this.root); List<Path> slots;
        try (Stream<Path> files=Files.list(this.root)) { slots=files.sorted().collect(Collectors.toList()); }
        for (Path slot:slots) { result.add(read(slot.getFileName().toString())); }
        if(active(slots)>LIMIT)throw new IOException("CAPACITY");return result;
    }
    GatewayKeyWorkflowAdmission.NotDispatched record(GatewayKeyWorkflowAdmission.Kind kind, String id, JsonObject request) throws Exception {
        validate(kind,request); if (!id.equals(id(kind,request))) { throw new IllegalArgumentException(); }
        list();
        List<Path> slots=new ArrayList<>();if(Files.exists(this.root,LinkOption.NOFOLLOW_LINKS))try(Stream<Path> files=Files.list(this.root)){slots=files.collect(Collectors.toList());}
        if(active(slots)>=LIMIT) { throw new Capacity(); }
        if (!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(this.root,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); sync(this.data);
        }
        directory(this.root); Path slot=this.root.resolve(id);
        Files.createDirectory(slot,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); sync(this.root);
        // The slot itself consumes the UUID. A partial receipt is never permission to dispatch it.
        JsonObject value=new JsonObject(); value.addProperty("schema",SCHEMA); value.addProperty("kind",kind.name());
        value.addProperty("dataDirectory",this.data.toString()); value.addProperty("dataDevice",attribute("unix:dev")); value.addProperty("dataInode",attribute("unix:ino"));
        value.add("request",request.deepCopy()); byte[] bytes=value.toString().getBytes(StandardCharsets.UTF_8);
        write(slot.resolve("receipt.json"),bytes); write(slot.resolve("complete"),(GatewayKeyJournal.hash(bytes)+"\n").getBytes(StandardCharsets.US_ASCII));
        sync(slot); return read(id);
    }
    byte[] original(String id) throws Exception {
        if(read(id)==null)throw new IOException("NOT_FOUND");return readFile(this.root.resolve(id).resolve("receipt.json"),12288);
    }
    private int active(List<Path> slots) throws Exception {
        int result=0;for(Path slot:slots){String id=slot.getFileName().toString();if(!this.archive.archived(id,readFile(slot.resolve("receipt.json"),12288))
                && !this.history.archived(GatewayKeyPrivateArchive.Kind.NOT_DISPATCHED,id))result++;}return result;
    }
    private String attribute(String name) throws IOException { return Files.getAttribute(this.data,name,LinkOption.NOFOLLOW_LINKS).toString(); }
    private void directory(Path path) throws IOException {
        PosixFileAttributes a=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!a.isDirectory() || !a.owner().equals(Files.getOwner(this.data,LinkOption.NOFOLLOW_LINKS))
                || !a.permissions().equals(PosixFilePermissions.fromString("rwx------"))) { throw new IOException("UNSAFE_JOURNAL"); }
    }
    private byte[] readFile(Path path,int limit) throws IOException {
        PosixFileAttributes a=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!a.isRegularFile() || a.size()>limit || !a.owner().equals(Files.getOwner(this.data,LinkOption.NOFOLLOW_LINKS))
                || !a.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                || ((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1) { throw new IOException("UNSAFE_JOURNAL"); }
        try (FileChannel file=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer=ByteBuffer.allocate((int)a.size()); while (buffer.hasRemaining()) { if (file.read(buffer)<0) { throw new IOException("UNSAFE_JOURNAL"); } }
            if (file.read(ByteBuffer.allocate(1))!=-1) { throw new IOException("UNSAFE_JOURNAL"); } return buffer.array();
        }
    }
    private static void write(Path path,byte[] bytes) throws IOException {
        try (FileChannel file=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes); while(buffer.hasRemaining()) { file.write(buffer); } file.force(true);
        }
    }
    private static String text(JsonObject value,String key) { return GatewayKeyProtocol.string(value,key); }
    private static void sync(Path path) throws IOException { try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ)) { file.force(true); } }
}
