// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.web.react;

import java.io.IOException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class Assets extends HttpServlet {
    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
        // HttpService owns the listeners. This public shell grants no REST session.
        String path = req.getPathInfo();
        boolean index = path == null || "/".equals(path) || "/index.html".equals(path);
        if (index) {
            path = "/index.html";
        } else if (!path.matches("/assets/[a-zA-Z0-9_-]+\\.(js|css)")) {
            res.sendError(404);
            return;
        }
        try (var in = Assets.class.getResourceAsStream("/www" + path)) {
            if (in == null) { res.sendError(404); return; }
            res.setHeader("Cache-Control", index ? "no-store" : "public, max-age=31536000, immutable");
            res.setHeader("X-Content-Type-Options", "nosniff");
            res.setHeader("Content-Security-Policy", "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; style-src 'self' 'unsafe-inline'; img-src 'self' data:");
            res.setContentType(index ? "text/html;charset=UTF-8" : path.endsWith(".js") ? "text/javascript" : "text/css");
            in.transferTo(res.getOutputStream());
        }
    }
}
