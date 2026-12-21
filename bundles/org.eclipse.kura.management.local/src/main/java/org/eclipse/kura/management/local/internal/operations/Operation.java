// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.util.Set;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.management.local.internal.LocalObject;

import com.google.gson.JsonObject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/** All operations use the signed-in local principal. No caller-supplied identities or service method names. */
final class Operation {
    private Operation() {}
    static final String ADMIN = "kura.admin";
    static final String DEVICE = "kura.device";

    @FunctionalInterface interface Work { Object apply(String user) throws Exception; }

    static Response run(HttpServletRequest request, SecurityContext security, IdentityService identities,
            String role, String action, Work work) {
        String user;
        try { user = permitted(request,security,identities,role); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        try {
            Object result = work.apply(user);
            Response response = json(200,result);
            if (action != null) audit(user,action,"RETURNED");
            return response;
        } catch (Exception | LinkageError e) {
            int status = 503;
            String code = action == null ? "UNAVAILABLE" : "RESULT_UNKNOWN";
            if (e instanceof Rejected rejected) {
                status = rejected.status;
                code = rejected.getMessage();
            } else if (e instanceof SecurityException) {
                status = 403;
                code = "FORBIDDEN";
            } else if (e instanceof IllegalArgumentException) {
                status = 400;
                code = "INVALID_ARGUMENT";
            } else if (e instanceof UnsupportedOperationException) {
                status = 422;
                code = "UNSUPPORTED";
            }
            if (action != null) audit(user,action,code);
            return error(status,code);
        }
    }

    static class Rejected extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;
        Rejected(int status, String code) { super(code); this.status = status; }
    }

    static void require(boolean valid) { if (!valid) throw new IllegalArgumentException(); }
    static <T> T present(T value) {
        if (value == null) throw new Rejected(503,"SERVICE_UNAVAILABLE");
        return value;
    }

    static JsonObject parse(String raw, int bytes) {
        try { return LocalObject.strict(raw,bytes); }
        catch (Exception invalid) { throw new Rejected(400,"INVALID_ARGUMENT"); }
    }

    static void keys(JsonObject object, String... names) { require(object.keySet().equals(Set.of(names))); }

    static String string(JsonObject object, String key) {
        var v = object.get(key);
        require(v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString());
        return v.getAsString();
    }

    static String id(JsonObject object, String key) {
        String value = string(object,key);
        require(!value.isBlank() && value.length() <= 256 && value.codePoints().noneMatch(Character::isISOControl));
        return value;
    }

    static boolean bool(JsonObject object, String key) {
        var value = object.get(key);
        require(value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean());
        return value.getAsBoolean();
    }
}
