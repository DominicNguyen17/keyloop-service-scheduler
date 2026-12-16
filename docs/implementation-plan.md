# Implementation Plan: Unified Service Scheduler

The build follows `CLAUDE.md` (rules 1–7) and `docs/system-design.md`. Every phase is **test-driven**.

## How every phase runs (TDD loop)

| Step | Who | Output |
|---|---|---|
| 1. Red | `test-writer` agent | Failing tests written from the phase's acceptance criteria. Run them and confirm each fails **for the expected reason** (not a compile error or a wiring problem). |
| 2. Green | `backend-developer` agent | Minimum production code to make the tests pass. The tests themselves are not edited. |
| 3. Refactor | `backend-developer` agent | Clean up with all tests green. |
| 4. Review | `code-reviewer` agent (+ `qa-subagent` on phases 3–4) | Check against the CLAUDE.md rules, look for bugs, look for missing cases. |
| 5. Gate | Human + Claude Code | Run `./mvnw verify` locally. Check that red came before green. Check that the README matches the code and still has every section CLAUDE.md rule 9 requires. Add an `ai-log.md` entry. Commit. |

Tests and code come from different agents. That way the implementer cannot weaken a test to make it pass, and the review step catches anything the tests miss.

---

## Phase 0: Project skeleton and build

**Goal:** an empty app that builds, boots and connects to PostgreSQL.

- **Red:** `SchedulerApplicationIT`, a context-load test against Testcontainers PostgreSQL. It asserts that `/actuator/health` returns `UP`.
- **Green:**
  - Generate the project on start.spring.io: Maven, Java 17, Boot 4.2.0. Dependencies: webmvc, validation, data-jpa, postgresql, flyway, actuator, testcontainers. Add springdoc, Lombok and MapStruct by hand.
  - Configure the `maven-compiler-plugin` annotation processors in order: `lombok`, then `lombok-mapstruct-binding`, then `mapstruct-processor`.
  - `application.yml`: `ddl-auto=validate`, `open-in-view=false`, `server.shutdown=graceful`.
  - `TestcontainersConfig` with `@ServiceConnection PostgreSQLContainer` (`postgres:17-alpine`), as a single shared container.
  - `compose.yaml`: postgres with a healthcheck. The app service comes later, in Phase 7.
  - Maven wrapper and `.gitignore`.
- **Done when:** `./mvnw verify` is green, and `./mvnw spring-boot:run` with `docker compose up -d postgres` reports health `UP`.

## Phase 1: Schema, constraints and seed data

**Goal:** the database enforces the no-overlap invariant on its own.

- **Red:** `AppointmentConstraintIT`, which uses plain `JdbcTemplate` and **bypasses the service** (rule 4).
  - Two overlapping CONFIRMED rows with the same technician give SQLSTATE `23P01`. The same holds for the same bay and the same vehicle.
  - Every overlap shape is rejected: start overlap, end overlap, containing and contained.
  - These are accepted: back-to-back rows (`[09:00,10:00)` and `[10:00,11:00)`), and an overlap where one row is `CANCELLED`.
  - A row with `end_time <= start_time` fails the check constraint.
  - A technician from dealership 2 on an appointment at dealership 1 fails the composite foreign key.
- **Green:**
  - `V1__init.sql`: tables, `btree_gist`, the three exclusion constraints, the check constraints, the composite foreign keys, and indexes. This includes the partial GiST index on `(dealership_id, tstzrange)`.
  - JPA entities with Lombok `@Getter/@Setter/@NoArgsConstructor` (no `@Data`), plus repositories.
  - `V1_1__demo_data.sql`: two dealerships in different zones, bays, technicians with mixed skills, service types, customers and vehicles.
- **Done when:** the constraint tests are green and the app boots with `validate` passing.

## Phase 2: Pure allocation core

**Goal:** the booking decision logic, as plain Java with no Spring and no database.

