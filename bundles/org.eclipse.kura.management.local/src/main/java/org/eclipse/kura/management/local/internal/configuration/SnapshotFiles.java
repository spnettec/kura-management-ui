/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonToken;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.core.configuration.XmlComponentConfigurations;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import org.eclipse.kura.marshalling.Marshaller;
import org.eclipse.kura.marshalling.Unmarshaller;
import org.eclipse.kura.rest.configuration.api.ComponentConfigurationDTO;
import org.eclipse.kura.rest.configuration.api.DTOUtil;

/** Administrative configuration exchange. No path argument, temp file, bulk update or credential restore. */
@Path("/local/v1/snapshot/files")
public final class SnapshotFiles {
    static final int LIMIT = 24 * 1024 * 1024;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    final Semaphore transfer = new Semaphore(1);
    ConfigurationService configuration;
    IdentityService identities;
    Marshaller writer;
    Unmarshaller parser;

    record Part(String pid, Map<String,Object> properties, ComponentConfiguration metadata) implements ComponentConfiguration {
        @Override public String getPid() { return pid; }
        @Override public OCD getDefinition() { return metadata == null ? null : metadata.getDefinition(); }
        @Override public OCD getLocalizedDefinition(String locale) { return metadata == null ? null : metadata.getLocalizedDefinition(locale); }
        @Override public Map<String,Object> getConfigurationProperties() { return properties; }
        @Override public String toString() { return "Snapshot component"; }
    }

