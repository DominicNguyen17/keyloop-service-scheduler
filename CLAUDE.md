# Keyloop Unified Service Scheduler — rules for agents

Spring Boot backend for Keyloop challenge Scenario A. Full design: `docs/system-design.md`, which is the **source of truth**: when this file, the README or the plan disagree with it, follow the design doc and fix the other file. Phases and their order: `docs/implementation-plan.md`. Log every meaningful AI interaction in `docs/ai-log.md`.

**Current state:** Phases 0–7 are built: guest booking, cancel by booking reference, availability, and observability with the API contract (`docs/openapi.yaml`, kept in sync by `OpenApiContractIT`). Phase 8 is in progress: the Docker packaging (`Dockerfile`, `app` service in `compose.yaml`) and the final code review are done; the clean-clone check is next.

## The brief (Scenario A, verbatim): every change must serve it

**Scenario A: The Unified Service Scheduler**
- **Domain:** Ownership
- **Task:** Build an Appointment Scheduler application to replace manual booking systems.
- **Core Requirements:**
  1. **Resource Constrained Booking:** Allow a user to request a service appointment for a specific vehicle, service type, and dealership at a desired time.
  2. **Real-Time Availability Check:** Before confirming, check for the availability of both a ServiceBay and a qualified Technician for the entire service duration.
  3. **Confirmed Appointment Record:** Upon success, create a persistent Appointment record associating the customer, vehicle, technician, and service bay.

When a business question comes up, check it against these three requirements first. Anything they do not ask for is an assumption (`docs/system-design.md` §2) or future work (§10).

## Implementation rules (mandatory)

1. **All booking operations are transactional.** Booking and cancel each run in a single `@Transactional` public service method: locks, finding or creating the customer and vehicle, the availability check and the insert/update all happen in that one transaction, so a rejected booking leaves no customer or vehicle behind. No self-invocation of transactional methods.
2. **Clean, maintainable, appropriately layered code.** Controller (HTTP + validation only) → service (transactions + business rules) → repository. Pure allocation logic has no Spring or DB dependencies. Feature packages, constructor injection, records for DTOs.
   - **Lombok** removes boilerplate: `@RequiredArgsConstructor` for injection, `@Slf4j`, and `@Getter`/`@Setter`/`@NoArgsConstructor` on entities. Never use `@Data`, `@EqualsAndHashCode` or `@ToString` on JPA entities, because they break lazy loading and identity.
   - **MapStruct** does all entity ↔ DTO mapping, one `@Mapper(componentModel = "spring")` per feature. No hand-written mapping code.
   - In `maven-compiler-plugin`, register the annotation processors in this order: `lombok`, `lombok-mapstruct-binding`, `mapstruct-processor`.
