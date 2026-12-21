/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import com.google.gson.JsonObject;

/** Metadata only. Registration never admits or retries a key operation. */
public final class GatewayKeySenderNamespace {
    private static final String PURPOSE = "yofc.kura.gwt-sender-namespace.v1";
    private static final Set<String> MUTATIONS = Set.of("backup-create", "restore", "generation-prepare",
            "generation-backup-verify", "generation-handoff-create");
    private static final Set<String> ORIGINAL_READS = Set.of("operation-read", "generation-handoff-read",
            "generation-handoff-token-read", "generation-publication-plan");
    private static final Set<String> METADATA_WRITES=Set.of("sender-private-fence","journal-archive","journal-archive-continue");
    private static final Set<String> METADATA_READS=Set.of("sender-private-fence-read","sender-private-fence-plan",
            "journal-archive-read","journal-archive-plan","journal-archive-reference-read");
    private static final ThreadLocal<JsonObject> BOUND = new ThreadLocal<>();
    @FunctionalInterface interface Endpoint { byte[] exchange(byte[] request) throws Exception; }
    private final Path data;
    private final Endpoint endpoint;

    public GatewayKeySenderNamespace(Path data) { this(data, new GatewayKeyRootTransport()::exchange); }
    GatewayKeySenderNamespace(Path data, Endpoint endpoint) {
        if (!data.isAbsolute()) { throw new IllegalArgumentException(); }
        this.data = data; this.endpoint = endpoint;
    }

    /** Bind first writers and metadata writes; original reads check the saved namespace without rebinding. */
    public <T> T call(JsonObject request, Callable<T> writer) throws Exception {
        String action = GatewayKeyProtocol.string(request, "action");
        boolean mutating = MUTATIONS.contains(action) || METADATA_WRITES.contains(action);
        Path marker = this.data.resolve("gateway-key-namespace.json");
        if(METADATA_READS.contains(action) && !Files.exists(marker,LinkOption.NOFOLLOW_LINKS))throw new IOException("CONFLICT");
        if (!mutating && ((!ORIGINAL_READS.contains(action) && !METADATA_READS.contains(action)) || !Files.exists(marker, LinkOption.NOFOLLOW_LINKS))) { return writer.call(); }
        if (BOUND.get() != null) {
            if (GatewayKeySenderAdmission.active() && this.data.toString().equals(text(BOUND.get(),"dataDirectory"))) { return writer.call(); }
            throw new IOException("BUSY");
        }
        JsonObject binding;
        if (mutating) { binding = bind(); }
        else {
            binding = readMarker(marker); JsonObject namespace = exchange(GatewayKeyProtocol.request("gwt-sender-namespace"));
            GatewayKeyProtocol.keys(namespace, "schema", "namespaceSha256", "rootDevice", "rootInode"); schema(namespace);
            for (String name : new String[] {"namespaceSha256", "rootDevice", "rootInode"}) {
                if (!namespace.get(name).equals(binding.get(name))) { throw new IOException("CONFLICT"); }
            }
            if (!this.data.equals(this.data.toRealPath()) || !this.data.toString().equals(text(binding,"dataDirectory"))
                    || !Files.getAttribute(this.data,"unix:dev",LinkOption.NOFOLLOW_LINKS).toString().equals(text(binding,"dataDevice"))
                    || !Files.getAttribute(this.data,"unix:ino",LinkOption.NOFOLLOW_LINKS).toString().equals(text(binding,"dataInode"))) {
                throw new IOException("CONFLICT");
            }
        }
        BOUND.set(binding);
        try { return writer.call(); }
        finally { BOUND.remove(); }
    }

    static byte[] encode(JsonObject request) throws IOException {
        JsonObject binding = BOUND.get();
        String action = GatewayKeyProtocol.string(request, "action");
        if (binding == null || !(MUTATIONS.contains(action) || ORIGINAL_READS.contains(action)
                || METADATA_WRITES.contains(action) || METADATA_READS.contains(action))) {
            return GatewayKeySenderAdmission.encode(request);
        }
        JsonObject frame = GatewayKeyProtocol.request("gwt-bound-request");
        frame.add("binding", binding); frame.add("request", request);
        return GatewayKeySenderAdmission.encode(frame);
    }

    static JsonObject currentBinding() throws IOException {
        if(BOUND.get()==null)throw new IOException("UNAVAILABLE");return BOUND.get().deepCopy();
    }

