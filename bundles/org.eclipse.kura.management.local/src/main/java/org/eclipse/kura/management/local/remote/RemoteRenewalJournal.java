/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.RemoteManagementService.Failure;
import org.eclipse.kura.management.RemoteManagementService.Reason;

/** Local public operation history. Never resumes or repeats an accepted writer. */
public final class RemoteRenewalJournal {
    @FunctionalInterface public interface Writer { Map<String,String> run() throws Exception; }
    @FunctionalInterface public interface Preparation { Prepared run() throws Exception; }
    @FunctionalInterface public interface OriginalReader { Map<String,String> read(String operationId) throws Exception; }
    @FunctionalInterface interface Boundary { void at(String name) throws IOException; }
    public static final class Prepared {
        final Map<String,String> fields;final Writer writer;
        public Prepared(Map<String,String> fields,Writer writer) { this.fields=RenewalProtocol.prepared(fields);this.writer=Objects.requireNonNull(writer); }
    }
    private static final Map<Path,Object> LOCKS=new ConcurrentHashMap<>();
    private static final int LIMIT=64;
    private static final Set<String> FILES=Set.of("request.json","request-complete","prepared.json","submitted","result.json","result-complete");
    private static final Set<String> REASONS=Set.of("INVALID_ARGUMENT","FORBIDDEN","CONFLICT","UNSUPPORTED","UNAVAILABLE","RECOVERY_REQUIRED");
    private final Path root;private final Boundary boundary;
    public RemoteRenewalJournal(Path root) { this(root,ignored->{}); }
    RemoteRenewalJournal(Path root,Boundary boundary) { this.root=root.toAbsolutePath().normalize();this.boundary=boundary; }

