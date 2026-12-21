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
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Caller holds the common workflow lock. Originals and their UUIDs always remain. */
final class GatewayKeyNoDispatchArchive {
    @FunctionalInterface interface Endpoint { byte[] exchange(byte[] request) throws Exception; }
    private final Path data;
    private final Endpoint endpoint;
    private final GatewayKeySenderNamespace namespace;

    GatewayKeyNoDispatchArchive(Path data) { this(data,new GatewayKeyRootTransport()::exchange); }
    GatewayKeyNoDispatchArchive(Path data,Endpoint endpoint) {
        this.data=data;this.endpoint=endpoint;this.namespace=new GatewayKeySenderNamespace(data,endpoint::exchange);
    }

    JsonObject archive(String id,byte[] original) throws Exception {
        JsonObject previous=intent(id,original);
        if(previous!=null)return query(previous);  // Any uncertain old attempt remains query-only.
        JsonObject selector=GatewayKeyProtocol.request("sender-private-fence");
        return this.namespace.call(selector,()->{
            JsonObject receipt=GatewayKeyGenerationProtocol.strict(original),binding=GatewayKeySenderNamespace.currentBinding();
            JsonObject request=GatewayKeyProtocol.request("sender-private-fence");
            request.addProperty("admissionId",UUID.randomUUID().toString());request.addProperty("source","gwt");
            request.add("namespaceSha256",binding.get("namespaceSha256"));
            for(String key:new String[]{"dataDirectory","dataDevice","dataInode","dataUid"})request.add(key,binding.get(key));
            request.add("kind",receipt.get("kind"));request.add("intent",receipt.get("request"));
            request.addProperty("receiptSha256",GatewayKeyJournal.hash(original));validate(id,original,request);
            JsonObject preview=request.deepCopy();preview.addProperty("action","sender-private-fence-plan");
            JsonObject plan=exchange(preview);
            GatewayKeyProtocol.keys(plan,"schema","state","admissionId","source","namespaceSha256","privateProof","directory","operationId","action","credentialsChanged","startRequested");
            schema(plan);
            if(!"PRIVATE_FENCE_PLAN".equals(text(plan,"state")) || !request.get("admissionId").equals(plan.get("admissionId"))
                    || !request.get("source").equals(plan.get("source")) || !request.get("namespaceSha256").equals(plan.get("namespaceSha256"))
                    || !("HANDOFF".equals(text(request,"kind"))?"handoffs":"operations").equals(text(plan,"directory")))throw new IOException("CONFLICT");
            verifyEffects(plan);verifyProof(request,plan.getAsJsonObject("privateProof"),text(plan,"operationId"),text(plan,"action"));
            Path path=path(id);
            byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
            try(FileChannel file=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())file.write(buffer);file.force(true);
            }
            // A torn local intent is retained. No Root call can precede its durable original UUID.
            try(FileChannel directory=FileChannel.open(path.getParent(),StandardOpenOption.READ)){directory.force(true);}
            JsonObject result=exchange(request);verify(request,result);return result;
        });
    }

    boolean archived(String id,byte[] original) throws Exception {
        JsonObject request=intent(id,original);return request!=null && "PRIVATE_FENCE_RECORDED".equals(text(query(request),"state"));
    }

    /** Local positive non-dispatch evidence may be reviewed before any namespace is bound. */
    JsonObject review(String id,byte[] original)throws Exception{
        JsonObject request=intent(id,original),view=new JsonObject();
        view.addProperty("privateAttempt",request!=null);view.addProperty("continueAllowed",false);view.addProperty("archived",false);
        view.addProperty("archiveAllowed",request==null);view.addProperty("state","LOCAL_RECEIPT");
        JsonObject fingerprint=new JsonObject();fingerprint.addProperty("receiptSha256",GatewayKeyJournal.hash(original));
        if(request!=null){
            view.add("archiveId",request.get("admissionId"));fingerprint.add("request",request);
            try{
                JsonObject observed=query(request);fingerprint.add("observed",observed);
                boolean done="PRIVATE_FENCE_RECORDED".equals(text(observed,"state"));
                view.addProperty("state",done?"ARCHIVE_RECORDED":"UNKNOWN");view.addProperty("archived",done);
            }catch(Exception unavailable){view.addProperty("state","UNAVAILABLE");view.addProperty("error","ARCHIVE_UNAVAILABLE");return view;}
        }
        view.addProperty("reviewSha256",GatewayKeyGenerationProtocol.sha(fingerprint));return view;
    }

    JsonObject intent(String id,byte[] original) throws Exception {
        Path path=path(id);if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return null;
        PosixFileAttributes attributes=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attributes.isRegularFile() || attributes.size()<1 || attributes.size()>16384
                || !attributes.owner().equals(Files.getOwner(this.data,LinkOption.NOFOLLOW_LINKS))
                || !attributes.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                || ((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1)throw new IOException("UNSAFE_JOURNAL");
        byte[] raw=new byte[(int)attributes.size()];
        try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            ByteBuffer buffer=ByteBuffer.wrap(raw);while(buffer.hasRemaining())if(file.read(buffer)<0)throw new IOException("UNSAFE_JOURNAL");
            if(file.read(ByteBuffer.allocate(1))!=-1)throw new IOException("UNSAFE_JOURNAL");
        }
        JsonObject request=GatewayKeyGenerationProtocol.strict(raw);validate(id,original,request);return request;
    }

    private void validate(String id,byte[] original,JsonObject request) throws Exception {
        GatewayKeyProtocol.keys(request,"schema","action","admissionId","source","namespaceSha256","dataDirectory","dataDevice","dataInode","dataUid","kind","intent","receiptSha256");
        schema(request);GatewayKeyProtocol.id(text(request,"admissionId"));GatewayKeyProtocol.hash(text(request,"namespaceSha256"));
        JsonObject receipt=GatewayKeyGenerationProtocol.strict(original);
        if(id.equals(text(request,"admissionId")) || !"sender-private-fence".equals(text(request,"action")) || !"gwt".equals(text(request,"source"))
                || !receipt.get("kind").equals(request.get("kind")) || !receipt.get("request").equals(request.get("intent"))
                || !GatewayKeyJournal.hash(original).equals(text(request,"receiptSha256"))
                || !this.data.toRealPath().equals(this.data) || !this.data.toString().equals(text(request,"dataDirectory")))throw new IOException("CONFLICT");
        for(String key:new String[]{"dataDevice","dataInode"}) {
            if(!receipt.get(key).equals(request.get(key)))throw new IOException("CONFLICT");
        }
        if(!Files.getAttribute(this.data,"unix:dev",LinkOption.NOFOLLOW_LINKS).toString().equals(text(request,"dataDevice"))
                || !Files.getAttribute(this.data,"unix:ino",LinkOption.NOFOLLOW_LINKS).toString().equals(text(request,"dataInode"))
                || !request.get("dataUid").isJsonPrimitive() || !request.getAsJsonPrimitive("dataUid").isNumber()
                || !Files.getAttribute(this.data,"unix:uid",LinkOption.NOFOLLOW_LINKS).toString().equals(request.get("dataUid").getAsString()))throw new IOException("CONFLICT");
        var kind=GatewayKeyWorkflowAdmission.Kind.valueOf(text(receipt,"kind"));JsonObject metadata=receipt.getAsJsonObject("request");
        GatewayKeyNoDispatchJournal.validate(kind,metadata);
        if(!id.equals(text(metadata,kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF?"handoffId":"operationId")))throw new IOException("CONFLICT");
    }

    private JsonObject query(JsonObject request) throws Exception {
        JsonObject read=GatewayKeyProtocol.request("sender-private-fence-read");
        for(String key:new String[]{"source","namespaceSha256","admissionId"})read.add(key,request.get(key));
        return this.namespace.call(read,()->{
            if(!GatewayKeySenderNamespace.currentBinding().get("namespaceSha256").equals(request.get("namespaceSha256")))throw new IOException("CONFLICT");
            JsonObject result=exchange(read);
            if("NOT_RECORDED".equals(text(result,"state"))){
                GatewayKeyProtocol.keys(result,"schema","state","admissionId","scope");schema(result);
                if(!request.get("admissionId").equals(result.get("admissionId")) || !"PRIVATE_FENCE_ONLY".equals(text(result,"scope")))throw new IOException("CONFLICT");
            } else verify(request,result);
            return result;
        });
    }

    private static void verify(JsonObject request,JsonObject result) throws Exception {
        GatewayKeyProtocol.keys(result,"schema","state","admissionId","source","namespaceSha256","nativeOperationId","nativeAction",
            "privateProof","receiptSha256","credentialsChanged","startRequested");schema(result);
        if(!"PRIVATE_FENCE_RECORDED".equals(text(result,"state")))throw new IOException("UNKNOWN");
        for(String key:new String[]{"admissionId","source","namespaceSha256"})if(!request.get(key).equals(result.get(key)))throw new IOException("CONFLICT");
        verifyEffects(result);
        GatewayKeyProtocol.hash(text(result,"receiptSha256"));JsonObject proof=GatewayKeyGenerationProtocol.object(result,"privateProof");
        verifyProof(request,proof,text(result,"nativeOperationId"),text(result,"nativeAction"));
    }
    private static void verifyEffects(JsonObject result) throws IOException {
        for(String key:new String[]{"credentialsChanged","startRequested"}){
            if(!result.get(key).isJsonPrimitive() || !result.getAsJsonPrimitive(key).isBoolean() || result.get(key).getAsBoolean())throw new IOException("CONFLICT");
        }
    }
    private static void verifyProof(JsonObject request,JsonObject proof,String operationId,String action) throws Exception {
        GatewayKeyProtocol.keys(proof,"dataDirectory","dataDevice","dataInode","dataUid","kind","metadataSha256","receiptSha256","blockedIds");
        for(String key:new String[]{"dataDirectory","dataDevice","dataInode","dataUid","kind","receiptSha256"})if(!request.get(key).equals(proof.get(key)))throw new IOException("CONFLICT");
        // The Root receipt hashes the entire original private byte stream, including Unicode metadata.
        GatewayKeyProtocol.hash(text(proof,"metadataSha256"));JsonObject intent=request.getAsJsonObject("intent");
        boolean handoff="HANDOFF".equals(text(request,"kind"));String id=text(intent,handoff?"handoffId":"operationId");
        if(!id.equals(operationId) || !text(intent,"action").equals(action))throw new IOException("CONFLICT");
        TreeSet<String> ids=new TreeSet<>();ids.add(id);if(handoff){ids.add(text(intent,"publicationId"));ids.add(text(intent,"startOperationId"));}
        JsonArray expected=new JsonArray();for(String identity:ids)expected.add(identity);
        if(!expected.equals(proof.get("blockedIds")))throw new IOException("CONFLICT");
    }

    private JsonObject exchange(JsonObject request) throws Exception {
        byte[] bytes=GatewayKeySenderNamespace.encode(request),response=null;
        try{
            response=this.endpoint.exchange(bytes);JsonObject result=GatewayKeyGenerationProtocol.strict(response);
            if(result.has("error"))throw new IOException("UNKNOWN");return result;
        }finally{Arrays.fill(bytes,(byte)0);if(response!=null)Arrays.fill(response,(byte)0);}
    }
    private Path path(String id){GatewayKeyProtocol.id(id);return this.data.resolve("gateway-key-not-dispatched").resolve(id).resolve("archive.json");}
    private static String text(JsonObject value,String key){return GatewayKeyProtocol.string(value,key);}
    private static void schema(JsonObject value){
        if(!value.get("schema").isJsonPrimitive() || !value.getAsJsonPrimitive("schema").isNumber() || !"1".equals(value.get("schema").getAsString()))throw new IllegalArgumentException();
    }
}
