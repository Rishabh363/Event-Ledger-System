package com.eventledger.gateway;

import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.dto.EventResponse;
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
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EventGatewayIntegrationTest {
    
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
    void setUp() {
        RestAssured.port = port;
        eventRepository.deleteAll();
        wireMockServer.resetAll();
    }
    
    @Test
    @Order(1)
    void shouldSubmitEventSuccessfully() {
        // Mock Account Service response
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"message\":\"Transaction applied successfully\",\"eventId\":\"evt-001\",\"accountId\":\"acct-123\"}")));
        
        EventRequest request = EventRequest.builder()
                .eventId("evt-001")
                .accountId("acct-123")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        EventResponse response = given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(200)
            .body("eventId", equalTo("evt-001"))
            .body("accountId", equalTo("acct-123"))
            .body("type", equalTo("CREDIT"))
            .body("amount", equalTo(100.00f))
            .body("status", equalTo("COMPLETED"))
            .extract()
            .as(EventResponse.class);
        
        assertNotNull(response.getReceivedAt());
    }
    
    @Test
    @Order(2)
    void shouldHandleIdempotency() {
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(200).withBody("{\"message\":\"OK\"}")));
        
        EventRequest request = EventRequest.builder()
                .eventId("evt-duplicate")
                .accountId("acct-123")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("50.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        // Submit first time
        EventResponse first = given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(200)
            .extract()
            .as(EventResponse.class);
        
        // Submit again (should return same event)
        EventResponse second = given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(200)
            .extract()
            .as(EventResponse.class);
        
        assertEquals(first.getEventId(), second.getEventId());
        assertEquals(first.getReceivedAt(), second.getReceivedAt());
    }
    
    @Test
    @Order(3)
    void shouldRetrieveEventById() {
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(200).withBody("{\"message\":\"OK\"}")));
        
        EventRequest request = EventRequest.builder()
                .eventId("evt-retrieve")
                .accountId("acct-123")
                .type(TransactionType.DEBIT)
                .amount(new BigDecimal("75.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events");
        
        given()
            .when()
                .get("/events/evt-retrieve")
            .then()
                .statusCode(200)
                .body("eventId", equalTo("evt-retrieve"))
                .body("accountId", equalTo("acct-123"))
                .body("type", equalTo("DEBIT"))
                .body("amount", equalTo(75.00f));
    }
    
    @Test
    @Order(4)
    void shouldListEventsInChronologicalOrder() {
        wireMockServer.stubFor(post(urlPathMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(200).withBody("{\"message\":\"OK\"}")));
        
        // Submit events out of order
        submitEvent("evt-3", "acct-chrono", "2026-05-15T14:03:00Z", "30.00");
        submitEvent("evt-1", "acct-chrono", "2026-05-15T14:01:00Z", "10.00");
        submitEvent("evt-2", "acct-chrono", "2026-05-15T14:02:00Z", "20.00");
        
        List<EventResponse> events = given()
            .when()
                .get("/events?account=acct-chrono")
            .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList(".", EventResponse.class);
        
        assertEquals(3, events.size());
        assertEquals("evt-1", events.get(0).getEventId());
        assertEquals("evt-2", events.get(1).getEventId());
        assertEquals("evt-3", events.get(2).getEventId());
    }
    
    @Test
    @Order(5)
    void shouldValidateRequiredFields() {
        EventRequest invalid = EventRequest.builder()
                .accountId("acct-123")
                .type(TransactionType.CREDIT)
                // Missing eventId, amount, currency, timestamp
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(invalid)
        .when()
            .post("/events")
        .then()
            .statusCode(400);
    }
    
    @Test
    @Order(6)
    void shouldRejectZeroAmount() {
        EventRequest request = EventRequest.builder()
                .eventId("evt-zero")
                .accountId("acct-123")
                .type(TransactionType.CREDIT)
                .amount(BigDecimal.ZERO)
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(400);
    }
    
    @Test
    @Order(7)
    void shouldRejectInvalidTimestampFormat() {
        EventRequest request = EventRequest.builder()
                .eventId("evt-badtime")
                .accountId("acct-123")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15 14:00:00")  // Wrong format
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events")
        .then()
            .statusCode(400);
    }
    
    @Test
    @Order(8)
    void shouldReturnHealthStatus() {
        given()
            .when()
                .get("/health")
            .then()
                .statusCode(200)
                .body("status", equalTo("UP"))
                .body("service", equalTo("event-gateway"))
                .body("database", equalTo("UP"))
                .body("circuitBreaker.state", notNullValue());
    }
    
    @Test
    @Order(9)
    void shouldReturn404ForNonExistentEvent() {
        given()
            .when()
                .get("/events/evt-nonexistent")
            .then()
                .statusCode(404);
    }
    
    private void submitEvent(String eventId, String accountId, String timestamp, String amount) {
        EventRequest request = EventRequest.builder()
                .eventId(eventId)
                .accountId(accountId)
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal(amount))
                .currency("USD")
                .eventTimestamp(timestamp)
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/events");
    }
}
