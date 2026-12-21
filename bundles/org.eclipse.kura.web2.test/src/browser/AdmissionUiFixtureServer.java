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
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;

/** Test-only TLS/RPC adapter. Human session and all Root/systemd replies are explicitly synthetic. */
public final class AdmissionUiFixtureServer {
    private static Path web, state;
    private static final Map<String,Fixture> fixtures = new ConcurrentHashMap<>();
    private static final class Fixture extends org.eclipse.kura.web.server.GwtGatewayKeyServiceImpl {
        @Override protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
            return action.run(type.cast(local), principal);
        }
        private final GatewayKeyServiceImpl local = new GatewayKeyServiceImpl() {
            @Override protected void authorize(String principal) { assert principal != null; }
            @Override protected Path dataDirectory() { return directory; }
            @Override protected GatewayKeySenderAdmission senderAdmission(Path path) { return new GatewayKeySenderAdmission(path,root,new GatewayKeySenderNamespace(path,namespace)); }
            @Override protected GatewayKeyWorkflowAdmission admission(Path path) { return new GatewayKeyWorkflowAdmission(path,GatewayKeyJournalTest::absent,
                r->{GatewayKeyGeneration v=new GatewayKeyGeneration();v.operationId=r.get("operationId").getAsString();v.state="UNKNOWN";v.error="NOT_FOUND";v.originalNotRecorded=true;v.resultSource="ROOT_ORIGINAL";return v;},
                r->{GatewayKeyHandoff v=new GatewayKeyHandoff();v.handoffId=identity;v.state="UNKNOWN";v.originalNotRecorded=true;v.resultSource="ROOT_ORIGINAL";v.scope="ORIGINAL_AUTHORIZATION_ONLY";return v;},senderAdmission(path)); }
        };

