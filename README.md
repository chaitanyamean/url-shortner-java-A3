# Request Workflow: POST /shorten

This document explains the step-by-step journey of a request when a user sends a **POST** request to `http://localhost:8080/shorten` with a valid JWT token.

## 1. Middleware Implementation Details

### A. Logging Middleware (`RequestLoggingFilter`)
This is the **first line of defense and observability**. It captures every single request hitting the server, regardless of authentication status.

**Database Schema (`request_logs` table)**
To support this middleware, we created a dedicated table to store audit trails.
```sql
CREATE TABLE request_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    http_method VARCHAR(10),      -- e.g., 'POST'
    url VARCHAR(255),             -- e.g., '/shorten'
    client_ip VARCHAR(50),        -- e.g., '192.168.1.5'
    user_agent VARCHAR(255),      -- e.g., 'Mozilla/5.0...'
    timestamp TIMESTAMP           -- Time of request
);
```

**Implementation Logic**
*   **Class**: `RequestLoggingFilter` (Extends `OncePerRequestFilter`)
*   **Order**: Global Filter (Runs **before** Security Chain)
*   **Logic**:
    1.  Intercepts the raw usage.
    2.  Extracts IP address (handling `X-Forwarded-For` for proxies).
    3.  Writes asynchronously (or synchronously in simple setups) to the PostgreSQL database.
    4.  Proceeds to the next filter.

---

### B. Authentication Middleware (`JwtAuthenticationFilter`)
This middleware is responsible for **identifying** the user before any rate limits or business rules are checked.

**Implementation Logic**
*   **Class**: `JwtAuthenticationFilter` (Extends `OncePerRequestFilter`)
*   **Order**: First Filter in **Spring Security Chain**.
*   **Logic**:
    1.  **Check Header**: Looks for `Authorization: Bearer <token>`.
    2.  **Validation**: Verifies the JWT signature using `JWTService`.
    3.  **Extraction**: Pulls the `userId` and `Roles` from the token claims.
    4.  **Context Setting**:
        *   If valid, it creates a `UsernamePasswordAuthenticationToken`.
        *   It caches this in `SecurityContextHolder.getContext().setAuthentication(auth)`.
    5.  **Result**: Subsequent filters (like Rate Limiting) can now simply call `SecurityContextHolder` to ask "Who is this?" without parsing the token again.

---

### C. Middleware Performance Monitoring (Bonus)
To ensure optimal performance, we implemented **Execution Timing** for each middleware. This allows us to track internal latency for granular debugging.

**Logs to Monitor**
You will see the following INFO logs in the console for each request:
```text
INFO: Middleware [RequestLoggingFilter] logic took 2 ms
INFO: Middleware [JwtAuthenticationFilter] logic took 5 ms
INFO: Middleware [RateLimitInterceptor] logic took 1 ms (ALLOWED)
```

**Implementation Logic**
Each filter captures `System.currentTimeMillis()` at the start of its execution and logs the difference before passing control to the `filterChain` (or returning a response).

---

## 2. High-Level Flow Diagram
Before the request reaches the `UrlServiceImpl.java` to actually shorten the URL, it must pass through a series of "Gates" (Filters).

```mermaid
graph TD
    User(Client) --> A[RequestLoggingFilter]
    A --> B{Spring Security Chain}
    subgraph "Security Chain (Ordered)"
        B --> C[JwtAuthenticationFilter]
        C --> D[RateLimitInterceptor]
    end
    D --> E[Spring Security Authorization]
    E --> F[DispatcherServlet]
    F --> G[UrlController]
    G --> H[UrlServiceImpl]
    H --> DB[(Database)]
```

---

## 3. Detailed Request Journey

### Gate 1: The Audit Log
**Component**: `RequestLoggingFilter`
*   **Action**: Immediately logs "Incoming Request" and saves to `request_logs`.
*   **Purpose**: Security audit trail. Captures IP and timestamp even for rejected requests.

### Gate 2: Authentication
**Component**: `JwtAuthenticationFilter` (Security Chain)
*   **Action**: Validates JWT signature and sets `SecurityContext`.
*   **Outcome**: The system identifies the caller as **User 101**.

### Gate 3: Rate Limiting
**Component**: `RateLimitInterceptor` (Security Chain)
*   **Action**: Checks User 101's bucket in `RateLimitingService`.
*   **Policy**: **5 Requests / Minute**.
*   **Outcome**:
    *   **Pass**: Token consumed.
    *   **Fail**: Returns `429 Too Many Requests`.

### Gate 4: Authorization
**Component**: Spring Security
*   **Action**: Verifies if User 101 has permission to access `/shorten`.
*   **Outcome**: Passes if user is authenticated.

### Gate 5: Controller & Service
**Component**: `UrlController` -> `UrlServiceImpl`
*   **Action**: Validates JSON body, generates short code, and saves to `urls` table.

---

## Check Summary
For a single request to succeed, it passes **5 Checks**:
1.  [x] **Audit Check**: Request is logged.
2.  [x] **Signature Check**: JWT is valid.
3.  [x] **Rate Limit Check**: User has tokens remaining (Max 5/min).
4.  [x] **Role Check**: User is authenticated.
5.  [x] **Validation Check**: Request body (JSON) is valid.
