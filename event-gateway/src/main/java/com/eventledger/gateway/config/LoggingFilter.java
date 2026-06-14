package com.eventledger.gateway.config;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.UUID;

@Component
public class LoggingFilter implements Filter {
    
    private static final String TRACE_ID_HEADER = "X-Trace-Id";
    private static final String TRACE_ID_MDC_KEY = "traceId";
    
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        
        // Generate trace ID for each request
        String traceId = UUID.randomUUID().toString();
        
        // Store in MDC for logging
        MDC.put(TRACE_ID_MDC_KEY, traceId);
        MDC.put("service", "event-gateway");
        
        // Store as request attribute for propagation
        request.setAttribute(TRACE_ID_MDC_KEY, traceId);
        
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.clear();
        }
    }
}
