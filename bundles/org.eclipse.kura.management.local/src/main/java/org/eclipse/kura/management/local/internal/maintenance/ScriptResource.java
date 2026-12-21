/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.script.validation.ScriptValidationError;
import org.eclipse.kura.script.validation.ScriptValidationResult;
import org.eclipse.kura.script.validation.ScriptValidationService;

/** Dispatch only to registered syntax validators. Never create an execution engine here. */
@Path("/local/v1/scripts")
@Produces(MediaType.APPLICATION_JSON)
public final class ScriptResource {
    IdentityService identities;
    static final int MAX_SOURCE = 256 * 1024;
    private static final int MAX_ERRORS = 80;
    private static final Pattern JAVA_LOCATION = Pattern.compile("\\.java:([0-9]{1,7}):");
    private static final Pattern XML_LOCATION = Pattern.compile("@([0-9]{1,7}):([0-9]{1,7})\\)");
    private final Semaphore checking = new Semaphore(1);
    volatile List<ScriptValidationService> validators = List.of();

    record Problem(int line, int column, String severity, String message) {}
    record Report(String language, String status, List<Problem> errors, int total) {}

    static String normalize(String language) {
        if (language == null || language.length() > 64) return "";
        String key = language.strip().toLowerCase(Locale.ROOT);
        return key.matches("[a-z0-9][a-z0-9_.+#-]{0,63}") ? key : "";
    }

    Map<String,ScriptValidationService> providers() {
        var result = new TreeMap<String,ScriptValidationService>();
        for (var service : validators) {
            var languages = service.getSupportedLanguages();
            if (languages == null) continue;
            for (var language : languages) {
                var key = normalize(language);
                if (!key.isEmpty()) result.putIfAbsent(key,service);
            }
        }
        return result;
    }

    @GET @Path("languages")
    public Response languages(@Context HttpServletRequest request, @Context SecurityContext context) {
        try {
            permitted(request,context,identities,"kura.admin");
            return json(200, Map.of("languages",providers().keySet(),"maxBytes",MAX_SOURCE));
        } catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        catch (RuntimeException | LinkageError e) { return error(503,"VALIDATION_UNAVAILABLE"); }
    }

    static Report report(String key, ScriptValidationResult result) {
        if (result == null) throw new IllegalStateException("Missing validation result");
        var issues = new ArrayList<Problem>();
        boolean errors = false;
        var all = result.getErrors() == null ? List.<ScriptValidationError>of() : result.getErrors();
        for (var issue : all) {
            boolean warning = ScriptValidationError.SEVERITY_WARNING.equalsIgnoreCase(issue.getSeverity());
            errors |= !warning;
            if (issues.size() < MAX_ERRORS) {
                var message = issue.getMessage() == null ? "" : issue.getMessage();
                int line = issue.getLine();
                int column = issue.getColumn();
                if (message.length() > 2048) message = message.substring(0,2048) + "…";
                // Some Camel loaders report the location only in the compiler diagnostic.
                if (line < 1 && "camel-java".equals(key)) {
                    var location = JAVA_LOCATION.matcher(message);
                    if (location.find()) line = Integer.parseInt(location.group(1));
                } else if (line < 1 && "camel-xml".equals(key)) {
                    var location = XML_LOCATION.matcher(message);
                    if (location.find()) {
                        line = Integer.parseInt(location.group(1));
                        column = Integer.parseInt(location.group(2));
                    }
                }
                issues.add(new Problem(line,column,warning ? "warning" : "error",message));
            }
        }
        // The script provider reports unavailable polyglot engines as invalid with warnings only.
        String status = errors ? "invalid" : !result.isValid() ? "unavailable" : all.isEmpty() ? "valid" : "warning";
        return new Report(key,status,issues,all.size());
    }

    @POST @Path("validate") @Consumes(MediaType.APPLICATION_OCTET_STREAM)
    public Response validate(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("language") String language, InputStream body) {
        try { permitted(request,context,identities,"kura.admin"); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if (body == null || request.getHeader("Content-Encoding") != null) return error(400,"INVALID_ARGUMENT");
        if (request.getContentLengthLong() > MAX_SOURCE) return error(413,"SCRIPT_SIZE");
        if (!checking.tryAcquire()) return error(429,"BUSY");
        try {
            String key = normalize(language);
            var service = providers().get(key);
            if (service == null) return error(422,"UNSUPPORTED_LANGUAGE");
            byte[] bytes = body.readNBytes(MAX_SOURCE + 1);
            if (bytes.length > MAX_SOURCE) return error(413,"SCRIPT_SIZE");
            String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (source.isBlank() || source.indexOf('\0') >= 0) return error(400,"INVALID_ARGUMENT");
            return json(200,report(key,service.validate(key,source)));
        } catch (IOException e) { return error(400,"INVALID_ARGUMENT"); }
        catch (RuntimeException | LinkageError e) { return error(503,"VALIDATION_UNAVAILABLE"); }
        finally { checking.release(); }
    }
}
