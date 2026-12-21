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
public final class ArchiveUiFixtureServer {
    private static Path web, state;
    private static final Map<String,Fixture> fixtures = new ConcurrentHashMap<>();
    private static final class Fixture extends org.eclipse.kura.web.server.GwtGatewayKeyServiceImpl {
        @Override protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
            return action.run(type.cast(local), principal);
        }
        private final GatewayKeyServiceImpl local = new GatewayKeyServiceImpl() {
            @Override protected void authorize(String principal) { assert principal != null; }
            @Override protected Path dataDirectory(){return directory;}
            @Override protected GatewayKeyWorkflowAdmission admission(Path path){return new GatewayKeyWorkflowAdmission(path,id->null,request->null,request->null,GatewayKeySenderAdmissionTest.model(path),catalog());}
            @Override protected GatewayKeyResult call(JsonObject request)throws Exception{keyWriters++;throw new AssertionError("Native key writer forbidden in archive fixture");}
        };

        final String session=UUID.randomUUID().toString();final Path directory;final String kind,identity;
        final GatewayKeyPrivateArchiveTest root=new GatewayKeyPrivateArchiveTest();
        final GatewayKeyNoDispatchArchiveTest fences=new GatewayKeyNoDispatchArchiveTest();
        final Map<String,JsonObject> originalCorrelations=new HashMap<>();
        final Map<String,String> originalFiles;
        int keyWriters,archiveRequests,reviewRequests;
        volatile boolean delayedReview,delayedToken,loseHttp,foreignOwner,denied;
        Fixture(String value) throws Exception {
            directory=state.resolve(session);Files.createDirectory(directory);Files.setPosixFilePermissions(directory,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            kind=value.equals("NOT_DISPATCHED_BOUND")?"NOT_DISPATCHED":value.equals("LEGACY_PAGED")?"LEGACY":value;
            root.temporary=directory;fences.temporary=directory;
            if(!value.equals("NOT_DISPATCHED"))root.bind();
            if(kind.equals("LEGACY"))identity=root.legacyRecord();
            else if(kind.equals("GENERATION"))identity=root.generationRecord();
            else if(kind.equals("HANDOFF")){
                JsonObject request=GatewayKeyHandoffProtocolTest.intent();request.addProperty("operator","admin");identity=request.get("handoffId").getAsString();
                var model=new GatewayKeyHandoffJournalTest.Root(request);
                new GatewayKeyHandoffJournal(directory.resolve("gateway-key-handoffs"),point->{},root.history()).submit(request,model::call);
                JsonObject c=new JsonObject();c.addProperty("kind","HANDOFF");c.add("request",request.deepCopy());c.addProperty("outcome","COMPLETED");root.correlations.put("handoffs:"+identity,c);
            }else{
                identity=UUID.randomUUID().toString();JsonObject request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",identity);request.addProperty("passphrase","synthetic-unused-passphrase");
                JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(GatewayKeyWorkflowAdmission.Kind.LEGACY,request,"admin");
                if(value.equals("ADMISSION")||value.equals("NOT_DISPATCHED_BOUND"))root.negativeAdmission(identity,metadata);
                if(kind.equals("NOT_DISPATCHED"))new GatewayKeyNoDispatchJournal(directory,new GatewayKeyNoDispatchArchive(directory,this::endpoint),root.history()).record(GatewayKeyWorkflowAdmission.Kind.LEGACY,identity,metadata);
            }
            if(value.equals("LEGACY_PAGED"))for(int i=1;i<23;i++)root.legacyRecord();
            originalFiles=GatewayKeyJournalTest.files(directory);
            root.correlations.forEach((id,valueCopy)->originalCorrelations.put(id,valueCopy.deepCopy()));
        }
        byte[] endpoint(byte[] raw)throws Exception{
            JsonObject wire=GatewayKeyGenerationProtocol.strict(raw);JsonObject request=wire.has("request")?wire.getAsJsonObject("request"):wire;
            return GatewayKeyProtocol.string(request,"action").startsWith("sender-private-fence")?fences.endpoint(raw):root.endpoint(raw);
        }
        GatewayKeyArchiveCatalog catalog(){return new GatewayKeyArchiveCatalog(directory,this::endpoint);}
        @Override public void checkXSRFToken(GwtXSRFToken token)throws GwtKuraException{if(token==null||!session.equals(token.getToken()))throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);}
        @Override protected void requireAdmin(){if(denied)throw new SecurityException("synthetic non-admin session");}
        @Override protected boolean isSecureChannel(){return true;}
        @Override protected String operator(){return foreignOwner?"other-admin":"admin";}
        @Override public GwtGatewayKeyArchive getArchive(GwtXSRFToken token,String type,String id)throws GwtKuraException{
            reviewRequests++;var result=super.getArchive(token,type,id);if(delayedReview)pause();return result;
        }
        @Override public GwtGatewayKeyArchive archiveRecord(GwtXSRFToken token,String type,String id,String sha,boolean continuation)throws GwtKuraException{
            archiveRequests++;return super.archiveRecord(token,type,id,sha,continuation);
        }
        static void pause(){try{Thread.sleep(600);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}}
        void mode(String value){
            root.loseBeforeIntent=value.equals("before");fences.loseBefore=value.equals("before");root.loseAfterIntent=value.equals("after-intent");
            root.loseAfterReceipt=value.equals("after-receipt");fences.loseAfter=value.equals("after-receipt");root.offline=value.equals("offline");fences.offline=value.equals("offline");
            delayedReview=value.equals("delay-review");delayedToken=value.equals("delay-token");loseHttp=value.equals("lose-http");foreignOwner=value.equals("foreign-owner");denied=value.equals("deny-admin");
            if(value.equals("stale"))root.correlations.values().forEach(c->c.addProperty("responseSha256","f".repeat(64)));
            if(value.equals("healthy")){root.correlations.clear();originalCorrelations.forEach((id,copy)->root.correlations.put(id,copy.deepCopy()));}
        }
        JsonObject metrics()throws Exception{
            JsonObject v=new JsonObject();v.addProperty("kind",kind);v.addProperty("identity",identity);v.addProperty("keyWriters",keyWriters);
            v.addProperty("firstWrites",root.firstWrites+fences.writes);v.addProperty("continuations",root.continuations);v.addProperty("archiveRequests",archiveRequests);v.addProperty("reviewRequests",reviewRequests);
            v.addProperty("namespaceBound",Files.exists(directory.resolve("gateway-key-namespace.json")));
            var current=GatewayKeyJournalTest.files(directory);v.addProperty("originalsPreserved",originalFiles.entrySet().stream().allMatch(e->e.getValue().equals(current.get(e.getKey()))));
            try{var view=catalog().review(kind,identity,"admin");if(view.archiveId!=null)v.addProperty("archiveId",view.archiveId);}catch(Exception ignored){}
            return v;
        }
    }
    public static void main(String[] args) throws Exception {
        web = Path.of(args[0]).toRealPath(); state = Path.of(args[1]).toRealPath();
        KeyStore keys = KeyStore.getInstance("PKCS12"); try (InputStream input = Files.newInputStream(Path.of(args[2]))) { keys.load(input, "fixture-only".toCharArray()); }
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); km.init(keys, "fixture-only".toCharArray());
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 8); server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(Executors.newFixedThreadPool(4)); server.createContext("/", ArchiveUiFixtureServer::handle); server.start();
        System.out.println("FIXTURE_READY https://127.0.0.1:"+server.getAddress().getPort()); System.out.flush();
    }
    private static void handle(HttpExchange exchange) throws IOException {
        try {
            Fixture fixture = null;
            for (String cookie : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
                for (String part : cookie.split(";")) { if (part.trim().startsWith("__Host-archive-fixture=")) { fixture = fixtures.get(part.trim().substring("__Host-archive-fixture=".length())); } }
            }
            if (fixture == null) {
                String query=String.valueOf(exchange.getRequestURI().getQuery());String kind="LEGACY";for(String candidate:new String[]{"LEGACY_PAGED","NOT_DISPATCHED_BOUND","NOT_DISPATCHED","GENERATION","HANDOFF","ADMISSION"})if(query.contains("kind="+candidate)){kind=candidate;break;}fixture = new Fixture(kind); fixtures.put(fixture.session, fixture);
                exchange.getResponseHeaders().add("Set-Cookie", "__Host-archive-fixture="+fixture.session+"; Secure; HttpOnly; SameSite=Strict; Path=/");
            }
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/fixture/state")) {
                JsonObject v=fixture.metrics();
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
                    try (InputStream input = Files.newInputStream(web.resolve("archivefixture").resolve(strong+".gwt.rpc"))) { return SerializationPolicyLoader.loadFromStream(input, null); }
                    catch (Exception failure) { throw new IllegalStateException("fixture policy unavailable"); }
                });
                Object value;
                if (service == GwtSecurityTokenService.class) { if(fixture.delayedToken)Fixture.pause();value = new GwtXSRFToken(fixture.session); }
                else { value = request.getMethod().invoke(fixture, request.getParameters()); }
                if(fixture.loseHttp&&request.getMethod().getName().equals("archiveRecord")){fixture.loseHttp=false;respond(exchange,500,"text/plain",new byte[0]);return;}
                respond(exchange, 200, "application/json;charset=utf-8", RPC.encodeResponseForSuccess(request.getMethod(), value, request.getSerializationPolicy()).getBytes(StandardCharsets.UTF_8)); return;
            }
            if (path.equals("/")) {
                String html = "<!doctype html><html lang=\""+(String.valueOf(exchange.getRequestURI().getQuery()).contains("locale=zh_CN")?"zh-CN":"en")+"\"><head><meta charset=utf-8><title>Key history archive fixture</title><meta name=viewport content=\"width=device-width,initial-scale=1\"></head><body><script src=\"/archivefixture/archivefixture.nocache.js\"></script></body></html>";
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
