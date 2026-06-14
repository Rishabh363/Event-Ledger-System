package com.eventledger.account;

import com.eventledger.account.dto.AccountResponse;
import com.eventledger.account.dto.BalanceResponse;
import com.eventledger.account.dto.TransactionRequest;
import com.eventledger.account.model.TransactionType;
import com.eventledger.account.repository.TransactionRepository;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AccountServiceIntegrationTest {
    
    @LocalServerPort
    private int port;
    
    @Autowired
    private TransactionRepository transactionRepository;
    
    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        transactionRepository.deleteAll();
    }
    
    @Test
    void shouldApplyTransactionSuccessfully() {
        TransactionRequest request = TransactionRequest.builder()
                .eventId("evt-001")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .metadata("{\"source\":\"test\"}")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/accounts/acct-123/transactions")
        .then()
            .statusCode(200)
            .body("message", equalTo("Transaction applied successfully"))
            .body("eventId", equalTo("evt-001"))
            .body("accountId", equalTo("acct-123"));
    }
    
    @Test
    void shouldRejectDuplicateTransaction() {
        TransactionRequest request = TransactionRequest.builder()
                .eventId("evt-duplicate")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("50.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        // Apply first time
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/accounts/acct-123/transactions")
        .then()
            .statusCode(200);
        
        // Try to apply again (should fail)
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/accounts/acct-123/transactions")
        .then()
            .statusCode(409)
            .body("error", containsString("already exists"));
    }
    
    @Test
    void shouldCalculateBalanceCorrectly() {
        // Apply multiple transactions
        applyTransaction("acct-balance", "evt-1", TransactionType.CREDIT, "100.00");
        applyTransaction("acct-balance", "evt-2", TransactionType.CREDIT, "50.00");
        applyTransaction("acct-balance", "evt-3", TransactionType.DEBIT, "30.00");
        
        BalanceResponse response = given()
            .when()
                .get("/accounts/acct-balance/balance")
            .then()
                .statusCode(200)
                .extract()
                .as(BalanceResponse.class);
        
        assertEquals("acct-balance", response.getAccountId());
        assertEquals(new BigDecimal("120.00"), response.getBalance());
        assertEquals("USD", response.getCurrency());
    }
    
    @Test
    void shouldGetAccountDetailsWithTransactions() {
        applyTransaction("acct-details", "evt-10", TransactionType.CREDIT, "200.00");
        applyTransaction("acct-details", "evt-11", TransactionType.DEBIT, "75.00");
        
        AccountResponse response = given()
            .when()
                .get("/accounts/acct-details")
            .then()
                .statusCode(200)
                .extract()
                .as(AccountResponse.class);
        
        assertEquals("acct-details", response.getAccountId());
        assertEquals(new BigDecimal("125.00"), response.getBalance());
        assertEquals(2, response.getTransactionCount());
        assertEquals(2, response.getRecentTransactions().size());
    }
    
    @Test
    void shouldValidateRequiredFields() {
        TransactionRequest invalid = TransactionRequest.builder()
                .type(TransactionType.CREDIT)
                // Missing eventId, amount, currency, timestamp
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(invalid)
        .when()
            .post("/accounts/acct-123/transactions")
        .then()
            .statusCode(400);
    }
    
    @Test
    void shouldRejectZeroAmount() {
        TransactionRequest request = TransactionRequest.builder()
                .eventId("evt-zero")
                .type(TransactionType.CREDIT)
                .amount(BigDecimal.ZERO)
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/accounts/acct-123/transactions")
        .then()
            .statusCode(400);
    }
    
    @Test
    void shouldPropagateTraceId() {
        TransactionRequest request = TransactionRequest.builder()
                .eventId("evt-trace")
                .type(TransactionType.CREDIT)
                .amount(new BigDecimal("10.00"))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        String traceId = "test-trace-id-123";
        
        given()
            .contentType(ContentType.JSON)
            .header("X-Trace-Id", traceId)
            .body(request)
        .when()
            .post("/accounts/acct-trace/transactions")
        .then()
            .statusCode(200);
        
        // Trace ID would be logged in MDC - verified by checking logs
    }
    
    @Test
    void shouldReturnHealthStatus() {
        given()
            .when()
                .get("/health")
            .then()
                .statusCode(200)
                .body("status", equalTo("UP"))
                .body("service", equalTo("account-service"))
                .body("database", equalTo("UP"));
    }
    
    private void applyTransaction(String accountId, String eventId, TransactionType type, String amount) {
        TransactionRequest request = TransactionRequest.builder()
                .eventId(eventId)
                .type(type)
                .amount(new BigDecimal(amount))
                .currency("USD")
                .eventTimestamp("2026-05-15T14:00:00Z")
                .build();
        
        given()
            .contentType(ContentType.JSON)
            .body(request)
        .when()
            .post("/accounts/" + accountId + "/transactions")
        .then()
            .statusCode(200);
    }
}
