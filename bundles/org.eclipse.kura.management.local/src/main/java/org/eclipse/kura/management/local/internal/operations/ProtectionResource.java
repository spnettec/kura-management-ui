// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.operations.Operation.*;
import static org.eclipse.kura.management.local.internal.LocalRequest.allowed;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.security.SecurityService;
import org.eclipse.kura.security.ThreatManagerService;
import org.eclipse.kura.security.tamper.detection.TamperDetectionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;

@Path("/local/v1/protection")
@Produces(MediaType.APPLICATION_JSON)
public final class ProtectionResource {
    IdentityService identities;
    volatile SecurityService security;
    volatile ThreatManagerService threats;
    volatile List<TamperDetectionService> detectors = List.of();
    static final String MAINTENANCE = "kura.maintenance";
    private final Semaphore changing = new Semaphore(1);

    record Sensor(String name,Boolean tampered,Map<String,String> properties) {}
    static List<Sensor> sensors(List<TamperDetectionService> services) {
        var result = new ArrayList<Sensor>();
        for (var service : services) {
            try {
                var status = service.getTamperStatus();
                var values = new TreeMap<String,String>();
                status.getProperties().forEach((key,value) -> values.put(key,Objects.toString(value.getValue(),"")));
                result.add(new Sensor(service.getDisplayName(),status.isDeviceTampered(),values));
            } catch (Exception e) {
                result.add(new Sensor(service.getDisplayName(),null,Map.of()));
            }
        }
        return result;
    }

    @GET @Path("status")
    public Response status(@Context HttpServletRequest req,@Context SecurityContext sec) {
        return run(req,sec,identities,MAINTENANCE,null,user -> {
            var service = security;
            var data = new LinkedHashMap<String,Object>();
            data.put("available",service!=null);
            data.put("admin",allowed(identities,user,ADMIN));
            data.put("debug",service != null ? service.isDebugEnabled() : null);
            data.put("threatManager",threats!=null);
            data.put("sensors",sensors(detectors));
            return data;
        });
    }

    @POST @Path("apply") @Consumes(MediaType.APPLICATION_JSON)
    public Response apply(@Context HttpServletRequest req,@Context SecurityContext sec,String body) {
        return run(req,sec,identities,MAINTENANCE,"SECURITY_MAINTENANCE",user -> {
            var input = parse(body,512);
            keys(input,"action","confirm");
            require(bool(input,"confirm"));
            var action = id(input,"action");
            if (!changing.tryAcquire()) throw new Rejected(429,"BUSY");
            try {
                if ("resetTamper".equals(action)) {
                    var current = detectors;
                    if (current.isEmpty()) throw new Rejected(503,"SERVICE_UNAVAILABLE");
                    for (var service : current) service.resetTamperStatus();
                } else {
                    if (!allowed(identities,user,ADMIN)) throw new SecurityException();
                    if ("reloadPolicy".equals(action)) present(security).reloadSecurityPolicyFingerprint();
                    else if ("reloadCommandLine".equals(action)) present(security).reloadCommandLineFingerprint();
                    else throw new IllegalArgumentException();
                }
                return Map.of("completed",action);
            } finally { changing.release(); }
        });
    }
}
