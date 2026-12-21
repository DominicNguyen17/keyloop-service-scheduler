# Implementation Plan: Unified Service Scheduler

The build follows `CLAUDE.md` (rules 1–9) and `docs/system-design.md`, which is the source of truth for the design. Every phase is **test-driven**.

**Status (2026-12-18):** Phases 0–8 are done. Guest booking was approved after Phase 4, so it was inserted as **Phase 5**, before cancel. Cancel and availability moved to Phase 6, and cancel is built by booking reference only. Observability and packaging moved to Phases 7 and 8.

## How every phase runs (TDD loop)

| Step | Who | Output |
|---|---|---|
| 1. Red | `test-writer` agent | Failing tests written from the phase's acceptance criteria. Run them and confirm each fails **for the expected reason** (not a compile error or a wiring problem). |
| 2. Green | `backend-developer` agent | Minimum production code to make the tests pass. The tests themselves are not edited. |
| 3. Refactor | `backend-developer` agent | Clean up with all tests green. |
| 4. Review | `code-reviewer` agent (+ `qa-subagent` on phases 3–5) | Check against the CLAUDE.md rules, look for bugs, look for missing cases. |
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
  - `compose.yaml`: postgres with a healthcheck. The app service comes later, in Phase 8.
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
  - `V1__init.sql`: tables, `btree_gist`, the three exclusion constraints, the check constraints, the composite foreign keys, and the indexes the first queries need. A planned partial GiST index on `(dealership_id, tstzrange)` was removed in review because no query needed it at this scale; it is future work (design doc §10.2).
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
  - The exception hierarchy (`NotFoundException`, `BusinessRuleException`, `ConflictException`) and an `ApiExceptionHandler` that produces `ProblemDetail` with `code` (the `traceId` is added in Phase 7 with tracing).
- **Done when:** all cases are green and the `code-reviewer` + `qa-subagent` review findings are resolved.

## Phase 4: Concurrency hardening

**Goal:** bookings stay correct under parallel requests (rule 3, Option A).

- **Red:** `ConcurrentBookingIT`. Twenty threads are released together by a `CountDownLatch`, all against the same slot.
  - **Capacity 1** (1 technician, 1 bay): exactly 1 × 201 and 19 × 409, with 1 row in the database, and **no 500s**. This fails now because `23P01` is not yet mapped and surfaces as a 500.
  - **Capacity 2** (2 technicians, 2 bays): exactly 2 × 201 and 18 × 409. This fails now because without a lock every thread picks the lowest-id technician, so only one succeeds.
  - *Review correction:* once the 23P01 backstop returns the same 409 as the pre-check, the race tests alone may pass even without a lock. Two deterministic tests were therefore added, each holding a lock from a JDBC connection. They are what prove each lock is required, shown by mutation: removing a lock makes its test fail.
  - Use `@RepeatedTest(5)` so a flaky pass cannot hide a race.
  - Carried over from Phase 3: an unexpected exception returns 500 `INTERNAL_ERROR` `An unexpected error occurred` with no stack trace or SQL in the body.
- **Green:**
  - `DealershipRepository.findByIdForUpdate` with `@Lock(PESSIMISTIC_WRITE)`, called first inside `book(...)`.
  - Then `VehicleRepository.findByIdForUpdate`, also `PESSIMISTIC_WRITE`. The red run showed that the dealership lock alone does not cover the same vehicle booked at two dealerships at once: those inserts hit the vehicle exclusion constraint and could also deadlock (`40P01`). Locks are always taken in the order dealership → vehicle, one of each, so they cannot form a cycle.
  - Backstop: map `DataIntegrityViolationException` with SQLSTATE `23P01` to the **same** 409 the pre-check gives, chosen by constraint name. The vehicle constraint gives `VEHICLE_ALREADY_BOOKED`; the technician or bay constraint gives `NO_CAPACITY`. No new codes, so clients get one consistent answer whichever path caught the race.
  - Add a `ponytail:` comment noting the per-dealership serialisation ceiling and the upgrade path (constraint plus retry).
- **Done when:** both scenarios are green 5 out of 5 times, and a second run of the whole suite is still green.

