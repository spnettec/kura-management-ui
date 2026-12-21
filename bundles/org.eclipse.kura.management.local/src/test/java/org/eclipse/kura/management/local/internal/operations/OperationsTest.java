// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.annotation.security.RolesAllowed;
import org.eclipse.kura.container.orchestration.ContainerInstanceDescriptor;
import org.eclipse.kura.container.orchestration.ContainerOrchestrationService;
import org.eclipse.kura.container.orchestration.ContainerState;
import org.eclipse.kura.container.orchestration.ImageInstanceDescriptor;
import org.eclipse.kura.net.status.wifi.WifiAccessPoint;
import org.eclipse.kura.net.status.wifi.WifiChannel;
import org.eclipse.kura.net.status.wifi.WifiInterfaceStatus;
import org.eclipse.kura.security.tamper.detection.TamperDetectionService;
import org.eclipse.kura.security.tamper.detection.TamperStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.osgi.service.event.Event;

import com.google.gson.JsonObject;

class OperationsTest {
    @TempDir Path folder;

    @Test void distinguishesSystemMemoryFromCommittedHeapAndFreePages() {
        var info = "MemTotal:   2689616 kB\nMemFree:  789 kB\nMemAvailable:\t945732 kB\n";
        assertEquals(new DiagnosticsResource.SystemMemory(2689616, 945732), DiagnosticsResource.parseMemory(info));
        assertEquals(new DiagnosticsResource.SystemMemory(2689616, 0),
                DiagnosticsResource.parseMemory(info.replace("945732", "0")));
        for (String invalid : List.of("", info + info, info.replace("MemAvailable", "Other"),
                info.replace("kB", "bytes"), info.replace("945732", "3689616"), info.replace("2689616", "0"),
                info.replace("945732", "999999999999999999999"), info.replace("945732", "-1"))) {
            assertNull(DiagnosticsResource.parseMemory(invalid));
        }
    }

    @Test void cannotConfuseTypesOrChangeTheMeaningOfACommand() {
        for (String bad : List.of("null", "[]", "{}", "{\"flag\":\"false\"}", "{\"flag\":false,\"flag\":true}",
                "{\"flag\":true}true", "{\"flag\":1}", "{\"flag\":false,\"user\":\"admin\"}")) {
            assertThrows(RuntimeException.class, () -> {
                var command = Operation.parse(bad, 256);
                Operation.keys(command, "flag");
                Operation.bool(command, "flag");
            });
        }
        assertFalse(Operation.bool(Operation.parse("{\"flag\":false}", 24), "flag"));
        assertThrows(Operation.Rejected.class, () -> Operation.parse("{\"id\":\"中文\"}", 13));
    }

    @Test void eventsHaveGenerationAndBoundedStableCursorAndCannotEchoUnexpectedFields() {
        var service = new EventsResource();
        var first = service.page(null, null);
        assertTrue(first.events().isEmpty());
        for (int i = 1; i <= 258; i++) {
            service.handleEvent(new Event("org/osgi/framework/BundleEvent/STARTED",
                    Map.of("bundle.id", i, "bundle", new Object(), "privateKey", "ignore", "name","x".repeat(257))));
        }
        var old = service.page(first.generation(), 0L);
        assertTrue(old.gap());
        assertEquals(256, old.events().size());
        assertEquals(258, old.latest());
        assertEquals(Map.of("bundle.id", "258"), old.events().get(0).fields());
        assertEquals(3, old.events().get(255).id());
        assertEquals(1, service.page(first.generation(), 257L).events().size());
        assertFalse(service.page(first.generation(), 2L).gap());
        assertTrue(service.page(first.generation(), 258L).events().isEmpty());
        assertTrue(service.page(first.generation(), 259L).gap());
        assertTrue(service.page("old", 258L).gap());
        assertThrows(IllegalArgumentException.class, () -> service.page(null, 1L));
        assertThrows(IllegalArgumentException.class, () -> service.page("wrong", -1L));
    }

