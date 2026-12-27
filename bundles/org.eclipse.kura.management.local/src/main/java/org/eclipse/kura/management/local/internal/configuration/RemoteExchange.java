// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.json;
import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * One bounded in-memory transfer per gateway. No file path or arbitrary URL
 * crosses the bridge. Only the durable admin command can consume a preview.
 */
final class RemoteExchange {
    static final int CHUNK = 384 * 1024;
    private static final String USER = "management-bridge";
    private final ExchangeResource api;
    private Transfer transfer;
    private long sequence;

    RemoteExchange(ExchangeResource api) { this.api = api; }

    static final class Transfer {
        final Set<String> access;
        final byte[] bytes;
        final boolean upload;
        final String token = UUID.randomUUID().toString();
        int position;
        JsonObject preview;
        String operation;
        String fingerprint;

        Transfer(Set<String> access, byte[] bytes, boolean upload) {
            this.access = Set.copyOf(access);
            this.bytes = bytes;
            this.upload = upload;
        }

        void advance(String key, int offset, boolean input, Set<String> allowed) {
            check(token.equals(key) && input == upload && position == offset && offset < bytes.length
                    && access.equals(allowed), "CONFLICT");
        }

        void append(byte[] chunk) {
            check(chunk.length == Math.min(CHUNK, bytes.length - position) && chunk.length > 0, "INVALID_ARGUMENT");
            System.arraycopy(chunk, 0, bytes, position, chunk.length);
            position += chunk.length;
        }

        boolean accepts(String id, String proof, Set<String> allowed) {
            return upload && preview != null && id.equals(operation) && proof.equals(fingerprint) && access.equals(allowed);
        }
    }

    private void renew() {
        long ticket = ++sequence;
        CompletableFuture.delayedExecutor(3, TimeUnit.MINUTES).execute(() -> expire(ticket));
    }

    private synchronized void expire(long ticket) {
        if (sequence == ticket) transfer = null;
    }

    private static Response problem(String code) {
        return json(200, Map.of("problem",code));
    }

    private static Response result(Response response) {
        try (response) {
            var text = (String) response.getEntity();
            return response.getStatus() == 200 ? Response.ok(text).build()
                    : problem(JsonParser.parseString(text).getAsJsonObject().get("error").getAsString());
        }
    }

    synchronized Response handle(JsonObject input, boolean apply) {
        var allowed = new HashSet<String>();
        input.getAsJsonArray("allowed").forEach(v -> allowed.add(v.getAsString()));
        input.remove("allowed");
        if (allowed.isEmpty()) return problem("FORBIDDEN");
        if (apply) {
            String id = text(input,"id");
            String proof = text(input,"fingerprint");
            var staged = transfer;
            if (staged == null || !staged.accepts(id, proof, allowed)) {
                return org.eclipse.kura.management.local.internal.LocalRequest.error(409,"CONFLICT");
            }
            transfer = null; // exactly one attempt, even if the response is lost
            return process(staged, staged.preview, id, proof);
        }
        try {
            return switch (text(input,"action")) {
                case "snapshots" -> json(200,Map.of("snapshots",api.components.configuration.getSnapshots().stream()
                        .sorted(Comparator.reverseOrder()).map(Object::toString).toList()));
                case "selection" -> result(api.selection(input.get("snapshot").getAsLong(),allowed));
                case "receipt" -> result(receipt(api.components.receipts,USER,text(input,"id")));
                case "download" -> download(input,allowed);
                case "begin" -> {
                    int size = input.get("size").getAsInt();
                    check(size > 0 && size <= ExchangeResource.LIMIT, "RESOURCE_EXHAUSTED");
                    transfer = new Transfer(allowed,new byte[size],true);
                    renew();
                    yield json(200,Map.of("token",transfer.token));
                }
                case "append", "fetch" -> chunk(input,allowed);
                case "preview" -> preview(input,allowed);
                default -> problem("INVALID_ARGUMENT");
            };
        } catch (Invalid e) {
            return problem(e.code);
        } catch (Exception e) {
            return problem("READ_FAILED");
        }
    }

    private Response download(JsonObject input, Set<String> allowed) throws Exception {
        if (input.getAsJsonArray("pids").isEmpty()) input.remove("pids");
        transfer = null;
        try (var response = api.download(USER,input.toString(),allowed)) {
            if (response.getStatus() != 200) return result(response);
            var output = new ByteArrayOutputStream();
            ((StreamingOutput) response.getEntity()).write(output);
            return provide(output.toByteArray(),allowed);
        }
    }

    private Response provide(byte[] bytes, Set<String> allowed) throws Exception {
        check(bytes.length > 0 && bytes.length <= ExchangeResource.LIMIT,"RESOURCE_EXHAUSTED");
        transfer = new Transfer(allowed,bytes,false);
        renew();
        return json(200,Map.of("token",transfer.token,"size",bytes.length,
                "sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))));
    }

    private Response chunk(JsonObject input, Set<String> allowed) {
        var t = transfer;
        check(t != null,"CONFLICT");
        boolean upload = "append".equals(text(input,"action"));
        t.advance(text(input,"token"), input.get("offset").getAsInt(),upload,allowed);
        renew();
        if (upload) {
            t.append(Base64.getDecoder().decode(text(input,"data")));
            return json(200,Map.of("offset",t.position));
        }
        int end = Math.min(t.position + CHUNK,t.bytes.length);
        String data = Base64.getEncoder().encodeToString(Arrays.copyOfRange(t.bytes,t.position,end));
        t.position = end;
        if (end == t.bytes.length) transfer = null;
        return json(200,Map.of("data",data,"offset",end));
    }

    private Response preview(JsonObject input, Set<String> allowed) throws Exception {
        var t = transfer;
        check(t != null && t.upload && t.position == t.bytes.length && t.token.equals(text(input,"token"))
                && t.access.equals(allowed), "CONFLICT");
        t.preview = null;
        try (var response = process(t,input,null,null)) {
            if (response.getStatus() != 200) return result(response);
            var body = (String) response.getEntity();
            var review = JsonParser.parseString(body).getAsJsonObject();
            if (!input.get("inspect").getAsBoolean()) {
                t.operation = text(review,"operationId");
                t.fingerprint = text(review,"fingerprint");
                t.preview = input;
                renew();
            }
            return Response.ok(body).build();
        }
    }

    private Response process(Transfer t, JsonObject input, String id, String proof) {
        String selection = text(input,"selection");
        return api.process(USER,text(input,"scope"),text(input,"format"),text(input,"pid"),
                input.get("empty").getAsBoolean(),input.get("replace").getAsBoolean(),
                input.get("inspect").getAsBoolean(),selection.isEmpty() ? null : selection,id,proof,
                new ByteArrayInputStream(t.bytes),t.bytes.length,t.access);
    }

    private static String text(JsonObject object,String key) { return object.get(key).getAsString(); }
}
