package org.eclipse.kura.web.server.remote;
import org.eclipse.kura.management.local.remote.RemoteIdentityStore;
import org.eclipse.kura.management.local.remote.RemoteIdentityRequestContext;

import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import com.google.gson.JsonObject;
import com.google.gwt.user.server.rpc.*;
import com.sun.net.httpserver.*;
import org.eclipse.kura.web.server.GwtRemoteManagementServiceImpl;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtRemoteManagementService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;

/** Synthetic authenticated session; actual production CSR/filesystem and GWT RPC. No Root or agent call. */
public final class CsrUiFixtureServer {
    private static Path web,state;
    private static final Map<String,Fixture> sessions=new ConcurrentHashMap<>();
    private static final class Fixture extends GwtRemoteManagementServiceImpl {
        final String session=UUID.randomUUID().toString();
        final Path original;volatile Path current;
        volatile String mode="healthy";
        final AtomicInteger attempts=new AtomicInteger(),lists=new AtomicInteger(),contexts=new AtomicInteger();
        Fixture() throws Exception {
            Path home=Files.createDirectory(state.resolve(session),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            original=Files.createDirectory(home.resolve("original"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));current=original;
        }
        @Override public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            if(token==null || !session.equals(token.getToken()))throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
        @Override protected boolean agentInstalled(){return true;}
        @Override protected RemoteIdentityStore identityStore(){return new RemoteIdentityStore(current.resolve("management-enrollment"));}
        @Override protected RemoteIdentityRequestContext identityRequestContext(){return new RemoteIdentityRequestContext(current);}
        @Override protected org.eclipse.kura.management.RemoteManagementService remoteService(){throw new AssertionError("No agent/native service in this fixture");}
        @Override public String getIdentityRequestContext(GwtXSRFToken token)throws GwtKuraException{contexts.incrementAndGet();return super.getIdentityRequestContext(token);}
        @Override public GwtRemoteIdentity prepareIdentityInContext(GwtXSRFToken token,String context,String request,String gateway)throws GwtKuraException{
            attempts.incrementAndGet();if(mode.equals("before"))throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR);
            GwtRemoteIdentity result=super.prepareIdentityInContext(token,context,request,gateway);
            if(mode.equals("lose"))throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE);
            return result;
        }
        @Override public List<GwtRemoteIdentity> listIdentityRequestsInContext(GwtXSRFToken token,String context)throws GwtKuraException{
            lists.incrementAndGet();return super.listIdentityRequestsInContext(token,context);
        }
        @Override public List<GwtRemoteIdentity> listIdentityRequests(GwtXSRFToken token)throws GwtKuraException{
            lists.incrementAndGet();return super.listIdentityRequests(token);
        }
        synchronized void mode(String value)throws Exception{
            if(value.equals("swap")){
                Path other=Files.createDirectory(original.getParent().resolve("other-"+UUID.randomUUID()),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                new RemoteIdentityRequestContext(other).requireOrCreate(UUID.randomUUID().toString());current=other;
            }else if(value.equals("original")){current=original;}
            else{mode=value;}
        }
        JsonObject metrics()throws Exception{
            JsonObject value=new JsonObject();value.addProperty("attempts",attempts.get());value.addProperty("lists",lists.get());value.addProperty("contexts",contexts.get());
            Path stage=original.resolve("management-enrollment");int requests=0;String digest="";
            if(Files.isDirectory(stage))try(var paths=Files.list(stage)){
                for(Path path:paths.filter(Files::isDirectory).toList()){
                    requests++;Path key=path.resolve("private.pk8");if(Files.exists(key))digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(key)));
                }
            }
            value.addProperty("requests",requests);value.addProperty("keySha256",digest);return value;
        }
    }
    public static void main(String[] args)throws Exception{
        web=Path.of(args[0]).toRealPath();state=Path.of(args[1]).toRealPath();
        KeyStore keys=KeyStore.getInstance("PKCS12");try(InputStream input=Files.newInputStream(Path.of(args[2]))){keys.load(input,"fixture-only".toCharArray());}
        KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(keys,"fixture-only".toCharArray());
        SSLContext tls=SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(),null,null);
        HttpsServer server=HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1",0),8);server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(Executors.newFixedThreadPool(4));server.createContext("/",CsrUiFixtureServer::handle);server.start();
        System.out.println("FIXTURE_READY https://127.0.0.1:"+server.getAddress().getPort());System.out.flush();
    }
    private static void handle(HttpExchange exchange)throws IOException{
        try{
            Fixture fixture=null;
            for(String cookie:exchange.getRequestHeaders().getOrDefault("Cookie",List.of()))for(String part:cookie.split(";"))
                if(part.trim().startsWith("__Host-csr-fixture="))fixture=sessions.get(part.trim().substring("__Host-csr-fixture=".length()));
            if(fixture==null){fixture=new Fixture();sessions.put(fixture.session,fixture);exchange.getResponseHeaders().add("Set-Cookie","__Host-csr-fixture="+fixture.session+"; Secure; HttpOnly; SameSite=Strict; Path=/");}
            String path=exchange.getRequestURI().getPath();
            if(path.equals("/fixture/state")){respond(exchange,200,"application/json",fixture.metrics().toString());return;}
            if(path.equals("/fixture/mode") && exchange.getRequestMethod().equals("POST")){
                fixture.mode(new String(exchange.getRequestBody().readNBytes(64),StandardCharsets.US_ASCII));respond(exchange,200,"text/plain","");return;
            }
            if(exchange.getRequestMethod().equals("POST") && (path.endsWith("/remoteManagement") || path.endsWith("/xsrf"))){
                String body=new String(exchange.getRequestBody().readNBytes(65537),StandardCharsets.UTF_8);if(body.length()>65536)throw new IOException();
                Class<?> service=path.endsWith("/xsrf")?GwtSecurityTokenService.class:GwtRemoteManagementService.class;
                RPCRequest request=RPC.decodeRequest(body,service,(module,strong)->{
                    if(!strong.matches("[A-F0-9]{32}"))throw new IllegalArgumentException();
                    try(InputStream input=Files.newInputStream(web.resolve("csrfixture").resolve(strong+".gwt.rpc"))){return SerializationPolicyLoader.loadFromStream(input,null);}
                    catch(Exception error){throw new IllegalStateException("fixture policy unavailable");}
                });
                Object result=service==GwtSecurityTokenService.class?new GwtXSRFToken(fixture.session):request.getMethod().invoke(fixture,request.getParameters());
                respond(exchange,200,"application/json;charset=utf-8",RPC.encodeResponseForSuccess(request.getMethod(),result,request.getSerializationPolicy()));return;
            }
            if(path.equals("/")){
                boolean zh="locale=zh_CN".equals(exchange.getRequestURI().getQuery());
                respond(exchange,200,"text/html;charset=utf-8","<!doctype html><html lang=\""+(zh?"zh-CN":"en")+"\"><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\"><title>CSR request fixture</title></head><body><script src=\"/csrfixture/csrfixture.nocache.js\"></script></body></html>");return;
            }
            Path file=web.resolve(path.substring(1)).normalize();if(!file.startsWith(web)||!Files.isRegularFile(file)){respond(exchange,404,"text/plain","");return;}
            byte[] data=Files.readAllBytes(file);exchange.getResponseHeaders().set("Content-Type",path.endsWith(".js")?"text/javascript":"application/octet-stream");exchange.sendResponseHeaders(200,data.length);exchange.getResponseBody().write(data);
        }catch(InvocationTargetException failure){respond(exchange,500,"text/plain","synthetic lost response");}
        catch(Exception failure){System.err.println("FIXTURE_ERROR "+failure.getClass().getSimpleName());respond(exchange,500,"text/plain","fixture unavailable");}
        finally{exchange.close();}
    }
    private static void respond(HttpExchange exchange,int status,String type,String value)throws IOException{
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type",type);exchange.getResponseHeaders().set("Cache-Control","no-store");
        exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
    }
}
