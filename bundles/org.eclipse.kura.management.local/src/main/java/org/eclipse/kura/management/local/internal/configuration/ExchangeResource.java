/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.io.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;

import com.google.gson.Gson;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.core.configuration.snapshot.SnapshotImportService;

/** Legacy file endpoints are optional and separate from ordinary one-component editing. */
@Path("/local/v1/exchange")
@RolesAllowed("kura.admin")
public final class ExchangeResource {
    static final int LIMIT = 48 * 1024 * 1024;
    private final RemoteExchange remote = new RemoteExchange(this);
    public Response remote(com.google.gson.JsonObject request, boolean apply) {
        return remote.handle(request, apply);
    }

    ComponentLifecycle components;
    SnapshotFiles files;
    SnapshotImportService importer;

    record Download(String scope, String format, String snapshot, List<String> pids, String pid) {}

    private static final class Bounded extends FilterInputStream {
        int left;
        Bounded(InputStream input, int left) { super(input); this.left = left; }
        @Override public int read() throws IOException {
            int b = super.read();
            if (b >= 0 && --left < 0) throw new SnapshotFiles.TooLarge();
            return b;
        }
        @Override public int read(byte[] data, int start, int n) throws IOException {
            int read = super.read(data,start, Math.min(left+1,n));
            if (read > 0 && (left -= read)<0) throw new SnapshotFiles.TooLarge();
            return read;
        }
        @Override public long skip(long n) { return 0; }
    }

    @GET @Path("selection") @Produces(MediaType.APPLICATION_JSON)
    public Response selection(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("snapshot") Long snapshot) {
        try { components.admin(request,context); }
        catch (SecurityException denied) { return error(403,"FORBIDDEN"); }
        return selection(snapshot, null);
    }

    Response selection(Long snapshot, Set<String> allowed) {
        if (snapshot == null || snapshot < 0) return error(400,"INVALID_ARGUMENT");
        if (!files.transfer.tryAcquire()) return error(429,"BUSY");
        try {
            if (!components.configuration.getSnapshots().contains(snapshot)) return error(404,"NOT_FOUND");
            var plan = new SnapshotPlan(components);
            var pids = new TreeSet<String>();
            var portable = new TreeSet<String>();
            for (var component : components.configuration.getSnapshot(snapshot)) {
                String pid = component.getPid();
                if (!ComponentResource.valid(pid) || allowed != null && !allowed.contains(pid)) continue;
                check(pids.add(pid), "DUPLICATE_PID");
                if (component.getConfigurationProperties() != null && plan.portable(component)) portable.add(pid);
            }
            return json(200, Map.of("snapshot", snapshot.toString(), "pids", pids, "portable", portable));
        } catch (Exception ex) { return failure(ex); }
        finally { files.transfer.release(); }
    }

    @POST @Path("download") @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response download(@Context HttpServletRequest request, @Context SecurityContext context, String body) {
        String user;
        try { user = components.admin(request,context); }
        catch (SecurityException denied) { return error(403,"FORBIDDEN"); }
        return download(user, body, null);
    }

