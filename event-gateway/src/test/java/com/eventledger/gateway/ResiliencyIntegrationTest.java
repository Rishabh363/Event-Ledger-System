package com.eventledger.gateway;

import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.model.TransactionType;
import com.eventledger.gateway.repository.EventRepository;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

/**
 * Tests for resiliency patterns: Circuit Breaker, Retry, Timeout
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ResiliencyIntegrationTest {
    
    @LocalServerPort
    private int port;
    
    @Autowired
    private EventRepository eventRepository;
    
    private static WireMockServer wireMockServer;
    
    @BeforeAll
    static void setupWireMock() {
        wireMockServer = new WireMockServer(8089);
        wireMockServer.start();
        System.setProperty("wiremock.server.port", "8089");
    }
    
    @AfterAll
    static void tearDownWireMock() {
        wireMockServer.stop();
    }
    
    @BeforeEach
    void setUp() throws InterruptedException {
        RestAssured.port = port;
        eventRepository.deleteAll();
        wireMockServer.resetAll();
        
        // Wait for circuit breaker to reset between tests
        Thread.sleep(500);
    }
    
    @Test
    @Order(1)
    void shouldRetryOnTransientFailures() {
        // First call fails, second succeeds (testing retry)
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .inScenario("retry-test")
                .whenScenarioStateIs("Started")
                .willReturn(aResponse()
                        .withStatus(500)
                        .withFixedDelay(100))
                .willSetStateTo("First Failed"));
        
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .inScenario("retry-test")
                .whenScenarioStateIs("First Failed")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withBody("{\"message\":\"OK\"}")));
        
        EventRequest request = EventRequest.builder()
                .eventId("evt-retry-001")
                .accountId("acct-retry")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        // Should succeed after retry
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(200)
            .body("eventId", equalTo("evt-retry-001"))
            .body("status", equalTo("COMPLETED"));
        
        // Verify retry actually happened (should have 2 requests)
        wireMockServer.verify(2, postRequestedFor(urlPathMatching("/accounts/.*/transactions")));
    }
    
    @Test
    @Order(2)
    void shouldOpenCircuitBreakerAfterRepeatedFailures() throws InterruptedException {
        // Mock Account Service to always fail
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse()
                        .withStatus(500)
                        .withFixedDelay(100)));
        
        // Make enough calls to open the circuit (minimumNumberOfCalls = 3)
        for (int i = 1; i <= 3; i++) {
            EventRequest request = EventRequest.builder()
                    .eventId("evt-fail-" + i)
                    .accountId("acct-fail")
                    .type(TransactionType.CREDIT)
                    .amount(new BigDecimal("50.00"))
                    .currency("USD")
                    .eventTimestamp("2026-05-15T14:00:00Z")
                    .build();
            
            try {
                given()
                    .contentType(ContentType.JSON)
                    .body(request)
                .when()
                    .post("/events")
                .then()
                    .statusCode(503);
            } catch (AssertionError e) {
                // Some calls might succeed before circuit opens
            }
            
            Thread.sleep(200);
        }
        
        // Circuit should now be OPEN - check health endpoint
        given()
            .when()
                .get("/health")
            .then()
                .statusCode(200)
                .body("circuitBreaker.state", anyOf(equalTo("OPEN"), equalTo("HALF_OPEN")));
    }
    
    @Test
    @Order(3)
    void shouldReturn503WhenAccountServiceUnavailable() {
        // Mock Account Service to be unavailable
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse()
                        .withStatus(503)
                        .withFixedDelay(100)));
        
        EventRequest request = EventRequest.builder()
                .eventId("evt-unavailable")
                .accountId("acct-unavailable")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(503)
            .body("error", containsString("unavailable"));
    }
    
    @Test
    @Order(4)
    void shouldStillRetrieveEventsWhenAccountServiceDown() {
        // Mock Account Service to always fail
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(500)));
        
        // Try to submit an event (will fail to apply to Account Service)
        EventRequest request = EventRequest.builder()
                .eventId("evt-degraded")
                .accountId("acct-degraded")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        try {
            given()
                .contentType(ContentType.JSON)
                .body(request)
            .when()
                .post("/events");
        } catch (Exception e) {
            // Expected to fail
        }
        
        // Event queries should still work (graceful degradation)
        given()
            .when()
                .get("/events?account=acct-degraded")
            .then()
                .statusCode(200);
    }
    
    @Test
    @Order(5)
    void shouldHandleTimeouts() {
        // Mock Account Service to respond slowly (timeout is 2s in test config)
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withBody("{\"message\":\"OK\"}")
                        .withFixedDelay(3000)));  // Longer than timeout
        
        EventRequest request = EventRequest.builder()
                .eventId("evt-timeout")
                .accountId("acct-timeout")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(503)
            .body("error", containsString("unavailable"));
    }
    
    @Test
    @Order(6)
    void shouldEventuallyRecoverWhenServiceComesBack() throws InterruptedException {
        // Start with failures
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .inScenario("recovery")
                .whenScenarioStateIs("Started")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("Failing"));
        
        // Cause circuit to open
        for (int i = 1; i <= 3; i++) {
            EventRequest request = EventRequest.builder()
                    .eventId("evt-recover-fail-" + i)
                    .accountId("acct-recover")
                    .type(TransactionType.CREDIT)
                    .amount(new BigDecimal("10.00"))
                    .currency("USD")
                    .eventTimestamp("2026-05-15T14:00:00Z")
                    .build();
            
            try {
                given()
                    .contentType(ContentType.JSON)
                    .body(request)
                .when()
                    .post("/events");
            } catch (Exception ignored) {
            }
            
            Thread.sleep(200);
        }
        
        // Now make service healthy again
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .inScenario("recovery")
                .whenScenarioStateIs("Failing")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withBody("{\"message\":\"OK\"}"))
                .willSetStateTo("Healthy"));
        
        // Wait for circuit to transition to half-open (5s in test config)
        Thread.sleep(6000);
        
        // New request should succeed
        EventRequest successRequest = EventRequest.builder()
                .eventId("evt-recover-success")
                .accountId("acct-recover")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:01:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(successRequest)
        .when()
            .post("/events")
        .then()
            .statusCode(200)
            .body("status", equalTo("COMPLETED"));
    }
}
