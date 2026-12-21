/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Set;
import com.google.gson.JsonObject;

/** Actual UID/Main PID/transport and private archive code; no key writer or installed gateway. */
public final class PrivateArchivePeerProbe {
    private static void write(Path path,JsonObject value)throws Exception{write(path,value.toString().getBytes(StandardCharsets.UTF_8));}
    private static void write(Path path,byte[] bytes)throws Exception{
        Files.createDirectories(path.getParent());Files.setPosixFilePermissions(path.getParent(),PosixFilePermissions.fromString("rwx------"));
        Files.write(path,bytes);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
    }
    private static void admission(Path data,String id,String admission,JsonObject metadata)throws Exception{
        Path parent=data.resolve("gateway-key-admissions");Files.createDirectories(parent);Files.setPosixFilePermissions(parent,PosixFilePermissions.fromString("rwx------"));
        Path slot=parent.resolve(id);JsonObject intent=GatewayKeyProtocol.request("unused");intent.remove("action");intent.addProperty("purpose","yofc.kura.sender-attempt.v1");
        intent.addProperty("admissionId",admission);intent.addProperty("kind","LEGACY");intent.addProperty("nativeOperationId",id);intent.add("request",metadata);
        byte[] raw=intent.toString().getBytes(StandardCharsets.UTF_8);write(slot.resolve("intent.json"),raw);write(slot.resolve("complete"),(GatewayKeyJournal.hash(raw)+"\n").getBytes(StandardCharsets.US_ASCII));
        JsonObject ns=GatewayKeyProtocol.request("unused");ns.remove("action");ns.add("namespaceSha256",GatewayKeyGenerationProtocol.strict(Files.readAllBytes(data.resolve("gateway-key-namespace.json"))).get("namespaceSha256"));write(slot.resolve("namespace.json"),ns);
    }
    public static void main(String[] args) throws Exception {
        Path data=Path.of(args[0]).toRealPath();var journal=new GatewayKeyNoDispatchJournal(data);
        var archive=new GatewayKeyNoDispatchArchive(data);var transport=new GatewayKeyRootTransport();
        var reader=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        System.out.println("CLIENT_READY");System.out.flush();String line;
        while((line=reader.readLine())!=null){
            JsonObject request=GatewayKeyGenerationProtocol.strict(line.getBytes(StandardCharsets.UTF_8)),result;
            if(!request.has("testAction"))result=GatewayKeyGenerationProtocol.strict(transport.exchange(line.getBytes(StandardCharsets.UTF_8)));
            else try(FileChannel file=FileChannel.open(data.resolve(".gateway-key-admission.lock"),
                    Set.of(StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));var lock=file.tryLock()){
                if(lock==null)throw new AssertionError("common lock unavailable");
                result=new JsonObject();String action=request.get("testAction").getAsString();
                if(action.equals("record")){
                    String id=request.get("operationId").getAsString();JsonObject nativeRequest=GatewayKeyProtocol.request("backup-create");
                    nativeRequest.addProperty("operationId",id);nativeRequest.addProperty("passphrase","synthetic-never-dispatched");
                    journal.record(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,GatewayKeyNoDispatchJournal.metadata(
                        GatewayKeyWorkflowAdmission.Kind.LEGACY,nativeRequest,"归档管理员"));result.addProperty("state","LOCAL_NO_DISPATCH_RECORDED");
                }else if(action.equals("archive")){
                    String id=request.get("operationId").getAsString();result=archive.archive(id,journal.original(id));
                }else if(action.equals("list"))result.addProperty("records",journal.list().size());
                else if(action.equals("history-seed")){
                    new GatewayKeySenderNamespace(data).call(GatewayKeyProtocol.request("journal-archive"),()->null);
                    String id=request.get("legacyId").getAsString();JsonObject metadata=GatewayKeyProtocol.request("backup-create");metadata.addProperty("operationId",id);metadata.addProperty("operator","归档管理员");
                    var saved=new GatewayKeyJournal(data.resolve("gateway-key-operations")).submit(id,"backup-create","归档管理员",null,null,
                        ()->{throw new AssertionError("metadata fixture must not dispatch key writer");},identity->{
                            JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",identity);
                            return new GatewayKeySenderNamespace(data).call(read,()->new GatewayKeyClient().call(read));
                        });
                    if(!"SUCCEEDED".equals(saved.state))throw new AssertionError("modeled original is not readable");
                    admission(data,id,request.get("admissionId").getAsString(),metadata);
                    String denied=request.get("deniedId").getAsString();metadata=metadata.deepCopy();metadata.addProperty("operationId",denied);
                    admission(data,denied,request.get("deniedAdmissionId").getAsString(),metadata);journal.record(GatewayKeyWorkflowAdmission.Kind.LEGACY,denied,metadata);
                    result.addProperty("state","HISTORICAL_METADATA_SEEDED");
                }else if(action.equals("history-archive"))result=new GatewayKeyPrivateArchive(data).archive(GatewayKeyPrivateArchive.Kind.valueOf(request.get("kind").getAsString()),request.get("operationId").getAsString(),false);
                else if(action.equals("history-list")){
                    result.addProperty("legacy",new GatewayKeyJournal(data.resolve("gateway-key-operations")).list().size());
                    result.addProperty("admissions",new GatewayKeySenderAdmission(data).list("归档管理员").size());result.addProperty("denied",journal.list().size());
                }else if(action.equals("history-old-id")){
                    String id=request.get("operationId").getAsString();AtomicInteger late=new AtomicInteger();
                    new GatewayKeyJournal(data.resolve("gateway-key-operations")).submit(id,"backup-create","归档管理员",null,null,()->{late.incrementAndGet();return null;},identity->{throw new AssertionError("cached original expected");});
                    result.addProperty("lateCallbacks",late.get());
                }
                else throw new AssertionError("unsupported fixture action");
            }
            System.out.println(result);System.out.flush();
        }
    }
}
