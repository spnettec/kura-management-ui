/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.log.LogProvider;
import org.eclipse.kura.system.SystemService;

/** Kura device log reader. File and journal paths originate only in trusted local configuration. */
@Path("/local/v1/logs")
@Produces(MediaType.APPLICATION_JSON)
public final class LogResource {
    IdentityService identities;
    SystemService system;
    private final Map<LogProvider,Source> sources = new IdentityHashMap<>();
    private final Semaphore reading = new Semaphore(4);
    private final Semaphore downloading = new Semaphore(1);

    private record Source(String pid, Object file, LogPages.Events events) {}
    record Info(String pid, Long fileBytes) {}

    synchronized void bindLog(LogProvider provider, Map<String,Object> properties) {
        if (!(properties.get("kura.service.pid") instanceof String pid) || pid.isBlank()) return;
        var source = new Source(pid,properties.get("logFilePath"),new LogPages.Events());
        provider.registerLogListener(source.events());
        sources.put(provider,source);
    }

    synchronized void unbindLog(LogProvider provider) {
        var previous = sources.remove(provider);
        if (previous != null) provider.unregisterLogListener(previous.events());
    }

    synchronized void updateLog(LogProvider provider, Map<String,Object> properties) {
        unbindLog(provider);
        bindLog(provider,properties);
    }

    private synchronized Map<String,Source> snapshot() {
        var result = new TreeMap<String,Source>();
        for (var source : sources.values()) result.putIfAbsent(source.pid(),source);
        return result;
    }

    @GET @Path("sources")
    public Response sources(@Context HttpServletRequest request, @Context SecurityContext context) {
        try {
            permitted(request,context,identities,"kura.device");
            var roots = LogFiles.roots(system.getProperties());
            var preferred = system.getDefaultLogManager().orElse("filesystem-kura-log");
            var available = new ArrayList<Info>();
            for (var source : snapshot().values()) {
                var path = LogFiles.file(source.file(),roots);
                available.add(new Info(source.pid(),LogFiles.size(path)));
            }
            available.sort(Comparator.comparing(info -> !info.pid().equals(preferred)));
            return json(200,Map.of("sources",available,"maxPage",LogPages.MAX_COUNT,"eventCapacity",LogPages.MAX_EVENTS));
        } catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        catch (RuntimeException e) { return error(503,"LOG_UNAVAILABLE"); }
    }

    /** Capture the runtime log boundary before applying a change, without returning prior entries. */
    @GET @Path("position")
    public Response position(@Context HttpServletRequest request, @Context SecurityContext context) {
        try { permitted(request,context,identities,"kura.device"); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if (!reading.tryAcquire()) return error(429,"BUSY");
        try {
            var registered = snapshot();
            var source = registered.get("filesystem-kura-log");
            if (source == null) source = registered.get(system.getDefaultLogManager().orElse(""));
            if (source == null || source.pid().equals("filesystem-kura-audit-log")) return error(404,"LOG_SOURCE");
            var file = LogFiles.file(source.file(),LogFiles.roots(system.getProperties()));
            var query = LogPages.Request.position();
            boolean readable = LogFiles.size(file) != null;
            var page = readable ? LogPages.file(file,query) : source.events().page(query);
            return json(200,Map.of("pid",source.pid(),"mode",readable ? "file" : "provider","after",page.after()));
        } catch (LogPages.Changed e) { return error(409,"LOG_CHANGED"); }
        catch (IOException | RuntimeException e) { return error(503,"LOG_UNAVAILABLE"); }
        finally { reading.release(); }
    }

    @GET @Path("lines")
    public Response lines(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("pid") String pid, @QueryParam("mode") String mode,
            @QueryParam("before") String before, @QueryParam("after") String after,
            @DefaultValue("200") @QueryParam("limit") int limit) {
        try { permitted(request,context,identities,"kura.device"); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if (pid == null || !("file".equals(mode) || "provider".equals(mode))) return error(400,"INVALID_ARGUMENT");
        if (!reading.tryAcquire()) return error(429,"BUSY");
        try {
            var query = new LogPages.Request(before,after,limit);
            var source = snapshot().get(pid);
            if (source == null) return error(404,"LOG_SOURCE");
            if ("provider".equals(mode)) return json(200,source.events().page(query));
            var file = LogFiles.file(source.file(),LogFiles.roots(system.getProperties()));
            if (file == null) return error(404,"LOG_SOURCE");
            return json(200,LogPages.file(file,query));
        } catch (LogPages.Changed e) { return error(409,"LOG_CHANGED"); }
        catch (IllegalArgumentException e) { return error(400,"INVALID_ARGUMENT"); }
        catch (IOException | RuntimeException e) { return error(503,"LOG_UNAVAILABLE"); }
        finally { reading.release(); }
    }

    @GET @Path("download") @Produces("application/zip")
    public Response download(@Context HttpServletRequest request, @Context SecurityContext context) {
        String user;
        try { user = permitted(request,context,identities,"kura.device"); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if (!downloading.tryAcquire()) return error(429,"BUSY");
        try {
            var download = new LogArchive().build(system.getProperties());
            audit(user,"LOG_DOWNLOAD","READY");
            return Response.ok((StreamingOutput)output -> {
                try (var input = download.input()) { input.transferTo(output); }
            }, "application/zip").header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff")
                    .header("Content-Disposition","attachment; filename=\"Kura_Logs.zip\"")
                    .header("Content-Length",download.length()).header("X-Kura-Journal",download.kura())
                    .header("X-System-Journal",download.system()).header("X-Skipped-Logs",download.skipped()).build();
        } catch (LogArchive.TooLarge e) {
            audit(user,"LOG_DOWNLOAD","TOO_LARGE");
            return error(413,"LOG_ARCHIVE_SIZE");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(503,"LOG_UNAVAILABLE");
        } catch (IOException | RuntimeException e) {
            audit(user,"LOG_DOWNLOAD","UNAVAILABLE");
            return error(503,"LOG_UNAVAILABLE");
        } finally { downloading.release(); }
    }
}