    @Test void publicSkinUsesOnlyApprovedLocalFilesAndFixedTokens() throws Exception {
        Files.writeString(folder.resolve("react.properties"), "brand=QA\ntitle.zh=示例\naccent=#123abc\n"
                + "navigation=red;display:none\nscript=bad\n");
        Files.writeString(folder.resolve("logo.png"), "<svg width=\"5\"></svg>");
        Files.createSymbolicLink(folder.resolve("favicon.ico"), Path.of("logo.png"));
        assertEquals(Map.of("brand","QA","title.zh","示例","accent","#123abc"), BrandingServlet.read(folder));
        assertNull(BrandingServlet.image(new ByteArrayInputStream(new byte[32]),16));
        assertNull(BrandingServlet.image(null,16));
        Files.writeString(folder.resolve("react.properties"), "brand=QA\n" + " ".repeat(4097));
        assertEquals(Map.of(), BrandingServlet.read(folder));
        assertEquals(Map.of(), BrandingServlet.read(Path.of("relative")));
        assertEquals("configuration", Arrays.stream(IconResource.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("icon")).findFirst().orElseThrow()
                .getAnnotation(RolesAllowed.class).value()[0]);
    }

    @Test void noProcessDumpOnListAndSingleStackOnlyOnExplicitRead() {
        long id = Thread.currentThread().threadId();
        var rows = DiagnosticsResource.threads(null);
        assertTrue(rows.stream().allMatch(row -> row.frames().isEmpty()));
        assertTrue(rows.stream().anyMatch(row -> row.id() == id));
        var detail = DiagnosticsResource.threads(id);
        assertEquals(1,detail.size());
        assertFalse(detail.get(0).frames().isEmpty());
        assertTrue(DiagnosticsResource.threads(Long.MAX_VALUE).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> DiagnosticsResource.threads(0L));
    }

    @Test void faultInOneDetectorDoesNotProduceAnAllClear() throws Exception {
        var broken = mock(TamperDetectionService.class);
        when(broken.getDisplayName()).thenReturn("unavailable");
        when(broken.getTamperStatus()).thenThrow(new IllegalStateException());
        var open = mock(TamperDetectionService.class);
        when(open.getDisplayName()).thenReturn("open");
        when(open.getTamperStatus()).thenReturn(new TamperStatus(true,Map.of()));
        var rows = ProtectionResource.sensors(List.of(broken,open));
        assertNull(rows.get(0).tampered());
        assertTrue(rows.get(1).tampered());
        verify(open, never()).resetTamperStatus();
    }

    @Test void systemInterfaceAndAccessPointFieldsAreExplicitProjections() {
        var channel = WifiChannel.builder(36,5180).withRadarDetection(true).build();
        var ap = WifiAccessPoint.builder().withChannel(channel).withSsid("Fixture")
                .withHardwareAddress(new byte[]{0,1,2,3,4,5}).withSignalStrength(-63).withSignalQuality(74).build();
        var status = WifiInterfaceStatus.builder().withInterfaceId("radio0").withInterfaceName("wlab")
                .withCountryCode("CN").withWifiChannels(List.of(channel)).withAvailableWifiAccessPoints(List.of(ap)).build();
        assertEquals("CN", NetworkResource.describe(status).get("country"));
        assertEquals("00:01:02:03:04:05",NetworkResource.accessPoint(ap).mac());
        assertEquals(5180,NetworkResource.accessPoint(ap).channel().frequency());
        assertEquals(Boolean.TRUE,NetworkResource.channel(channel).radar());
        assertNull(NetworkResource.channel(channel).passive());
    }

    @Test void wifiVerificationIsBoundedAndDoesNotAllowAnUnsecuredFallback() {
        var input = Operation.parse("{\"ssid\":\"qa\",\"security\":\"WPA3\",\"passphrase\":\"only-in-unit-test\"}",256);
        assertEquals("qa",NetworkResource.credentials(input).getSSID());
        input.addProperty("ssid", "网".repeat(11));
        assertThrows(IllegalArgumentException.class, () -> NetworkResource.credentials(input));
        input.addProperty("ssid","qa");
        input.addProperty("security","NONE");
        assertThrows(IllegalArgumentException.class, () -> NetworkResource.credentials(input));
    }

    private ContainerInstanceDescriptor container(String key,boolean managed) {
        return ContainerInstanceDescriptor.builder().setContainerName("sample").setContainerID(key)
                .setFrameworkManaged(managed).setContainerImage("test").setContainerImageTag("one")
                .setContainerPorts(List.of()).setContainerState(ContainerState.ACTIVE).build();
    }

