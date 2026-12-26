package com.chozy.server.common.security;

import com.chozy.server.common.error.ErrorCode;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.web.filter.OncePerRequestFilter;

/** Per-instance backstop. Only the servlet peer address is trusted. */
final class RequestLimitFilter extends OncePerRequestFilter {
  private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);
  private static final int MAX_PEERS = 20_000;
  private final LinkedHashMap<String, Window> windows = new LinkedHashMap<>();
  private final SecurityErrorWriter errors;
  private final LongSupplier clock;
  private final int totalLimit;
  private final int writeLimit;

  private static final class Window {
    final long start;
    int total;
    int writes;

    Window(long start) {
      this.start = start;
    }
  }

  RequestLimitFilter(SecurityErrorWriter errors, LongSupplier clock, int totalLimit, int writeLimit) {
    if (totalLimit < 1 || writeLimit < 1 || writeLimit > totalLimit) {
      throw new IllegalArgumentException("Require 0 < write limit <= total request limit");
    }
    this.errors = errors;
    this.clock = clock;
    this.totalLimit = totalLimit;
    this.writeLimit = writeLimit;
  }

  private synchronized long retryAfter(String peer, boolean write) {
    long now = clock.getAsLong();
    while (!windows.isEmpty() && now - windows.firstEntry().getValue().start >= MINUTE) {
      windows.pollFirstEntry();
    }
    Window window = windows.get(peer);
    if (window == null) {
      if (windows.size() >= MAX_PEERS) return 1;
      window = new Window(now);
      windows.put(peer, window);
    }
    if (window.total >= totalLimit || (write && window.writes >= writeLimit)) {
      return TimeUnit.NANOSECONDS.toSeconds(MINUTE - (now - window.start) - 1) + 1;
    }
    window.total++;
    if (write) window.writes++;
    return 0;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
      FilterChain chain) throws ServletException, IOException {
    boolean write = switch (request.getMethod()) {
      case "OPTIONS", "HEAD", "GET" -> false;
      default -> true;
    };
    long retry = retryAfter(request.getRemoteAddr(), write);
    if (retry > 0) {
      response.setHeader("Retry-After", Long.toString(retry));
      errors.write(response, ErrorCode.TOO_MANY_REQUESTS);
      return;
    }
    chain.doFilter(request, response);
  }
}
