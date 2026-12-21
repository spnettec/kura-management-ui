// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import java.util.*;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.identity.IdentityService;
import org.osgi.framework.BundleContext;
import org.osgi.service.metatype.MetaTypeService;

/** Same OSGi 32px icon as the old component view, loaded for one selected item only. */
@Path("/local/v1/icons")
@Produces(MediaType.APPLICATION_JSON)
public final class IconResource {
    IdentityService identities;
    volatile MetaTypeService metadata;
    BundleContext context;
    void activate(BundleContext context) { this.context=context; }

    @GET @RolesAllowed("configuration")
    public Response icon(@Context HttpServletRequest request,@Context SecurityContext security,
            @QueryParam("pid") String pid,@QueryParam("factory") String factory) {
        try { principal(request,security); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if ((pid==null)==(factory==null)) return error(400,"INVALID_ARGUMENT");
        final String name = pid==null?factory:pid;
        if (name.isBlank() || name.length()>512 || name.codePoints().anyMatch(Character::isISOControl))
            return error(400,"INVALID_ARGUMENT");
        var service=metadata;
        if (service!=null) for (var bundle : context.getBundles()) {
            try {
                var info=service.getMetaTypeInformation(bundle);
                if (info==null) continue;
                var keys=pid==null?info.getFactoryPids():info.getPids();
                if (keys==null || !Arrays.asList(keys).contains(name)) continue;
                var definition=info.getObjectClassDefinition(name,null);
                if (definition==null) continue;
                try (var stream=definition.getIcon(32)) {
                    String icon=BrandingServlet.image(stream,65536);
                    if (icon!=null) return json(200,Map.of("image",icon));
                }
            } catch (Exception | LinkageError absent) { /* Optional metadata sources may disappear. */ }
        }
        return json(200,Map.of());
    }
}
