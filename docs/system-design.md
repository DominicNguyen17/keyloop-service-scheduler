# System Design: Unified Service Scheduler (Keyloop Scenario A)

## 1. Problem and scope

The scheduler replaces manual booking of service appointments at car dealerships. A user asks for a service for a vehicle at a dealership at a chosen time. The system confirms the appointment only if a **service bay** and a **qualified technician** are both free for the **whole service duration**. It then stores an appointment that links the customer, vehicle, technician and bay.

**Layer implemented:** the backend (REST API and PostgreSQL). The client side is stubbed with the OpenAPI spec and Swagger UI, plus cURL examples in the README.

**In scope:**
- book an appointment
- get an appointment
- cancel an appointment
- list available start times for a day

**Out of scope (see §10):**
- authentication
- create/update/delete endpoints for reference data (it is seeded instead)
- technician shifts and holidays
- notifications
- idempotency keys
- the frontend

## 2. Assumptions

The brief leaves these points open. Each one is the assumption we made.

| Topic | Assumption |
|---|---|
| Qualified technician | The technician works at the requested dealership, is active, and has a skill for the service type (the `technician_skill` table). Certification levels and expiry are not modelled. |
| Service bay | Any active bay at the dealership can host any service. Bay types are not modelled. |
| Service duration | Each service type has a fixed duration in the catalog. The server computes `end = start + duration`; the client never sends it. |
| Choosing the technician and bay | The system assigns both automatically, picking the free candidate with the lowest id so the result is deterministic. Clients do not choose. |
| Opening hours | Each dealership has one daily `opens_at`–`closes_at` window and an IANA time zone. An appointment must start and end within that window on the same local day. |
| Technician availability | Technicians work all of the dealership's opening hours. No rosters, breaks or leave. |
| Time handling | The API takes ISO-8601 timestamps with an offset; a timestamp without an offset is rejected. Start times must be on a whole minute (no seconds), so the stored value always equals the requested one. Times are stored as `timestamptz` (UTC). Opening hours are checked in the dealership's zone, so daylight-saving changes are handled. |
| Interval semantics | Intervals are half-open `[start, end)`. An appointment ending at 10:00 does not conflict with one starting at 10:00. |
| Customer and vehicle | Both are already registered (seeded). The request names the vehicle and customer, and the vehicle must belong to that customer. |
| Vehicle double-booking | A vehicle cannot be in two confirmed appointments that overlap, at any dealership. |
| "Real-time" | Availability is checked synchronously inside the booking transaction. Nothing is held or reserved before confirmation. |
| Cancellation | Cancelling sets `status = CANCELLED`, which frees the technician and bay straight away. |

## 3. Architecture

A single stateless Spring Boot service backed by one PostgreSQL database. The database enforces the scheduling invariants, so any number of app instances can run behind a load balancer.

```mermaid
flowchart LR
  UI["Client stub<br/>Swagger UI / cURL"]
  subgraph App["scheduler-service (Spring Boot, stateless, 1..N instances)"]
    direction TB
    C["REST controllers<br/>Appointment, Availability"]
    EH["ApiExceptionHandler<br/>RFC 9457 ProblemDetail"]
    S["BookingService<br/>@Transactional, dealership lock, rules"]
    A["ResourceAllocator<br/>pure Java: overlap + tech/bay selection"]
    R["Spring Data JPA repositories"]
    ACT["Actuator / Micrometer<br/>health, metrics, tracing"]
  end
  DB[("PostgreSQL 17<br/>Flyway schema<br/>GiST exclusion constraints")]
  LOGS["stdout: JSON logs"]
  PROM["Prometheus (scrape)"]

  UI -->|JSON over HTTP| C --> S --> A
  S --> R -->|JDBC / HikariCP| DB
  C -.errors.-> EH
  ACT --> PROM
  App -.-> LOGS
```

### Component roles

| Component | Role |
|---|---|
| `AppointmentController`, `AvailabilityController` | Handle HTTP, apply Bean Validation, and map between DTOs and entities. They contain no business logic. |
| `ApiExceptionHandler` | Turns exceptions into RFC 9457 `ProblemDetail` responses that carry a stable `code` and the `traceId`. |
| `BookingService` | Owns the transaction. It locks the dealership, applies the business rules, asks the allocator for a technician and bay, and saves the result. It also handles cancel. |
| `ResourceAllocator` | Pure function with no Spring or database dependencies. It detects overlaps and picks a free qualified technician and a free bay. Booking and the availability endpoint both use it. Its unit tests run in milliseconds. |
| Repositories | Spring Data JPA, plus a query that loads a dealership's confirmed appointments for a day. |
| PostgreSQL | Stores the data and is the final guard: exclusion constraints make overlapping appointments impossible. |
| Flyway | Versioned SQL migrations for the schema, the constraints and the demo seed data. |
| Actuator / Micrometer | Health probes, Prometheus metrics, and the trace ids written into the logs. |

