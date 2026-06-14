package com.eventledger.gateway.service;

import com.eventledger.gateway.client.AccountServiceClient;
import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.dto.EventResponse;
import com.eventledger.gateway.exception.ServiceUnavailableException;
import com.eventledger.gateway.model.Event;
import com.eventledger.gateway.repository.EventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class EventService {
    
    private final EventRepository eventRepository;
    private final AccountServiceClient accountServiceClient;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();
    
    @Transactional
    public EventResponse submitEvent(EventRequest request) {
        String traceId = MDC.get("traceId");
        
        log.info("Submitting event - eventId: {}, accountId: {}, type: {}, amount: {}, traceId: {}", 
                request.getEventId(), request.getAccountId(), request.getType(), 
                request.getAmount(), traceId);
        
        // Check for duplicate event (idempotency)
        Optional<Event> existingEvent = eventRepository.findByEventId(request.getEventId());
        if (existingEvent.isPresent()) {
            log.info("Duplicate event detected - eventId: {}, traceId: {}", request.getEventId(), traceId);
            return convertToResponse(existingEvent.get());
        }
        
        // Store event in Gateway database
        Event event = Event.builder()
                .eventId(request.getEventId())
                .accountId(request.getAccountId())
                .type(request.getType())
                .amount(request.getAmount())
                .currency(request.getCurrency())
                .eventTimestamp(Instant.parse(request.getEventTimestamp()))
                .receivedAt(Instant.now())
                .metadata(request.getMetadata() != null ? request.getMetadata().toString() : null)
                .status("PENDING")
                .build();
        
        eventRepository.save(event);
        log.info("Event stored in gateway - eventId: {}, traceId: {}", request.getEventId(), traceId);
        
        // Check circuit breaker state before calling Account Service
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker("accountService");
        if (circuitBreaker.getState() == CircuitBreaker.State.OPEN) {
            log.warn("Circuit breaker is OPEN - Account Service unavailable - eventId: {}, traceId: {}", 
                    request.getEventId(), traceId);
            event.setStatus("FAILED");
            eventRepository.save(event);
            throw new ServiceUnavailableException(
                    "Account Service is currently unavailable. Event has been stored and will be processed later.");
        }
        
        // Call Account Service with resiliency patterns
        try {
            CompletableFuture<Boolean> future = accountServiceClient.applyTransaction(
                    request.getAccountId(),
                    request.getEventId(),
                    request.getType(),
                    request.getAmount(),
                    request.getCurrency(),
                    request.getEventTimestamp(),
                    request.getMetadata() != null ? request.getMetadata().toString() : null
            );
            
            Boolean success = future.get(4, TimeUnit.SECONDS);
            
            if (Boolean.TRUE.equals(success)) {
                event.setStatus("COMPLETED");
                eventRepository.save(event);
                log.info("Event processed successfully - eventId: {}, traceId: {}", request.getEventId(), traceId);
            } else {
                event.setStatus("FAILED");
                eventRepository.save(event);
                log.error("Account Service call failed - eventId: {}, traceId: {}", request.getEventId(), traceId);
                throw new ServiceUnavailableException(
                        "Failed to apply transaction to Account Service. Event has been stored.");
            }
            
        } catch (Exception e) {
            event.setStatus("FAILED");
            eventRepository.save(event);
            log.error("Error calling Account Service - eventId: {}, error: {}, traceId: {}", 
                    request.getEventId(), e.getMessage(), traceId);
            throw new ServiceUnavailableException(
                    "Account Service is currently unavailable. Event has been stored and will be processed later.");
        }
        
        return convertToResponse(event);
    }
    
    @Transactional(readOnly = true)
    public EventResponse getEvent(String eventId) {
        String traceId = MDC.get("traceId");
        
        log.info("Retrieving event - eventId: {}, traceId: {}", eventId, traceId);
        
        Event event = eventRepository.findByEventId(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found: " + eventId));
        
        return convertToResponse(event);
    }
    
    @Transactional(readOnly = true)
    public List<EventResponse> getEventsByAccount(String accountId) {
        String traceId = MDC.get("traceId");
        
        log.info("Retrieving events for account - accountId: {}, traceId: {}", accountId, traceId);
        
        List<Event> events = eventRepository.findByAccountIdOrderByEventTimestampAsc(accountId);
        
        log.info("Found {} events for account - accountId: {}, traceId: {}", events.size(), accountId, traceId);
        
        return events.stream()
                .map(this::convertToResponse)
                .collect(Collectors.toList());
    }
    
    private EventResponse convertToResponse(Event event) {
        JsonNode metadata = null;
        if (event.getMetadata() != null) {
            try {
                metadata = objectMapper.readTree(event.getMetadata());
            } catch (JsonProcessingException e) {
                log.warn("Failed to parse metadata for event: {}", event.getEventId());
            }
        }
        
        return EventResponse.builder()
                .eventId(event.getEventId())
                .accountId(event.getAccountId())
                .type(event.getType().name())
                .amount(event.getAmount())
                .currency(event.getCurrency())
                .eventTimestamp(event.getEventTimestamp().toString())
                .metadata(metadata)
                .receivedAt(event.getReceivedAt().toString())
                .status(event.getStatus())
                .build();
    }
}
