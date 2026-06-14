package com.eventledger.gateway.client;

import com.eventledger.gateway.model.TransactionType;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Component
@RequiredArgsConstructor
@Slf4j
public class AccountServiceClient {
    
    private final RestTemplate restTemplate;
    
    @Value("${account-service.url}")
    private String accountServiceUrl;
    
    private static final String TRACE_ID_HEADER = "X-Trace-Id";
    
    @CircuitBreaker(name = "accountService", fallbackMethod = "applyTransactionFallback")
    @Retry(name = "accountService")
    @TimeLimiter(name = "accountService")
    public CompletableFuture<Boolean> applyTransaction(
            String accountId,
            String eventId,
            TransactionType type,
            BigDecimal amount,
            String currency,
            String eventTimestamp,
            String metadata) {
        
        String traceId = MDC.get("traceId");
        
        log.info("Calling Account Service - accountId: {}, eventId: {}, traceId: {}", 
                accountId, eventId, traceId);
        
        return CompletableFuture.supplyAsync(() -> {
            try {
                Map<String, Object> requestBody = new HashMap<>();
                requestBody.put("eventId", eventId);
                requestBody.put("type", type);
                requestBody.put("amount", amount);
                requestBody.put("currency", currency);
                requestBody.put("eventTimestamp", eventTimestamp);
                requestBody.put("metadata", metadata);
                
                HttpHeaders headers = new HttpHeaders();
                headers.set(TRACE_ID_HEADER, traceId);
                
                HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);
                
                String url = accountServiceUrl + "/accounts/" + accountId + "/transactions";
                
                ResponseEntity<Map> response = restTemplate.exchange(
                        url,
                        HttpMethod.POST,
                        entity,
                        Map.class
                );
                
                log.info("Account Service responded successfully - eventId: {}, traceId: {}", eventId, traceId);
                return response.getStatusCode().is2xxSuccessful();
                
            } catch (RestClientException e) {
                log.error("Account Service call failed - eventId: {}, error: {}, traceId: {}", 
                        eventId, e.getMessage(), traceId);
                throw e;
            }
        });
    }
    
    @SuppressWarnings("unused")
    private CompletableFuture<Boolean> applyTransactionFallback(
            String accountId,
            String eventId,
            TransactionType type,
            BigDecimal amount,
            String currency,
            String eventTimestamp,
            String metadata,
            Exception e) {
        
        String traceId = MDC.get("traceId");
        log.error("Circuit breaker fallback triggered - eventId: {}, error: {}, traceId: {}", 
                eventId, e.getMessage(), traceId);
        
        return CompletableFuture.completedFuture(false);
    }
}
