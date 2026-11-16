/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeySenderAdmissionTest {
    @TempDir Path temporary;
    static final class Root implements GatewayKeySenderAdmission.Endpoint {
        int reservations; boolean lose,existing,denied;
        final List<byte[]> buffers=new ArrayList<>();
        @Override public byte[] exchange(byte[] raw) throws Exception {
            buffers.add(raw);JsonObject input=GatewayKeyGenerationProtocol.strict(raw);assertEquals("sender-reserve",input.get("action").getAsString());
            reservations++;if(lose) { throw new IOException("reservation response lost"); }
            JsonObject nativeRequest=input.getAsJsonObject("request").getAsJsonObject("request");
            JsonObject reply=new JsonObject();reply.addProperty("schema",1);reply.add("admissionId",input.get("admissionId"));
            reply.addProperty("state",denied?"NOT_ADMITTED":"RESERVED");reply.addProperty("source","gwt");reply.add("namespaceSha256",input.get("namespaceSha256"));
            reply.add("nativeOperationId",nativeRequest.get(nativeRequest.has("handoffId")?"handoffId":"operationId"));
            reply.add("nativeAction",nativeRequest.get("action"));reply.addProperty("newlyReserved",!existing && !denied);
            byte[] response=reply.toString().getBytes(StandardCharsets.UTF_8);buffers.add(response);return response;
        }
    }
    static GatewayKeySenderAdmission model(Path data) {
        return new GatewayKeySenderAdmission(data,new Root(),new GatewayKeySenderNamespace(data,new GatewayKeySenderNamespaceTest.Root()));
    }
    private GatewayKeySenderAdmission sender(Root root) throws Exception {
        return new GatewayKeySenderAdmission(temporary.toRealPath(),root,new GatewayKeySenderNamespace(temporary.toRealPath(),new GatewayKeySenderNamespaceTest.Root()));
    }
    private JsonObject request() {
        JsonObject value=GatewayKeyProtocol.request("backup-create");value.addProperty("operationId",GatewayKeySenderNamespaceTest.ID);
        value.addProperty("passphrase","admission-synthetic-secret");return value;
    }
    @Test void rootReservationPrecedesTheKeyIntentAndEveryMutatorGetsTheSingleIntakeEnvelope() throws Exception {
        Root root=new Root();JsonObject request=request();
        byte[] frame=sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request,"admin",()->{
            assertEquals(1,root.reservations);
            assertFalse(Files.exists(temporary.resolve("gateway-key-operations")));
            return GatewayKeySenderNamespace.encode(request);
        });
        JsonObject outer=GatewayKeyGenerationProtocol.strict(frame);assertEquals("sender-command",outer.get("action").getAsString());
        assertEquals("gwt-bound-request",outer.getAsJsonObject("request").get("action").getAsString());
        assertEquals(request,outer.getAsJsonObject("request").getAsJsonObject("request"));
        for(byte[] buffer:root.buffers) { assertArrayEquals(new byte[buffer.length],buffer); }
        try(Stream<Path> files=Files.walk(temporary)) {
            for(Path file:(Iterable<Path>)files::iterator) {
                if(Files.isRegularFile(file)) { assertFalse(Files.readString(file).contains("admission-synthetic-secret")); }
            }
        }
    }
    @Test void reservationLossConsumesTheLocalAttemptAndNeverCreatesOrRepeatsAKeyWriter() throws Exception {
        Root root=new Root();root.lose=true;AtomicInteger callbacks=new AtomicInteger();
        assertThrows(Exception.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        root.lose=false;
        assertThrows(Exception.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals(0,callbacks.get());assertEquals(1,root.reservations);assertFalse(Files.exists(temporary.resolve("gateway-key-operations")));
    }
    @Test void anExistingRootReservationIsNeverFirstWriterPermission() throws Exception {
        Root root=new Root();root.existing=true;AtomicInteger callbacks=new AtomicInteger();
        assertThrows(Exception.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals(0,callbacks.get());
    }
    @Test void scopeClearsAfterWriterFailureAndCannotWrapAChangedRequest() throws Exception {
        Root root=new Root();JsonObject request=request();
        assertThrows(IOException.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request,"admin",()->{
            JsonObject changed=request.deepCopy();changed.addProperty("passphrase","another");
            assertThrows(IOException.class,()->GatewayKeySenderNamespace.encode(changed));throw new IOException("writer response lost");
        }));
        assertFalse(GatewayKeySenderAdmission.active());assertEquals(request,GatewayKeyGenerationProtocol.strict(GatewayKeySenderNamespace.encode(request)));
    }
    @Test void originalReadsStayReadOnlyInsideTheReservedScope() throws Exception {
        Root root=new Root();JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",GatewayKeySenderNamespaceTest.ID);
        byte[] frame=sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",()->GatewayKeySenderNamespace.encode(read));
        assertEquals("gwt-bound-request",GatewayKeyGenerationProtocol.strict(frame).get("action").getAsString());
    }
    @Test void rootRejectionBecomesAnImmutableLocalNoDispatchReceiptOnlyBeforeTheKeyCallback() throws Exception {
        Root root=new Root();root.denied=true;Path data=temporary.toRealPath();AtomicInteger callbacks=new AtomicInteger();
        GatewayKeyWorkflowAdmission gate=new GatewayKeyWorkflowAdmission(data,GatewayKeyJournalTest::absent,
            request->null,request->null,sender(root));
        var denied=assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,
            GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals("NOT_DISPATCHED",denied.legacyResult().state);assertEquals(0,callbacks.get());
        assertNotNull(gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));
        root.denied=false;
        assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,
            GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals(0,callbacks.get());assertEquals(1,root.reservations);
    }
}