    @Test void staleManagedAndAmbiguousContainerRowsDoNotDispatch() throws Exception {
        var service = mock(ContainerOrchestrationService.class);
        var command = Operation.parse("{\"id\":\"a\",\"name\":\"sample\",\"action\":\"stop\",\"state\":\"ACTIVE\"}",256);
        when(service.listContainerDescriptors()).thenReturn(List.of(container("a",true)));
        assertEquals(403, assertThrows(Operation.Rejected.class, () -> Workloads.change(service,command)).status);
        when(service.listContainerDescriptors()).thenReturn(List.of(container("b",false)));
        assertEquals(409, assertThrows(Operation.Rejected.class, () -> Workloads.change(service,command)).status);
        when(service.listContainerDescriptors()).thenReturn(List.of(container("a",false),container("b",false)));
        assertThrows(Operation.Rejected.class, () -> Workloads.change(service,command));
        verify(service,never()).stopContainer(anyString());
        when(service.listContainerDescriptors()).thenReturn(List.of(container("a",false)));
        Workloads.change(service,command);
        verify(service).stopContainer("a");
        command.addProperty("action","start");
        assertThrows(Operation.Rejected.class, () -> Workloads.change(service,command));
        verify(service, never()).startContainer(anyString());
    }

    @Test void deletionRequiresAnUnambiguousUnusedImage() throws Exception {
        var service = mock(ContainerOrchestrationService.class);
        var image = ImageInstanceDescriptor.builder().setImageId("fixed").setImageName("test").setImageTag("one")
                .setImageArch("arm64").setimageSize(2048L).setImageAuthor("qa").setImageLabels(Map.of()).build();
        var command = Operation.parse("{\"id\":\"fixed\",\"name\":\"test\",\"tag\":\"one\",\"action\":\"delete\"}",128);
        when(service.listImageInstanceDescriptors()).thenReturn(List.of(image,image));
        assertThrows(Operation.Rejected.class, () -> Workloads.change(service,command));
        when(service.listImageInstanceDescriptors()).thenReturn(List.of(image));
        when(service.listContainerDescriptors()).thenReturn(List.of(container("qa",false)));
        assertThrows(Operation.Rejected.class, () -> Workloads.change(service,command));
        verify(service,never()).deleteImage(anyString());
        when(service.listContainerDescriptors()).thenReturn(List.of());
        Workloads.change(service,command);
        verify(service).deleteImage("fixed");
    }

    @Test void incompleteReceiptAndCallerProvidedOperatorAreRejected() {
        var incomplete = Map.of("bound","true","legacyIdentity","false","canEnroll","false","recoveryRequired","false");
        assertThrows(Operation.Rejected.class, () -> RemoteResource.project(incomplete,true));
        assertThrows(Operation.Rejected.class, () -> RemoteResource.directory("partial",null));
        assertThrows(Operation.Rejected.class, () -> RemoteResource.directory("/opt/a","/opt/b"));
        assertEquals(Path.of("/opt/a"),RemoteResource.directory("/opt/a","/opt/a/"));
        var input = Operation.parse("{\"action\":\"enable\",\"revision\":\"abc\",\"enabled\":true,\"operator\":\"fake\"}",256);
        assertThrows(IllegalArgumentException.class, () -> RemoteResource.submit(input,"operator",null,null));
    }

    @Test void projectionAndAssociationNeverAdoptUnmatchedIdentities() throws Exception {
        var status = Map.of("bound","false","canEnroll","true","legacyIdentity","false","recoveryRequired","false",
                "extra","not public");
        assertFalse(RemoteResource.project(status,true).containsKey("extra"));
        var req = new JsonObject();
        req.addProperty("action","associate");
        req.addProperty("context",UUID.randomUUID().toString());
        req.addProperty("request",UUID.randomUUID().toString());
        req.addProperty("gateway","fixture");
        req.addProperty("publicKeySha256","a".repeat(64));
        Files.setPosixFilePermissions(folder, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        var stores = new RemoteResource.Stores(folder,null,"operator");
        assertThrows(Operation.Rejected.class, () -> RemoteResource.submit(req,"operator",null,stores));
        assertNull(stores.context.read());
    }
}