## 4. Data model

```mermaid
erDiagram
  DEALERSHIP ||--o{ SERVICE_BAY : has
  DEALERSHIP ||--o{ TECHNICIAN : employs
  TECHNICIAN ||--o{ TECHNICIAN_SKILL : holds
  SERVICE_TYPE ||--o{ TECHNICIAN_SKILL : qualifies
  CUSTOMER ||--o{ VEHICLE : owns
  CUSTOMER ||--o{ APPOINTMENT : books
  VEHICLE ||--o{ APPOINTMENT : "serviced in"
  SERVICE_TYPE ||--o{ APPOINTMENT : "performed in"
  DEALERSHIP ||--o{ APPOINTMENT : hosts
  TECHNICIAN ||--o{ APPOINTMENT : "assigned to"
  SERVICE_BAY ||--o{ APPOINTMENT : "occupied by"

  DEALERSHIP { bigint id PK
    varchar name
    varchar time_zone
    time opens_at
    time closes_at }
  SERVICE_BAY { bigint id PK
    bigint dealership_id FK
    varchar name
    boolean active }
  TECHNICIAN { bigint id PK
    bigint dealership_id FK
    varchar name
    boolean active }
  SERVICE_TYPE { bigint id PK
    varchar code UK
    varchar name
    int duration_minutes }
  TECHNICIAN_SKILL { bigint technician_id PK
    bigint service_type_id PK }
  CUSTOMER { bigint id PK
    varchar name
    varchar email UK }
  VEHICLE { bigint id PK
    bigint customer_id FK
    varchar vin UK
    varchar make
    varchar model }
  APPOINTMENT { bigint id PK
    bigint dealership_id FK
    bigint customer_id FK
    bigint vehicle_id FK
    bigint service_type_id FK
    bigint technician_id FK
    bigint service_bay_id FK
    timestamptz start_time
    timestamptz end_time
    varchar status
    int version
    timestamptz created_at }
```

**Key constraints on `appointment`**, in `V1__init.sql`:

```sql
CREATE EXTENSION IF NOT EXISTS btree_gist;

CONSTRAINT ck_appointment_interval CHECK (end_time > start_time),
CONSTRAINT ck_appointment_status   CHECK (status IN ('CONFIRMED', 'CANCELLED')),
-- technician and bay must belong to the appointment's dealership
FOREIGN KEY (technician_id,  dealership_id) REFERENCES technician (id, dealership_id),
FOREIGN KEY (service_bay_id, dealership_id) REFERENCES service_bay (id, dealership_id),
-- no two CONFIRMED appointments may overlap for the same technician, bay or vehicle
CONSTRAINT appointment_technician_no_overlap EXCLUDE USING gist
  (technician_id  WITH =, tstzrange(start_time, end_time, '[)') WITH &&) WHERE (status = 'CONFIRMED'),
CONSTRAINT appointment_bay_no_overlap EXCLUDE USING gist
  (service_bay_id WITH =, tstzrange(start_time, end_time, '[)') WITH &&) WHERE (status = 'CONFIRMED'),
CONSTRAINT appointment_vehicle_no_overlap EXCLUDE USING gist
  (vehicle_id     WITH =, tstzrange(start_time, end_time, '[)') WITH &&) WHERE (status = 'CONFIRMED')
```

- **Partial constraints.** The constraints only cover `CONFIRMED` rows, so cancelling an appointment frees its slot without any extra code.
- **`dealership_id` on the appointment** is deliberate denormalisation. It lets the composite foreign keys check that the technician and bay belong to the dealership, and it makes the per-dealership day query cheap.
- **Checked in the application, not by database constraints:**
  - The technician is qualified for the service. A foreign key here would block revoking a skill from a technician who has past appointments.
  - The vehicle belongs to the customer. Ownership changes would break historical rows.

## 5. Booking and concurrency

### Overlap rule

`[s1, e1)` and `[s2, e2)` overlap when `s1 < e2 && s2 < e1`. The allocator and PostgreSQL's `&&` on `'[)'` ranges use the same rule, so the application and the database cannot disagree.