    static final class TooLarge extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
    private static final class LimitedInput extends FilterInputStream {
        private int left = LIMIT;
        LimitedInput(InputStream source) { super(source); }
        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0 && --left < 0) { throw new TooLarge(); }
            return value;
        }
        @Override public int read(byte[] array, int offset, int length) throws IOException {
            int count = super.read(array, offset, Math.min(length, left + 1));
            if (count > 0 && (left -= count) < 0) { throw new TooLarge(); }
            return count;
        }
        @Override public long skip(long length) throws IOException {
            long count = super.skip(Math.min(length, (long) left + 1));
            if ((left -= (int) count) < 0) { throw new TooLarge(); }
            return count;
        }
    }
    private static final class BoundedOutput extends ByteArrayOutputStream {
        private final int maximum;
        BoundedOutput(int maximum) { this.maximum = maximum; }
        private boolean overflow;
        boolean completeXml() {
            byte[] end = "</esf:configurations>".getBytes(StandardCharsets.UTF_8);
            int last = count;
            while (last > 0 && Character.isWhitespace(buf[last-1])) { last--; }
            return last >= end.length && java.util.Arrays.equals(buf, last - end.length, last, end, 0, end.length);
        }
        @Override public void write(int value) {
            if (count >= maximum) { overflow = true; throw new TooLarge(); }
            super.write(value);
        }
        @Override public void write(byte[] data, int offset, int length) {
            if (length > maximum - count) { overflow = true; throw new TooLarge(); }
            super.write(data, offset, length);
        }
    }

    private String admin(HttpServletRequest request, SecurityContext context) {
        String user = principal(request, context);
        try { identities.checkPermission(user, new Permission("kura.admin")); }
        catch (Exception denied) { throw new SecurityException(); }
        return user;
    }

    private static boolean format(String format) { return "xml".equals(format) || "json".equals(format); }

    @GET @Path("download") @RolesAllowed("kura.admin") @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response download(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("id") Long id, @QueryParam("format") String format, @QueryParam("pid") String pid) {
        String user;
        try { user = admin(request, context); }
        catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        if (id == null || id < 0 || !format(format) || pid != null && !ComponentResource.valid(pid)) {
            return error(400, "INVALID_ARGUMENT");
        }
        if (!transfer.tryAcquire()) { return error(429, "BUSY"); }
        String outcome = "failed";
        try {
            if (!configuration.getSnapshots().contains(id)) { return error(404, "NOT_FOUND"); }
            var exported = projection(configuration.getSnapshot(id), pid);
            if (exported.isEmpty()) { return error(404, "NOT_FOUND"); }
            var bytes = encode(exported, format);
            outcome = "exported";
            return Response.ok((StreamingOutput) bytes::writeTo, MediaType.APPLICATION_OCTET_STREAM)
                    .header("Content-Disposition", "attachment; filename=\"configuration-" + id + "." + format + "\"")
                    .header("Cache-Control", "no-store").header("X-Content-Type-Options", "nosniff").build();
        } catch (TooLarge full) { return error(413, "RESOURCE_EXHAUSTED"); }
        catch (Exception failure) { return error(503, "READ_FAILED"); }
        finally {
            transfer.release();
            audit(user, "snapshot.download." + id + "." + format, outcome);
        }
    }

    ByteArrayOutputStream encode(List<ComponentConfiguration> exported, String format) throws Exception {
        return encode(exported, format, LIMIT);
    }

    ByteArrayOutputStream encode(List<ComponentConfiguration> exported, String format, int maximum) throws Exception {
        var bytes = new BoundedOutput(maximum);
        if ("xml".equals(format)) {
            var snapshot = new XmlComponentConfigurations();
            snapshot.setConfigurations(exported);
            // Password fields were excluded. Select Core's compact streaming encoder.
            snapshot.setPasswordEncoding(XmlComponentConfigurations.LOGICAL_PASSWORD_ENCODING);
            try { writer.marshal(bytes, snapshot); }
            finally { if (bytes.overflow) { throw new TooLarge(); } }
            // Older XML providers swallowed transformer failures. Never publish a truncated file.
            if (!bytes.completeXml()) { throw new IOException("Incomplete export"); }
        } else {
            try (var out = JSON.newJsonWriter(new OutputStreamWriter(bytes, StandardCharsets.UTF_8))) {
                out.beginObject().name("configs").beginArray();
                for (var component : exported) {
                    JSON.toJson(DTOUtil.toComponentConfigurationDTO(component, null, false),
                            ComponentConfigurationDTO.class, out);
                }
                out.endArray().endObject();
            }
        }
        if (bytes.size() == 0) { throw new IOException("Incomplete export"); }
        return bytes;
    }

    static List<ComponentConfiguration> projection(List<ComponentConfiguration> source, String pid) {
        if (source.size() > 10000) { throw new TooLarge(); }
        var result = new ArrayList<ComponentConfiguration>();
        Set<String> seen = new HashSet<>();
        for (var entry : source) {
            String key = entry.getPid();
            if (pid != null && !pid.equals(key) || !ComponentResource.valid(key)) { continue; }
            if (!seen.add(key)) { throw new IllegalArgumentException(); }
            var values = new LinkedHashMap<String,Object>();
            if (entry.getConfigurationProperties() != null) {
                entry.getConfigurationProperties().forEach((name, value) -> {
                    if (ConfigurationView.safeForExport(name, value)) { values.put(name, value); }
                });
            }
            if (entry.getDefinition() != null && entry.getDefinition().getAD() != null) {
                for (var ad : entry.getDefinition().getAD()) {
                    if (ConfigurationView.sensitive(ad, values.get(ad.getId()))) { values.remove(ad.getId()); }
                }
            }
            result.add(new Part(key, values, null));
        }
        return result;
    }

    // Read-only: an imported file is never passed to updateConfigurations. Only a selected
    // component is projected against the installed schema. Saving still uses the ordinary CAS editor.
    @POST @Path("preview") @RolesAllowed("kura.admin")
    @Consumes(MediaType.APPLICATION_OCTET_STREAM) @Produces(MediaType.APPLICATION_JSON)
    public Response preview(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("format") String format, @QueryParam("pid") String pid,
            @QueryParam("locale") String locale, InputStream body) {
        String user;
        try { user = admin(request, context); }
        catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        if (!format(format) || !ComponentResource.valid(pid) || !"zh".equals(locale) && !"en".equals(locale)
                || body == null || request.getHeader("Content-Encoding") != null) { return error(400, "INVALID_ARGUMENT"); }
        if (request.getContentLengthLong() > LIMIT) { return error(413, "RESOURCE_EXHAUSTED"); }
        if (!transfer.tryAcquire()) { return error(429, "BUSY"); }
        String outcome = "rejected";
        try (var input = new LimitedInput(body)) {
            Map<String,Object> values = select(input, format, pid);
            if (values == null) { return error(404, "NOT_FOUND"); }
            var metadata = configuration.getComponentConfiguration(pid);
            if (metadata == null || !ComponentResource.ordinary(metadata) ||
                    !Objects.equals(metadata.getConfigurationProperties().get("service.factoryPid"), values.get("service.factoryPid"))) {
                return error(422, "UNSUPPORTED");
            }
            var view = ConfigurationView.read(new Part(pid, values, metadata), locale, 0, null, configuration);
            if (view.get("fieldCount").getAsInt() > 512) { return error(413, "RESOURCE_EXHAUSTED"); }
            view.addProperty("writable", false);
            view.addProperty("updateEnabled", false);
            outcome = "preview";
            return json(200, view);
        } catch (TooLarge full) { return error(413, "RESOURCE_EXHAUSTED"); }
        catch (Exception malformed) { return error(400, "INVALID_ARGUMENT"); }
        finally {
            transfer.release();
            audit(user, "snapshot.preview." + format, outcome);
        }
    }

    Map<String,Object> select(InputStream data, String format, String pid) throws Exception {
        Set<String> seen = new HashSet<>();
        Map<String,Object> selected = null;
        if ("xml".equals(format)) {
            var snapshot = parser.unmarshal(data, XmlComponentConfigurations.class);
            for (var part : snapshot.getConfigurations()) {
                unique(seen, part.getPid());
                if (pid.equals(part.getPid())) { selected = part.getConfigurationProperties(); }
            }
        } else {
            try (Reader stream = new InputStreamReader(data, StandardCharsets.UTF_8.newDecoder());
                    var reader = JSON.newJsonReader(stream)) {
                reader.beginObject();
                if (!"configs".equals(reader.nextName())) { throw new IllegalArgumentException(); }
                reader.beginArray();
                while (reader.hasNext()) {
                    ComponentConfigurationDTO dto = JSON.fromJson(reader, ComponentConfigurationDTO.class);
                    unique(seen, dto.getPid());
                    if (pid.equals(dto.getPid())) { selected = DTOUtil.dtosToConfigurationProperties(dto.getProperties()); }
                }
                reader.endArray();
                reader.endObject();
                if (reader.peek() != JsonToken.END_DOCUMENT) { throw new IllegalArgumentException(); }
            }
        }
        return selected;
    }

    private static void unique(Set<String> seen, String pid) {
        if (pid == null || pid.isBlank() || !seen.add(pid)) { throw new IllegalArgumentException(); }
        if (seen.size() > 10000) { throw new TooLarge(); }
    }
}
