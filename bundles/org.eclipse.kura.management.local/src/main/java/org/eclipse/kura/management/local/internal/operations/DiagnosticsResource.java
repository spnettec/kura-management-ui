// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.operations.Operation.*;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.net.NetworkInterface;
import java.util.*;
import java.util.function.Supplier;

import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.position.PositionService;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.watchdog.WatchdogService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;

@Path("/local/v1/diagnostics")
@Produces(MediaType.APPLICATION_JSON)
public final class DiagnosticsResource {
    IdentityService identities;
    SystemService system;
    volatile org.eclipse.kura.system.SystemAdminService systemAdmin;
    volatile org.eclipse.kura.container.orchestration.ContainerOrchestrationService workloads;
    private final java.util.concurrent.Semaphore changing = new java.util.concurrent.Semaphore(1);
    volatile PositionService position;
    volatile WatchdogService watchdog;

    private static Object read(Supplier<?> source) {
        try { return source.get(); }
        catch (Exception | LinkageError unavailable) { return null; }
    }

    record SystemMemory(long totalKiB, long availableKiB) {}

    // SystemService.getTotalMemory()/getFreeMemory() report the Java heap in this runtime.
    private static SystemMemory systemMemory() {
        try (var input = Files.newInputStream(java.nio.file.Path.of("/proc/meminfo"))) {
            var bytes = input.readNBytes(65537);
            if (bytes.length > 65536) return null;
            return parseMemory(new String(bytes, StandardCharsets.US_ASCII));
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    static SystemMemory parseMemory(String info) {
        long total = -1, available = -1;
        for (String line : info.split("\n")) {
            boolean capacity = line.startsWith("MemTotal:");
            if (!capacity && !line.startsWith("MemAvailable:")) continue;
            String[] fields = line.trim().split("\\s+");
            if (fields.length != 3 || !fields[2].equals("kB") || !fields[1].matches("[0-9]{1,15}")) return null;
            if (!fields[0].equals(capacity ? "MemTotal:" : "MemAvailable:")) return null;
            if ((capacity ? total : available) >= 0) return null;
            if (capacity) total = Long.parseLong(fields[1]);
            else available = Long.parseLong(fields[1]);
        }
        return total > 0 && available >= 0 && available <= total ? new SystemMemory(total, available) : null;
    }

    static Map<String,Object> watchdogInfo(WatchdogService service) {
        var status = service.getWatchdogStatus();
        var data = new LinkedHashMap<String,Object>();
        data.put("state",status.getState().name());
        data.put("open",status.isDeviceOpen());
        data.put("device",status.getDevicePath().orElse(null));
        data.put("refreshMs",status.getRefreshIntervalMs());
        data.put("lastRefresh",status.getLastRefreshTime().map(Object::toString).orElse(null));
        data.put("failure",status.getFailureReason().orElse(null));
        return data;
    }

    private static Object location(PositionService service) {
        var fix = service.getPosition();
        double lat = Math.toDegrees(fix.getLatitude().getValue());
        double lon = Math.toDegrees(fix.getLongitude().getValue());
        if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)) return null;
        return Map.of("latitude",lat,"longitude",lon,"altitude",Objects.toString(fix.getAltitude(),""));
    }