### Strategy: lock the dealership, with exclusion constraints as backstop (Option A)

Each booking runs in **one transaction**:

1. `SELECT … FOR UPDATE` on the dealership row, which serialises bookings within that dealership.
2. Load the qualified active technicians, the active bays, and the dealership's confirmed appointments for that local day.
3. `ResourceAllocator.allocate(...)` picks the lowest-id free technician and the lowest-id free bay. If there is no pair, the response is 409 `NO_CAPACITY`.
4. Insert the `CONFIRMED` appointment and commit, which releases the lock.

Bookings for other dealerships still run in parallel. If the exclusion constraints ever reject an insert (SQLSTATE `23P01`), the error is mapped to 409. This can happen if a future code path skips the lock, or when the same vehicle is booked at two dealerships concurrently.

### Options considered

| Option | Verdict |
|---|---|
| **Dealership row lock + exclusion constraints** | **Chosen.** Correct, needs no retry loop, and always assigns the same way for the same inputs. The cost is that one dealership's bookings run one at a time, which is irrelevant at a few dozen bookings per dealership per day. |
| Exclusion constraints + bounded retry, without a lock | Correct, and bookings for different resources never block each other. It needs a retry loop and parsing of the constraint name. **This is the upgrade path** if one dealership's booking rate ever becomes a bottleneck. |
| `FOR UPDATE` on technician and bay rows | Deadlock-prone, because several candidate rows are locked in varying order. A single code path that forgets a lock breaks correctness. |
| `@Version` optimistic locking on resources | Raises false conflicts between bookings that do not overlap, and adds artificial writes. |
| `SERIALIZABLE` isolation | Correct, but triggers false-positive `40001` failures and needs retries everywhere. The guarantee is implicit and easy to lose. |

### Booking sequence (data flow)

```mermaid
sequenceDiagram
  autonumber
  actor Client
  participant C as AppointmentController
  participant S as BookingService
  participant A as ResourceAllocator
  participant DB as PostgreSQL

  Client->>C: POST /api/v1/appointments
  C->>C: Bean Validation (400/422)
  C->>S: book(request)
  Note over S,DB: one @Transactional boundary
  S->>DB: load service type, customer, vehicle (404 if missing)
  S->>DB: SELECT dealership FOR UPDATE
  S->>S: rules: future start, opening hours, ownership, service offered (422)
  S->>DB: qualified techs, active bays, day's CONFIRMED appointments
  S->>A: allocate(interval, techs, bays, bookings)
  alt no free tech + bay pair
    A-->>S: empty
    S-->>C: NoCapacityException
    C-->>Client: 409 NO_CAPACITY
  else pair found
    A-->>S: technicianId, bayId
    S->>DB: INSERT appointment (exclusion constraints check)
    alt 23P01 (backstop)
      DB-->>S: violation, rollback
      C-->>Client: 409 (VEHICLE_ALREADY_BOOKED / BOOKING_CONFLICT)
    else commit
      DB-->>S: committed, lock released
      C-->>Client: 201 Created + Location
    end
  end
```

### Availability query

`GET /dealerships/{id}/availability?serviceTypeId=&date=` loads the same day snapshot once. It generates candidate start times every 15 minutes inside opening hours, then keeps the ones where `allocate` finds a pair.

The result is advisory and reserves nothing; `POST /appointments` remains the authority.

## 6. REST API

Base path `/api/v1`. Bodies are JSON and times are ISO-8601 with an offset. The full contract is in `docs/openapi.yaml`, generated by springdoc, and Swagger UI is served at `/swagger-ui.html`.

| Method | Path | Purpose | Success |
|---|---|---|---|
| POST | `/appointments` | Book: check availability and assign a technician and bay | 201 + `Location` |
| GET | `/appointments/{id}` | Fetch an appointment | 200 |
| POST | `/appointments/{id}/cancel` | Cancel; frees the technician and bay | 200 |
| GET | `/dealerships/{id}/availability?serviceTypeId=&date=` | Free start times on a local date | 200 |
| GET | `/appointments?dealershipId=&date=` | A dealership's appointments (all statuses) starting on a local date | 200 |
| GET | `/dealerships`, `/service-types`, `/customers` | Read-only seeded reference data (dealerships include bays, technicians and skills; customers include vehicles) | 200 |

The last two rows exist for the frontend test harness (`src/main/resources/static/index.html`, served at `/`). It is a testing and demonstration interface, not a production frontend. It contains no business rules: it sends requests and shows the API's answers, errors included, unchanged.

