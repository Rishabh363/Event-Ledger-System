package com.eventledger.gateway.controller;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class HealthController {
    
    private final JdbcTemplate jdbcTemplate;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("status", "UP");
        health.put("service", "event-gateway");
        health.put("timestamp", Instant.now().toString());
        
        // Check database connectivity
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            health.put("database", "UP");
        } catch (Exception e) {
            health.put("database", "DOWN");
            health.put("status", "DEGRADED");
        }
        
        // Check circuit breaker state
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker("accountService");
        Map<String, Object> cbState = new LinkedHashMap<>();
        cbState.put("state", circuitBreaker.getState().toString());
        cbState.put("failureRate", String.format("%.2f%%", circuitBreaker.getMetrics().getFailureRate()));
        cbState.put("slowCallRate", String.format("%.2f%%", circuitBreaker.getMetrics().getSlowCallRate()));
        health.put("circuitBreaker", cbState);
        
        return ResponseEntity.ok(health);
    }
}