    Response download(String user, String body, Set<String> allowed) {
        if (body == null || body.length() > 512 * 1024) return error(400,"INVALID_ARGUMENT");
        if (!files.transfer.tryAcquire()) return error(429,"BUSY");
        String result = "failed";
        try {
            var cmd = new Gson().fromJson(WireDocument.parse(body), Download.class);
            check(cmd != null && valid(cmd.scope(),cmd.format()), "INVALID_ARGUMENT");
            StreamingOutput data;
            if ("channels".equals(cmd.scope())) {
                check(ComponentResource.valid(cmd.pid()), "INVALID_PID");
                if (allowed != null && !allowed.contains(cmd.pid())) return error(403,"FORBIDDEN");
                var asset = components.revisions.readRevision(cmd.pid()).configuration();
                var bytes = schema(asset).export(asset.getConfigurationProperties());
                data = out -> out.write(bytes);
            } else {
                List<ComponentConfiguration> selected;
                if ("device".equals(cmd.scope())) {
                    long id = Long.parseLong(cmd.snapshot());
                    if (!components.configuration.getSnapshots().contains(id)) return error(404,"NOT_FOUND");
                    Set<String> pids = cmd.pids() == null ? Set.of() : new LinkedHashSet<>(cmd.pids());
                    check((cmd.pids() == null || !pids.isEmpty()) && pids.size() <= 4096 && pids.stream().allMatch(ComponentResource::valid)
                            && (cmd.pids() == null || pids.size() == cmd.pids().size()), "INVALID_SELECTION");
                    if (allowed != null && !allowed.containsAll(pids)) return error(403,"FORBIDDEN");
                    var all = components.configuration.getSnapshot(id);
                    if (allowed != null) all = all.stream().filter(c -> allowed.contains(c.getPid())).toList();
                    if (!pids.isEmpty()) all = all.stream().filter(c -> pids.contains(c.getPid())).toList();
                    selected = SnapshotFiles.projection(all,null);
                    check(!selected.isEmpty() && (pids.isEmpty() || pids.size() == selected.size()), "INVALID_SELECTION");
                } else selected = wires();
                if (allowed != null && selected.stream().anyMatch(c -> !allowed.contains(c.getPid()))) {
                    return error(403,"FORBIDDEN");
                }
                var bytes = files.encode(selected,cmd.format(), allowed == null ? SnapshotFiles.LIMIT : LIMIT);
                data = bytes::writeTo;
            }
            result = "exported";
            return Response.ok(data,MediaType.APPLICATION_OCTET_STREAM)
                    .header("Content-Disposition","attachment; filename=\"" + cmd.scope() + "." + cmd.format() + "\"")
                    .header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").build();
        } catch (SnapshotFiles.TooLarge full) { return error(413,"RESOURCE_EXHAUSTED"); }
        catch (Exception ex) { return failure(ex); }
        finally { files.transfer.release(); audit(user,"exchange.download",result); }
    }

    private List<ComponentConfiguration> wires() throws KuraException {
        var service = components.configuration;
        long before = latest(service);
        var read = components.revisions.readRevision(GRAPH);
        var graph = new WireDocument((String)read.configuration().getConfigurationProperties().get("WireGraph"));
        Set<String> ids = new LinkedHashSet<>(graph.pids());
        var result = new ArrayList<ComponentConfiguration>();
        for (String pid : graph.pids()) {
            var config = service.getComponentConfiguration(pid);
            check(config != null, "INCOMPLETE_GRAPH");
            if (WIRE_ASSET.equals(factory(config))) {
                var driver = config.getConfigurationProperties().get(DRIVER);
                check(driver instanceof String id && ComponentResource.valid(id), "MISSING_DRIVER");
                ids.add((String)driver);
            }
            result.addAll(SnapshotFiles.projection(List.of(config),null));
        }
        for (String pid : ids) {
            if (graph.pids().contains(pid)) continue;
            var driver = service.getComponentConfiguration(pid);
            check(driver != null, "MISSING_DRIVER");
            result.addAll(SnapshotFiles.projection(List.of(driver),null));
        }
        result.addAll(SnapshotFiles.projection(List.of(read.configuration()),null));
        check(result.size() == ids.size()+1, "INCOMPLETE_GRAPH");
        if (before != latest(service) || !read.revision().equals(components.revisions.readRevision(GRAPH).revision())) {
            throw new Invalid(409,"CONFLICT");
        }
        return result;
    }

    private static boolean valid(String scope, String format) {
        return ("device".equals(scope) || "wires".equals(scope)) && ("xml".equals(format) || "json".equals(format))
                || "channels".equals(scope) && "csv".equals(format);
    }

    private LegacyChannels schema(ComponentConfiguration asset) throws Exception {
        check(Set.of(ASSET,WIRE_ASSET).contains(factory(asset)), "NOT_ASSET");
        String driver = (String)asset.getConfigurationProperties().get(DRIVER);
        check(ComponentResource.valid(driver),"MISSING_DRIVER");
        return LegacyChannels.forDriver(components.context,driver);
    }

