package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public final class LocalBoundary implements Filter {
  private final ConcurrentHashMap<String, String> sessions = new ConcurrentHashMap<>();

  public String session(HttpServletRequest request, HttpServletResponse response) {
    String sid = "";
    if (request.getCookies() != null)
      for (Cookie c : request.getCookies())
        if (c.getName().equals("switchback_session")) sid = c.getValue();
    if (!sessions.containsKey(sid)) {
      sid = id("sid_");
      if (sessions.size() > 256) sessions.remove(sessions.keys().nextElement());
      sessions.put(sid, id("csrf_"));
    }
    response.addHeader(
        "Set-Cookie", "switchback_session=" + sid + "; Path=/; HttpOnly; SameSite=Strict");
    return sessions.get(sid);
  }

  private void reject(HttpServletResponse response, int status, String code, String message)
      throws IOException {
    response.setStatus(status);
    response.setContentType("application/json");
    response.getWriter().write(json(Map.of("error", Map.of("code", code, "message", message))));
  }

  @Override
  public void doFilter(ServletRequest raw, ServletResponse out, FilterChain chain)
      throws IOException, ServletException {
    HttpServletRequest request = (HttpServletRequest) raw;
    HttpServletResponse response = (HttpServletResponse) out;
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("Referrer-Policy", "no-referrer");
    response.setHeader("X-Frame-Options", "DENY");
    response.setHeader("Cache-Control", "no-store");
    response.setHeader(
        "Content-Security-Policy",
        "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self'"
            + " data:; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors"
            + " 'none'");
    if (!Set.of("127.0.0.1", "localhost", "::1", "[::1]").contains(request.getServerName())) {
      reject(response, 400, "host_boundary", "Use the owned loopback workspace address.");
      return;
    }
    if (request.getRequestURI().startsWith("/api/")
        && !Set.of("GET", "HEAD").contains(request.getMethod())) {
      String origin = request.getHeader("Origin");
      if (origin != null && !origin.equals("http://" + request.getHeader("Host"))) {
        reject(response, 403, "origin_boundary", "Use this workspace from its own browser origin.");
        return;
      }
      String sid = "";
      if (request.getCookies() != null)
        for (Cookie c : request.getCookies())
          if (c.getName().equals("switchback_session")) sid = c.getValue();
      String expected = sessions.get(sid), given = request.getHeader("X-Switchback-CSRF");
      if (expected == null
          || given == null
          || !MessageDigest.isEqual(
              expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8))) {
        reject(
            response,
            403,
            "session_expired",
            "Reload the local workspace session before making changes.");
        return;
      }
    }
    chain.doFilter(request, response);
  }
}