**Request:**

```json
{ "dealershipId": 1, "customerId": 10, "vehicleId": 100, "serviceTypeId": 3,
  "startTime": "2026-12-21T09:00:00+00:00" }
```

**Response (201):** the appointment, with its `status`, the assigned `technician` and `serviceBay`, and its `startTime` and `endTime`.

**Error model:** `ProblemDetail` with `code` and `traceId`. Every `detail` is a clear, human-readable message that names the resource and the value involved, for example `Vehicle with id 100 does not exist`. Responses never include stack traces or SQL.

| Status | `code` | When |
|---|---|---|
| 400 | `MALFORMED_REQUEST` / `VALIDATION_FAILED` | The JSON cannot be parsed, or a field is missing or invalid |
| 404 | `NOT_FOUND` | Unknown dealership, service type, customer, vehicle or appointment |
| 409 | `NO_CAPACITY` | No free qualified technician and bay together for the whole duration (also when the dealership has no active bay). If no *active* technician holds the skill at all, the answer is 422 `SERVICE_NOT_OFFERED` instead. |
| 409 | `VEHICLE_ALREADY_BOOKED` | The vehicle already has an overlapping confirmed appointment |
| 409 | `BOOKING_CONFLICT` | The database constraint rejected the insert (backstop) |
| 409 | `INVALID_STATE` | Cancelling an appointment that is not confirmed |
| 422 | `START_IN_PAST`, `OUTSIDE_OPENING_HOURS`, `VEHICLE_NOT_OWNED_BY_CUSTOMER`, `SERVICE_NOT_OFFERED` | Business-rule failures |

## 7. Technology choices

| Technology | Why |
|---|---|
| Java 17 (LTS) | Spring Boot 4 baseline. It has everything this design uses (records, text blocks, `instanceof` patterns). It is the lowest barrier for reviewers. Moving to 21 or 25 is a one-line change if virtual threads are ever needed. |
| Spring Boot 4.2.x | Current supported line. Provides Web, Validation, Data JPA, Actuator and ProblemDetail out of the box. |
| PostgreSQL 17 | `tstzrange` with `btree_gist` exclusion constraints enforce "no overlap" in the database for every write path. Mature and free. |
| Flyway | Versioned, reviewable SQL migrations. Exclusion constraints need raw SQL anyway. |
| Spring Data JPA / Hibernate | Standard repositories and the pessimistic lock via `@Lock`. Runs with `ddl-auto=validate` and `open-in-view=false`. |
| springdoc-openapi | Generates the OpenAPI spec from the code, and Swagger UI serves as the client stub. |
| Micrometer + Prometheus registry, Micrometer Tracing | Vendor-neutral metrics and trace ids in the logs. |
| Lombok | Removes boilerplate: constructor injection, loggers, entity accessors. `@Data` is never used on entities. |
| MapStruct | Generates entity ↔ DTO mappers at compile time. Type-safe, with no reflection and no hand-written mapping code. |
| JUnit 5, AssertJ, Mockito | Standard test stack. The allocator tests need no mocks. Development is test-first (TDD). |
| Testcontainers (PostgreSQL) | Tests run against real PostgreSQL. H2 cannot express exclusion constraints, so it would hide the very bugs we care about. |
| Docker Compose, Maven Wrapper | One command runs PostgreSQL and the app. The build is reproducible without a local Maven install. |

**Deliberately not used:** Redis, Kafka, Spring Retry. No requirement needs them.

## 8. Observability

**Logging**
- Spring Boot structured logging writes JSON to stdout.
- Every line carries `traceId`/`spanId` from Micrometer Tracing. An incoming W3C `traceparent` header is honoured.
- The trace id is returned in every `ProblemDetail`, so a support ticket links straight to the logs.
- One INFO line per booking outcome, with `appointmentId`, `dealershipId`, `serviceType`, `technicianId`, `bayId`, `outcome` and `durationMs`.
- No personal data in logs: ids only, never names, emails or VINs.

**Metrics** at `/actuator/prometheus`:

| Metric | Type | Use |
|---|---|---|
| `scheduler.booking` | timer, tag `outcome` (confirmed / no_capacity / rejected / conflict) | Booking latency SLO and outcome rates. A rising `no_capacity` share is the business signal that a dealership needs more capacity. |
| `scheduler.appointments.cancelled` | counter | Cancellation churn |
| `http.server.requests`, `hikaricp.connections.*`, `jvm.*` | auto | Golden signals and connection-pool saturation |

