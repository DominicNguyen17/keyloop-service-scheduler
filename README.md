# Keyloop Unified Service Scheduler

Keyloop technical assessment, **Scenario A: The Unified Service Scheduler**. This is a Spring Boot backend that books a dealership service appointment for a vehicle **only if a qualified technician and a service bay are both free for the whole service duration**. It then saves an appointment that links the customer, vehicle, technician and bay.

The backend is the deliverable. A small test-harness UI is included to try it out (see [Frontend test harness](#frontend-test-harness)).

| Document | Contents |
|---|---|
| [`docs/system-design.md`](docs/system-design.md) | System Design Document: architecture and data flow diagrams, components, technology choices, observability, GenAI use |
| [`docs/implementation-plan.md`](docs/implementation-plan.md) | The phased TDD plan and the requirement → test traceability table |
| [`docs/ai-log.md`](docs/ai-log.md) | A record of every meaningful AI interaction: prompts, decisions, and what was revised |

**Stack:** Java 17, Spring Boot 4.2, Spring Data JPA, PostgreSQL 17, Flyway, Lombok, MapStruct, JUnit 5, Testcontainers, Docker Compose, Maven wrapper.

## Build, run and test

### Prerequisites

- **JDK 17** or newer.
- **Docker**, running. The database and the integration tests use it.
- Maven is not needed: the repository includes the Maven wrapper (`./mvnw`, or `mvnw.cmd` on Windows).

### Build and test

```powershell
./mvnw clean verify
```

This compiles the code and runs every test. Unit tests run with Surefire (`*Test`). Integration tests run with Failsafe (`*IT`) against a real PostgreSQL 17 that Testcontainers starts in Docker. No local database is needed for the tests.

To run only the fast unit tests:

```powershell
./mvnw test
```

### Run the application

**Option 1: one command, no setup.** This starts the app with a throwaway PostgreSQL in Docker through Testcontainers. Data is lost when you stop it.

```powershell
./mvnw spring-boot:test-run
```

**Option 2: Docker Compose PostgreSQL**, where data persists between runs:

```powershell
docker compose up -d
```

```powershell
./mvnw spring-boot:run
```

Flyway creates the schema and loads demo data on startup: 2 dealerships, their bays and technicians with skills, 4 service types, and 3 customers with 5 vehicles. Then open:

- `http://localhost:8080/`: the frontend test harness
- `http://localhost:8080/actuator/health`: health check

> **If port 5432 is already in use** (for example by a local PostgreSQL), use another port for both the database and the app:
>
> ```powershell
> $env:POSTGRES_PORT=55432; docker compose up -d
> ```
>
> ```powershell
> $env:DB_URL="jdbc:postgresql://localhost:55432/scheduler"; ./mvnw spring-boot:run
> ```

| Variable | Default | Used by |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/scheduler` | application |
| `DB_USERNAME` / `DB_PASSWORD` | `scheduler` / `scheduler` | application |
| `POSTGRES_PORT` | `5432` | `compose.yaml` |

### Try the API with cURL

```powershell
curl.exe -i -X POST http://localhost:8080/api/v1/appointments -H "Content-Type: application/json" -d '{\"dealershipId\":1,\"customerId\":1,\"vehicleId\":1,\"serviceTypeId\":1,\"startTime\":\"2099-01-05T09:00:00Z\"}'
```

The command above is for Windows PowerShell 5.1. In bash or Git Bash:

```bash
curl -i -X POST http://localhost:8080/api/v1/appointments -H 'Content-Type: application/json' -d '{"dealershipId":1,"customerId":1,"vehicleId":1,"serviceTypeId":1,"startTime":"2099-01-05T09:00:00Z"}'
```

The response is `201 Created`, with a `Location` header and the appointment, including the technician and bay the server assigned. Send the same request again and you get `409` with code `VEHICLE_ALREADY_BOOKED`.

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/appointments` | Book an appointment |
| GET | `/api/v1/appointments/{id}` | Fetch one appointment |
| GET | `/api/v1/appointments?dealershipId=&date=` | A dealership's appointments on a local date |
| GET | `/api/v1/dealerships`, `/api/v1/service-types`, `/api/v1/customers` | Read-only demo reference data |

Errors use RFC 9457 `application/problem+json` with a machine-readable `code` and a human-readable `detail`. The full contract is in [`docs/system-design.md` §6](docs/system-design.md).

## Business rules

The rules the backend enforces today. Each rule has a test. The reasoning behind each assumption is in [`docs/system-design.md` §2](docs/system-design.md).

- **Duration comes from the service type.** `end = start + duration`. The client never sends the duration or the end time.
- **The server assigns the technician and the bay.** The client cannot choose them. The choice is not random: the server takes the **lowest-id free** qualified technician and the **lowest-id free** bay, so the same request against the same schedule always gives the same result.
- **Qualified technician:** works at that dealership, is active, and has the skill for the service type. **Bay:** any active bay at the dealership.
- **Free for the whole duration.** Any overlap blocks the booking. Times are half-open `[start, end)`, so back-to-back bookings (one ends at 10:00, the next starts at 10:00) are allowed.
- **Opening hours** are checked in the dealership's own time zone. The appointment must start and end inside them on the same local day. Daylight-saving changes are handled.
- **The start time** must be in the future, an ISO-8601 timestamp with an offset (e.g. `2099-01-05T09:00:00Z`), and on a whole minute.
- **The vehicle must belong to the customer** and **cannot have two overlapping confirmed appointments**, at any dealership.
- **Cancelled appointments never block**, and **inactive technicians and bays are never used**.

The checks run in this order, and the first failure is returned:

| # | Check | Status | `code` |
|---|---|---|---|
| 1 | Request is well formed | 400 | `VALIDATION_FAILED` / `MALFORMED_REQUEST` |
| 2 | Dealership, service type, customer and vehicle exist | 404 | `NOT_FOUND` |
| 3 | Start time is in the future | 422 | `START_IN_PAST` |
| 4 | Fits in opening hours | 422 | `OUTSIDE_OPENING_HOURS` |
| 5 | Vehicle belongs to the customer | 422 | `VEHICLE_NOT_OWNED_BY_CUSTOMER` |
| 6 | An active technician at the dealership has the skill | 422 | `SERVICE_NOT_OFFERED` |
| 7 | Vehicle has no overlapping confirmed appointment | 409 | `VEHICLE_ALREADY_BOOKED` |
| 8 | A qualified technician and a bay are both free | 409 | `NO_CAPACITY` |

**Planned, not built yet:**
- Phase 4: under concurrent requests for the last slot, exactly one wins and the rest get 409.
- Phase 5: cancel (`POST /appointments/{id}/cancel`) and free start times (`GET /dealerships/{id}/availability`).
- Not modelled: technician shifts, leave, per-weekday hours, bay types, and choosing a technician or bay. These are listed under future work in the design doc.

## Tests

The suite validates the core business logic at three levels:

| Level | Classes | What it proves |
|---|---|---|
| Unit (pure logic, milliseconds) | `IntervalTest`, `OpeningHoursTest`, `ResourceAllocatorTest` | Overlap rules, opening hours across time zones and DST, lowest-id assignment, free-slot generation |
| Database constraints | `AppointmentConstraintIT`, `PersistenceMappingIT` | PostgreSQL itself rejects overlapping appointments for a technician, bay or vehicle (SQLSTATE `23P01`), **even when inserts bypass the application** |
| API (end to end) | `AppointmentApiIT`, `AppointmentApiErrorsIT`, `AppointmentListApiIT`, `ReferenceDataApiIT`, `ServiceSchedulerApplicationIT` | Every business rule and error above, with the exact status, `code` and message. Each failed request is also checked to write no row |

Integration tests run against real PostgreSQL, never H2, because H2 cannot enforce exclusion constraints.

## Frontend test harness

A single page served at `http://localhost:8080/` (`src/main/resources/static/index.html`, plain HTML/CSS/JS, no build step). It lets you book appointments from the demo data, see every API response and error exactly as returned, view a dealership's day as a timeline per technician and bay, and look up appointments.

- The frontend is intended primarily as a testing and demonstration interface for the backend, not a full production frontend.
- The backend is the primary deliverable. The frontend is deliberately simple, with no business logic in the client: it sends requests and shows the API's answers unchanged.

## AI Collaboration Narrative

The full step-by-step record is in [`docs/ai-log.md`](docs/ai-log.md). This section summarises it.

### Strategy: how I guided the AI

- **Design before code.** Two agents analysed the brief in parallel: `plan` (requirements, assumptions, phases) and `java-architect` (architecture, data model, concurrency). I compared where they disagreed and made the calls myself:
  - **Concurrency:** a dealership row lock plus PostgreSQL exclusion constraints, with no retry loop.
  - **Java version:** 17, not 21, because nothing in the design needs 21.
  - **Scope:** I cut what the brief did not need, such as idempotency keys and tracing infrastructure.
- **Rules the AI must follow, written down.** `CLAUDE.md` holds the project's rules, and every agent loads it. Examples:
  - transactional booking and layered code
  - database constraints tested by bypassing the application
  - clear error messages
  - Lombok and MapStruct
  - TDD
  - a simple frontend
  - business rules and this README kept current

  Each rule came from a decision I made during the project, so the agents do not have to rediscover it in every session.
- **Small phases with separate roles.** The work was split into 8 phases. In each phase:
  1. `test-writer` writes failing tests (red).
  2. `backend-developer` makes them pass without editing the tests (green). Splitting the roles stops the implementer from weakening a test to make it pass.
  3. `code-reviewer` and `qa-subagent` review the result.

### Verification: how I checked and refined the output

- **Red is checked before green.** Every phase records why each new test failed before any code was written, so a test that cannot fail is caught early.
- **The gate is run independently.** An agent's word that the build passes is never accepted on its own: `./mvnw clean verify` is re-run outside the agent, and the code that matters (for example `BookingService` and the exception handler) is read.
- **Independent reviews feed back into TDD.** Review findings become new failing tests first. In Phase 3 that exposed real bugs the first test round missed:
  - `"dealershipId": 1.9` was silently truncated to 1 **and made a booking**.
  - Epoch numbers were accepted as timestamps.
  - Spring's own errors had no `code`.
- **Wrong AI suggestions caught by tests.** In Phase 0, the orchestrating AI suggested a time-zone fix (a static initializer). It passed one test but left the database session in the wrong zone. The UTC tests exposed it, and it was replaced with an `EnvironmentPostProcessor`.
- **Manual checks.** The running app was exercised through the test-harness UI, and each error message was compared with the API contract.
- **Honest log.** Mistakes are kept visible. One example: an AI summary that understated a review blocker was corrected in the log, with a note explaining the correction.

### Quality: how I ensured the final quality

- The core rule ("no double-booking") does not rest on application code alone. PostgreSQL exclusion constraints enforce it, and tests prove those constraints work with plain JDBC.
- The allocation logic is a pure class with no Spring or database dependencies, covered by fast unit tests, including daylight-saving edge cases.
- Every error has a clear, tested message: it names the resource, the value and the local time.
- Complexity was kept down on purpose: no caching, messaging or retries, and no interfaces with a single implementation. Deferred ideas are recorded under future work instead of being built.
