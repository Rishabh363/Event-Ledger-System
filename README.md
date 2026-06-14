# Event Ledger System

A distributed event processing system composed of two microservices that handle financial transaction events with idempotency, out-of-order tolerance, distributed tracing, and resiliency patterns.

## Architecture Overview

The system consists of two independently deployable microservices:

### 1. Event Gateway API (Port 8080)
- **Role**: Public-facing entry point for transaction events
- **Responsibilities**:
  - Receives and validates transaction events
  - Enforces idempotency (prevents duplicate event processing)
  - Stores event records in its own H2 database
  - Propagates requests to Account Service with distributed tracing
  - Implements resiliency patterns (Circuit Breaker + Timeout + Retry)
- **Database**: Independent H2 in-memory database

### 2. Account Service (Port 8081)
- **Role**: Internal service managing account state
- **Responsibilities**:
  - Maintains account balances and transaction history
  - Processes transactions atomically
  - Handles out-of-order events correctly
  - Provides account balance and transaction queries
- **Database**: Independent H2 in-memory database

### Communication Flow
```
Client → [Event Gateway API] → HTTP REST → [Account Service]
           ↓ (stores event)        ↓ (applies transaction)
         H2 Database            H2 Database
```

### Key Design Decisions

**1. Resiliency Pattern: Circuit Breaker + Timeout + Retry**
- **Circuit Breaker** (Resilience4j): Prevents cascading failures when Account Service is down
  - Opens after 3 consecutive failures
  - Half-open state after 30 seconds to test recovery
  - Returns 503 Service Unavailable when open
- **Timeout**: 3-second timeout on Account Service calls
- **Retry with Exponential Backoff**: Up to 2 retries with increasing delays
- **Why this combination?**: Provides multiple layers of defense while balancing responsiveness and fault tolerance

**2. Distributed Tracing**
- Trace ID generated at Gateway for each request
- Propagated via `X-Trace-Id` HTTP header
- Logged in structured JSON format by both services
- Full request path traceable across service boundaries

**3. Idempotency**
- Event Gateway stores events with unique `eventId` constraint
- Duplicate submissions return 200 OK with original event (not 409)
- Prevents duplicate balance updates in Account Service

**4. Out-of-Order Handling**
- Events stored with original `eventTimestamp`
- Balance calculations always correct (sum-based, not order-dependent)
- Event listings returned in chronological order

**5. Graceful Degradation**
- Gateway continues to accept and store events when Account Service is down
- Event queries (GET /events) work independently
- Balance queries return clear 503 errors when Account Service unavailable

## Prerequisites

- **Java 17** or higher
- **Maven 3.6+**
- **Docker & Docker Compose** (optional, for containerized deployment)
- **curl** (for testing)

## Setup Instructions

### Option 1: Docker Compose 

1. **Build and start both services**:
   ```bash
   docker-compose up --build
   ```

2. **Services will be available at**:
   - Event Gateway API: http://localhost:8080
   - Account Service: http://localhost:8081

3. **Stop services**:
   ```bash
   docker-compose down
   ```

### Option 2: Manual Setup

1. **Build both services**:
   ```bash
   # Build Account Service
   cd account-service
   mvn clean package
   
   # Build Event Gateway
   cd ../event-gateway
   mvn clean package
   ```

2. **Start Account Service** (Terminal 1):
   ```bash
   cd account-service
   mvn spring-boot:run
   ```
   Wait for "Started AccountServiceApplication" message

3. **Start Event Gateway** (Terminal 2):
   ```bash
   cd event-gateway
   mvn spring-boot:run
   ```
   Wait for "Started EventGatewayApplication" message

4. **Services will be available at**:
   - Event Gateway API: http://localhost:8080
   - Account Service: http://localhost:8081

## Running Tests

### Run All Tests (Both Services)

```bash
# Test Account Service
cd account-service
mvn test

# Test Event Gateway
cd event-gateway
mvn test
```

### Test Coverage Includes:
- ✅ **Core Functionality**: Idempotency, out-of-order events, balance calculation, validation
- ✅ **Resiliency**: Circuit breaker behavior, timeout handling, retry logic
- ✅ **Trace Propagation**: Trace ID flow from Gateway to Account Service
- ✅ **Integration**: Full end-to-end Gateway → Account Service flows
- ✅ **Graceful Degradation**: Service unavailability scenarios

### Run Specific Test Classes

```bash
# Example: Run only resiliency tests
cd event-gateway
mvn test -Dtest=ResiliencyIntegrationTest
```

## API Usage Examples

### Health Checks
```bash
# Gateway health
curl http://localhost:8080/health

# Account Service health
curl http://localhost:8081/health
```

### Submit an Event (CREDIT)
```bash
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-001",
    "accountId": "acct-123",
    "type": "CREDIT",
    "amount": 150.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:02:11Z",
    "metadata": {
      "source": "mainframe-batch",
      "batchId": "B-9042"
    }
  }'
```