- **Red:** `ResourceAllocatorTest` (parameterised JUnit, no mocks).
  - Overlap: back-to-back gives no conflict. Each of the four overlap shapes gives a conflict.
  - Allocation:
    - technician free but bay busy gives empty;
    - bay free but technician busy gives empty;
    - no qualified technician gives empty;
    - several free gives the lowest technician id and the lowest bay id.
  - An unqualified technician is never chosen, even when free.
  - `OpeningHoursTest`:
    - an appointment fully inside hours passes;
    - one ending after close fails;
    - one starting before open fails;
    - one crossing midnight fails;
    - a daylight-saving transition day uses local time correctly.
  - Slot generation: 15-minute steps, `start + duration <= close`, and busy slots excluded.
- **Green:** `Interval` record, `ResourceAllocator.allocate(...)`, `ResourceAllocator.freeSlots(...)`, and the opening-hours check.
- **Done when:** all unit tests are green and run in under a second, and the class has no imports from Spring or JPA.

## Phase 3: Booking API (happy path, rules, errors)

**Goal:** `POST /appointments` and `GET /appointments/{id}`, with every error giving a clear message (rule 6).

- **Red:** `AppointmentApiIT` (MockMvc + Testcontainers). Each test asserts the **status, the `code` and the exact `detail` message**.

  | Request | Expected response |
  |---|---|
  | Valid booking | 201, a `Location` header, and a body with the assigned technician and bay, `endTime = start + duration`, and a persisted row |
  | `GET /appointments/{id}` | 200. An unknown id gives 404 `Appointment with id 999 does not exist` |
  | Unknown dealership, service type, customer or vehicle | 404, with a message naming which one |
  | Missing or invalid fields | 400 `VALIDATION_FAILED`, one entry per field. Malformed JSON gives 400 `MALFORMED_REQUEST` |
  | Start in the past, outside opening hours, vehicle not owned by the customer, service not offered | 422 with the matching code |
  | Technician busy, bay busy, or only unqualified technicians free | 409 `NO_CAPACITY` |
  | Vehicle already booked at an overlapping time | 409 `VEHICLE_ALREADY_BOOKED` |
  | First technician busy | The second technician is assigned |

- **Green:**
  - Request and response records, plus a MapStruct `AppointmentMapper`.
  - `AppointmentController`.
  - `BookingService.book(...)` as one `@Transactional` method (rule 1), **without the dealership lock yet**. Phase 4 adds the lock, driven by its own failing test.
  - The exception hierarchy (`NotFoundException`, `BusinessRuleException`, `ConflictException`) and an `ApiExceptionHandler` that produces `ProblemDetail` with `code` (the `traceId` is added in Phase 6 with tracing).
- **Done when:** all cases are green and the `code-reviewer` + `qa-subagent` review findings are resolved.

## Phase 4: Concurrency hardening

**Goal:** bookings stay correct under parallel requests (rule 3, Option A).

- **Red:** `ConcurrentBookingIT`. Twenty threads are released together by a `CountDownLatch`, all against the same slot.
  - **Capacity 1** (1 technician, 1 bay): exactly 1 × 201 and 19 × 409, with 1 row in the database, and **no 500s**. This fails now because `23P01` is not yet mapped and surfaces as a 500.
  - **Capacity 2** (2 technicians, 2 bays): exactly 2 × 201 and 18 × 409. This fails now because without a lock every thread picks the lowest-id technician, so only one succeeds. This test is what justifies the lock.
  - Use `@RepeatedTest(5)` so a flaky pass cannot hide a race.
  - Carried over from Phase 3: an unexpected exception returns 500 `INTERNAL_ERROR` `An unexpected error occurred` with no stack trace or SQL in the body.
- **Green:**
  - `DealershipRepository.findByIdForUpdate` with `@Lock(PESSIMISTIC_WRITE)`, called first inside `book(...)`.
  - Map `DataIntegrityViolationException` with SQLSTATE `23P01` to 409, using the constraint name to pick the code (`VEHICLE_ALREADY_BOOKED` or `BOOKING_CONFLICT`).
  - Add a `ponytail:` comment noting the per-dealership serialisation ceiling and the upgrade path (constraint plus retry).
