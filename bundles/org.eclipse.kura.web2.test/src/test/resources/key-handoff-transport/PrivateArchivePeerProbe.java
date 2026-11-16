/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import com.google.gson.JsonObject;

/** Actual UID/Main PID/transport and private archive code; no key writer or installed gateway. */
public final class PrivateArchivePeerProbe {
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
                else throw new AssertionError("unsupported fixture action");
            }
            System.out.println(result);System.out.flush();
        }
    }
}