    @POST @Path("import") @Consumes(MediaType.APPLICATION_OCTET_STREAM) @Produces(MediaType.APPLICATION_JSON)
    public Response upload(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("scope") String scope, @QueryParam("format") String format, @QueryParam("pid") String pid,
            @QueryParam("emptyStrings") boolean emptyStrings, @QueryParam("replace") boolean replace,
            @QueryParam("inspect") boolean inspect,
            @HeaderParam("X-Selection") String selection,
            @HeaderParam("X-Operation-Id") String id, @HeaderParam("X-Preview") String fingerprint, InputStream body) {
        String user;
        try { user = components.admin(request,context); }
        catch (SecurityException denied) { return error(403,"FORBIDDEN"); }
        if (request.getHeader("Content-Encoding") != null) return error(400,"INVALID_ARGUMENT");
        return process(user, scope, format, pid, emptyStrings, replace, inspect, selection, id, fingerprint,
                body, request.getContentLengthLong(), null);
    }

    Response process(String user, String scope, String format, String pid, boolean emptyStrings, boolean replace,
            boolean inspect, String selection, String id, String fingerprint, InputStream body, long length,
            Set<String> allowed) {
        if (!valid(scope,format) || body == null
                || inspect && (id != null || fingerprint != null || selection != null || !"device".equals(scope))
                || selection != null && !"device".equals(scope)
                || (replace || emptyStrings) && !"channels".equals(scope)) return error(400,"INVALID_ARGUMENT");
        int limit = "channels".equals(scope) ? LegacyChannels.LIMIT : LIMIT;
        if (length > limit) return error(413,"RESOURCE_EXHAUSTED");
        if (!files.transfer.tryAcquire()) return error(429,"BUSY");
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var key : List.of(scope,format,Objects.toString(pid,""),Boolean.toString(emptyStrings), Boolean.toString(replace),
                    Objects.toString(selection,""))) feed(digest,key);
            var stream = new DigestInputStream(new Bounded(body,limit),digest);
            var plan = new ChangePlan(components.revisions,latest(components.configuration));
            if ("channels".equals(scope)) {
                check(ComponentResource.valid(pid), "INVALID_PID");
                if (allowed != null && !allowed.contains(pid)) return error(403,"FORBIDDEN");
                var asset = plan.read(pid).configuration();
                var schema = schema(asset);
                plan.read((String)asset.getConfigurationProperties().get(DRIVER));
                schema.plan(plan,pid,asset.getConfigurationProperties(),stream.readAllBytes(),emptyStrings,replace);
            } else {
                LegacySnapshot archive;
                try { archive = LegacySnapshot.read(stream,format); }
                catch (Invalid | SnapshotFiles.TooLarge known) { throw known; }
                catch (Exception invalid) { throw new Invalid(422, "INVALID_FILE"); }
                var planner = new SnapshotPlan(components);
                if (inspect) {
                    // A partial import must remain possible even when the full file requires
                    // an absent instance (e.g. the first driver of its kind on this site).
                    audit(user, "exchange.contents", "read");
                    return json(200, planner.contents(archive));
                }
                if (allowed != null) {
                    int index = 0;
                    if (selection != null) check(selection.length() == archive.entries.size(), "INVALID_SELECTION");
                    for (String key : archive.entries.keySet()) {
                        if ((selection == null || selection.charAt(index) == '1') && !allowed.contains(key)) {
                            return error(403,"FORBIDDEN");
                        }
                        index++;
                    }
                }
                planner.prepare(plan,archive,"wires".equals(scope),selection);
            }
            if (allowed != null && (!allowed.containsAll(plan.guards.keySet()) || !plan.deleting.isEmpty()
                    || !plan.creations.isEmpty() || plan.updates.stream().anyMatch(c -> !allowed.contains(c.getPid())))) {
                return error(403,"FORBIDDEN");
            }
            return plan.finish(user, HexFormat.of().formatHex(digest.digest()), id, fingerprint, importer, components.receipts);
        } catch (SnapshotFiles.TooLarge full) { return error(413,"RESOURCE_EXHAUSTED"); }
        catch (Exception ex) {
            audit(user,"exchange.import","rejected");
            return failure(ex);
        } finally { files.transfer.release(); }
    }
}