### Submit a DEBIT Event
```bash
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-002",
    "accountId": "acct-123",
    "type": "DEBIT",
    "amount": 50.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:05:30Z",
    "metadata": {
      "source": "web-app"
    }
  }'
```

### Get Event by ID
```bash
curl http://localhost:8080/events/evt-001
```

### List Events for Account (Chronological Order)
```bash
curl "http://localhost:8080/events?account=acct-123"
```

### Get Account Balance
```bash
curl http://localhost:8081/accounts/acct-123/balance
```

### Get Account Details
```bash
curl http://localhost:8081/accounts/acct-123
```

## Testing Resiliency Patterns

### Test Circuit Breaker

1. **Stop Account Service**:
   ```bash
   # If using Docker Compose
   docker-compose stop account-service
   
   # If running manually, stop the Account Service terminal
   ```

2. **Submit events** (Circuit breaker will open after 3 failures):
   ```bash
   # These will fail and open the circuit
   curl -X POST http://localhost:8080/events \
     -H "Content-Type: application/json" \
     -d '{"eventId":"evt-100","accountId":"acct-999","type":"CREDIT","amount":100,"currency":"USD","eventTimestamp":"2026-06-13T10:00:00Z"}'
   ```

3. **Observe 503 responses** with circuit breaker open message

4. **Verify event queries still work**:
   ```bash
   curl "http://localhost:8080/events?account=acct-123"
   ```

5. **Restart Account Service** and wait 30 seconds for circuit to half-open

## Project Structure

```
event-ledger/
├── event-gateway/              # Public-facing API service
│   ├── src/
│   │   ├── main/java/com/eventledger/gateway/
│   │   │   ├── controller/     # REST controllers
│   │   │   ├── service/        # Business logic
│   │   │   ├── repository/     # Data access
│   │   │   ├── model/          # Domain models
│   │   │   ├── config/         # Configuration (Circuit Breaker, etc.)
│   │   │   └── client/         # Account Service client
│   │   └── test/java/          # Tests
│   ├── pom.xml
│   └── Dockerfile
│
├── account-service/            # Internal account management service
│   ├── src/
│   │   ├── main/java/com/eventledger/account/
│   │   │   ├── controller/     # REST controllers
│   │   │   ├── service/        # Business logic
│   │   │   ├── repository/     # Data access
│   │   │   └── model/          # Domain models
│   │   └── test/java/          # Tests
│   ├── pom.xml
│   └── Dockerfile
│
├── docker-compose.yml          # Orchestration
├── README.md
└── .gitignore
```

## Observability Features

### Structured Logging
- **Format**: JSON with timestamp, level, service name, trace ID, message
- **Trace ID**: Propagated across services for request correlation
- **Log Levels**: INFO, WARN, ERROR

### Metrics (Custom)
- Request count by endpoint
- Circuit breaker state transitions
- Account Service call success/failure rates
- Logged in structured format

### Health Checks
- Database connectivity status
- Service availability
- Circuit breaker state
- Response includes diagnostics

## Technology Stack

- **Framework**: Spring Boot 3.2
- **Language**: Java 17
- **Database**: H2 (in-memory, independent per service)
- **Resiliency**: Resilience4j (Circuit Breaker, Retry, Timeout)
- **Logging**: SLF4J with Logback (JSON format)
- **Testing**: JUnit 5, Mockito, Spring Boot Test, WireMock
- **Build**: Maven
- **Containerization**: Docker, Docker Compose

## Design Highlights

1. **Service Independence**: Each service has its own database and can run independently
2. **Idempotency**: Database-level unique constraints prevent duplicate processing
3. **Fault Tolerance**: Multi-layer resiliency (circuit breaker + timeout + retry)
4. **Observability**: Full request traceability with structured logging
5. **Testability**: Comprehensive test coverage including failure scenarios
6. **Production-Ready**: Health checks, graceful degradation, proper error handling

## Resiliency Pattern Explanation

**Why Circuit Breaker + Timeout + Retry?**

This combination provides layered defense:

1. **Timeout (3s)**: Prevents hanging on slow responses, ensures fast failure
2. **Retry (2 attempts, exponential backoff)**: Handles transient failures automatically
3. **Circuit Breaker**: Prevents cascading failures and resource exhaustion when Account Service is persistently down

**Behavior:**
- Under normal load: Requests succeed immediately
- Transient failures: Automatic retry with backoff
- Persistent failures: Circuit opens, fast-fail with 503
- Recovery: Circuit half-opens after 30s to test if service recovered

This pattern is ideal for synchronous service-to-service communication where we want to balance automatic recovery with fail-fast behavior.

## Future Enhancements (Not Implemented)

- OpenTelemetry Collector + Jaeger for trace visualization
- Prometheus metrics endpoint
- Async event processing with message queue
- Rate limiting
- Contract testing with Pact
- Event replay mechanism

## License

This is a take-home assessment project.