**Tracing**
- Micrometer Tracing with the OpenTelemetry bridge.
- The sampling rate is configurable. Spans can be exported over OTLP to any collector when one exists; nothing is bundled.

**Health**
- `/actuator/health` checks the database.
- Liveness and readiness probes are enabled for container orchestrators.

## 9. Non-functional considerations

- **Scalability.** The app is stateless and the database guarantees correctness, so instances scale horizontally. The known ceiling is that bookings for one dealership are serialised. The upgrade path, in order:
  1. Constraint plus bounded retry, without the lock.
  2. A read replica for availability queries.
  3. Partitioning by `dealership_id`, which is the natural shard key.
- **Performance.** A booking is a handful of indexed queries plus one insert. A partial GiST index on `(dealership_id, tstzrange)` serves the day query. Each query does its work as one set-based statement, so there are no N+1 patterns. Statement and transaction timeouts are set.
- **Reliability.**
  - The schema is versioned by Flyway and validated at startup.
  - Constraints guard against bugs and manual SQL.
  - Cancellation uses `@Version` to avoid lost updates.
  - Shutdown is graceful.
- **Maintainability.**
  - Feature packages (`booking`, `dealership`, `customer`, `common`).
  - The allocation core is pure Java.
  - One exception handler, and no interfaces with only one implementation.

## 10. Future work (deliberately not built)

- Authentication and authorization: an OAuth2/JWT resource server, with customers scoped to their own appointments.
- An `Idempotency-Key` header so clients can safely retry `POST /appointments`.
- Technician shifts and leave, opening hours per weekday, holidays, bay types, and buffer time between jobs.
- A transactional outbox that emits `AppointmentConfirmed` for notifications and DMS integration.
- Slot holds: a `HELD` status with a TTL, for "reserve, then confirm" flows.
- Assigning the least-loaded technician instead of the lowest id.

## 11. Testing strategy

The code is built test-first (TDD). Each behaviour starts as a failing test drawn from the acceptance criteria. Then comes the minimum code to make it pass, then a refactor with the tests green.

| Test | Type | Proves |
|---|---|---|
| `ResourceAllocatorTest` | pure JUnit, parameterised | Back-to-back bookings are allowed. Every overlap shape is rejected (start, end, containing, contained). Technician free but bay busy, and the reverse. An unqualified technician is never picked. Assignment is deterministic. Slot generation respects opening hours. |
| `AppointmentApiIT` | `@SpringBootTest` + Testcontainers + MockMvc | 201 happy path with a persisted record. The 404, 409 and 422 cases. Cancel frees the slot. |
| `ConcurrentBookingIT` | Testcontainers, `ExecutorService` + `CountDownLatch` | 20 parallel requests for a slot with capacity 1 give exactly one 201 and nineteen 409s, and one row. With capacity 2, exactly two are confirmed. |
| `AppointmentConstraintIT` | Testcontainers, plain JDBC | Inserting overlapping rows while **bypassing the service** fails with SQLSTATE `23P01` for technician, bay and vehicle. Back-to-back rows and cancelled rows are accepted. |

## 12. How GenAI was used in the design phase

Tool: Claude Code (Claude Opus 5.5). The full prompt and decision record is in `docs/ai-log.md`.

1. **Requirement analysis.** A `plan` agent turned the three requirements into testable acceptance criteria. It also listed the ambiguities and proposed an assumption for each; these were reviewed and became §2.
2. **Architecture in parallel.** A `java-architect` agent designed the data model, API, concurrency approach, stack and observability, independently of the planner. Running two agents separately exposed real trade-offs instead of a single unchallenged answer.
3. **Resolving the disagreement.** The agents disagreed on concurrency. The planner proposed a dealership lock with the constraint as a backstop; the architect proposed constraint plus retry. I compared them (§5) and chose the lock, because it is simpler and fits dealership-scale volume. The retry design was kept as the documented upgrade path.
4. **Trimming scope.** The architect proposed idempotency keys, catalog endpoints, a Jaeger profile and a coverage gate. I cut these to §10 to keep the MVP focused. Kept: cancel and the availability endpoint, both cheap and useful for the client stub.
5. **Guardrails for implementation.** The decisions and the rules below are recorded in `CLAUDE.md`, so every implementing agent follows them:
   - transactional booking
   - clean layering
   - concurrency integration tests
   - constraint tests that bypass the service
   - no premature optimization
