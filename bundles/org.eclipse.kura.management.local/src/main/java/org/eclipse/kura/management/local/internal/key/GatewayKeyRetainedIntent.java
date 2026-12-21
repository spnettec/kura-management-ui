/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.google.gson.JsonObject;

/** Exact retained bytes, never a replacement journal or authority to send the old ID. */
final class GatewayKeyRetainedIntent {
    private GatewayKeyRetainedIntent() { }
    static Path path(Path data,GatewayKeyWorkflowAdmission.Kind kind,String id) {
        GatewayKeyProtocol.id(id);
        return kind==GatewayKeyWorkflowAdmission.Kind.LEGACY?data.resolve("gateway-key-operations").resolve(id):
            data.resolve(kind==GatewayKeyWorkflowAdmission.Kind.GENERATION?"gateway-key-generations":"gateway-key-handoffs").resolve(id+".json");
    }
    static JsonObject snapshot(Path data,GatewayKeyWorkflowAdmission.Kind kind,String id,JsonObject metadata) throws Exception {
        GatewayKeyNoDispatchJournal.validate(kind,metadata);JsonObject files=new JsonObject();Path owning=path(data,kind,id);
        boolean found = false;
        for(var candidate:GatewayKeyWorkflowAdmission.Kind.values()) {
            Path slot=path(data,candidate,id),parent=slot.getParent();
            try { directory(data,parent); } catch(NoSuchFileException absent) { continue; }
            try { Files.readAttributes(slot,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS); }
            catch(NoSuchFileException absent) { continue; }
            if(candidate!=kind)throw new IOException("CONFLICT");
            found = true;
        }
        if (!found) { return files; }
        if(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY) {
            if(!new GatewayKeyJournal(owning.getParent()).retainedMetadata(id).equals(metadata))throw new IOException("CONFLICT");
            directory(data,owning);List<Path> entries;
            try(Stream<Path> stream=Files.list(owning)){entries=stream.sorted().collect(Collectors.toList());}
            for(Path p:entries) {
                if(!Set.of("request.json","request-complete","submitted","result.json","result-complete").contains(p.getFileName().toString()))throw new IOException("UNSAFE_JOURNAL");
                files.addProperty(p.getFileName().toString(),GatewayKeyJournal.hash(read(data,p,GatewayKeyProtocol.MAX_FRAME)));
            }
        }else {
            byte[] raw=read(data,owning,8192);JsonObject saved=GatewayKeyGenerationProtocol.strict(raw);
            GatewayKeyNoDispatchJournal.validate(kind,saved);if(!saved.equals(metadata))throw new IOException("CONFLICT");
            files.addProperty("intent",GatewayKeyJournal.hash(raw));
        }
        if(files.size()==0)throw new IOException("UNSAFE_JOURNAL");return files;
    }
    static void directory(Path data,Path path) throws IOException {
        var a=Files.readAttributes(path,java.nio.file.attribute.PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!a.isDirectory() || !a.owner().equals(Files.getOwner(data,LinkOption.NOFOLLOW_LINKS))
                || !a.permissions().equals(PosixFilePermissions.fromString("rwx------")))throw new IOException("UNSAFE_JOURNAL");
    }
    static byte[] read(Path data,Path path,int limit) throws IOException {
        var before=Files.readAttributes(path,"unix:dev,ino,uid,gid,mode,nlink,size,lastModifiedTime,ctime",LinkOption.NOFOLLOW_LINKS);
        long size=((Number)before.get("size")).longValue();int mode=((Number)before.get("mode")).intValue();
        if((mode&0170000)!=0100000 || (mode&07777)!=0600 || size<0 || size>limit || ((Number)before.get("nlink")).longValue()!=1
                || !Files.getOwner(path,LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(data,LinkOption.NOFOLLOW_LINKS)))throw new IOException("UNSAFE_JOURNAL");
        try(FileChannel file=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer=ByteBuffer.allocate((int)size);while(buffer.hasRemaining())if(file.read(buffer)<0)throw new IOException("UNSAFE_JOURNAL");
            if(file.read(ByteBuffer.allocate(1))!=-1 || !before.equals(Files.readAttributes(path,"unix:dev,ino,uid,gid,mode,nlink,size,lastModifiedTime,ctime",LinkOption.NOFOLLOW_LINKS)))throw new IOException("UNSAFE_JOURNAL");
            return buffer.array();
        }
    }
}