    public Map<String,String> submit(String operation,String submissionSha256,String operator,Preparation preparation,OriginalReader reader) throws Exception {
        RenewalProtocol.id(operation);RenewalProtocol.hash(submissionSha256);RenewalProtocol.text(operator,128);
        return locked(true,()->{
            Path slot=this.root.resolve(operation);
            if(Files.exists(slot,LinkOption.NOFOLLOW_LINKS)) { throw new IOException("DUPLICATE_OPERATION"); }
            List<Path> previous=slots();if(previous.size()>=LIMIT) { throw new IOException("RESOURCE_EXHAUSTED"); }
            Files.createDirectory(slot,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));sync(this.root);
            directory(slot);this.boundary.at("operation-created");
            JsonObject request=new JsonObject();request.addProperty("schema","yofc.kura.identity-renewal.request.v1");request.addProperty("operationId",operation);
            request.addProperty("submissionSha256",submissionSha256);request.addProperty("operator",operator);request.addProperty("createdAtUnixMs",System.currentTimeMillis());
            byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);String hash=CertificateMaterial.hash(bytes);
            write(slot.resolve("request.json"),bytes);this.boundary.at("request");
            write(slot.resolve("request-complete"),(hash+"\n").getBytes(StandardCharsets.US_ASCII));this.boundary.at("request-complete");
            for(Path old:previous) {
                String id=old.getFileName().toString();
                if("UNKNOWN".equals(originalLocked(id,reader).get("state"))) {
                    return finish(slot,hash,rejected(operation,operator,"SERVER_PREFLIGHT","RECOVERY_REQUIRED",id));
                }
            }
            Prepared prepared;
            try {
                prepared=preparation.run();
                if(!operator.equals(prepared.fields.get("operator"))) { throw new IllegalArgumentException(); }
            } catch(Exception failure) {
                return finish(slot,hash,rejected(operation,operator,"SERVER_PREFLIGHT",preflightReason(failure),null));
            }
            JsonObject document=new JsonObject();document.addProperty("schema","yofc.kura.identity-renewal.prepared.v1");document.addProperty("requestSha256",hash);
            document.add("fields",object(prepared.fields));byte[] preparedBytes=document.toString().getBytes(StandardCharsets.UTF_8);
            write(slot.resolve("prepared.json"),preparedBytes);this.boundary.at("prepared");
            write(slot.resolve("submitted"),(hash+"\n"+CertificateMaterial.hash(preparedBytes)+"\n").getBytes(StandardCharsets.US_ASCII));
            this.boundary.at("submitted");
            Map<String,String> result;
            try { result=RenewalProtocol.agent(prepared.writer.run(),operation,prepared.fields); }
            catch(Failure failure) {
                if(Set.of(Reason.INVALID_ARGUMENT,Reason.FORBIDDEN,Reason.CONFLICT,Reason.UNSUPPORTED).contains(failure.getReason())) {
                    return finish(slot,hash,rejected(operation,operator,"AGENT_REJECTION",failure.getReason().name(),null));
                }
                return unknown(operation);
            } catch(Exception failure) { return unknown(operation); }
            this.boundary.at("writer-returned");
            return "UNKNOWN".equals(result.get("state")) ? result : finish(slot,hash,result);
        });
    }

    /** Original evidence only. This method never changes the journal or calls a writer. */
    public Map<String,String> original(String operation,OriginalReader reader) throws Exception {
        RenewalProtocol.id(operation);
        if(!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { return unknown(operation); }
        return locked(false,()->originalLocked(operation,reader));
    }
    /** Local inventory only; unresolved rows require an explicit original-ID read. */
    public List<Map<String,String>> list() throws Exception {
        if(!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { return List.of(); }
        return locked(false,()->{
            List<Map<String,String>> result=new ArrayList<>();
            for(Path slot:slots()) {
                String id=slot.getFileName().toString();Map<String,String> view=new HashMap<>(originalLocked(id,null));
                try { JsonObject request=request(slot,id);view.put("operator",RenewalProtocol.string(request,"operator"));view.put("createdAtUnixMs",request.get("createdAtUnixMs").getAsString()); }
                catch(Exception failure) { /* No current-state reconstruction of damaged original history. */ }
                result.add(Map.copyOf(view));
            }
            return result;
        });
    }

    private Map<String,String> originalLocked(String id,OriginalReader reader) {
        try {
            Path slot=this.root.resolve(id);JsonObject request=request(slot,id);String hash=CertificateMaterial.hash(read(slot.resolve("request.json"),16384));
            if(Files.exists(slot.resolve("result.json"),LinkOption.NOFOLLOW_LINKS) || Files.exists(slot.resolve("result-complete"),LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes=read(slot.resolve("result.json"),16384);
                if(!new String(read(slot.resolve("result-complete"),65),StandardCharsets.US_ASCII).equals(CertificateMaterial.hash(bytes)+"\n")) { throw new IOException(); }
                JsonObject result=RenewalProtocol.strict(new String(bytes,StandardCharsets.UTF_8),16384);
                if(!result.keySet().equals(Set.of("schema","requestSha256","result")) || !"yofc.kura.identity-renewal.result.v1".equals(RenewalProtocol.string(result,"schema"))
                        || !hash.equals(RenewalProtocol.string(result,"requestSha256"))) { throw new IOException(); }
                Map<String,String> value=RenewalProtocol.strings(result.getAsJsonObject("result"));String source=value.get("resultSource");
                if("AGENT_ORIGINAL".equals(source)) { return RenewalProtocol.agent(value,id,prepared(slot,hash)); }
                String operator=RenewalProtocol.string(request,"operator");
                if(!Set.of("SERVER_PREFLIGHT","AGENT_REJECTION").contains(source) || !id.equals(value.get("operationId")) || !"REJECTED".equals(value.get("state"))
                        || !operator.equals(value.get("operator")) || !REASONS.contains(value.get("rejectionCode"))) { throw new IOException(); }
                Set<String> keys=new HashSet<>(Set.of("operationId","state","resultSource","rejectionCode","operator"));
                if(value.containsKey("blockingOperationId")) { RenewalProtocol.id(value.get("blockingOperationId"));keys.add("blockingOperationId"); }
                if(!keys.equals(value.keySet())) { throw new IOException(); }
                if("AGENT_REJECTION".equals(source)) {
                    if(!Set.of("INVALID_ARGUMENT","FORBIDDEN","CONFLICT","UNSUPPORTED").contains(value.get("rejectionCode"))) { throw new IOException(); }
                    prepared(slot,hash);
                }
                return Map.copyOf(value);
            }
            if(!Files.exists(slot.resolve("submitted"),LinkOption.NOFOLLOW_LINKS) || reader==null) { return unknown(id); }
            Map<String,String> expected=prepared(slot,hash);
            return RenewalProtocol.agent(reader.read(id),id,expected);
        } catch(Exception failure) { return unknown(id); }
    }

    private JsonObject request(Path slot,String id) throws Exception {
        RenewalProtocol.id(id);directory(slot);
        try(Stream<Path> entries=Files.list(slot)) {
            if(entries.anyMatch(path->!FILES.contains(path.getFileName().toString()))) { throw new IOException(); }
        }
        byte[] bytes=read(slot.resolve("request.json"),16384);String hash=CertificateMaterial.hash(bytes);
        if(!new String(read(slot.resolve("request-complete"),65),StandardCharsets.US_ASCII).equals(hash+"\n")) { throw new IOException(); }
        JsonObject request=RenewalProtocol.strict(new String(bytes,StandardCharsets.UTF_8),16384);
        if(!request.keySet().equals(Set.of("schema","operationId","submissionSha256","operator","createdAtUnixMs"))
                || !"yofc.kura.identity-renewal.request.v1".equals(RenewalProtocol.string(request,"schema")) || !id.equals(RenewalProtocol.string(request,"operationId"))) { throw new IOException(); }
        RenewalProtocol.hash(RenewalProtocol.string(request,"submissionSha256"));RenewalProtocol.text(RenewalProtocol.string(request,"operator"),128);
        if(!request.getAsJsonPrimitive("createdAtUnixMs").isNumber()) { throw new IOException(); }
        RenewalProtocol.integer(request.get("createdAtUnixMs").getAsString(),1,Long.MAX_VALUE);return request;
    }
    private Map<String,String> prepared(Path slot,String requestHash) throws Exception {
        byte[] bytes=read(slot.resolve("prepared.json"),16384);
        String marker=requestHash+"\n"+CertificateMaterial.hash(bytes)+"\n";
        if(!marker.equals(new String(read(slot.resolve("submitted"),130),StandardCharsets.US_ASCII))) { throw new IOException(); }
        JsonObject value=RenewalProtocol.strict(new String(bytes,StandardCharsets.UTF_8),16384);
        if(!value.keySet().equals(Set.of("schema","requestSha256","fields")) || !"yofc.kura.identity-renewal.prepared.v1".equals(RenewalProtocol.string(value,"schema"))
                || !requestHash.equals(RenewalProtocol.string(value,"requestSha256"))) { throw new IOException(); }
        Map<String,String> fields=RenewalProtocol.prepared(RenewalProtocol.strings(value.getAsJsonObject("fields")));
        JsonObject request=request(slot,slot.getFileName().toString());
        if(!RenewalProtocol.string(request,"operator").equals(fields.get("operator"))) { throw new IOException(); }return fields;
    }
    private Map<String,String> finish(Path slot,String hash,Map<String,String> value) throws Exception {
        JsonObject result=new JsonObject();result.addProperty("schema","yofc.kura.identity-renewal.result.v1");result.addProperty("requestSha256",hash);result.add("result",object(value));
        byte[] bytes=result.toString().getBytes(StandardCharsets.UTF_8);write(slot.resolve("result.json"),bytes);this.boundary.at("result");
        write(slot.resolve("result-complete"),(CertificateMaterial.hash(bytes)+"\n").getBytes(StandardCharsets.US_ASCII));this.boundary.at("result-complete");return value;
    }
    private static Map<String,String> rejected(String id,String operator,String source,String reason,String blocking) {
        Map<String,String> result=new HashMap<>();result.put("operationId",id);result.put("state","REJECTED");result.put("resultSource",source);result.put("rejectionCode",reason);result.put("operator",operator);
        if(blocking!=null) { result.put("blockingOperationId",blocking); }return Map.copyOf(result);
    }
    private static String preflightReason(Exception failure) {
        if(failure instanceof Failure) {
            Reason reason=((Failure)failure).getReason();return Set.of(Reason.INVALID_ARGUMENT,Reason.FORBIDDEN,Reason.CONFLICT,Reason.UNSUPPORTED).contains(reason)?reason.name():"UNAVAILABLE";
        }
        return failure instanceof IllegalArgumentException ? "INVALID_ARGUMENT" : failure instanceof IOException ? "CONFLICT" : "UNAVAILABLE";
    }
    private static Map<String,String> unknown(String id) { return Map.of("operationId",id,"state","UNKNOWN","resultSource","UNRESOLVED"); }
    private static JsonObject object(Map<String,String> values) { JsonObject value=new JsonObject();values.forEach(value::addProperty);return value; }
    private List<Path> slots() throws Exception {
        List<Path> result;
        try(Stream<Path> entries=Files.list(this.root)) {
            result=entries.filter(path->!path.getFileName().toString().equals(".renewal.lock")).sorted().collect(java.util.stream.Collectors.toList());
        }
        if(result.size()>LIMIT) { throw new IOException("RESOURCE_EXHAUSTED"); }
        for(Path path:result) { RenewalProtocol.id(path.getFileName().toString());directory(path); }return result;
    }
    private <T> T locked(boolean create,Callable<T> action) throws Exception {
        synchronized(LOCKS.computeIfAbsent(this.root,ignored->new Object())) {
            if(!create && !Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { throw new IOException("UNAVAILABLE"); }
            directory(this.root);Path lock=this.root.resolve(".renewal.lock");
            try(FileChannel channel=FileChannel.open(lock,Set.of(StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));FileLock guard=channel.tryLock()) {
                if(guard==null) { throw new IOException("CONFLICT"); }read(lock,0);return action.call();
            }
        }
    }
    private void directory(Path path) throws IOException {
        if(Files.isSymbolicLink(path) || Files.isSymbolicLink(path.getParent())) { throw new IOException("FORBIDDEN"); }
        if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS)) {
            if(!path.equals(this.root)) { throw new IOException("MISSING_HISTORY"); }
            Files.createDirectory(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));sync(path.getParent());
        }
        PosixFileAttributes info=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!info.isDirectory() || !info.permissions().equals(PosixFilePermissions.fromString("rwx------")) || !info.owner().equals(Files.getOwner(this.root.getParent()))) { throw new IOException("FORBIDDEN"); }
    }
    private byte[] read(Path path,int limit) throws IOException {
        PosixFileAttributes info=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!info.isRegularFile() || !info.permissions().equals(PosixFilePermissions.fromString("rw-------")) || !info.owner().equals(Files.getOwner(this.root))
                || info.size()>limit || ((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1) { throw new IOException("FORBIDDEN"); }
        try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer bytes=ByteBuffer.allocate((int)info.size());while(bytes.hasRemaining()) { if(file.read(bytes)<0) { throw new IOException(); } }
            if(file.read(ByteBuffer.allocate(1))!=-1) { throw new IOException(); }return bytes.array();
        }
    }
    private static void write(Path path,byte[] bytes) throws IOException {
        try(FileChannel file=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining()) { file.write(buffer); }file.force(true);
        }
        sync(path.getParent());
    }
    private static void sync(Path path) throws IOException { try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ)) { file.force(true); } }
}