## Phase 5: Guest booking

**Goal:** a customer books online as a guest, with contact details and a registration plate instead of ids, and gets a booking confirmation with an unguessable booking reference. Design: `docs/system-design.md` §2, §3 (system boundary), §4 (schema), §5 (find or create, order of checks), §6 (API) and §10.1 (accepted risks). Scheduling, the dealership and vehicle locks and the exclusion constraints do not change.

- **Red** (each API test asserts the status, the `code` and the exact `detail`):
  - `PhoneNumberNormalizerTest` (pure JUnit, parameterised):
    - `07400 123456` with `GB` and `+44 7400 123456` both give `+447400123456`;
    - `0151 23456789` with `DE` gives `+4915123456789`;
    - `+4915123456789` read at a `GB` dealership stays German;
    - `12345`, `abc` and a number too long are rejected with the exact message.
  - `RegistrationPlateTest`: `ab12 cde` gives `AB12CDE`; `B-LF 1234` gives `BLF1234`; blank, longer than 15 characters after normalisation, or other characters are rejected.
  - `BookingReferenceTest`: 22 Base64url characters, different every time, and SHA-256 of the token matches the stored hash.
  - `GuestBookingApiIT` (Testcontainers + MockMvc):

    | Request | Expected response |
    |---|---|
    | New phone, new plate | 201 with `bookingReference`, dealership, vehicle, service type, start and end; one new customer (E.164 phone) and one new vehicle (normalised plate); the appointment row links customer, vehicle, technician and bay |
    | Seeded phone in national format, with a different name and email | 201; no new customer; the stored name and email are unchanged |
    | Seeded phone with a new plate | 201; a new vehicle linked to that customer |
    | Seeded phone with its own plate, different make and model | 201; the stored make and model are unchanged |
    | New phone with a plate of another customer | 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER` `Vehicle LD19KXP is registered to another customer. …`; no customer, vehicle or appointment written |
    | `customer.phone` = `12345` | 400 `VALIDATION_FAILED` `customer.phone '12345' is not a valid phone number for GB (the dealership's country)` |
    | Missing name, phone, plate, make or model | 400 `VALIDATION_FAILED`, one entry per field; email and VIN may be omitted |
    | Name over 100, email over 254, make or model over 50 characters | 400 `must be at most N characters` per field |
    | Lower-case VIN on a new plate | 201; stored upper case |
    | New plate with a VIN of another vehicle | 422 `VIN_ALREADY_REGISTERED` `VIN WVWZZZ1KZ8W123456 is already registered to another vehicle`; nothing written |
    | New customer, but the slot is full (409) or in the past (422) | the error, and no customer or vehicle left behind |
    | `GET /appointments/{reference}` | 200, the same confirmation; an unknown reference or `GET /appointments/1` gives 404 `No appointment matches this booking reference` |
    | `GET /customers` | no longer exists |
    | Any response | contains no internal appointment, customer or vehicle id; the day view contains no customer or vehicle data |

  - Added to `ConcurrentBookingIT`: parallel first-time bookings with the same new phone and plate (different times) create exactly one customer row and one vehicle row, with no 500s; with the same time, exactly one 201 and the rest 409 `VEHICLE_ALREADY_BOOKED`.
  - Added to `AppointmentConstraintIT` (plain JDBC): duplicate phone, plate or booking-reference hash gives `23505`; a phone that is not E.164 or a plate that is not normalised gives `23514`. The existing `23P01` tests keep passing with the new NOT NULL columns filled in.
  - **Existing tests move to the new contract first**, as part of red: `AppointmentApiIT`, `AppointmentApiErrorsIT`, `AppointmentListApiIT`, `ReferenceDataApiIT`, `ConcurrentBookingIT`, `ConstraintBackstopApiIT` and `UnexpectedErrorApiIT` send the guest-booking request instead of `customerId`/`vehicleId`, and JDBC fixtures insert `phone`, `registration` and `booking_reference_hash`. Their scheduling assertions do not change.
- **Green:**
  - **Migrations** (applied files are never edited):
    - `db/migration/V2__guest_booking.sql`: `dealership.country_code`; `customer.phone` with E.164 CHECK and UNIQUE; email no longer unique and nullable; `vehicle.registration` with CHECK and UNIQUE; VIN nullable; `appointment.booking_reference_hash` UNIQUE, back-filled with a random hash for existing rows.
    - `db/demo/V2_1__demo_guest_data.sql`: demo back-fill (values below).
    - `db/migration/V2_2__guest_booking_not_null.sql`: the new columns become NOT NULL.
  - `com.googlecode.libphonenumber:libphonenumber` in `pom.xml`.
  - Pure classes `PhoneNumberNormalizer`, `RegistrationPlate`, `BookingReference` (no Spring, no database).
  - `BookingService.book(...)`: the order of checks in design §5; customer and vehicle found or created with native `INSERT … ON CONFLICT DO NOTHING` queries, then read, with the vehicle row locked; all in the existing transaction.
  - New request and confirmation records and MapStruct mappers; `GET /appointments/{reference}`; a day-view record without customer or vehicle data; `CustomerController` and `GET /appointments/{id}` removed.
  - Frontend harness (rule 8): a contact-details form and plate, make, model and VIN fields replace the customer and vehicle dropdowns; the confirmation is shown, with the booking reference; a "manage booking" box looks a booking up by reference.
  - README and design doc: guest booking moves from "planned" to built; the cURL examples and test scenarios below are run and moved into **Build, run and test**.
- **Demo data after Phase 5** (all numbers are fictional but pass libphonenumber validation; the red step asserts this):

  | Customer | Phone (E.164) | Vehicles (plate → make model) |
  |---|---|---|
  | John Carter | `+447400123456` | `LD19KXP` → Ford Focus, `LD21JGX` → Jaguar XE |
  | Maria Rossi | `+447400654321` | `MR68FIA` → Fiat 500 |
  | Lena Fischer | `+4915123456789` | `BLF1234` → Volkswagen Golf, `BLF5678` → BMW 3 Series |

  Dealerships: Keyloop London `GB`, Keyloop Berlin `DE`. The seeded VINs stay.
- **Done when:** all tests are green twice in a row; the four README scenarios (new customer, returning customer, plate of another customer, invalid phone) are run against the running app with the exact responses written down; no endpoint returns another customer's data or an internal id.

## Phase 6: Cancel and availability

**Goal:** cancel by booking reference, and free start times. There is no id-based cancel, now or later.

- **Red:**
  - Cancel (`POST /appointments/{reference}/cancel`):
    - a confirmed appointment returns 200 with the confirmation and `status: CANCELLED`;
    - the same slot can then be booked again;
    - cancelling twice gives 409 `INVALID_STATE` `This appointment is already CANCELLED`;
    - an unknown reference, or a numeric id in its place, gives 404 `No appointment matches this booking reference`, which does not echo the reference.
  - Availability:
    - returns slots inside opening hours on the dealership's local date;
    - excludes slots where the technician or bay is busy;
    - excludes past slots;
    - an unknown dealership or service type gives 404;
    - a missing `date` gives 400.
    - Carried over from Phase 3 (rule 7, branches with no test yet): a missing or malformed query parameter (e.g. `date=abc`) gives 400 `VALIDATION_FAILED` naming the parameter, which covers the `has an invalid value` / framework-400 fallbacks in `ApiExceptionHandler`.
- **Green:**
  - `cancel(reference)` as one `@Transactional` method that loads the appointment by the reference's hash with a row lock (`PESSIMISTIC_WRITE`), so two concurrent cancels serialise and the second gets 409. It locks nothing else, so it cannot form a cycle with a booking. An appointment that has already started gives 422 `APPOINTMENT_ALREADY_STARTED`.
  - `AvailabilityController` and a service method that reuses `ResourceAllocator.freeSlots`.
  - Frontend harness: a Cancel button in the "manage booking" box.
- **Done when:** the tests are green, and README and design doc list cancel and availability as built.

## Phase 7: Observability and API contract

**Goal:** the service can be operated and its contract is documented.

- **Red:**
  - After a booking, `/actuator/prometheus` contains `scheduler_booking_seconds_count{outcome="confirmed"}`. After a 409 it contains `outcome="no_capacity"`.
  - A `ProblemDetail` includes a non-empty `traceId`.
  - `/v3/api-docs` lists the guest booking, booking-reference, cancel and availability endpoints, with the guest-booking request and confirmation schemas.
  - Booking logs contain no phone number, plate or booking reference.
- **Green:**
  - A Micrometer `Timer` or `Observation` around booking, tagged by outcome, and a cancel counter.
  - Structured JSON logging (`logging.structured.format.console=ecs`).
  - Micrometer Tracing (OpenTelemetry bridge) so the trace id reaches the MDC.
  - One INFO line per booking outcome, with ids only and no personal data.
  - Liveness and readiness probes.
  - springdoc annotations only where they add something, such as error examples. Export the contract to `docs/openapi.yaml`.
- **Done when:** the tests are green, and manually: Swagger UI can run a booking, and the logs are JSON with a `traceId`.

## Phase 8: Packaging, docs and final verification

**Goal:** a reviewer can clone, run and test the service with only Docker and a JDK.

- Multi-stage `Dockerfile` (a Maven build stage, then `eclipse-temurin:17-jre`). Add the `app` service to `compose.yaml`.
- `README.md` covering:
  - prerequisites;
  - `./mvnw verify`;
  - `docker compose up`;
  - cURL examples for every endpoint and error, including the four guest-booking scenarios;
  - a Swagger link;
  - which tests prove which requirement;
  - the **AI Collaboration Narrative**, drawn from `docs/ai-log.md`.
- `docs/system-design.md`: update any parts that drifted during the build.
- Final review: run `code-reviewer` over the whole codebase and `qa-subagent` against the acceptance criteria. Then a clean-clone check: delete the working copy, clone it, follow the README only.
- **Done when:** the clean clone builds and passes, the compose stack serves a booking, and every brief deliverable is ticked off.

**Deliverables of the brief (checked 2026-12-18 on a clean clone of `main`):**

| Deliverable | Where | Status |
|---|---|---|
| Design: architecture diagram, component roles | `docs/system-design.md` §3 | Done |
| Design: data flow | `docs/system-design.md` §5 | Done |
| Design: technologies with justifications | `docs/system-design.md` §7 | Done |
| Design: observability strategy | `docs/system-design.md` §8 | Done |
| Design: how GenAI helped | `docs/system-design.md` §12 | Done |
| Design: assumptions | `docs/system-design.md` §2 | Done |
| REST API with a persistent database; client side stubbed | the service; test page, cURL examples, `docs/openapi.yaml` | Done |
| README: build, run and test | `README.md`, Build, run and test | Done |
| README: AI Collaboration Narrative | `README.md`, AI Collaboration Narrative | Done |
| Tests for the core business logic | `src/test`, described in `README.md`, Tests | Done |
| Video, 5–10 minutes | submitted separately, not in this repository | To do |

---

## Requirement → test traceability

| Brief requirement | Proven by |
|---|---|
| 1. Booking for a vehicle, service type and dealership at a desired time | `AppointmentApiIT`, happy path and 404/422 cases; from Phase 5 `GuestBookingApiIT` (a guest books for their own vehicle by plate) |
| 2. Bay **and** qualified technician free for the full duration | `ResourceAllocatorTest`, `AppointmentApiIT` 409 cases, `ConcurrentBookingIT`, `AppointmentConstraintIT` |
| 3. Persistent appointment linking customer, vehicle, technician and bay | `AppointmentApiIT` (row asserted in the database); from Phase 5 `GuestBookingApiIT` (row asserted, retrieved by `GET /appointments/{reference}`) |

## Prerequisites (checked 2026-12-16)

| Tool | Found | Needed |
|---|---|---|
| JDK | 17.0.12 | 17+ (the project targets Java 17) |
| Docker | 29.9.3, daemon running | Any recent version (for Testcontainers and Compose) |
| Maven | not installed | Not needed: the Maven wrapper is used |
