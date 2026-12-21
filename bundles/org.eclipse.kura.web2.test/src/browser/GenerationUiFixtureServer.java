/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import org.eclipse.kura.management.local.*;

import static org.eclipse.kura.management.local.internal.key.GatewayKeyGenerationProtocolTest.*;
import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import com.google.gson.JsonObject;
import com.google.gwt.user.server.rpc.*;
import com.sun.net.httpserver.*;
import org.eclipse.kura.web.server.GwtGatewayKeyHandoffServiceImpl;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;

/** Test-only TLS/RPC adapter. Human session and all Root/systemd replies are explicitly synthetic. */
public final class GenerationUiFixtureServer {
    private static Path web, state;
    private static final Map<String,Fixture> fixtures = new ConcurrentHashMap<>();
    private static final class Fixture extends GwtGatewayKeyHandoffServiceImpl {
        @Override protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
            return action.run(type.cast(local), principal);
        }
        private final GatewayKeyHandoffServiceImpl local = new GatewayKeyHandoffServiceImpl() {
            @Override protected void authorize(String principal) { assert principal != null; }
            @Override protected Path dataDirectory() { return directory; }
            @Override protected <T> T withSenderNamespace(Path directory, JsonObject request, Callable<T> action) throws Exception {
                return GatewayKeySenderNamespaceTest.rooted(directory,request,action);
            }
            @Override protected GatewayKeyGenerationJournal generationJournal(Path directory) { return new GatewayKeyGenerationJournal(directory.resolve("gateway-key-generations")); }
            @Override protected GatewayKeyHandoffJournal journal(Path directory) { return new GatewayKeyHandoffJournal(directory.resolve("gateway-key-handoffs")); }
            @Override protected GatewayKeyWorkflowAdmission admission(Path directory) {
                return new GatewayKeyWorkflowAdmission(directory,id->id.equals(blockingId) && !blocked?GatewayKeyJournalTest.success(id):GatewayKeyJournalTest.absent(id),this::callGeneration,this::call,
                    new GatewayKeySenderAdmission(directory,admissions,new GatewayKeySenderNamespace(directory,namespace)));
            }
            @Override protected synchronized GatewayKeyGeneration callGeneration(JsonObject request) throws Exception {
                String action = request.get("action").getAsString();
                if (action.equals("core-validation-info")) {
                    JsonObject b = new JsonObject(); b.addProperty("schema", 1); b.addProperty("purpose", "yofc-kura-core-credential-validation-v1");
                    b.addProperty("activeKeySha256", OLD); b.add("ringSha256", com.google.gson.JsonNull.INSTANCE); b.addProperty("cohortSha256", COHORT);
                    JsonObject v = new JsonObject(); v.addProperty("schema", 1); v.addProperty("state", "CORE_CREDENTIALS_READY");
                    v.add("binding", b); v.addProperty("bindingSha256", GatewayKeyGenerationProtocol.sha(b));
                    return GatewayKeyGenerationProtocol.project(request, bytes(v));
                }
                boolean mutation=action.equals("generation-prepare") || action.equals("generation-backup-verify");
                if(mutation){if(beforeIntake)throw new IOException("interrupted before native intake");phase(request,"INTAKE");}
                var result = root.call(request);if(mutation)phase(request,"TERMINAL");
                if (action.equals("generation-prepare") && losePrepare) {
                    if (erasePrepare) { root.records.remove(result.operationId); } throw new IOException("synthetic response loss");
                }
                return result;
            }
            @Override protected synchronized GatewayKeyHandoff call(JsonObject request) throws Exception {
                GatewayKeyHandoffProtocol.validate(request);
                String identity=request.get("handoffId").getAsString();
                if (!handoffs.containsKey(identity) && !request.get("action").getAsString().equals("generation-handoff-create")) {
                    JsonObject v=new JsonObject();v.addProperty("schema",1);v.addProperty("handoffId",request.get("handoffId").getAsString());
                    v.addProperty("state","NOT_RECORDED");v.addProperty("scope","ORIGINAL_AUTHORIZATION_ONLY");return GatewayKeyHandoffProtocol.project(request,bytes(v));
                }
                if (request.get("action").getAsString().equals("generation-handoff-create")) {
                    if(beforeIntake)throw new IOException("interrupted before native authority intake");phase(request,"INTAKE");
                    issued++; handoff = request.deepCopy();handoffs.put(identity,handoff);phase(request,"TERMINAL");
                }
                JsonObject value=GatewayKeyHandoffProtocolTest.grant(handoffs.get(identity),!"generation-handoff-read".equals(request.get("action").getAsString()));
                String disposition=dispositions.get(identity);
                if(disposition!=null){value.addProperty("state",disposition.equals("expired")?"GRANT_RECORDED":disposition);value.addProperty("mutationWindowOpen",false);}
                return GatewayKeyHandoffProtocol.project(request,GatewayKeyHandoffProtocolTest.bytes(value));
            }
        };

