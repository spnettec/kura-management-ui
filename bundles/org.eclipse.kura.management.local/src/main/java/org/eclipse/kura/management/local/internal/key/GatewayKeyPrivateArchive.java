/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Logical owner-private archives. The caller holds the common or owning journal lock. */
final class GatewayKeyPrivateArchive {
    enum Kind { LEGACY, GENERATION, HANDOFF, ADMISSION, NOT_DISPATCHED }
    @FunctionalInterface interface Endpoint { byte[] exchange(byte[] request) throws Exception; }
    private static final String PURPOSE="yofc.kura.gwt-private-archive.v1";
    private final Path data,root;
    private final Endpoint endpoint;
    private final GatewayKeySenderNamespace namespace;
    GatewayKeyPrivateArchive(Path data){this(data,new GatewayKeyRootTransport()::exchange);}
    GatewayKeyPrivateArchive(Path data,Endpoint endpoint){
        this.data=data;this.root=data.resolve("gateway-key-archives");this.endpoint=endpoint;
        this.namespace=new GatewayKeySenderNamespace(data,endpoint::exchange);
    }
    private static final class Snapshot {
        final JsonObject files=new JsonObject();JsonObject metadata,attempt,closed;String admission;
    }
    private boolean exists(Path path) throws IOException {
        try{Files.readAttributes(path,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);return true;}
        catch(NoSuchFileException absent){return false;}
    }
    private byte[] read(Path path,int limit)throws Exception{return GatewayKeyRetainedIntent.read(this.data,path,limit);}
    private JsonObject json(Path path,int limit)throws Exception{return GatewayKeyGenerationProtocol.archiveMetadata(read(path,limit));}
    private void fingerprint(Snapshot snapshot,Path path)throws Exception{
        snapshot.files.addProperty(this.data.relativize(path).toString(),GatewayKeyJournal.hash(read(path,65536)));
    }
    private Path owning(Kind kind,String id){
        return kind==Kind.LEGACY?this.data.resolve("gateway-key-operations").resolve(id):this.data.resolve(
            kind==Kind.GENERATION?"gateway-key-generations":"gateway-key-handoffs").resolve(id+".json");
    }
    private Snapshot snapshot(Kind kind,String id)throws Exception{
        GatewayKeyProtocol.id(id);Snapshot result=new Snapshot();Path slot;
        if(kind==Kind.LEGACY || kind==Kind.GENERATION || kind==Kind.HANDOFF){
            slot=owning(kind,id);GatewayKeyRetainedIntent.directory(this.data,slot.getParent());
            if(kind==Kind.LEGACY){
                result.metadata=new GatewayKeyJournal(slot.getParent()).archiveMetadata(id);GatewayKeyRetainedIntent.directory(this.data,slot);
                try(var files=Files.list(slot)){for(Path file:files.collect(Collectors.toList()))fingerprint(result,file);}
            }else{
                result.metadata=json(slot,kind==Kind.HANDOFF?8192:4096);
                GatewayKeyNoDispatchJournal.validate(GatewayKeyWorkflowAdmission.Kind.valueOf(kind.name()),result.metadata);fingerprint(result,slot);
                if(!id.equals(text(result.metadata,kind==Kind.HANDOFF?"handoffId":"operationId")))throw new IOException("CONFLICT");
            }
            for(Kind other:new Kind[]{Kind.LEGACY,Kind.GENERATION,Kind.HANDOFF})if(other!=kind && exists(owning(other,id)))throw new IOException("CONFLICT");
            if(exists(this.data.resolve("gateway-key-not-dispatched").resolve(id)))throw new IOException("CONFLICT");
            return result;
        }
        slot=this.data.resolve(kind==Kind.ADMISSION?"gateway-key-admissions":"gateway-key-not-dispatched").resolve(id);
        GatewayKeyRetainedIntent.directory(this.data,slot.getParent());GatewayKeyRetainedIntent.directory(this.data,slot);
        Set<String> names;try(var files=Files.list(slot)){names=files.map(p->p.getFileName().toString()).collect(Collectors.toSet());}
        if(kind==Kind.NOT_DISPATCHED){
            if(!names.equals(Set.of("receipt.json","complete")))throw new IOException("CONFLICT");
            new GatewayKeyNoDispatchJournal(this.data).read(id);JsonObject receipt=json(slot.resolve("receipt.json"),12288);
            result.metadata=receipt.getAsJsonObject("request");
            for(Kind other:new Kind[]{Kind.LEGACY,Kind.GENERATION,Kind.HANDOFF})if(exists(owning(other,id)))throw new IOException("CONFLICT");
        }else{
            if(!names.equals(Set.of("intent.json","complete")) && !names.equals(Set.of("intent.json","complete","namespace.json"))
                    && !names.equals(Set.of("intent.json","complete","namespace.json","closed.json")))throw new IOException("UNSAFE_JOURNAL");
            byte[] raw=read(slot.resolve("intent.json"),12288);
            if(!new String(read(slot.resolve("complete"),65),StandardCharsets.US_ASCII).equals(GatewayKeyJournal.hash(raw)+"\n"))throw new IOException("UNSAFE_JOURNAL");
            result.attempt=GatewayKeyGenerationProtocol.strict(raw);GatewayKeyProtocol.keys(result.attempt,"schema","purpose","admissionId","kind","nativeOperationId","request");
            schema(result.attempt);
            if(!"yofc.kura.sender-attempt.v1".equals(text(result.attempt,"purpose")) || !id.equals(text(result.attempt,"nativeOperationId")))throw new IOException("CONFLICT");
            result.admission=text(result.attempt,"admissionId");GatewayKeyProtocol.id(result.admission);
            result.metadata=result.attempt.getAsJsonObject("request");var type=GatewayKeyWorkflowAdmission.Kind.valueOf(text(result.attempt,"kind"));
            GatewayKeyNoDispatchJournal.validate(type,result.metadata);
            if(!id.equals(text(result.metadata,type==GatewayKeyWorkflowAdmission.Kind.HANDOFF?"handoffId":"operationId")))throw new IOException("CONFLICT");
            if(names.contains("namespace.json")){
                JsonObject binding=json(slot.resolve("namespace.json"),4096);GatewayKeyProtocol.keys(binding,"schema","namespaceSha256");schema(binding);GatewayKeyProtocol.hash(text(binding,"namespaceSha256"));
            }
            if(names.contains("closed.json"))result.closed=json(slot.resolve("closed.json"),12288);
        }
        for(String name:names)fingerprint(result,slot.resolve(name));return result;
    }
    private Snapshot admission(String id)throws Exception{return snapshot(Kind.ADMISSION,id);}
    private JsonObject reference(Kind kind,String id,Snapshot snapshot)throws Exception{
        String directory=kind==Kind.HANDOFF?"handoffs":"operations",identity=id;
        if(kind==Kind.ADMISSION || kind==Kind.NOT_DISPATCHED || exists(this.data.resolve("gateway-key-admissions").resolve(id).resolve("closed.json"))){
            Snapshot sender=kind==Kind.ADMISSION?snapshot:admission(id);
            if(!sender.metadata.equals(snapshot.metadata))throw new IOException("CONFLICT");directory="sender-admissions";identity=sender.admission;
        }
        JsonObject result=new JsonObject();result.addProperty("directory",directory);result.addProperty("operationId",identity);return result;
    }
    private void correlate(Kind kind,String id,Snapshot snapshot,JsonObject reference,JsonObject correlation)throws Exception{
        if("sender-admissions".equals(text(reference,"directory"))){
            GatewayKeyProtocol.keys(correlation,"kind","source","actorUid","target","outcome");
            Snapshot sender=kind==Kind.ADMISSION?snapshot:admission(id);JsonObject target=correlation.getAsJsonObject("target");
            GatewayKeyProtocol.keys(target,"directory","operationId","action","continuation");
            if(!"ADMISSION".equals(text(correlation,"kind")) || !"gwt".equals(text(correlation,"source"))
                    || !correlation.get("actorUid").equals(GatewayKeySenderNamespace.currentBinding().get("dataUid"))
                    || !id.equals(text(target,"operationId")) || !text(snapshot.metadata,"action").equals(text(target,"action"))
                    || !sender.admission.equals(text(reference,"operationId")) || !sender.metadata.equals(snapshot.metadata)
                    || !target.get("continuation").isJsonPrimitive() || !target.getAsJsonPrimitive("continuation").isBoolean() || target.get("continuation").getAsBoolean())throw new IOException("CONFLICT");
            String directory="HANDOFF".equals(text(sender.attempt,"kind"))?"handoffs":"operations";
            if(!directory.equals(text(target,"directory")) || !Set.of("COMPLETED","NOT_ADMITTED").contains(text(correlation,"outcome")))throw new IOException("CONFLICT");
            if(kind==Kind.ADMISSION && sender.closed==null && "NOT_ADMITTED".equals(text(correlation,"outcome"))
                    && exists(owning(Kind.valueOf(text(sender.attempt,"kind")),id)))throw new IOException("UNRESOLVED_OPERATION");
            JsonObject localNamespace=json(this.data.resolve("gateway-key-admissions").resolve(id).resolve("namespace.json"),4096);
            if(!GatewayKeySenderNamespace.currentBinding().get("namespaceSha256").equals(localNamespace.get("namespaceSha256")))throw new IOException("CONFLICT");
            if(kind!=Kind.ADMISSION && !"NOT_ADMITTED".equals(text(correlation,"outcome")))throw new IOException("CONFLICT");
            if(sender.closed!=null){
                JsonObject closed=sender.closed;GatewayKeyProtocol.keys(closed,"schema","purpose","admissionId","kind","nativeOperationId","namespaceSha256","files");schema(closed);
                if(!"NOT_ADMITTED".equals(text(correlation,"outcome")) || !"yofc.kura.gwt-unconsumed-intent.v1".equals(text(closed,"purpose"))
                        || !id.equals(text(closed,"nativeOperationId")) || !sender.admission.equals(text(closed,"admissionId"))
                        || !sender.attempt.get("kind").equals(closed.get("kind")) || !GatewayKeySenderNamespace.currentBinding().get("namespaceSha256").equals(closed.get("namespaceSha256"))
                        || !GatewayKeyRetainedIntent.snapshot(this.data,GatewayKeyWorkflowAdmission.Kind.valueOf(text(sender.attempt,"kind")),id,sender.metadata).equals(closed.get("files")))throw new IOException("CONFLICT");
            }else if(kind!=Kind.ADMISSION && kind!=Kind.NOT_DISPATCHED)throw new IOException("CONFLICT");
            return;
        }
        if(kind==Kind.HANDOFF){
            GatewayKeyProtocol.keys(correlation,"kind","request","outcome");
            if(!"HANDOFF".equals(text(correlation,"kind")) || !snapshot.metadata.equals(correlation.get("request"))
                    || !Set.of("COMPLETED","REVOKED").contains(text(correlation,"outcome")))throw new IOException("CONFLICT");return;
        }
        GatewayKeyProtocol.keys(correlation,"kind","action","binding","outcome","responseSha256");
        if(!"OPERATION".equals(text(correlation,"kind")) || !"COMPLETED".equals(text(correlation,"outcome"))
                || !text(snapshot.metadata,"action").equals(text(correlation,"action")))throw new IOException("CONFLICT");
        JsonObject binding=correlation.getAsJsonObject("binding");
        for(String key:binding.keySet())if(!snapshot.metadata.has(key)||!binding.get(key).equals(snapshot.metadata.get(key)))throw new IOException("CONFLICT");
        String action=text(snapshot.metadata,"action");
        GatewayKeyProtocol.keys(binding,"restore".equals(action)?new String[]{"expectedKeySha256"}:"generation-prepare".equals(action)?new String[]{"expectedSource"}:
            "generation-backup-verify".equals(action)?new String[]{"preparationId","expectedRingSha256","backupSha256"}:new String[]{});
        GatewayKeyProtocol.hash(text(correlation,"responseSha256"));
        if(kind==Kind.LEGACY && exists(owning(kind,id).resolve("result.json"))){
            JsonObject result=json(owning(kind,id).resolve("result.json"),65536).getAsJsonObject("result");
            if("SERVER_PREFLIGHT".equals(text(result,"resultSource")))throw new IOException("CONFLICT");
            if("SUCCEEDED".equals(text(result,"state")) && !GatewayKeyGenerationProtocol.sha(result.getAsJsonObject("original")).equals(text(correlation,"responseSha256")))throw new IOException("CONFLICT");
        }
    }
    private JsonObject lookup(JsonObject reference)throws Exception{
        JsonObject request=GatewayKeyProtocol.request("journal-archive-reference-read");request.add("namespaceSha256",GatewayKeySenderNamespace.currentBinding().get("namespaceSha256"));
        for(String key:reference.keySet())request.add(key,reference.get(key));JsonObject result=exchange(request);
        GatewayKeyProtocol.keys(result,"schema","state","namespaceSha256","entry","correlation","archive","continuationAllowed","credentialsChanged","startRequested");schema(result);
        if(!request.get("namespaceSha256").equals(result.get("namespaceSha256"))||!Set.of("ARCHIVABLE","ARCHIVE_RECORDED","UNKNOWN").contains(text(result,"state")))throw new IOException("CONFLICT");
        JsonObject entry=result.getAsJsonObject("entry");GatewayKeyProtocol.keys(entry,"directory","operationId","sha256");
        for(String key:reference.keySet())if(!reference.get(key).equals(entry.get(key)))throw new IOException("CONFLICT");GatewayKeyProtocol.hash(text(entry,"sha256"));
        for(String key:new String[]{"credentialsChanged","startRequested"})if(!result.get(key).isJsonPrimitive()||!result.getAsJsonPrimitive(key).isBoolean()||result.get(key).getAsBoolean())throw new IOException("CONFLICT");
        if(!result.get("continuationAllowed").isJsonPrimitive()||!result.getAsJsonPrimitive("continuationAllowed").isBoolean()
                || result.get("archive").isJsonNull() && result.get("continuationAllowed").getAsBoolean())throw new IOException("CONFLICT");return result;
    }
    JsonObject metadata(Kind kind,String id)throws Exception{return snapshot(kind,id).metadata.deepCopy();}
    /** Read-only view; a saved original metadata UUID remains visible when Root is unavailable. */
    JsonObject review(Kind kind,String id)throws Exception{
        Snapshot snapshot=snapshot(kind,id);JsonObject marker=exists(path(kind,id))?checkedMarker(kind,id,snapshot):null;
        JsonObject view=new JsonObject();view.addProperty("privateAttempt",marker!=null);
        if(marker!=null)view.add("archiveId",marker.getAsJsonObject("request").get("archiveId"));
        view.addProperty("archiveAllowed",false);view.addProperty("continueAllowed",false);view.addProperty("archived",false);
        try{
            JsonObject observed=preview(kind,id);String state=text(observed,"state");JsonObject proof=observed.get("archive").isJsonNull()?null:observed.getAsJsonObject("archive");
            if(marker==null&&proof!=null)view.add("archiveId",proof.get("archiveId"));
            boolean done="ARCHIVE_RECORDED".equals(state);
            view.addProperty("state",marker!=null&&proof==null?"UNKNOWN":state);
            view.addProperty("archiveAllowed",marker==null&&(!"UNKNOWN".equals(state)||observed.get("continuationAllowed").getAsBoolean()));
            view.addProperty("continueAllowed",marker!=null&&!done&&proof!=null&&marker.get("continuationAllowed").getAsBoolean()&&observed.get("continuationAllowed").getAsBoolean());
            view.addProperty("archived",marker!=null&&done);
            JsonObject fingerprint=new JsonObject();fingerprint.addProperty("kind",kind.name());fingerprint.addProperty("operationId",id);
            fingerprint.add("privateFiles",snapshot.files);fingerprint.add("observed",observed);fingerprint.addProperty("privateAttempt",marker!=null);
            fingerprint.add("localIntent",marker==null?com.google.gson.JsonNull.INSTANCE:marker);
            view.addProperty("reviewSha256",GatewayKeyGenerationProtocol.sha(fingerprint));
        }catch(Exception unavailable){
            view.addProperty("state","UNAVAILABLE");view.addProperty("error","ARCHIVE_UNAVAILABLE");view.remove("reviewSha256");
            view.addProperty("archiveAllowed",false);view.addProperty("continueAllowed",false);view.addProperty("archived",false);
        }
        return view;
    }
    JsonObject preview(Kind kind,String id)throws Exception{
        if(exists(path(kind,id)))return query(kind,id,false);
        Snapshot snapshot=snapshot(kind,id);JsonObject reference=reference(kind,id,snapshot);
        return this.namespace.call(GatewayKeyProtocol.request("journal-archive-reference-read"),()->{
            JsonObject result=lookup(reference);correlate(kind,id,snapshot,reference,result.getAsJsonObject("correlation"));return result;
        });
    }
    JsonObject archive(Kind kind,String id,boolean continueMetadata)throws Exception{
        Path path=path(kind,id);
        if(exists(path))return query(kind,id,continueMetadata);
        if(continueMetadata)throw new IOException("NOT_FOUND");
        Snapshot snapshot=snapshot(kind,id);JsonObject reference=reference(kind,id,snapshot);
        return this.namespace.call(GatewayKeyProtocol.request("journal-archive"),()->{
            JsonObject observed=lookup(reference);correlate(kind,id,snapshot,reference,observed.getAsJsonObject("correlation"));
            JsonObject request;boolean owned;
            if(!observed.get("archive").isJsonNull()){
                JsonObject old=observed.getAsJsonObject("archive");request=requestFromView(old);owned=observed.get("continuationAllowed").getAsBoolean();
            }else{
                JsonObject plan=GatewayKeyProtocol.request("journal-archive-plan");plan.add("namespaceSha256",observed.get("namespaceSha256"));JsonArray refs=new JsonArray();refs.add(reference);plan.add("entries",refs);
                JsonObject value=exchange(plan);GatewayKeyProtocol.keys(value,"schema","state","namespaceSha256","entries","entriesSha256","originalsRetained","credentialsChanged","startRequested");schema(value);
                if(!"ARCHIVE_PLAN".equals(text(value,"state"))||!observed.get("namespaceSha256").equals(value.get("namespaceSha256"))
                        || value.getAsJsonArray("entries").size()!=1||!observed.get("entry").equals(value.getAsJsonArray("entries").get(0)))throw new IOException("CONFLICT");
                for(String field:new String[]{"originalsRetained","credentialsChanged","startRequested"})
                    if(!value.get(field).isJsonPrimitive()||!value.getAsJsonPrimitive(field).isBoolean()||value.get(field).getAsBoolean()!=field.equals("originalsRetained"))throw new IOException("CONFLICT");
                if(!GatewayKeyGenerationProtocol.sha(value.getAsJsonArray("entries")).equals(text(value,"entriesSha256")))throw new IOException("CONFLICT");
                request=GatewayKeyProtocol.request("journal-archive");request.addProperty("archiveId",UUID.randomUUID().toString());request.add("namespaceSha256",observed.get("namespaceSha256"));request.add("entries",refs);request.add("expectedEntriesSha256",value.get("entriesSha256"));owned=true;
            }
            JsonObject marker=new JsonObject();marker.addProperty("schema",1);marker.addProperty("purpose",PURPOSE);marker.addProperty("kind",kind.name());marker.addProperty("operationId",id);
            marker.add("binding",GatewayKeySenderNamespace.currentBinding());marker.add("privateFiles",snapshot.files);marker.add("reference",reference);marker.add("entrySha256",observed.getAsJsonObject("entry").get("sha256"));marker.add("request",request);marker.addProperty("continuationAllowed",owned);
            if(!exists(this.root)){Files.createDirectory(this.root,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));sync(this.data);}GatewayKeyRetainedIntent.directory(this.data,this.root);
            write(path,marker);
            if(!snapshot.files.equals(snapshot(kind,id).files))throw new IOException("CONFLICT");
            if(observed.get("archive").isJsonNull())exchange(request);  // Exactly one first metadata send after the durable private intent.
            return lookupAndCheck(kind,id,marker,snapshot);
        });
    }
    boolean archived(Kind kind,String id)throws Exception{
        if(!exists(path(kind,id)))return false;return "ARCHIVE_RECORDED".equals(text(query(kind,id,false),"state"));
    }
    String outcome(Kind kind,String id)throws Exception{return text(query(kind,id,false).getAsJsonObject("correlation"),"outcome");}
    private JsonObject query(Kind kind,String id,boolean continueMetadata)throws Exception{
        Snapshot snapshot=snapshot(kind,id);JsonObject marker=checkedMarker(kind,id,snapshot);
        JsonObject selector=GatewayKeyProtocol.request("journal-archive-reference-read");
        return this.namespace.call(selector,()->{
            if(!GatewayKeySenderNamespace.currentBinding().equals(marker.get("binding")))throw new IOException("CONFLICT");
            JsonObject observed=lookupAndCheck(kind,id,marker,snapshot);
            if(continueMetadata && !"ARCHIVE_RECORDED".equals(text(observed,"state"))){
                if(!marker.get("continuationAllowed").isJsonPrimitive()||!marker.getAsJsonPrimitive("continuationAllowed").isBoolean()||!marker.get("continuationAllowed").getAsBoolean()
                        || observed.get("archive").isJsonNull() || !observed.get("continuationAllowed").getAsBoolean())throw new IOException("UNRESOLVED_ARCHIVE");
                JsonObject original=marker.getAsJsonObject("request").deepCopy();original.addProperty("action","journal-archive-continue");exchange(original);observed=lookupAndCheck(kind,id,marker,snapshot);
            }
            return observed;
        });
    }
    private JsonObject checkedMarker(Kind kind,String id,Snapshot snapshot)throws Exception{
        GatewayKeyRetainedIntent.directory(this.data,this.root);JsonObject marker=json(path(kind,id),65536);
        GatewayKeyProtocol.keys(marker,"schema","purpose","kind","operationId","binding","privateFiles","reference","entrySha256","request","continuationAllowed");schema(marker);
        if(!PURPOSE.equals(text(marker,"purpose"))||!kind.name().equals(text(marker,"kind"))||!id.equals(text(marker,"operationId"))
                ||!snapshot.files.equals(marker.get("privateFiles"))||!reference(kind,id,snapshot).equals(marker.get("reference")))throw new IOException("CONFLICT");
        GatewayKeyProtocol.hash(text(marker,"entrySha256"));JsonObject request=marker.getAsJsonObject("request");
        GatewayKeyProtocol.keys(request,"schema","action","archiveId","namespaceSha256","entries","expectedEntriesSha256");schema(request);
        GatewayKeyProtocol.id(text(request,"archiveId"));GatewayKeyProtocol.hash(text(request,"namespaceSha256"));GatewayKeyProtocol.hash(text(request,"expectedEntriesSha256"));
        if(!"journal-archive".equals(text(request,"action"))||!marker.get("continuationAllowed").isJsonPrimitive()||!marker.getAsJsonPrimitive("continuationAllowed").isBoolean())throw new IOException("CONFLICT");
        validateReferences(request.getAsJsonArray("entries"));if(!request.getAsJsonArray("entries").contains(marker.get("reference")))throw new IOException("CONFLICT");
        return marker;
    }
    private JsonObject lookupAndCheck(Kind kind,String id,JsonObject marker,Snapshot snapshot)throws Exception{
        JsonObject observed=lookup(marker.getAsJsonObject("reference"));correlate(kind,id,snapshot,marker.getAsJsonObject("reference"),observed.getAsJsonObject("correlation"));
        if(!marker.get("entrySha256").equals(observed.getAsJsonObject("entry").get("sha256")))throw new IOException("CONFLICT");
        JsonObject request=marker.getAsJsonObject("request");GatewayKeyProtocol.keys(request,"schema","action","archiveId","namespaceSha256","entries","expectedEntriesSha256");schema(request);
        if(!marker.get("continuationAllowed").isJsonPrimitive()||!marker.getAsJsonPrimitive("continuationAllowed").isBoolean())throw new IOException("CONFLICT");
        if(!"journal-archive".equals(text(request,"action"))||!GatewayKeySenderNamespace.currentBinding().get("namespaceSha256").equals(request.get("namespaceSha256")))throw new IOException("CONFLICT");
        GatewayKeyProtocol.id(text(request,"archiveId"));GatewayKeyProtocol.hash(text(request,"expectedEntriesSha256"));
        validateReferences(request.getAsJsonArray("entries"));
        if(!request.getAsJsonArray("entries").contains(marker.get("reference")))throw new IOException("CONFLICT");
        if(!observed.get("archive").isJsonNull()){
            JsonObject proof=observed.getAsJsonObject("archive");
            if(!request.get("archiveId").equals(proof.get("archiveId"))||!request.get("expectedEntriesSha256").equals(proof.get("entriesSha256")))throw new IOException("CONFLICT");
            if(!observed.get("state").equals(proof.get("state")) || !proof.getAsJsonArray("entries").contains(observed.get("entry")))throw new IOException("CONFLICT");
            if(!request.equals(requestFromView(proof)))throw new IOException("CONFLICT");
        }else if(!"ARCHIVABLE".equals(text(observed,"state")))throw new IOException("CONFLICT");
        return observed;
    }
    private JsonObject requestFromView(JsonObject proof)throws Exception{
        GatewayKeyProtocol.keys(proof,proof.has("receiptSha256")?new String[]{"schema","archiveId","namespaceSha256","state","scope","entries","entriesSha256","intentSha256","originalsRetained","credentialsChanged","startRequested","receiptSha256"}:
            new String[]{"schema","archiveId","namespaceSha256","state","scope","entries","entriesSha256","intentSha256","originalsRetained","credentialsChanged","startRequested"});schema(proof);
        if(!"ROOT_JOURNAL_ACTIVE_CAPACITY_ONLY".equals(text(proof,"scope"))||!Set.of("UNKNOWN","ARCHIVE_RECORDED").contains(text(proof,"state"))
                || !GatewayKeySenderNamespace.currentBinding().get("namespaceSha256").equals(proof.get("namespaceSha256")))throw new IOException("CONFLICT");
        for(String key:new String[]{"entriesSha256","intentSha256"})GatewayKeyProtocol.hash(text(proof,key));GatewayKeyProtocol.id(text(proof,"archiveId"));
        for(String key:new String[]{"credentialsChanged","startRequested","originalsRetained"}){
            if(!proof.get(key).isJsonPrimitive()||!proof.getAsJsonPrimitive(key).isBoolean()||proof.get(key).getAsBoolean()!=key.equals("originalsRetained"))throw new IOException("CONFLICT");
        }
        if("ARCHIVE_RECORDED".equals(text(proof,"state"))){if(!proof.has("receiptSha256"))throw new IOException("CONFLICT");GatewayKeyProtocol.hash(text(proof,"receiptSha256"));}
        else if(proof.has("receiptSha256"))throw new IOException("CONFLICT");
        JsonArray refs=new JsonArray();for(var entry:proof.getAsJsonArray("entries")){
            JsonObject row=entry.getAsJsonObject();GatewayKeyProtocol.keys(row,"directory","operationId","sha256");GatewayKeyProtocol.hash(text(row,"sha256"));GatewayKeyProtocol.id(text(row,"operationId"));
            JsonObject ref=new JsonObject();ref.add("directory",row.get("directory"));ref.add("operationId",row.get("operationId"));refs.add(ref);
        }
        validateReferences(refs);
        if(!GatewayKeyGenerationProtocol.sha(proof.getAsJsonArray("entries")).equals(text(proof,"entriesSha256")))throw new IOException("CONFLICT");
        JsonObject request=GatewayKeyProtocol.request("journal-archive");for(String key:new String[]{"archiveId","namespaceSha256"})request.add(key,proof.get(key));request.add("entries",refs);request.add("expectedEntriesSha256",proof.get("entriesSha256"));return request;
    }
    private static void validateReferences(JsonArray refs){
        if(refs==null||refs.size()<1||refs.size()>128)throw new IllegalArgumentException();java.util.HashSet<String> found=new java.util.HashSet<>();String previous=null;
        for(var element:refs){JsonObject row=element.getAsJsonObject();GatewayKeyProtocol.keys(row,"directory","operationId");String directory=text(row,"directory");
            if(!Set.of("operations","startups","handoffs","sender-admissions","package-history").contains(directory))throw new IllegalArgumentException();
            String id=text(row,"operationId");GatewayKeyProtocol.id(id);String key=directory+":"+id;
            if(!found.add(key)||(previous!=null&&previous.compareTo(key)>0))throw new IllegalArgumentException();previous=key;
        }
    }
    private Path path(Kind kind,String id){GatewayKeyProtocol.id(id);return this.root.resolve(kind.name()+"-"+id+".json");}
    private JsonObject exchange(JsonObject request)throws Exception{
        byte[] raw=GatewayKeySenderNamespace.encode(request),response=null;
        try{response=this.endpoint.exchange(raw);JsonObject result=GatewayKeyGenerationProtocol.archiveMetadata(response);if(result.has("error"))throw new IOException(text(result,"error"));return result;}
        finally{Arrays.fill(raw,(byte)0);if(response!=null)Arrays.fill(response,(byte)0);}
    }
    private void write(Path path,JsonObject value)throws Exception{
        byte[] raw=value.toString().getBytes(StandardCharsets.UTF_8);
        if(raw.length>65536)throw new IOException("CAPACITY");
        try(FileChannel file=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){
            ByteBuffer buffer=ByteBuffer.wrap(raw);while(buffer.hasRemaining())file.write(buffer);file.force(true);
        }sync(path.getParent());
    }
    private static void sync(Path path)throws IOException{try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ)){file.force(true);}}
    private static String text(JsonObject value,String key){return GatewayKeyProtocol.string(value,key);}
    private static void schema(JsonObject value){if(!value.get("schema").isJsonPrimitive()||!value.getAsJsonPrimitive("schema").isNumber()||!"1".equals(value.get("schema").getAsString()))throw new IllegalArgumentException();}
}
