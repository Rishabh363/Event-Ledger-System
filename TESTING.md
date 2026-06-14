# Testing Guide

This document provides detailed information about the test suite and how to run various test scenarios.

## Test Coverage Summary

### Account Service Tests
- ✅ **Core Functionality**
  - Apply transactions (CREDIT/DEBIT)
  - Calculate balances correctly
  - Reject duplicate transactions
  - Retrieve account details
- ✅ **Validation**
  - Required fields validation
  - Zero/negative amount rejection
- ✅ **Trace Propagation**
  - Trace ID received and logged
- ✅ **Health Checks**

### Event Gateway Tests

#### Core Integration Tests (`EventGatewayIntegrationTest`)
- ✅ Submit events successfully
- ✅ Idempotency (duplicate event handling)
- ✅ Retrieve event by ID
- ✅ List events in chronological order (out-of-order tolerance)
- ✅ Validation (required fields, zero amount, timestamp format)
- ✅ Health check endpoint
- ✅ 404 for non-existent events

#### Resiliency Tests (`ResiliencyIntegrationTest`)
- ✅ **Retry Pattern**: Automatic retry on transient failures
- ✅ **Circuit Breaker**: Opens after repeated failures
- ✅ **Service Unavailability**: Returns 503 when Account Service down
- ✅ **Graceful Degradation**: Event queries work when Account Service down
- ✅ **Timeout Handling**: Handles slow Account Service responses
- ✅ **Recovery**: Circuit breaker transitions to half-open and recovers

#### Trace Propagation Tests (`TracePropagationTest`)
- ✅ Trace ID propagated to Account Service
- ✅ Unique trace IDs for each request
- ✅ Same trace ID across retries
- ✅ Trace ID included in logs

## Running Tests

### Run All Tests for Both Services

```bash
# Test Account Service
cd account-service
mvn clean test

# Test Event Gateway
cd ../event-gateway
mvn clean test
```

### Run Specific Test Classes

```bash
# Run only resiliency tests
cd event-gateway
mvn test -Dtest=ResiliencyIntegrationTest

# Run only trace propagation tests
mvn test -Dtest=TracePropagationTest

# Run only core integration tests
mvn test -Dtest=EventGatewayIntegrationTest
```

### Run Tests with Detailed Output

```bash
mvn test -X
```

### Generate Test Coverage Report

```bash
mvn clean test jacoco:report
```

The coverage report will be available at `target/site/jacoco/index.html`

## Test Architecture

### WireMock for Service Mocking
- Tests use WireMock to mock the Account Service
- Allows testing resiliency patterns without real service dependency
- Enables simulation of failures, timeouts, and slow responses

### Test Profiles
- Tests use `application-test.yml` configuration
- Reduced timeout values for faster test execution
- Smaller circuit breaker window for easier testing

### Test Order
- Some tests use `@Order` annotations to control execution sequence
- Critical for circuit breaker tests that need state isolation

## Manual Testing Scenarios

### Scenario 1: Happy Path
```bash
# Start services
docker-compose up

# Submit a CREDIT event
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-001",
    "accountId": "acct-123",
    "type": "CREDIT",
    "amount": 100.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:00:00Z"
  }'

# Check balance
curl http://localhost:8081/accounts/acct-123/balance
```

### Scenario 2: Idempotency
```bash
# Submit same event twice
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-duplicate",
    "accountId": "acct-123",
    "type": "CREDIT",
    "amount": 50.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:00:00Z"
  }'

# Submit again (should return same event)
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-duplicate",
    "accountId": "acct-123",
    "type": "CREDIT",
    "amount": 50.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:00:00Z"
  }'
```

### Scenario 3: Out-of-Order Events
```bash
# Submit events out of chronological order
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-3",
    "accountId": "acct-order",
    "type": "CREDIT",
    "amount": 30.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:03:00Z"
  }'

curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-1",
    "accountId": "acct-order",
    "type": "CREDIT",
    "amount": 10.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:01:00Z"
  }'

curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-2",
    "accountId": "acct-order",
    "type": "CREDIT",
    "amount": 20.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:02:00Z"
  }'

# List events (should be in chronological order)
curl "http://localhost:8080/events?account=acct-order"
```

### Scenario 4: Circuit Breaker Testing
```bash
# Stop Account Service
docker-compose stop account-service

# Try to submit events (circuit will open after 3 failures)
for i in {1..5}; do
  curl -X POST http://localhost:8080/events \
    -H "Content-Type: application/json" \
    -d "{
      \"eventId\": \"evt-cb-$i\",
      \"accountId\": \"acct-cb\",
      \"type\": \"CREDIT\",
      \"amount\": 10.00,
      \"currency\": \"USD\",
      \"eventTimestamp\": \"2026-05-15T14:00:00Z\"
    }"
  sleep 1
done

# Check health (circuit breaker state should be OPEN)
curl http://localhost:8080/health

# Event queries should still work
curl "http://localhost:8080/events?account=acct-cb"

# Restart Account Service
docker-compose start account-service

# Wait 30 seconds for circuit to transition to HALF_OPEN
sleep 30

# Try again (should succeed)
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-recovery",
    "accountId": "acct-cb",
    "type": "CREDIT",
    "amount": 100.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:01:00Z"
  }'
```

### Scenario 5: Balance Calculation
```bash
# Submit multiple transactions
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-bal-1",
    "accountId": "acct-balance",
    "type": "CREDIT",
    "amount": 100.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:00:00Z"
  }'

curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-bal-2",
    "accountId": "acct-balance",
    "type": "DEBIT",
    "amount": 30.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:01:00Z"
  }'

curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-bal-3",
    "accountId": "acct-balance",
    "type": "CREDIT",
    "amount": 50.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:02:00Z"
  }'

# Check balance (should be 120.00)
curl http://localhost:8081/accounts/acct-balance/balance
```

## Viewing Logs

### View structured logs with trace IDs
```bash
# Gateway logs
docker-compose logs -f event-gateway

# Account Service logs
docker-compose logs -f account-service

# Both services
docker-compose logs -f
```

### Example log output (JSON format)
```json
{
  "timestamp": "2026-05-15T14:00:00.123Z",
  "level": "INFO",
  "service": "event-gateway",
  "traceId": "abc-123-def-456",
  "message": "Submitting event - eventId: evt-001, accountId: acct-123"
}
```

## Test Results Interpretation

### Success Indicators
- All tests pass with status 200/201 as expected
- Circuit breaker opens and closes correctly
- Trace IDs are propagated
- Events are stored even when Account Service fails
- Balance calculations are correct

### Common Issues
- **Timeouts**: Increase timeout values in test config
- **Circuit breaker not opening**: Check failure threshold and window size
- **Trace ID not propagated**: Verify LoggingFilter and header propagation
- **Test flakiness**: Add delays between circuit breaker state transitions

## Performance Considerations

- Tests use in-memory H2 databases (fast)
- WireMock adds minimal overhead
- Circuit breaker state may need reset between tests
- Parallel test execution may cause issues with shared circuit breaker state