        final String session = UUID.randomUUID().toString();
        final Path directory;
        final GatewayKeyGenerationJournalTest.Root root = new GatewayKeyGenerationJournalTest.Root();
        JsonObject handoff; int issued; boolean losePrepare, erasePrepare, blocked;
        final Map<String,JsonObject> handoffs=new HashMap<>();final Map<String,String> dispositions=new HashMap<>();
        final GatewayKeySenderAdmissionTest.Root admissions=new GatewayKeySenderAdmissionTest.Root();
        final GatewayKeySenderNamespaceTest.Root namespace=new GatewayKeySenderNamespaceTest.Root();boolean beforeIntake;
        String blockingId;
        Fixture() throws Exception { directory = state.resolve(session); Files.createDirectory(directory); }
        @Override public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            if (token == null || !session.equals(token.getToken())) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected void requireAdmin() { }
        @Override protected boolean isSecureChannel() { return true; }
        @Override protected String operator() { return USER; }
        void phase(JsonObject request,String state)throws IOException{
            String key=request.has("handoffId")?"handoffId":"operationId",id=request.get(key).getAsString();
            for(JsonObject record:admissions.records.values())if(id.equals(record.get("nativeOperationId").getAsString())){record.addProperty("state",state);return;}
            throw new IOException("missing modeled original sender reservation");
        }
        synchronized void block(boolean value) throws Exception {
            if (value && blockingId==null) {
                blockingId=UUID.randomUUID().toString();
                new GatewayKeyJournal(directory.resolve("gateway-key-operations")).submit(blockingId,"backup-create","other-admin",null,null,()->{throw new IOException("synthetic lost prior result");},GatewayKeyJournalTest::absent);
            }
            // Test-only Root original becomes available; no production writer is invoked.
            blocked=value;
        }
    }
    public static void main(String[] args) throws Exception {
        web = Path.of(args[0]).toRealPath(); state = Path.of(args[1]).toRealPath();
        KeyStore keys = KeyStore.getInstance("PKCS12"); try (InputStream input = Files.newInputStream(Path.of(args[2]))) { keys.load(input, "fixture-only".toCharArray()); }
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); km.init(keys, "fixture-only".toCharArray());
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 8); server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(Executors.newFixedThreadPool(4)); server.createContext("/", GenerationUiFixtureServer::handle); server.start();
        System.out.println("FIXTURE_READY https://127.0.0.1:"+server.getAddress().getPort()); System.out.flush();
    }
    private static void handle(HttpExchange exchange) throws IOException {
        try {
            Fixture fixture = null;
            for (String cookie : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
                for (String part : cookie.split(";")) { if (part.trim().startsWith("__Host-generation-fixture=")) { fixture = fixtures.get(part.trim().substring(26)); } }
            }
            if (fixture == null) {
                fixture = new Fixture(); fixtures.put(fixture.session, fixture);
                exchange.getResponseHeaders().add("Set-Cookie", "__Host-generation-fixture="+fixture.session+"; Secure; HttpOnly; SameSite=Strict; Path=/");
            }
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/fixture/state")) {
                JsonObject v = new JsonObject(); v.addProperty("writes", fixture.root.writes.get()); v.addProperty("issued", fixture.issued);
                v.addProperty("reads", fixture.root.reads.get()); respond(exchange, 200, "application/json", bytes(v)); return;
            }
            if (path.equals("/fixture/mode") && exchange.getRequestMethod().equals("POST")) {
                String mode = new String(exchange.getRequestBody().readNBytes(128), StandardCharsets.UTF_8);
                fixture.losePrepare = mode.contains("lose"); fixture.erasePrepare = mode.contains("erase");
                if (mode.equals("block") || mode.equals("unblock")) { fixture.block(mode.equals("block")); }
                if(mode.equals("before-intake"))fixture.beforeIntake=true;
                if(mode.equals("healthy"))fixture.beforeIntake=false;
                if(mode.equals("close-unconsumed")){
                    JsonObject original=fixture.admissions.records.values().stream().filter(v->"RESERVED".equals(v.get("state").getAsString())).findFirst().orElseThrow();
                    String id=original.get("nativeOperationId").getAsString(),action=original.get("nativeAction").getAsString();
                    fixture.local.admission(fixture.directory).closeSenderAdmission(action.equals("generation-handoff-create")?GatewayKeyWorkflowAdmission.Kind.HANDOFF:GatewayKeyWorkflowAdmission.Kind.GENERATION,id,USER);
                }
                if(fixture.handoff!=null){
                    String id=fixture.handoff.get("handoffId").getAsString();
                    if(mode.equals("revoke"))fixture.dispositions.put(id,"GRANT_REVOKED");
                    if(mode.equals("revoking"))fixture.dispositions.put(id,"GRANT_REVOKING");
                    if(mode.equals("expired"))fixture.dispositions.put(id,"expired");
                    if(mode.equals("erase-grant"))fixture.handoffs.remove(id);
                }
                respond(exchange, 200, "text/plain", new byte[0]); return;
            }
            if (exchange.getRequestMethod().equals("POST") && (path.endsWith("/gatewayKeyHandoff") || path.endsWith("/xsrf"))) {
                String raw = new String(exchange.getRequestBody().readNBytes(131073), StandardCharsets.UTF_8);
                if (raw.length() > 131072) { throw new IOException(); }
                Class<?> service = path.endsWith("/xsrf") ? GwtSecurityTokenService.class : GwtGatewayKeyHandoffService.class;
                RPCRequest request = RPC.decodeRequest(raw, service, (module, strong) -> {
                    if (!strong.matches("[A-F0-9]{32}")) { throw new IllegalArgumentException(); }
                    try (InputStream input = Files.newInputStream(web.resolve("generationfixture").resolve(strong+".gwt.rpc"))) { return SerializationPolicyLoader.loadFromStream(input, null); }
                    catch (Exception failure) { throw new IllegalStateException("fixture policy unavailable"); }
                });
                Object value;
                if (service == GwtSecurityTokenService.class) { value = new GwtXSRFToken(fixture.session); }
                else { value = request.getMethod().invoke(fixture, request.getParameters()); }
                respond(exchange, 200, "application/json;charset=utf-8", RPC.encodeResponseForSuccess(request.getMethod(), value, request.getSerializationPolicy()).getBytes(StandardCharsets.UTF_8)); return;
            }
            if (path.equals("/")) {
                String html = "<!doctype html><html lang=\""+("locale=zh_CN".equals(exchange.getRequestURI().getQuery())?"zh-CN":"en")+"\"><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\"></head><body><script src=\"/generationfixture/generationfixture.nocache.js\"></script></body></html>";
                respond(exchange, 200, "text/html;charset=utf-8", html.getBytes(StandardCharsets.UTF_8)); return;
            }
            Path file = web.resolve(path.substring(1)).normalize(); if (!file.startsWith(web) || !Files.isRegularFile(file)) { respond(exchange, 404, "text/plain", new byte[0]); return; }
            respond(exchange, 200, path.endsWith(".js") ? "text/javascript" : "application/octet-stream", Files.readAllBytes(file));
        } catch (InvocationTargetException failure) { respond(exchange, 500, "text/plain", "fixture RPC failed".getBytes(StandardCharsets.UTF_8)); }
        catch (Exception failure) { System.err.println("FIXTURE_ERROR "+failure.getClass().getSimpleName()); respond(exchange, 500, "text/plain", new byte[0]); }
        finally { exchange.close(); }
    }
    private static void respond(HttpExchange x, int status, String type, byte[] data) throws IOException {
        x.getResponseHeaders().set("Content-Type", type); x.getResponseHeaders().set("Cache-Control", "no-store");
        x.getResponseHeaders().set("Referrer-Policy", "no-referrer"); x.sendResponseHeaders(status, data.length); x.getResponseBody().write(data);
    }
}
