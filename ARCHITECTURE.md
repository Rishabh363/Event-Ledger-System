# Architecture Documentation

## System Overview

The Event Ledger system is a distributed microservices architecture designed to handle financial transaction events with high reliability, observability, and resiliency.

```
┌─────────────────────────────────────────────────────────────┐
│                        Client/Browser                        │
└────────────────────────────┬────────────────────────────────┘
                             │ HTTP/REST
                             ▼
┌────────────────────────────────────────────────────────────┐
│                   Event Gateway API                         │
│                    (Port 8080)                              │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ Controllers: /events, /health                        │  │
│  │ - EventController                                    │  │
│  │ - HealthController                                   │  │
│  └──────────────────────────┬───────────────────────────┘  │
│                             ▼                               │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ Service Layer                                        │  │
│  │ - EventService (idempotency, validation)            │  │
│  │ - AccountServiceClient (circuit breaker)            │  │
│  └──────────────────────────┬───────────────────────────┘  │
│                             ▼                               │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ Repository Layer                                     │  │
│  │ - EventRepository (JPA)                              │  │
│  └──────────────────────────┬───────────────────────────┘  │
│                             ▼                               │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ H2 Database (gatewaydb)                              │  │
│  │ - events table                                       │  │
│  └──────────────────────────────────────────────────────┘  │
│                                                             │
│  Cross-cutting Concerns:                                   │
│  - Trace ID Generation (LoggingFilter)                     │
│  - Circuit Breaker (Resilience4j)                          │
│  - Retry Logic                                             │
│  - Timeout Handling                                        │
│  - Structured Logging                                      │
└────────────────────────────┬───────────────────────────────┘
                             │ HTTP/REST + X-Trace-Id
                             ▼
┌────────────────────────────────────────────────────────────┐
│                  Account Service                            │
│                    (Port 8081)                              │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ Controllers: /accounts, /health                      │  │
│  │ - AccountController                                  │  │
│  │ - HealthController                                   │  │
│  └──────────────────────────┬───────────────────────────┘  │
│                             ▼                               │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ Service Layer                                        │  │
│  │ - AccountService (transactions, balances)           │  │
│  └──────────────────────────┬───────────────────────────┘  │
│                             ▼                               │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ Repository Layer                                     │  │
│  │ - TransactionRepository (JPA)                        │  │
│  └──────────────────────────┬───────────────────────────┘  │
│                             ▼                               │
│  ┌──────────────────────────────────────────────────────┐  │
│  │ H2 Database (accountdb)                              │  │
│  │ - transactions table                                 │  │
│  └──────────────────────────────────────────────────────┘  │
│                                                             │
│  Cross-cutting Concerns:                                   │
│  - Trace ID Propagation (LoggingFilter)                    │
│  - Structured Logging                                      │
└────────────────────────────────────────────────────────────┘
```

## Component Details

### Event Gateway API

**Purpose**: Public-facing API that receives transaction events from clients

**Responsibilities**:
1. **Request Validation**: Validates incoming event payloads
2. **Idempotency Enforcement**: Prevents duplicate event processing
3. **Event Storage**: Persists events in local database
4. **Service Orchestration**: Calls Account Service to apply transactions
5. **Resiliency Management**: Implements circuit breaker, retry, timeout
6. **Trace Generation**: Creates unique trace IDs for each request
7. **Graceful Degradation**: Continues event storage even when Account Service is down

**Key Components**:
- **EventController**: REST endpoints for event submission and queries
- **EventService**: Business logic for event processing
- **AccountServiceClient**: Resilient HTTP client with circuit breaker
- **EventRepository**: Data access layer
- **LoggingFilter**: Trace ID generation and MDC setup

**Database Schema**:
```sql
CREATE TABLE events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_id VARCHAR(255) NOT NULL UNIQUE,
    account_id VARCHAR(255) NOT NULL,
    type VARCHAR(20) NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    currency VARCHAR(10) NOT NULL,
    event_timestamp TIMESTAMP NOT NULL,
    received_at TIMESTAMP NOT NULL,
    metadata TEXT,
    status VARCHAR(20) NOT NULL,
    INDEX idx_account_id (account_id),
    INDEX idx_event_timestamp (event_timestamp)
);
```

### Account Service

**Purpose**: Internal service managing account state and balances

