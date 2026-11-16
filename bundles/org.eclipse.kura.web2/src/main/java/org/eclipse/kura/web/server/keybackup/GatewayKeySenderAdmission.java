/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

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
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import com.google.gson.JsonObject;

/** A local admission attempt is consumed before any reservation RPC; a key intent follows Root reservation. */
public final class GatewayKeySenderAdmission {
    static final class NotAdmitted extends IOException { private static final long serialVersionUID=1L; }
    @FunctionalInterface interface Endpoint { byte[] exchange(byte[] request) throws Exception; }
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static final Set<String> MUTATIONS = Set.of("backup-create","restore","generation-prepare","generation-backup-verify","generation-handoff-create");
    private static final class Scope {
        final String id, namespace; final JsonObject expected;
        Scope(String id,String namespace,JsonObject expected) { this.id=id;this.namespace=namespace;this.expected=expected; }
    }
    private final Path data, root;
    private final Endpoint endpoint;
    private final GatewayKeySenderNamespace namespace;
    public GatewayKeySenderAdmission(Path data) { this(data,new GatewayKeyRootTransport()::exchange,new GatewayKeySenderNamespace(data)); }
    GatewayKeySenderAdmission(Path data,Endpoint endpoint,GatewayKeySenderNamespace namespace) {
        this.data=data;this.root=data.resolve("gateway-key-admissions");this.endpoint=endpoint;this.namespace=namespace;
    }
    static boolean active() { return CURRENT.get()!=null; }