- **Done when:** both scenarios are green 5 out of 5 times, and a second run of the whole suite is still green.

## Phase 5: Cancel and availability

**Goal:** the remaining two endpoints.

- **Red:**
  - Cancel:
    - a confirmed appointment returns 200 with `CANCELLED`;
    - the same slot can then be booked again;
    - cancelling twice gives 409 `INVALID_STATE` `Appointment 5 is already CANCELLED`;
    - an unknown id gives 404.
  - Availability:
    - returns slots inside opening hours on the dealership's local date;
    - excludes slots where the technician or bay is busy;
    - excludes past slots;
    - an unknown dealership or service type gives 404;
    - a missing `date` gives 400.
    - Carried over from Phase 3 (rule 7, branches with no test yet): a missing or malformed query parameter (e.g. `date=abc`) gives 400 `VALIDATION_FAILED` naming the parameter, which covers the `has an invalid value` / framework-400 fallbacks in `ApiExceptionHandler`.
- **Green:**
  - `cancel(...)` as a `@Transactional` method, with `@Version` on `Appointment`.
  - `AvailabilityController` and a service method that reuses `ResourceAllocator.freeSlots`.
- **Done when:** the tests are green.

## Phase 6: Observability and API contract

**Goal:** the service can be operated and its contract is documented.

- **Red:**
  - After a booking, `/actuator/prometheus` contains `scheduler_booking_seconds_count{outcome="confirmed"}`. After a 409 it contains `outcome="no_capacity"`.
  - A `ProblemDetail` includes a non-empty `traceId`.
  - `/v3/api-docs` lists all four endpoints.
- **Green:**
  - A Micrometer `Timer` or `Observation` around booking, tagged by outcome, and a cancel counter.
  - Structured JSON logging (`logging.structured.format.console=ecs`).
  - Micrometer Tracing (OpenTelemetry bridge) so the trace id reaches the MDC.
  - One INFO line per booking outcome, with ids only and no personal data.
  - Liveness and readiness probes.
  - springdoc annotations only where they add something, such as error examples. Export the contract to `docs/openapi.yaml`.
- **Done when:** the tests are green, and manually: Swagger UI can run a booking, and the logs are JSON with a `traceId`.

## Phase 7: Packaging, docs and final verification

**Goal:** a reviewer can clone, run and test the service with only Docker and a JDK.

- Multi-stage `Dockerfile` (a Maven build stage, then `eclipse-temurin:17-jre`). Add the `app` service to `compose.yaml`.
- `README.md` covering:
  - prerequisites;
  - `./mvnw verify`;
  - `docker compose up`;
  - cURL examples for every endpoint and error;
  - a Swagger link;
  - which tests prove which requirement;
  - the **AI Collaboration Narrative**, drawn from `docs/ai-log.md`.
- `docs/system-design.md`: update any parts that drifted during the build.
- Final review: run `code-reviewer` over the whole codebase and `qa-subagent` against the acceptance criteria. Then a clean-clone check: delete the working copy, clone it, follow the README only.
- **Done when:** the clean clone builds and passes, the compose stack serves a booking, and every brief deliverable is ticked off.

---

## Requirement → test traceability

| Brief requirement | Proven by |
|---|---|
| 1. Booking for a vehicle, service type and dealership at a desired time | `AppointmentApiIT`, happy path and 404/422 cases |
| 2. Bay **and** qualified technician free for the full duration | `ResourceAllocatorTest`, `AppointmentApiIT` 409 cases, `ConcurrentBookingIT`, `AppointmentConstraintIT` |
| 3. Persistent appointment linking customer, vehicle, technician and bay | `AppointmentApiIT` (row asserted in the database), `GET /appointments/{id}` |

## Prerequisites (checked 2026-12-16)

| Tool | Found | Needed |
|---|---|---|
| JDK | 17.0.12 | 17+ (the project targets Java 17) |
| Docker | 29.9.3, daemon running | Any recent version (for Testcontainers and Compose) |
| Maven | not installed | Not needed: the Maven wrapper is used |