**Responsibilities**:
1. **Transaction Application**: Applies CREDIT/DEBIT transactions
2. **Balance Calculation**: Computes account balances
3. **Duplicate Detection**: Prevents duplicate transaction processing
4. **Transaction History**: Maintains chronological transaction records
5. **Trace Propagation**: Receives and logs trace IDs

**Key Components**:
- **AccountController**: REST endpoints for transaction application and queries
- **AccountService**: Business logic for account operations
- **TransactionRepository**: Data access with balance calculation queries
- **LoggingFilter**: Trace ID extraction and MDC setup

**Database Schema**:
```sql
CREATE TABLE transactions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_id VARCHAR(255) NOT NULL UNIQUE,
    account_id VARCHAR(255) NOT NULL,
    type VARCHAR(20) NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    currency VARCHAR(10) NOT NULL,
    event_timestamp TIMESTAMP NOT NULL,
    processed_at TIMESTAMP NOT NULL,
    metadata TEXT,
    INDEX idx_account_id (account_id),
    INDEX idx_event_timestamp (event_timestamp)
);
```

## Design Patterns

### 1. Circuit Breaker Pattern

**Implementation**: Resilience4j CircuitBreaker on AccountServiceClient

**States**:
- **CLOSED**: Normal operation, requests flow through
- **OPEN**: Failures exceeded threshold, requests fast-fail
- **HALF_OPEN**: Testing if service recovered

**Configuration**:
```yaml
slidingWindowSize: 10          # Monitor last 10 calls
minimumNumberOfCalls: 3        # Need 3 calls before evaluation
failureRateThreshold: 50       # Open if 50% fail
waitDurationInOpenState: 30s   # Stay open for 30 seconds
```

**Behavior**:
```
Normal → 3 failures → OPEN (fast-fail)
                      ↓ (after 30s)
                    HALF_OPEN (test with 2 calls)
                      ↓ (if successful)
                    CLOSED (resume normal)
```

### 2. Retry Pattern

**Implementation**: Resilience4j Retry with exponential backoff

**Configuration**:
```yaml
maxAttempts: 3                    # Try up to 3 times
waitDuration: 500ms               # Initial delay
exponentialBackoffMultiplier: 2   # Double each time
```

**Retry Schedule**:
- Attempt 1: Immediate
- Attempt 2: After 500ms
- Attempt 3: After 1000ms

### 3. Timeout Pattern

**Implementation**: Resilience4j TimeLimiter

**Configuration**:
```yaml
timeoutDuration: 3s  # Fail if response takes > 3 seconds
```

### 4. Repository Pattern

**Implementation**: Spring Data JPA repositories

**Benefits**:
- Clean separation of data access logic
- Type-safe queries
- Transaction management
- Easy testing with mocks

### 5. DTO Pattern

**Implementation**: Separate DTOs for requests/responses

**Benefits**:
- Decouples API from domain models
- Enables validation at API boundary
- Prevents over-fetching/under-fetching

## Data Flow

### Successful Event Submission

```
1. Client → POST /events
   └─ EventController receives request
   
2. EventService.submitEvent()
   ├─ Check for duplicate (eventId)
   ├─ Save event to Gateway database (status: PENDING)
   ├─ Check circuit breaker state
   └─ Call AccountServiceClient
   
3. AccountServiceClient.applyTransaction()
   ├─ Add X-Trace-Id header
   ├─ Apply timeout (3s)
   ├─ Apply retry (up to 3 attempts)
   ├─ Apply circuit breaker
   └─ POST /accounts/{accountId}/transactions
   
4. AccountService receives request
   ├─ Extract trace ID from header
   ├─ Check for duplicate (eventId)
   ├─ Save transaction
   └─ Return 200 OK
   
5. EventService updates event (status: COMPLETED)

6. Client receives EventResponse
```

### Account Service Down

```
1. Client → POST /events
   └─ EventController receives request
   
2. EventService.submitEvent()
   ├─ Check for duplicate
   ├─ Save event to Gateway database (status: PENDING)
   └─ Check circuit breaker state → OPEN
   
3. EventService handles failure
   ├─ Update event (status: FAILED)
   └─ Throw ServiceUnavailableException
   
4. EventController catches exception
   └─ Return 503 Service Unavailable
   
5. Client receives error but event is stored

Note: GET /events still works (reads from Gateway database)
```

