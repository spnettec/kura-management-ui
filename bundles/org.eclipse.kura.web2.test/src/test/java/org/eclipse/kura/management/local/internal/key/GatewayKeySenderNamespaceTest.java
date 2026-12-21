/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeySenderNamespaceTest {
    static final String ID="e78c96eb-1540-40e4-aee2-cfe9be4aa3f2";
    @TempDir Path temporary;
    static final class Root implements GatewayKeySenderNamespace.Endpoint {
        String namespace="b".repeat(64); boolean loseBind, badReply;
        int binds, reads; JsonObject binding;
        final List<byte[]> raw=new ArrayList<>();
        @Override public byte[] exchange(byte[] request) throws Exception {
            raw.add(request); JsonObject input=GatewayKeyGenerationProtocol.strict(request), result;
            if ("gwt-sender-namespace".equals(input.get("action").getAsString())) {
                reads++; result=new JsonObject(); result.addProperty("schema",1); result.addProperty("namespaceSha256",namespace);
                result.addProperty("rootDevice","3"); result.addProperty("rootInode","17");
            } else {
                assertEquals("gwt-sender-bind",input.remove("action").getAsString()); binds++;
                input.addProperty("purpose","yofc.kura.gwt-sender-namespace.v1");
                if (binding!=null && !binding.equals(input)) { throw new IOException("CONFLICT"); }
                binding=input.deepCopy(); if (loseBind) { throw new IOException("response lost"); }
                result=input; result.addProperty("state","GWT_SENDER_BOUND");
                if (badReply) { result.addProperty("dataInode","999"); }
            }
            byte[] reply=result.toString().getBytes(StandardCharsets.UTF_8);raw.add(reply);return reply;
        }
    }
    /** Existing servlet tests still use synthetic Root authority, through the production namespace codec. */
    static <T> T rooted(Path directory,JsonObject request,Callable<T> action) throws Exception {
        return new GatewayKeySenderNamespace(directory,new Root()).call(request,action);
    }
    private JsonObject write() {
        JsonObject request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",ID);
        request.addProperty("passphrase","synthetic-secret-never-journalled");return request;
    }
    private GatewayKeySenderNamespace namespace(Root root) throws Exception { return new GatewayKeySenderNamespace(temporary.toRealPath(),root); }
    private Path marker() { return temporary.resolve("gateway-key-namespace.json"); }

    @Test void bindsBeforeCallbackAndWrapsTheOriginalRequestWithoutPersistingItsSecrets() throws Exception {
        Root root=new Root();JsonObject request=write();
        byte[] frame=namespace(root).call(request,()->{
            assertTrue(Files.isRegularFile(marker()));assertEquals(1,root.binds);return GatewayKeySenderNamespace.encode(request);
        });
        JsonObject outer=GatewayKeyGenerationProtocol.strict(frame);
        assertEquals("gwt-bound-request",outer.get("action").getAsString());assertEquals(request,outer.getAsJsonObject("request"));
        assertEquals(root.binding,outer.getAsJsonObject("binding"));
        assertFalse(Files.readString(marker()).contains("synthetic-secret"));assertFalse(Files.readString(marker()).contains("operationId"));
        assertEquals(PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(marker()));
        for(byte[] raw:root.raw){assertArrayEquals(new byte[raw.length],raw);}Arrays.fill(frame,(byte)0);
    }

    @Test void repeatRegistrationDoesNotRewriteTheLocalNamespaceOrChangeTheRootBinding() throws Exception {
        Root root=new Root();namespace(root).call(write(),()->null);byte[] before=Files.readAllBytes(marker());
        var time=Files.getLastModifiedTime(marker());namespace(root).call(write(),()->null);
        assertArrayEquals(before,Files.readAllBytes(marker()));assertEquals(time,Files.getLastModifiedTime(marker()));assertEquals(2,root.binds);
    }

    @Test void changedRootNamespaceNeverReachesTheWriterAndPreservesTheLocalMarker() throws Exception {
        Root root=new Root();namespace(root).call(write(),()->null);byte[] original=Files.readAllBytes(marker());root.namespace="c".repeat(64);
        AtomicInteger writer=new AtomicInteger();assertThrows(Exception.class,()->namespace(root).call(write(),writer::incrementAndGet));
        assertEquals(0,writer.get());assertEquals(1,root.binds);assertArrayEquals(original,Files.readAllBytes(marker()));
    }

    @Test void rootRegistrationLossLeavesTheOriginalLocalIntentAndCannotRedispatchIt() throws Exception {
        Root root=new Root();root.loseBind=true;AtomicInteger writer=new AtomicInteger();
        Path data=temporary.toRealPath();GatewayKeyJournal journal=new GatewayKeyJournal(data.resolve("gateway-key-operations"));
        var first=journal.submit(ID,"backup-create","admin",null,null,
            ()->new GatewayKeySenderNamespace(data,root).call(write(),()->{writer.incrementAndGet();return GatewayKeyJournalTest.success(ID);}),GatewayKeyJournalTest::absent);
        assertEquals("UNKNOWN",first.state);assertEquals(0,writer.get());assertTrue(Files.exists(data.resolve("gateway-key-operations").resolve(ID).resolve("request-complete")));
        root.loseBind=false;
        assertEquals("UNKNOWN",journal.submit(ID,"backup-create","admin",null,null,
            ()->{writer.incrementAndGet();return GatewayKeyJournalTest.success(ID);},GatewayKeyJournalTest::absent).state);
        assertEquals(0,writer.get());assertEquals(1,root.binds);
    }

    @Test void badRegistrationReplyCannotReachTheKeyWriter() throws Exception {
        Root root=new Root();root.badReply=true;AtomicInteger writer=new AtomicInteger();
        assertThrows(Exception.class,()->namespace(root).call(write(),writer::incrementAndGet));assertEquals(0,writer.get());
        assertTrue(Files.exists(marker()));
    }

    @Test void allThreeMutationKindsUseTheBoundEnvelopeAndTheScopeClearsAfterAnException() throws Exception {
        Root root=new Root();
        for(String action:List.of("backup-create","restore","generation-prepare","generation-backup-verify","generation-handoff-create")) {
            JsonObject request=GatewayKeyProtocol.request(action);
            byte[] frame=namespace(root).call(request,()->GatewayKeySenderNamespace.encode(request));
            assertEquals("gwt-bound-request",GatewayKeyGenerationProtocol.strict(frame).get("action").getAsString());
        }
        assertThrows(IOException.class,()->namespace(root).call(write(),()->{throw new IOException();}));
        assertEquals(write(),GatewayKeyGenerationProtocol.strict(GatewayKeySenderNamespace.encode(write())));
    }

    @Test void originalReadsUseTheBoundNamespaceWithoutRegisteringOrRewritingIt() throws Exception {
        Root root=new Root();namespace(root).call(write(),()->null);byte[] original=Files.readAllBytes(marker());
        JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",ID);
        byte[] frame=namespace(root).call(read,()->GatewayKeySenderNamespace.encode(read));
        assertEquals("gwt-bound-request",GatewayKeyGenerationProtocol.strict(frame).get("action").getAsString());
        assertEquals(1,root.binds);assertArrayEquals(original,Files.readAllBytes(marker()));
        root.namespace="c".repeat(64);AtomicInteger calls=new AtomicInteger();
        assertThrows(Exception.class,()->namespace(root).call(read,calls::incrementAndGet));assertEquals(0,calls.get());
    }

    @Test void originalReadWithoutAMarkerRemainsReadOnlyAndDoesNotInventARegistration() throws Exception {
        Root root=new Root();JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",ID);
        assertEquals(7,namespace(root).call(read,()->7));assertEquals(0,root.reads);assertFalse(Files.exists(marker()));
    }

    @Test void movedOrLinkedOrPublicLocalMarkerIsRefusedWithoutRepair() throws Exception {
        Root root=new Root();namespace(root).call(write(),()->null);Files.setPosixFilePermissions(marker(),PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(Exception.class,()->namespace(root).call(write(),()->null));
        Files.setPosixFilePermissions(marker(),PosixFilePermissions.fromString("rw-------"));Path alias=temporary.resolve("alias");Files.createLink(alias,marker());
        assertThrows(Exception.class,()->namespace(root).call(write(),()->null));Files.delete(alias);
        Path old=temporary.resolve("old");Files.move(marker(),old);Files.createSymbolicLink(marker(),old);
        assertThrows(Exception.class,()->namespace(root).call(write(),()->null));assertTrue(Files.isSymbolicLink(marker()));
    }

    @Test void truncatedMarkerAndRecursiveScopeCannotBeRepairedOrDispatch() throws Exception {
        Root root=new Root();namespace(root).call(write(),()->{
            assertThrows(IOException.class,()->namespace(root).call(write(),()->null));return null;
        });
        Files.writeString(marker(),"{");assertThrows(Exception.class,()->namespace(root).call(write(),()->null));assertEquals("{",Files.readString(marker()));
    }
}