    public <T> T submit(GatewayKeyWorkflowAdmission.Kind kind,String id,JsonObject request,String user,Callable<T> callback) throws Exception {
        if (CURRENT.get()!=null) { throw new IOException("BUSY"); }
        GatewayKeyProtocol.id(id);JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(kind,request,user);
        if (!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(this.root,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));sync(this.data);
        }
        directory(this.root);Path slot=this.root.resolve(id);
        if (Files.exists(slot,LinkOption.NOFOLLOW_LINKS)) {
            directory(slot);JsonObject previous=GatewayKeyGenerationProtocol.strict(read(slot.resolve("intent.json"),12288));
            GatewayKeyProtocol.keys(previous,"schema","purpose","admissionId","kind","nativeOperationId","request");
            if (!previous.get("schema").isJsonPrimitive() || !previous.getAsJsonPrimitive("schema").isNumber()
                    || !"1".equals(previous.get("schema").getAsString()) || !"yofc.kura.sender-attempt.v1".equals(text(previous,"purpose"))
                    || !kind.name().equals(text(previous,"kind")) || !id.equals(text(previous,"nativeOperationId"))
                    || !metadata.equals(previous.getAsJsonObject("request"))) { throw new IOException("CONFLICT"); }
            // Even a reservation with no response is query-only. Never create a later first writer.
            throw new IOException("ADMISSION_PENDING");
        }
        try (Stream<Path> files=Files.list(this.root)) { if(files.count()>=256) { throw new IOException("CAPACITY"); } }
        Files.createDirectory(slot,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));sync(this.root);
        String admission=UUID.randomUUID().toString();JsonObject intent=new JsonObject();intent.addProperty("schema",1);
        intent.addProperty("purpose","yofc.kura.sender-attempt.v1");intent.addProperty("admissionId",admission);
        intent.addProperty("kind",kind.name());intent.addProperty("nativeOperationId",id);intent.add("request",metadata);
        byte[] raw=intent.toString().getBytes(StandardCharsets.UTF_8);write(slot.resolve("intent.json"),raw);
        write(slot.resolve("complete"),(GatewayKeyJournal.hash(raw)+"\n").getBytes(StandardCharsets.US_ASCII));sync(slot);
        return this.namespace.call(request,()->{
            byte[] wireBytes=GatewayKeySenderNamespace.encode(request);
            JsonObject wire;
            try { wire=GatewayKeyGenerationProtocol.strict(wireBytes); }
            finally { Arrays.fill(wireBytes,(byte)0); }
            String realm=text(wire.getAsJsonObject("binding"),"namespaceSha256");
            JsonObject binding=new JsonObject();binding.addProperty("schema",1);binding.addProperty("namespaceSha256",realm);
            write(slot.resolve("namespace.json"),binding.toString().getBytes(StandardCharsets.UTF_8));sync(slot);
            JsonObject reserve=GatewayKeyProtocol.request("sender-reserve");reserve.addProperty("admissionId",admission);
            reserve.addProperty("source","gwt");reserve.addProperty("namespaceSha256",realm);reserve.add("request",wire);
            JsonObject response=exchange(reserve);
            GatewayKeyProtocol.keys(response,"schema","admissionId","state","source","namespaceSha256","nativeOperationId","nativeAction","newlyReserved");
            if (!response.get("schema").isJsonPrimitive() || !response.getAsJsonPrimitive("schema").isNumber()
                    || !"1".equals(response.get("schema").getAsString()) || !admission.equals(text(response,"admissionId"))
                    || !Set.of("RESERVED","NOT_ADMITTED").contains(text(response,"state")) || !"gwt".equals(text(response,"source"))
                    || !realm.equals(text(response,"namespaceSha256")) || !id.equals(text(response,"nativeOperationId"))
                    || !text(request,"action").equals(text(response,"nativeAction"))
                    || !response.get("newlyReserved").isJsonPrimitive() || !response.getAsJsonPrimitive("newlyReserved").isBoolean()) { throw new IOException("ADMISSION_PENDING"); }
            if("NOT_ADMITTED".equals(text(response,"state")) && !response.get("newlyReserved").getAsBoolean()) { throw new NotAdmitted(); }
            if(!response.get("newlyReserved").getAsBoolean()) { throw new IOException("ADMISSION_PENDING"); }
            CURRENT.set(new Scope(admission,realm,wire));
            try { return callback.call(); }
            finally { CURRENT.remove();wire.getAsJsonObject("request").remove("passphrase");wire.getAsJsonObject("request").remove("backup"); }
        });
    }

    static byte[] encode(JsonObject wire) throws IOException {
        Scope scope=CURRENT.get();JsonObject nativeRequest="gwt-bound-request".equals(text(wire,"action"))?wire.getAsJsonObject("request"):wire;
        if(scope==null || !MUTATIONS.contains(text(nativeRequest,"action"))) { return wire.toString().getBytes(StandardCharsets.UTF_8); }
        if(!scope.expected.equals(wire)) { throw new IOException("CONFLICT"); }
        JsonObject frame=GatewayKeyProtocol.request("sender-command");frame.addProperty("admissionId",scope.id);
        frame.addProperty("source","gwt");frame.addProperty("namespaceSha256",scope.namespace);frame.add("request",wire);
        return frame.toString().getBytes(StandardCharsets.UTF_8);
    }
    private JsonObject exchange(JsonObject request) throws Exception {
        byte[] raw=request.toString().getBytes(StandardCharsets.UTF_8),response=null;
        try { response=this.endpoint.exchange(raw);return GatewayKeyGenerationProtocol.strict(response); }
        finally { Arrays.fill(raw,(byte)0);if(response!=null) { Arrays.fill(response,(byte)0); } }
    }
    private void directory(Path path) throws IOException {
        PosixFileAttributes info=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!info.isDirectory() || !info.owner().equals(Files.getOwner(this.data,LinkOption.NOFOLLOW_LINKS))
                || !info.permissions().equals(PosixFilePermissions.fromString("rwx------"))) { throw new IOException("UNSAFE_JOURNAL"); }
    }
    private byte[] read(Path path,int limit) throws IOException {
        PosixFileAttributes info=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!info.isRegularFile() || info.size()>limit || !info.owner().equals(Files.getOwner(this.data,LinkOption.NOFOLLOW_LINKS))
                || !info.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                || ((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1) { throw new IOException("UNSAFE_JOURNAL"); }
        try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer=ByteBuffer.allocate((int)info.size());while(buffer.hasRemaining()) { if(file.read(buffer)<0) { throw new IOException(); } }
            if(file.read(ByteBuffer.allocate(1))!=-1) { throw new IOException(); }return buffer.array();
        }
    }
    private static void write(Path path,byte[] raw) throws IOException {
        try(FileChannel file=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer value=ByteBuffer.wrap(raw);while(value.hasRemaining()) { file.write(value); }file.force(true);
        }
    }
    private static void sync(Path path) throws IOException { try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ)) { file.force(true); } }
    private static String text(JsonObject value,String key) { return GatewayKeyProtocol.string(value,key); }
}
