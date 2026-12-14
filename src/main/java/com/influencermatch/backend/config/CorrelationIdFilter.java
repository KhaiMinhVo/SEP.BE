package com.influencermatch.backend.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@lombok.extern.slf4j.Slf4j
public class CorrelationIdFilter implements Filter {
  @org.springframework.beans.factory.annotation.Value("${application.performance.slow-request-ms:1000}")
  private long slowRequestMs = 1000;
  public static final String HEADER = "X-Correlation-ID";
  private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    HttpServletRequest req = (HttpServletRequest) request;
    HttpServletResponse res = (HttpServletResponse) response;
    String candidate = req.getHeader(HEADER);
    String traceId =
        candidate != null && SAFE.matcher(candidate).matches()
            ? candidate
            : UUID.randomUUID().toString();
    MDC.put("traceId", traceId);
    res.setHeader(HEADER, traceId);
    long started = System.nanoTime();
    try {
      chain.doFilter(request, response);
    } finally {
      // Streaming responses remain open by design; query strings can contain credentials.
      long elapsedMs = (System.nanoTime() - started) / 1_000_000;
      if (!req.isAsyncStarted() && elapsedMs >= slowRequestMs) {
        log.warn("Slow request method={} path={} status={} elapsedMs={} traceId={}",
            req.getMethod(), req.getRequestURI(), res.getStatus(), elapsedMs, traceId);
      }
      MDC.remove("traceId");
    }
  }
}