    record InterfaceInfo(String name,boolean up,List<String> addresses) {}
    static List<InterfaceInfo> interfaces() {
        var result = new ArrayList<InterfaceInfo>();
        try {
            for (var network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isLoopback()) result.add(new InterfaceInfo(network.getName(),network.isUp(),
                        network.getInterfaceAddresses().stream().map(a -> a.getAddress().getHostAddress()
                                + "/" + a.getNetworkPrefixLength()).toList()));
            }
        } catch (java.net.SocketException unavailable) { throw new Rejected(503,"UNAVAILABLE"); }
        return result;
    }

    @GET @Path("status")
    public Response status(@Context HttpServletRequest req, @Context SecurityContext sec) {
        return run(req,sec,identities,DEVICE,null,user -> {
            Map<String,Object> result = new LinkedHashMap<>();
            var runtime = Runtime.getRuntime();
            result.put("uptimeMs",ManagementFactory.getRuntimeMXBean().getUptime());
            result.put("heapUsed",runtime.totalMemory()-runtime.freeMemory());
            result.put("heapCommitted",runtime.totalMemory());
            result.put("heapMax",runtime.maxMemory());
            result.put("threads",ManagementFactory.getThreadMXBean().getThreadCount());
            result.put("os",read(system::getOsName));
            result.put("osVersion",read(system::getOsVersion));
            result.put("arch",read(system::getOsArch));
            result.put("firmware",read(system::getFirmwareVersion));
            result.put("device",read(system::getDeviceName));
            result.put("kura",read(system::getKuraVersion));
            result.put("topChannel",read(system::getKuraWifiTopChannel));
            result.put("systemUptimeMs",read(() -> Long.parseLong(systemAdmin.getUptime())));
            result.put("processors",read(system::getNumberOfProcessors));
            result.put("javaVersion",read(system::getJavaVersion));
            result.put("vendor",read(system::getJavaVendor));
            var properties = read(system::getProperties);
            if (properties instanceof Properties values) {
                for (var key : List.of(SystemService.KEY_JAVA_VM_NAME,SystemService.KEY_JAVA_VM_VERSION,
                        SystemService.KEY_OSGI_FW_NAME,SystemService.KEY_OSGI_FW_VERSION)) {
                    result.put(key,values.getProperty(key));
                }
            }
            result.put("model",read(system::getModelName));
            result.put("modelId",read(system::getModelId));
            result.put("serial",read(system::getSerialNumber));
            result.put("part",read(system::getPartNumber));
            result.put("bios",read(system::getBiosVersion));
            result.put("mac",read(system::getPrimaryMacAddress));
            result.put("internet",read(() -> system.getInternetConnectionStatus().toString()));
            result.put("systemMemory",read(DiagnosticsResource::systemMemory));
            result.put("interfaces",read(DiagnosticsResource::interfaces));
            result.put("watchdog",read(() -> watchdogInfo(watchdog)));
            result.put("position",read(() -> location(position)));
            return result;
        });
    }

    @GET @Path("containers")
    public Response containers(@Context HttpServletRequest request, @Context SecurityContext security) {
        return run(request, security, identities, DEVICE, null, user -> Workloads.containers(workloads));
    }

    @GET @Path("images")
    public Response images(@Context HttpServletRequest request, @Context SecurityContext security) {
        return run(request, security, identities, DEVICE, null, user -> Workloads.images(workloads));
    }

    @POST @Path("workloads") @Consumes(MediaType.APPLICATION_JSON)
    public Response change(@Context HttpServletRequest request, @Context SecurityContext security, String body) {
        return run(request, security, identities, ADMIN, "workloads.change", user -> {
            var input = parse(body, 4096);
            if (!changing.tryAcquire()) throw new Rejected(429, "BUSY");
            try { return Workloads.change(workloads, input); }
            finally { changing.release(); }
        });
    }

    record ThreadItem(long id,String name,String group,String state,int priority,boolean daemon,String loader,
            List<String> frames) {}

    static List<ThreadItem> threads(Long selected) {
        if (selected != null) require(selected > 0);
        var result = new ArrayList<ThreadItem>();
        Thread.getAllStackTraces().forEach((thread, trace) -> {
            if (selected != null && thread.threadId() != selected) return;
            var group = thread.getThreadGroup();
            var cl = thread.getContextClassLoader();
            result.add(new ThreadItem(thread.threadId(),thread.getName(),group != null ? group.getName() : "",
                    thread.getState().name(),thread.getPriority(),thread.isDaemon(),
                    cl == null ? "bootstrap" : cl.getClass().getName(),
                    selected == null ? List.of() : Arrays.stream(trace).limit(128).map(Object::toString).toList()));
        });
        result.sort(Comparator.comparingLong(ThreadItem::id));
        return result;
    }

    @GET @Path("threads")
    public Response threads(@Context HttpServletRequest req, @Context SecurityContext sec,@QueryParam("id") Long id) {
        return run(req,sec,identities,DEVICE,null,user -> Map.of("threads",threads(id)));
    }
}
