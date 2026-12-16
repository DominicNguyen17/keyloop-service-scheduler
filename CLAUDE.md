# Keyloop Unified Service Scheduler — rules for agents

Spring Boot backend for Keyloop challenge Scenario A. Full design: `docs/system-design.md`. Log every meaningful AI interaction in `docs/ai-log.md`.

## Implementation rules (mandatory)

1. **All booking operations are transactional.** Booking and cancel each run in a single `@Transactional` public service method: lock, availability check and insert/update happen in that one transaction. No self-invocation of transactional methods.
2. **Clean, maintainable, appropriately layered code.** Controller (HTTP + validation only) → service (transactions + business rules) → repository. Pure allocation logic has no Spring or DB dependencies. Feature packages, constructor injection, records for DTOs.
   - **Lombok** removes boilerplate: `@RequiredArgsConstructor` for injection, `@Slf4j`, and `@Getter`/`@Setter`/`@NoArgsConstructor` on entities. Never use `@Data`, `@EqualsAndHashCode` or `@ToString` on JPA entities, because they break lazy loading and identity.
   - **MapStruct** does all entity ↔ DTO mapping, one `@Mapper(componentModel = "spring")` per feature. No hand-written mapping code.
   - In `maven-compiler-plugin`, register the annotation processors in this order: `lombok`, `lombok-mapstruct-binding`, `mapstruct-processor`.
3. **Integration tests for concurrent booking requests.** Parallel requests released together (`ExecutorService` + `CountDownLatch`) against real PostgreSQL via Testcontainers; assert exact success/409 counts and the rows in the DB.
4. **Verify PostgreSQL constraints reject overlapping appointments even when inserts bypass the application service.** A test inserts overlapping rows with plain JDBC and expects SQLSTATE `23P01`, for the technician, bay and vehicle constraints.
5. **Avoid unnecessary complexity and premature optimization.** No interfaces with a single implementation, no caching, messaging, retries or extra infrastructure unless a requirement needs it. Put ideas in "Future work" in the design doc instead.
6. **Every error carries a clear, human-readable message.** The `ProblemDetail.detail` must say exactly what went wrong, naming the resource and the id or value involved. A generic text like "Not Found" or "Bad Request" is never enough.
   - 404: `Vehicle with id 100 does not exist`
   - 409: `No qualified technician and service bay are both free from 09:00 to 11:00 UTC at dealership 1`
   - 422: `Requested time 18:30 is outside opening hours 08:00-18:00 (Europe/London)`
   - 400 (validation): `startTime must not be null`, with one entry per invalid field

   Never expose stack traces, SQL or internal class names. A 500 says `An unexpected error occurred` plus the `traceId`. Tests assert the message as well as the status code.
7. **Test-driven development (red → green → refactor).** For every behaviour:
   1. Write a failing test first and run it to confirm it fails for the expected reason.
   2. Write the minimum code that makes it pass.
   3. Refactor with the tests green.

   No production code without a test that required it. Start each feature from its acceptance criteria: unit tests for `ResourceAllocator` and the business rules, Testcontainers integration tests for the API, the constraints and concurrency. Commit or report in red/green steps so the TDD trail is visible.

## Decisions already made (do not reopen without asking)

- **Stack:** Java 17 (LTS; moving to 21/25 later is a one-line `java.version` change), Spring Boot 4.2.x (latest GA, checked on start.spring.io 2026-12-16), Spring Data JPA, PostgreSQL 17, Flyway, Lombok, MapStruct, springdoc-openapi, Actuator + Micrometer, Testcontainers, Maven wrapper, Docker Compose.
- **Concurrency (Option A):**
  - In a booking transaction, first lock the dealership row (`@Lock(PESSIMISTIC_WRITE)`), then check availability and insert.
  - The PostgreSQL exclusion constraints (`btree_gist` + `tstzrange(start_time, end_time, '[)')`, partial `WHERE status = 'CONFIRMED'`) on technician, bay and vehicle are the hard guarantee.
  - Map SQLSTATE `23P01` to HTTP 409. No retry loop.
- **Intervals:** half-open `[start, end)`; back-to-back bookings are allowed. Store `timestamptz` in UTC. Check opening hours in the dealership's `ZoneId`.
- **Duration:** comes from `ServiceType.durationMinutes`. The client never sends it.
- **Assignment:** the server auto-assigns. Pick the lowest-id free qualified technician and the lowest-id free bay.
- **Tests:** PostgreSQL only, never H2 (H2 cannot enforce exclusion constraints).
- **Errors:** RFC 9457 `ProblemDetail` with a `code` property. 400 for malformed requests, 404 for unknown ids, 409 for conflicts, 422 for business-rule failures.
- **Scope:** `POST /appointments`, `GET /appointments/{id}`, `POST /appointments/{id}/cancel`, `GET /dealerships/{id}/availability`. Reference data is seeded by Flyway.
