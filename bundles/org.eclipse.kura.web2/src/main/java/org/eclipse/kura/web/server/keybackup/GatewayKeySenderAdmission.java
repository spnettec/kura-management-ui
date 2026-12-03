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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyAdmission;

/** A local admission attempt is consumed before any reservation RPC; a key intent follows Root reservation. */
public final class GatewayKeySenderAdmission {
    static final int MAX_ACTIVE = 256;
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
    private final GatewayKeyPrivateArchive history;
    public GatewayKeySenderAdmission(Path data) { this(data,new GatewayKeyRootTransport()::exchange,new GatewayKeySenderNamespace(data)); }
    GatewayKeySenderAdmission(Path data,Endpoint endpoint,GatewayKeySenderNamespace namespace) {
        this.data=data;this.root=data.resolve("gateway-key-admissions");this.endpoint=endpoint;this.namespace=namespace;
        this.history=new GatewayKeyPrivateArchive(data,endpoint::exchange);
    }
    static boolean active() { return CURRENT.get()!=null; }

    private static final class Attempt {
        final GatewayKeyWorkflowAdmission.Kind kind; final String id, admission; final JsonObject metadata, namespace;
        Attempt(GatewayKeyWorkflowAdmission.Kind kind,String id,String admission,JsonObject metadata,JsonObject namespace) {
            this.kind=kind;this.id=id;this.admission=admission;this.metadata=metadata;this.namespace=namespace;
        }
    }
    private Attempt attempt(String id) throws Exception {
        GatewayKeyProtocol.id(id);directory(this.root);Path slot=this.root.resolve(id);directory(slot);
        Set<String> names;
        try(Stream<Path> files=Files.list(slot)) { names=files.map(p->p.getFileName().toString()).collect(java.util.stream.Collectors.toSet()); }
        if(!names.equals(Set.of("intent.json","complete")) && !names.equals(Set.of("intent.json","complete","namespace.json"))
                && !names.equals(Set.of("intent.json","complete","namespace.json","closed.json"))) { throw new IOException("UNSAFE_JOURNAL"); }
        byte[] raw=read(slot.resolve("intent.json"),12288);
        if(!new String(read(slot.resolve("complete"),65),StandardCharsets.US_ASCII).equals(GatewayKeyJournal.hash(raw)+"\n")) { throw new IOException("UNSAFE_JOURNAL"); }
        JsonObject value=GatewayKeyGenerationProtocol.strict(raw);
        GatewayKeyProtocol.keys(value,"schema","purpose","admissionId","kind","nativeOperationId","request");
        if(!value.get("schema").isJsonPrimitive() || !value.getAsJsonPrimitive("schema").isNumber() || !"1".equals(value.get("schema").getAsString())
                || !"yofc.kura.sender-attempt.v1".equals(text(value,"purpose")) || !id.equals(text(value,"nativeOperationId"))) { throw new IOException("UNSAFE_JOURNAL"); }
        String admission=text(value,"admissionId");GatewayKeyProtocol.id(admission);
        GatewayKeyWorkflowAdmission.Kind kind=GatewayKeyWorkflowAdmission.Kind.valueOf(text(value,"kind"));
        JsonObject metadata=GatewayKeyGenerationProtocol.object(value,"request");GatewayKeyNoDispatchJournal.validate(kind,metadata);
        if(!id.equals(text(metadata,kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF?"handoffId":"operationId"))) { throw new IOException("CONFLICT"); }
        JsonObject binding=null;
        if(names.contains("namespace.json")) {
            binding=GatewayKeyGenerationProtocol.strict(read(slot.resolve("namespace.json"),4096));GatewayKeyProtocol.keys(binding,"schema","namespaceSha256");
            if(!binding.get("schema").isJsonPrimitive() || !binding.getAsJsonPrimitive("schema").isNumber() || !"1".equals(binding.get("schema").getAsString())) { throw new IOException("UNSAFE_JOURNAL"); }
            GatewayKeyProtocol.hash(text(binding,"namespaceSha256"));
        }
        return new Attempt(kind,id,admission,metadata,binding);
    }
    private GwtGatewayKeyAdmission inspect(Attempt value,boolean close) throws Exception {
        GwtGatewayKeyAdmission result=new GwtGatewayKeyAdmission();result.kind=value.kind.name();result.operationId=value.id;result.state="UNKNOWN";
        if(value.namespace==null) { if(close) { throw new IOException("ADMISSION_PENDING"); }return result; }
        JsonObject original=GatewayKeyProtocol.request("operation-read");original.addProperty("operationId",value.id);
        try {
            if(!Files.exists(this.data.resolve("gateway-key-namespace.json"),LinkOption.NOFOLLOW_LINKS)) { throw new IOException("CONFLICT"); }
            return this.namespace.call(original,()->{
                JsonObject request=GatewayKeyProtocol.request(close?"sender-admission-close":"sender-admission-read");
                request.addProperty("admissionId",value.admission);request.addProperty("source","gwt");request.add("namespaceSha256",value.namespace.get("namespaceSha256"));
                JsonObject response=exchange(request);
                GatewayKeyProtocol.keys(response,"schema","admissionId","state","source","namespaceSha256","nativeOperationId","nativeAction","newlyReserved");
                if(!response.get("schema").isJsonPrimitive() || !response.getAsJsonPrimitive("schema").isNumber() || !"1".equals(response.get("schema").getAsString())
                        || !value.admission.equals(text(response,"admissionId")) || !"gwt".equals(text(response,"source"))
                        || !value.id.equals(text(response,"nativeOperationId")) || !text(value.metadata,"action").equals(text(response,"nativeAction"))
                        || !value.namespace.get("namespaceSha256").equals(response.get("namespaceSha256"))
                        || !response.get("newlyReserved").isJsonPrimitive() || !response.getAsJsonPrimitive("newlyReserved").isBoolean()
                        || response.get("newlyReserved").getAsBoolean()) { throw new IOException("ADMISSION_PENDING"); }
                String phase=text(response,"state");
                if(!Set.of("RESERVED","INTAKE","TERMINAL","NOT_ADMITTED").contains(phase) || close && !"NOT_ADMITTED".equals(phase)) { throw new IOException("ADMISSION_PENDING"); }
                result.state="INTAKE".equals(phase)?"UNKNOWN":phase;
                result.closeAllowed="RESERVED".equals(phase) || "NOT_ADMITTED".equals(phase);return result;
            });
        } catch(Exception failure) { if(close) { throw failure; }return result; }
    }
    List<String> operationIds() throws IOException {
        if (!Files.exists(this.root, LinkOption.NOFOLLOW_LINKS)) { return List.of(); }
        directory(this.root);
        try (Stream<Path> files = Files.list(this.root)) {
            return files.map(path -> path.getFileName().toString()).sorted()
                    .collect(java.util.stream.Collectors.toList());
        }
    }

