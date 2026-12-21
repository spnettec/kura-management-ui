// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import com.google.gson.Gson;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.kura.system.SystemService;

/** Public login branding. Never evaluate skin scripts or resolve request-supplied filenames. */
public final class BrandingServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    SystemService system;

    @Override protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!request.isSecure()) { response.sendError(403); return; }
        if (!"/theme.json".equals(request.getPathInfo())) { response.sendError(404); return; }
        response.setHeader("Cache-Control","no-store");
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("Content-Security-Policy","default-src 'none'; frame-ancestors 'none'");
        response.setContentType("application/json;charset=UTF-8");
        String directory = system.getKuraStyleDirectory();
        Map<String,String> theme = Map.of();
        try { if (directory!=null && !directory.isBlank()) theme=read(Path.of(directory)); }
        catch (RuntimeException unavailable) { /* An invalid optional skin cannot interrupt login. */ }
        response.getWriter().write(new Gson().toJson(theme));
    }

    static Map<String,String> read(Path dir) {
        Map<String,String> result = new HashMap<>();
        if (!dir.isAbsolute() || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return result;
        Path props = dir.resolve("react.properties");
        if (Files.isRegularFile(props,LinkOption.NOFOLLOW_LINKS)) try (var in=Files.newInputStream(props,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=in.readNBytes(4097);
            if (bytes.length<=4096) {
                Properties settings=new Properties();
                settings.load(new StringReader(new String(bytes,StandardCharsets.UTF_8)));
                for (String key : List.of("brand","title.zh","title.en","accent","navigation")) {
                    String value=settings.getProperty(key,"").trim();
                    boolean color=key.equals("accent") || key.equals("navigation");
                    if (color ? value.matches("#[A-Fa-f0-9]{6}") : !value.isBlank()
                            && value.length() <= (key.equals("brand")?16:48) && value.codePoints().noneMatch(Character::isISOControl))
                        result.put(key,value);
                }
            }
        } catch (IOException | IllegalArgumentException ignore) { /* Use defaults. */ }
        firstImage(result,"logo",dir,"logo.png","logo.jpg","logo.jpeg");
        firstImage(result,"favicon",dir,"favicon-32x32.png","favicon-16x16.png","favicon-96x96.png","favicon.ico");
        return result;
    }

    private static void firstImage(Map<String,String> result, String name, Path dir, String... files) {
        for (String key : files) {
            Path file=dir.resolve(key);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
                var value=image(in,128*1024);
                if (value!=null) { result.put(name,value); return; }
            } catch (IOException ignore) { /* Try the next approved variant. */ }
        }
    }

    static String image(InputStream stream, int limit) throws IOException {
        if (stream==null) return null;
        byte[] data=stream.readNBytes(limit+1);
        if (data.length<12 || data.length>limit) return null;
        var header=HexFormat.of().formatHex(data,0,8);
        String type;
        if ("89504e470d0a1a0a".equals(header)) type="png";
        else if (header.startsWith("ffd8ff")) type="jpeg";
        else if (header.startsWith("00000100")) type="x-icon";
        else if (header.startsWith("474946383761") || header.startsWith("474946383961")) type="gif";
        else return null;
        return "data:image/"+type+";base64,"+Base64.getEncoder().encodeToString(data);
    }
}