## Distributed Tracing

### Trace ID Flow

```
Request arrives at Gateway
    ↓
LoggingFilter generates UUID
    ↓
Store in MDC (thread-local)
    ↓
All logs include trace ID
    ↓
AccountServiceClient adds X-Trace-Id header
    ↓
Account Service LoggingFilter extracts header
    ↓
Store in MDC
    ↓
All Account Service logs include same trace ID
```

### Log Format

**Gateway Log**:
```json
{
  "timestamp": "2026-05-15T14:00:00.123Z",
  "level": "INFO",
  "service": "event-gateway",
  "traceId": "abc-123-def-456",
  "logger": "com.eventledger.gateway.service.EventService",
  "message": "Submitting event - eventId: evt-001, accountId: acct-123"
}
```

**Account Service Log**:
```json
{
  "timestamp": "2026-05-15T14:00:00.456Z",
  "level": "INFO",
  "service": "account-service",
  "traceId": "abc-123-def-456",
  "logger": "com.eventledger.account.service.AccountService",
  "message": "Applying transaction - eventId: evt-001, accountId: acct-123"
}
```

## Scalability Considerations

### Current Limitations
- In-memory databases (H2) - not persistent
- Single instance deployment
- No horizontal scaling support
- No load balancing

### Production Improvements
1. **Database**: Replace H2 with PostgreSQL/MySQL
2. **Scaling**: Deploy multiple instances behind load balancer
3. **Caching**: Add Redis for frequently accessed data
4. **Async Processing**: Queue failed events for retry
5. **Service Discovery**: Use Eureka or Consul
6. **API Gateway**: Add Kong or Spring Cloud Gateway
7. **Metrics**: Export to Prometheus/Grafana
8. **Tracing**: Integrate OpenTelemetry + Jaeger

## Security Considerations

### Current State
- No authentication/authorization
- HTTP (not HTTPS)
- No API rate limiting
- No input sanitization

### Production Requirements
1. **Authentication**: OAuth 2.0 / JWT tokens
2. **Authorization**: Role-based access control
3. **Encryption**: TLS/HTTPS for all communication
4. **Rate Limiting**: Prevent abuse
5. **Input Validation**: Sanitize all inputs
6. **Secrets Management**: Vault or AWS Secrets Manager

## Monitoring & Observability

### Available Metrics
1. **Health Endpoints**: Service and database status
2. **Circuit Breaker Metrics**: State, failure rate, slow call rate
3. **Request Logging**: All requests logged with trace ID
4. **Error Tracking**: Structured error logs

### Monitoring Strategy
```
Health Checks → Kubernetes Liveness/Readiness Probes
Logs → ELK Stack (Elasticsearch, Logstash, Kibana)
Metrics → Prometheus + Grafana
Traces → Jaeger (if OpenTelemetry added)
Alerts → PagerDuty based on error rates, circuit breaker state
```

## Testing Strategy

### Test Types
1. **Unit Tests**: Individual component testing
2. **Integration Tests**: Full flow Gateway → Account Service
3. **Resiliency Tests**: Circuit breaker, retry, timeout behavior
4. **Contract Tests**: API contract validation (not implemented)

### Test Tools
- JUnit 5: Test framework
- Mockito: Mocking
- WireMock: HTTP service mocking
- Rest Assured: API testing
- Spring Boot Test: Integration testing

## Performance Characteristics

### Latency (Estimated)
- Event submission (success): 50-100ms
- Event submission (with retry): 100-500ms
- Event query: 10-20ms
- Balance query: 20-30ms

### Throughput (Estimated)
- Single instance: ~1000 req/sec
- With horizontal scaling: ~5000 req/sec

### Resource Requirements
- Gateway: 512MB RAM, 0.5 CPU
- Account Service: 256MB RAM, 0.3 CPU

## Future Enhancements

1. **Event Sourcing**: Full event log for audit trail
2. **CQRS**: Separate read and write models
3. **Saga Pattern**: Distributed transaction coordination
4. **Event Streaming**: Kafka for async event processing
5. **API Versioning**: Support multiple API versions
6. **GraphQL**: Alternative query interface
7. **WebSockets**: Real-time balance updates