    boolean archived(String id) throws Exception {
        return this.history.archived(GatewayKeyPrivateArchive.Kind.ADMISSION, id);
    }

    GwtGatewayKeyAdmission view(String id, String operator) throws Exception {
        Attempt value = attempt(id);
        return operator == null || operator.equals(text(value.metadata, "operator")) ? inspect(value, false) : null;
    }

    public List<GwtGatewayKeyAdmission> list(String operator) throws Exception {
        List<String> ids = operationIds();
        int active = 0;
        for (String id : ids) {
            if (!archived(id) && ++active > MAX_ACTIVE) { throw new IOException("CAPACITY"); }
        }
        List<GwtGatewayKeyAdmission> result = new ArrayList<>();
        for (String id : ids) {
            GwtGatewayKeyAdmission row = view(id, operator);
            if (row != null) { result.add(row); }
        }
        return result;
    }
    JsonObject close(GatewayKeyWorkflowAdmission.Kind kind,String id,String operator) throws Exception {
        Attempt value=attempt(id);
        if(value.kind!=kind || !operator.equals(text(value.metadata,"operator"))) { throw new IOException("FORBIDDEN"); }
        if(!inspect(value,false).closeAllowed) { throw new IOException("ADMISSION_PENDING"); }
        if(!"NOT_ADMITTED".equals(inspect(value,true).state)) { throw new IOException("ADMISSION_PENDING"); }
        return value.metadata.deepCopy();
    }

    void refuseFresh(GatewayKeyWorkflowAdmission.Kind kind, String id, JsonObject request, String operator)
            throws Exception {
        try {
            // Reserve this ID without entering the key journal or issuing a sender-command.
            submit(kind, id, request, operator, () -> null);
        } catch (NotAdmitted alreadyRefused) {
            return;
        }
        close(kind, id, operator);
    }