        final String session=UUID.randomUUID().toString();final Path directory;
        final GatewayKeySenderAdmissionTest.Root root=new GatewayKeySenderAdmissionTest.Root();
        final GatewayKeySenderNamespaceTest.Root namespace=new GatewayKeySenderNamespaceTest.Root();
        final String identity=UUID.randomUUID().toString();final GatewayKeyWorkflowAdmission.Kind kind;
        final JsonObject request;
        int keyWriters;
        Fixture(String value) throws Exception {
            directory=state.resolve(session);Files.createDirectory(directory);kind=GatewayKeyWorkflowAdmission.Kind.valueOf(value);
            if(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY) {
                request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",identity);request.addProperty("passphrase","synthetic-browser-unused-password");
            } else if(kind==GatewayKeyWorkflowAdmission.Kind.GENERATION) {
                request=prepare();request.addProperty("operationId",identity);
            } else {
                request=GatewayKeyHandoffProtocolTest.intent();request.addProperty("handoffId",identity);request.addProperty("operator",USER);
            }
            root.lose=true;
            try { local.senderAdmission(directory).submit(kind,identity,request,USER,()->{keyWriters++;throw new AssertionError("No key callback in reservation fixture");});throw new AssertionError(); }
            catch(IOException expected) { }
            root.lose=false;
        }
        @Override public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            if(token==null || !session.equals(token.getToken())) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected void requireAdmin() { }
        @Override protected boolean isSecureChannel() { return true; }
        @Override protected String operator() { return USER; }
        void mode(String value) throws Exception {
            root.loseClose=value.equals("lose-close");
            if(value.equals("unknown")) { root.records.values().forEach(r->r.addProperty("state","INTAKE")); }
            if(value.equals("bad-proof")) { root.records.values().forEach(r->r.addProperty("nativeAction","foreign")); }
            if(value.equals("owning")) {
                if(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY)new GatewayKeyJournal(directory.resolve("gateway-key-operations")).submit(identity,"backup-create",USER,null,null,()->{throw new IOException("synthetic uncertain private intent");},GatewayKeyJournalTest::absent);
                else{
                    Path path=GatewayKeyRetainedIntent.path(directory,kind,identity);Files.createDirectory(path.getParent(),java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
                    Files.writeString(path,GatewayKeyNoDispatchJournal.metadata(kind,request,USER).toString(),StandardOpenOption.CREATE_NEW);Files.setPosixFilePermissions(path,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                }
            }
        }
    }
    public static void main(String[] args) throws Exception {
        web = Path.of(args[0]).toRealPath(); state = Path.of(args[1]).toRealPath();
        KeyStore keys = KeyStore.getInstance("PKCS12"); try (InputStream input = Files.newInputStream(Path.of(args[2]))) { keys.load(input, "fixture-only".toCharArray()); }
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); km.init(keys, "fixture-only".toCharArray());
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 8); server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(Executors.newFixedThreadPool(4)); server.createContext("/", AdmissionUiFixtureServer::handle); server.start();
        System.out.println("FIXTURE_READY https://127.0.0.1:"+server.getAddress().getPort()); System.out.flush();
    }
    private static void handle(HttpExchange exchange) throws IOException {
        try {
            Fixture fixture = null;
            for (String cookie : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
                for (String part : cookie.split(";")) { if (part.trim().startsWith("__Host-admission-fixture=")) { fixture = fixtures.get(part.trim().substring(25)); } }
            }
            if (fixture == null) {
                String query=String.valueOf(exchange.getRequestURI().getQuery());fixture = new Fixture(query.contains("kind=HANDOFF")?"HANDOFF":query.contains("kind=GENERATION")?"GENERATION":"LEGACY"); fixtures.put(fixture.session, fixture);
                exchange.getResponseHeaders().add("Set-Cookie", "__Host-admission-fixture="+fixture.session+"; Secure; HttpOnly; SameSite=Strict; Path=/");
            }
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/fixture/state")) {
                JsonObject v=new JsonObject();v.addProperty("keyWriters",fixture.keyWriters);v.addProperty("reservations",fixture.root.reservations);v.addProperty("closes",fixture.root.closes);v.addProperty("reads",fixture.root.reads);v.addProperty("identity",fixture.identity);v.addProperty("kind",fixture.kind.name());
                v.addProperty("state",fixture.root.records.values().iterator().next().get("state").getAsString());
                try(var files=Files.walk(fixture.directory.resolve("gateway-key-admissions"))){v.addProperty("retainedClosures",files.filter(p->p.getFileName().toString().equals("closed.json")).count());}
                JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(fixture.kind,fixture.request,USER);
                if(Files.exists(GatewayKeyRetainedIntent.path(fixture.directory,fixture.kind,fixture.identity),LinkOption.NOFOLLOW_LINKS))v.add("privateIntent",GatewayKeyRetainedIntent.snapshot(fixture.directory,fixture.kind,fixture.identity,metadata));
                else v.add("privateIntent",new JsonObject());
                respond(exchange,200,"application/json",bytes(v));return;
            }
            if (path.equals("/fixture/mode") && exchange.getRequestMethod().equals("POST")) {
                String mode = new String(exchange.getRequestBody().readNBytes(128), StandardCharsets.UTF_8);
                fixture.mode(mode);
                respond(exchange, 200, "text/plain", new byte[0]); return;
            }
            if (exchange.getRequestMethod().equals("POST") && (path.endsWith("/gatewayKey") || path.endsWith("/xsrf"))) {
                String raw = new String(exchange.getRequestBody().readNBytes(131073), StandardCharsets.UTF_8);
                if (raw.length() > 131072) { throw new IOException(); }
                Class<?> service = path.endsWith("/xsrf") ? GwtSecurityTokenService.class : org.eclipse.kura.web.shared.service.GwtGatewayKeyService.class;
                RPCRequest request = RPC.decodeRequest(raw, service, (module, strong) -> {
                    if (!strong.matches("[A-F0-9]{32}")) { throw new IllegalArgumentException(); }
                    try (InputStream input = Files.newInputStream(web.resolve("admissionfixture").resolve(strong+".gwt.rpc"))) { return SerializationPolicyLoader.loadFromStream(input, null); }
                    catch (Exception failure) { throw new IllegalStateException("fixture policy unavailable"); }
                });
                Object value;
                if (service == GwtSecurityTokenService.class) { value = new GwtXSRFToken(fixture.session); }
                else { value = request.getMethod().invoke(fixture, request.getParameters()); }
                respond(exchange, 200, "application/json;charset=utf-8", RPC.encodeResponseForSuccess(request.getMethod(), value, request.getSerializationPolicy()).getBytes(StandardCharsets.UTF_8)); return;
            }
            if (path.equals("/")) {
                String html = "<!doctype html><html lang=\""+(String.valueOf(exchange.getRequestURI().getQuery()).contains("locale=zh_CN")?"zh-CN":"en")+"\"><head><meta charset=utf-8><title>Original key reservation fixture</title><meta name=viewport content=\"width=device-width,initial-scale=1\"></head><body><script src=\"/admissionfixture/admissionfixture.nocache.js\"></script></body></html>";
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