    private JsonObject bind() throws Exception {
        if (!this.data.equals(this.data.toRealPath()) || !Files.isDirectory(this.data, LinkOption.NOFOLLOW_LINKS)
                || (((Number) Files.getAttribute(this.data, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue() & 0022) != 0) {
            throw new IOException("UNSAFE_JOURNAL");
        }
        JsonObject namespace = exchange(GatewayKeyProtocol.request("gwt-sender-namespace"));
        GatewayKeyProtocol.keys(namespace, "schema", "namespaceSha256", "rootDevice", "rootInode");
        schema(namespace); GatewayKeyProtocol.hash(text(namespace, "namespaceSha256"));
        decimal(namespace, "rootDevice", false); decimal(namespace, "rootInode", true);
        JsonObject binding = namespace.deepCopy(); binding.addProperty("purpose", PURPOSE);
        binding.addProperty("dataDirectory", this.data.toString());
        binding.addProperty("dataDevice", Files.getAttribute(this.data, "unix:dev", LinkOption.NOFOLLOW_LINKS).toString());
        binding.addProperty("dataInode", Files.getAttribute(this.data, "unix:ino", LinkOption.NOFOLLOW_LINKS).toString());
        binding.addProperty("dataUid", ((Number) Files.getAttribute(this.data, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue());
        Path marker = this.data.resolve("gateway-key-namespace.json");
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = binding.toString().getBytes(StandardCharsets.UTF_8);
            // A partial marker is retained and refuses future writes. Never overwrite or repair it.
            try (FileChannel file = FileChannel.open(marker, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                ByteBuffer value = ByteBuffer.wrap(bytes); while (value.hasRemaining()) { file.write(value); } file.force(true);
            }
            try (FileChannel directory = FileChannel.open(this.data, StandardOpenOption.READ)) { directory.force(true); }
        }
        if (!readMarker(marker).equals(binding)) { throw new IOException("CONFLICT"); }
        JsonObject registration = binding.deepCopy(); registration.remove("purpose"); registration.addProperty("action", "gwt-sender-bind");
        JsonObject reply = exchange(registration);
        if (!reply.has("state") || !"GWT_SENDER_BOUND".equals(text(reply, "state"))) { throw new IOException("UNKNOWN"); }
        reply.remove("state");
        if (!reply.equals(binding) || !readMarker(marker).equals(binding)) { throw new IOException("CONFLICT"); }
        return binding;
    }

    private JsonObject exchange(JsonObject request) throws Exception {
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8), response = null;
        try { response = this.endpoint.exchange(bytes); return GatewayKeyGenerationProtocol.strict(response); }
        finally { Arrays.fill(bytes, (byte) 0); if (response != null) { Arrays.fill(response, (byte) 0); } }
    }

    private JsonObject readMarker(Path path) throws Exception {
        Map<String, Object> before = attributes(path);
        long size = ((Number) before.get("size")).longValue();
        if ((((Number) before.get("mode")).intValue() & 0177777) != 0100600 || size < 1 || size > 8192
                || ((Number) before.get("nlink")).longValue() != 1
                || !before.get("uid").equals(Files.getAttribute(this.data, "unix:uid", LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("UNSAFE_JOURNAL");
        }
        byte[] raw = new byte[(int) size];
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(raw);
            while (buffer.hasRemaining()) { if (file.read(buffer) < 0) { throw new IOException("UNSAFE_JOURNAL"); } }
            if (file.read(ByteBuffer.allocate(1)) != -1 || !attributes(path).equals(before)) { throw new IOException("UNSAFE_JOURNAL"); }
        }
        return GatewayKeyGenerationProtocol.strict(raw);
    }

    private static Map<String, Object> attributes(Path path) throws IOException {
        return Files.readAttributes(path, "unix:mode,uid,nlink,size,dev,ino,lastModifiedTime,ctime", LinkOption.NOFOLLOW_LINKS);
    }
    private static void schema(JsonObject value) {
        if (!value.has("schema") || !value.get("schema").isJsonPrimitive()
                || !value.getAsJsonPrimitive("schema").isNumber() || !"1".equals(value.get("schema").getAsString())) {
            throw new IllegalArgumentException();
        }
    }
    private static void decimal(JsonObject value, String key, boolean positive) {
        String text = text(value, key);
        if (!text.matches("0|[1-9][0-9]{0,19}") || positive && "0".equals(text)) { throw new IllegalArgumentException(); }
    }
    private static String text(JsonObject value, String key) { return GatewayKeyProtocol.string(value, key); }
}
