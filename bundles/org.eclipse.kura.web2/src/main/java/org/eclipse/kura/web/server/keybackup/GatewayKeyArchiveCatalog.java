/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.PriorityQueue;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchivePage;
import org.eclipse.kura.web.shared.util.GatewayKeyArchiveInputs;

/** Called only while WorkflowAdmission holds the common private-journal lock. */
final class GatewayKeyArchiveCatalog {
    private static final int PAGE_SIZE=20;
    private final Path data;
    private final GatewayKeyPrivateArchive.Endpoint endpoint;
    GatewayKeyArchiveCatalog(Path data){this(data,new GatewayKeyRootTransport()::exchange);}
    GatewayKeyArchiveCatalog(Path data,GatewayKeyPrivateArchive.Endpoint endpoint){this.data=data.normalize();this.endpoint=endpoint;}
    boolean sameDirectory(Path directory){return this.data.equals(directory.normalize());}
    private GatewayKeyPrivateArchive history()throws Exception{return new GatewayKeyPrivateArchive(this.data.toRealPath(),this.endpoint);}
    private GatewayKeyNoDispatchArchive fence()throws Exception{return new GatewayKeyNoDispatchArchive(this.data.toRealPath(),this.endpoint::exchange);}
    private GatewayKeyNoDispatchJournal noDispatch()throws Exception{return new GatewayKeyNoDispatchJournal(this.data.toRealPath(),fence(),history());}
    private static String key(GwtGatewayKeyArchive row){return row.kind+":"+row.operationId;}
    private Path directory(GatewayKeyPrivateArchive.Kind kind)throws Exception{
        String name;
        switch(kind){
            case LEGACY:name="gateway-key-operations";break;
            case GENERATION:name="gateway-key-generations";break;
            case HANDOFF:name="gateway-key-handoffs";break;
            case ADMISSION:name="gateway-key-admissions";break;
            default:name="gateway-key-not-dispatched";
        }
        return this.data.toRealPath().resolve(name);
    }
    private static boolean exists(Path path)throws IOException{
        try{Files.readAttributes(path,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);return true;}
        catch(NoSuchFileException missing){return false;}
    }
    private JsonObject metadata(GatewayKeyPrivateArchive.Kind kind,String id)throws Exception{
        if(kind==GatewayKeyPrivateArchive.Kind.NOT_DISPATCHED){
            JsonObject receipt=GatewayKeyGenerationProtocol.strict(noDispatch().original(id));
            return receipt.getAsJsonObject("request").deepCopy();
        }
        return history().metadata(kind,id);
    }
    private static boolean owned(JsonObject metadata,String operator){return operator.equals(GatewayKeyProtocol.string(metadata,"operator"));}
    private static GwtGatewayKeyArchive row(GatewayKeyPrivateArchive.Kind kind,String id,JsonObject metadata){
        GwtGatewayKeyArchive result=new GwtGatewayKeyArchive();result.kind=kind.name();result.operationId=id;
        result.action=GatewayKeyProtocol.string(metadata,"action");result.state="LOCAL";return result;
    }
    GwtGatewayKeyArchivePage list(String operator,String cursor)throws Exception{
        if(!GatewayKeyArchiveInputs.cursor(cursor))throw new IllegalArgumentException();
        String after=cursor==null?"":cursor;Path canonical=this.data.toRealPath();
        Comparator<GwtGatewayKeyArchive> order=Comparator.comparing(GatewayKeyArchiveCatalog::key);
        PriorityQueue<GwtGatewayKeyArchive> page=new PriorityQueue<>(PAGE_SIZE+2,order.reversed());
        // Stream physical history: no invented physical cap, no Root request and no hidden archived rows.
        for(GatewayKeyPrivateArchive.Kind kind:GatewayKeyPrivateArchive.Kind.values()){
            Path directory=directory(kind);if(!exists(directory))continue;GatewayKeyRetainedIntent.directory(canonical,directory);
            try(var slots=Files.list(directory)){
                var iterator=slots.iterator();while(iterator.hasNext()){
                    String name=iterator.next().getFileName().toString();boolean json=kind==GatewayKeyPrivateArchive.Kind.GENERATION||kind==GatewayKeyPrivateArchive.Kind.HANDOFF;
                    String lock=kind==GatewayKeyPrivateArchive.Kind.LEGACY?".key.lock":kind==GatewayKeyPrivateArchive.Kind.GENERATION?".generation.lock":kind==GatewayKeyPrivateArchive.Kind.HANDOFF?".handoff.lock":null;
                    if(name.equals(lock)){GatewayKeyRetainedIntent.read(canonical,directory.resolve(name),0);continue;}
                    if(json&&!name.endsWith(".json"))throw new IOException("UNSAFE_JOURNAL");
                    String id=json?name.substring(0,name.length()-5):name;GatewayKeyProtocol.id(id);
                    if((kind.name()+":"+id).compareTo(after)<=0)continue;
                    JsonObject metadata=metadata(kind,id);if(!owned(metadata,operator))continue;
                    page.add(row(kind,id,metadata));if(page.size()>PAGE_SIZE+1)page.remove();
                }
            }
        }
        java.util.List<GwtGatewayKeyArchive> sorted=new java.util.ArrayList<>(page);sorted.sort(order);
        boolean more=sorted.size()>PAGE_SIZE;if(more)sorted.remove(sorted.size()-1);
        GwtGatewayKeyArchivePage result=new GwtGatewayKeyArchivePage();result.records.addAll(sorted);
        if(more)result.nextCursor=key(sorted.get(sorted.size()-1));return result;
    }
    private boolean standaloneFence(GatewayKeyPrivateArchive.Kind kind,String id)throws Exception{
        return kind==GatewayKeyPrivateArchive.Kind.NOT_DISPATCHED&&!exists(directory(GatewayKeyPrivateArchive.Kind.ADMISSION).resolve(id));
    }
    GwtGatewayKeyArchive review(String name,String id,String operator)throws Exception{
        if(!GatewayKeyArchiveInputs.kind(name))throw new IllegalArgumentException();GatewayKeyProtocol.id(id);
        GatewayKeyPrivateArchive.Kind kind=GatewayKeyPrivateArchive.Kind.valueOf(name);JsonObject metadata=metadata(kind,id);
        if(!owned(metadata,operator))throw new IOException("FORBIDDEN");
        JsonObject view=standaloneFence(kind,id)?fence().review(id,noDispatch().original(id)):history().review(kind,id);
        GwtGatewayKeyArchive result=row(kind,id,metadata);
        result.state=GatewayKeyProtocol.string(view,"state");result.privateAttempt=view.get("privateAttempt").getAsBoolean();
        result.archiveAllowed=view.get("archiveAllowed").getAsBoolean();result.continueAllowed=view.get("continueAllowed").getAsBoolean();result.archived=view.get("archived").getAsBoolean();
        if(view.has("archiveId"))result.archiveId=GatewayKeyProtocol.string(view,"archiveId");
        if(view.has("reviewSha256"))result.reviewSha256=GatewayKeyProtocol.string(view,"reviewSha256");
        if(view.has("error"))result.error=GatewayKeyProtocol.string(view,"error");return result;
    }
    GwtGatewayKeyArchive archive(String name,String id,String operator,String expectedReview,boolean continuation)throws Exception{
        GatewayKeyProtocol.hash(expectedReview);GwtGatewayKeyArchive reviewed=review(name,id,operator);
        if(reviewed.archived)return reviewed;
        if(!expectedReview.equals(reviewed.reviewSha256)){
            reviewed.error="STALE_REVIEW";reviewed.archiveAllowed=false;reviewed.continueAllowed=false;return reviewed;
        }
        if(continuation?!reviewed.continueAllowed:!reviewed.archiveAllowed){
            reviewed.error="ARCHIVE_NOT_ALLOWED";reviewed.archiveAllowed=false;reviewed.continueAllowed=false;return reviewed;
        }
        GatewayKeyPrivateArchive.Kind kind=GatewayKeyPrivateArchive.Kind.valueOf(name);
        try{
            if(standaloneFence(kind,id)){
                if(continuation)throw new IOException("ARCHIVE_NOT_ALLOWED");
                fence().archive(id,noDispatch().original(id));
            }else history().archive(kind,id,continuation);
        }catch(Exception uncertain){
            // One metadata dispatch only. Recovery is an original read, never a repeated first send.
            GwtGatewayKeyArchive result=review(name,id,operator);if(!result.archived)result.error=result.privateAttempt?"ARCHIVE_UNCONFIRMED":"ARCHIVE_PREFLIGHT_REFUSED";return result;
        }
        return review(name,id,operator);
    }
}