3. **Integration tests for concurrent booking requests.** Parallel requests released together (`ExecutorService` + `CountDownLatch`) against real PostgreSQL via Testcontainers; assert exact success/409 counts and the rows in the DB. This includes parallel first-time bookings with the same new phone number and plate: exactly one customer row and one vehicle row, and no 500s.
4. **Verify PostgreSQL constraints reject overlapping appointments even when inserts bypass the application service.** A test inserts overlapping rows with plain JDBC and expects SQLSTATE `23P01`, for the technician, bay and vehicle constraints. The same plain-JDBC approach proves the guest-booking constraints: duplicate phone, plate or booking-reference hash gives `23505`, and a phone or plate that is not normalised gives `23514`.
5. **Avoid unnecessary complexity and premature optimization.** No interfaces with a single implementation, no caching, messaging, retries or extra infrastructure unless a requirement needs it. Put ideas in "Future work" in the design doc instead.
6. **Every error carries a clear, human-readable message.** The `ProblemDetail.detail` must say exactly what went wrong, naming the resource and the id or value involved. A generic text like "Not Found" or "Bad Request" is never enough.
   - 404: `Dealership with id 7 does not exist`
   - 409: `No qualified technician and service bay are both free from 09:00 to 11:00 (Europe/London) on 2030-01-07 at dealership 1`
   - 422: `Requested time 17:00-18:30 is outside opening hours 08:00-18:00 (Europe/London)`
   - 400 (validation): `startTime must not be null`, or `customer.phone '12345' is not a valid phone number for GB (the dealership's country)`, with one entry per invalid field

   **Two privacy exceptions** to naming the value: a 404 for a booking reference never echoes the reference (`No appointment matches this booking reference`), and a 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER` names the plate but never the other customer. Never expose stack traces, SQL or internal class names. A 500 says `An unexpected error occurred` plus the `traceId`. Tests assert the message as well as the status code.
7. **Test-driven development (red → green → refactor).** For every behaviour:
   1. Write a failing test first and run it to confirm it fails for the expected reason.
   2. Write the minimum code that makes it pass.
   3. Refactor with the tests green.

   No production code without a test that required it. Start each feature from its acceptance criteria: unit tests for `ResourceAllocator` and the business rules, Testcontainers integration tests for the API, the constraints and concurrency. Commit or report in red/green steps so the TDD trail is visible.

8. **The frontend is a test harness, not a product.** `src/main/resources/static/index.html` (plain HTML/CSS/JS, no build step, no framework) exists to test and demonstrate the backend. The backend is the primary deliverable. Do not over-engineer the frontend and never put business rules in the client: the UI sends requests and shows the API's answers, including errors, unchanged. From Phase 5 it books as a guest (contact details and plate in a form, never dropdowns of customers or vehicles), shows the booking confirmation, and looks bookings up by booking reference. It never shows other customers' data.

9. **The README meets the assessment's requirements and is kept current.** The brief requires a `README.md` with (a) clear instructions to build, run and test the application, (b) a dedicated **AI Collaboration Narrative** section describing the high-level strategy for guiding the AI, the process for verifying and refining its output, and how the final quality of the code was ensured, and (c) a test suite that validates the core business logic. Keep these sections, in this order:
   1. **Overview:** the scenario, what the service does, links to `docs/`, the stack.
   2. **Build, run and test** (required): prerequisites, exact copy-pasteable commands, configuration variables, known pitfalls (e.g. port 5432 in use), and a cURL example. Every command in this section must have been run successfully before it is written down. Example requests for a feature that is not built yet may appear only under the clearly labelled "planned, not built yet" part of **Business rules**, marked as not run; they move here once they have been run.
   3. **Business rules:** every rule the backend enforces, in plain language: assignment, validation, opening hours, conflicts, the order of checks with the status and `code` of each, and what is planned but not built. Keep it short; the detail lives in `docs/system-design.md` §2 and §6.
   4. **Tests:** what the suite proves at each level (unit, database constraints, API), naming the test classes.
   5. **Frontend test harness:** what it is for, and that it is not the deliverable (rule 8).
   6. **AI Collaboration Narrative** (required): three subsections (*Strategy*, *Verification*, *Quality*), drawn from `docs/ai-log.md`, with concrete examples, including what the AI got wrong and how it was caught. Never claim something the log does not show.

   Any change that adds or changes a business rule, a command, a configuration variable, an endpoint or a test class updates the README **in the same change**, together with `docs/system-design.md` where it applies. A phase is not done while the README disagrees with the code.

## Decisions already made (do not reopen without asking)

- **Stack:** Java 17 (LTS; moving to 21/25 later is a one-line `java.version` change), Spring Boot 4.2.x (latest GA, checked on start.spring.io 2026-12-16), Spring Data JPA, PostgreSQL 17, Flyway, Lombok, MapStruct, springdoc-openapi, Actuator + Micrometer, Testcontainers, Maven wrapper, Docker Compose. Phase 5 adds Google libphonenumber.
- **Booking channel:** customers book online as **guests** (contact details, no account). The client never sends a customer id or a vehicle id.
- **Customer identity:** the phone number, normalised to **E.164** with **libphonenumber** before every lookup and every write. National numbers are read in the dealership's country (`dealership.country_code`). An invalid number is a 400 `VALIDATION_FAILED`. A matched customer is reused and **never overwritten** with the request's name or email.
- **Vehicle identity:** the normalised **registration plate** (upper case, no spaces or hyphens) is the unique key; the VIN is optional. Unknown plate: create the vehicle for this customer. Plate of another customer: 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`. A matched vehicle is never overwritten. **Never transfer vehicle ownership**: in production that belongs to the DMS/CRM.
- **Required fields:** customer name and phone; vehicle plate, make and model. Optional: email (blank counts as none, stored NULL), VIN (any case, stored upper case; a new plate with another vehicle's VIN is 422 `VIN_ALREADY_REGISTERED`). Length limits: name 100, email 254, make 50, model 50, phone 32, plate 20. No control characters, line breaks or invalid Unicode in free text. An E.164 result over 15 digits is invalid.
- **Booking reference:** 128 random bits from `SecureRandom`, Base64url, returned once in the `201`; only its SHA-256 hash is stored. Retrieval and cancel use it. **Sequential appointment ids are never a public identifier**, and no id-based cancel is ever built. A lost reference cannot be recovered in the MVP.
- **Migrations:** applied Flyway files are never edited; schema changes go in new versions (`V2__…`).
- **Concurrency (Option A):**
  - In a booking transaction, first lock the dealership row (`@Lock(PESSIMISTIC_WRITE)`), then find or create the customer (`INSERT … ON CONFLICT (phone) DO NOTHING`, then read it), then find or create the vehicle (`INSERT … ON CONFLICT DO NOTHING` with no conflict target, so a plate or VIN clash is skipped) and read it by plate with its row lock (`PESSIMISTIC_WRITE`), then check availability and insert. Always in that order, at most one of each, so there is no lock cycle. The vehicle lock was added in Phase 4: without it, the same vehicle booked at two dealerships at once could deadlock (`40P01`).
  - The PostgreSQL exclusion constraints (`btree_gist` + `tstzrange(start_time, end_time, '[)')`, partial `WHERE status = 'CONFIRMED'`) on technician, bay and vehicle are the hard guarantee.
  - Map SQLSTATE `23P01` to HTTP 409 with the same `code` and `detail` the pre-check gives (`VEHICLE_ALREADY_BOOKED` or `NO_CAPACITY`, chosen by constraint name). No retry loop.
- **Intervals:** half-open `[start, end)`; back-to-back bookings are allowed. Store `timestamptz` in UTC. Check opening hours in the dealership's `ZoneId`.
- **Duration:** comes from `ServiceType.durationMinutes`. The client never sends it.
- **Assignment:** the server auto-assigns. Pick the lowest-id free qualified technician and the lowest-id free bay.
- **Tests:** PostgreSQL only, never H2 (H2 cannot enforce exclusion constraints).
- **Errors:** RFC 9457 `ProblemDetail` with a `code` property. 400 for malformed or invalid requests (including an invalid phone number), 404 for an unknown dealership, service type or booking reference, 409 for conflicts, 422 for business-rule failures.
- **Scope (target API after Phase 6):** `POST /appointments` (guest booking), `GET /appointments/{reference}`, `POST /appointments/{reference}/cancel`, `GET /dealerships/{id}/availability`, plus the harness endpoints `GET /appointments?dealershipId=&date=` (no customer data) and `GET /dealerships`, `GET /service-types`. `GET /customers` and `GET /appointments/{id}` are removed in Phase 5.
- **Data ownership:** dealerships, bays, technicians, skills and service types are seeded by Flyway and read-only. Customers and vehicles are created by guest booking (and seeded for the demo). In production they would come from the DMS/CRM.
- **Out of scope:** authentication and staff logins, SMS one-time codes and email verification, real email or SMS notifications, rate limiting, ownership transfer, DMS/CRM integration. They are future work in the design doc (§10).