    JsonObject metadata(GatewayKeyWorkflowAdmission.Kind kind,String id,String operator) throws Exception {
        Attempt value=attempt(id);
        if(value.kind!=kind || operator!=null && !operator.equals(text(value.metadata,"operator")))throw new IOException("FORBIDDEN");
        return value.metadata.deepCopy();
    }
    List<GwtGatewayKeyAdmission> retained(String operator) throws Exception {
        List<GwtGatewayKeyAdmission> rows=new ArrayList<>();
        try{directory(this.root);}catch(java.nio.file.NoSuchFileException absent){return rows;}
        List<Path> paths;try(Stream<Path> files=Files.list(this.root)){paths=files.sorted().collect(java.util.stream.Collectors.toList());}
        if(active(paths)>MAX_ACTIVE)throw new IOException("CAPACITY");
        for(Path slot:paths){
            Attempt value=attempt(slot.getFileName().toString());
            if(operator!=null && !operator.equals(text(value.metadata,"operator")))continue;
            try{Files.readAttributes(slot.resolve("closed.json"),PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);}
            catch(java.nio.file.NoSuchFileException absent){continue;}
            GwtGatewayKeyAdmission row=new GwtGatewayKeyAdmission();row.kind=value.kind.name();row.operationId=value.id;rows.add(row);
        }
        return rows;
    }
    JsonObject closed(GatewayKeyWorkflowAdmission.Kind kind,String id,String operator) throws Exception {
        Path path=this.root.resolve(id).resolve("closed.json");GatewayKeyProtocol.id(id);
        try { Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS); }
        catch(java.nio.file.NoSuchFileException absent){return null;}
        Attempt value=attempt(id);JsonObject metadata=metadata(kind,id,operator);
        JsonObject receipt=GatewayKeyGenerationProtocol.strict(read(path,12288));
        GatewayKeyProtocol.keys(receipt,"schema","purpose","admissionId","kind","nativeOperationId","namespaceSha256","files");
        if(!receipt.get("schema").isJsonPrimitive() || !receipt.getAsJsonPrimitive("schema").isNumber() || !"1".equals(receipt.get("schema").getAsString())
                || !"yofc.kura.gwt-unconsumed-intent.v1".equals(text(receipt,"purpose")) || !id.equals(text(receipt,"nativeOperationId"))
                || !kind.name().equals(text(receipt,"kind")) || !value.admission.equals(text(receipt,"admissionId"))
                || value.namespace==null || !value.namespace.get("namespaceSha256").equals(receipt.get("namespaceSha256"))
                || !"NOT_ADMITTED".equals(inspect(value,false).state))throw new IOException("UNRESOLVED_OPERATION");
        if(!GatewayKeyRetainedIntent.snapshot(this.data,kind,id,metadata).equals(GatewayKeyGenerationProtocol.object(receipt,"files")))throw new IOException("UNSAFE_JOURNAL");
        return metadata;
    }
    void retainClosed(GatewayKeyWorkflowAdmission.Kind kind,String id,String operator,JsonObject files) throws Exception {
        Attempt value=attempt(id);metadata(kind,id,operator);
        if(value.namespace==null || !"NOT_ADMITTED".equals(inspect(value,false).state)
                || !files.equals(GatewayKeyRetainedIntent.snapshot(this.data,kind,id,value.metadata)))throw new IOException("UNRESOLVED_OPERATION");
        JsonObject receipt=new JsonObject();receipt.addProperty("schema",1);receipt.addProperty("purpose","yofc.kura.gwt-unconsumed-intent.v1");
        receipt.addProperty("admissionId",value.admission);receipt.addProperty("kind",kind.name());receipt.addProperty("nativeOperationId",id);
        receipt.add("namespaceSha256",value.namespace.get("namespaceSha256"));receipt.add("files",files.deepCopy());Path path=this.root.resolve(id).resolve("closed.json");
        try { Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS); }
        catch(java.nio.file.NoSuchFileException absent){write(path,receipt.toString().getBytes(StandardCharsets.UTF_8));sync(path.getParent());}
        if(closed(kind,id,operator)==null)throw new IOException("UNRESOLVED_OPERATION");
    }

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
        try (Stream<Path> files=Files.list(this.root)) { if(active(files.collect(java.util.stream.Collectors.toList()))>=MAX_ACTIVE) { throw new IOException("CAPACITY"); } }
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
    private int active(List<Path> rows)throws Exception{int count=0;for(Path row:rows)if(!this.history.archived(GatewayKeyPrivateArchive.Kind.ADMISSION,row.getFileName().toString()))count++;return count;}
}
