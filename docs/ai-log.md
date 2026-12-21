# AI Collaboration Log

Running record of prompts given to AI tools, decisions taken, and revisions made to AI output.
Feeds the **AI Collaboration Narrative** in `README.md` and the GenAI section of the System Design Document.

**Scenario:** A — The Unified Service Scheduler
**AI tools:** Claude Code (Claude Opus 5.5)

## How to use this log

Add one entry per meaningful interaction. Keep it honest: record what the AI got wrong and how you caught it, not only what went right.

- **Prompt**: what was asked, verbatim or summarized.
- **AI output**: what came back, in brief.
- **Decision**: accepted, revised or rejected, and why.
- **Verification**: how it was checked (tests, manual run, review, docs).

---

## Entry template

```markdown
### YYYY-MM-DD — <short title>
- **Phase:** Design | Implementation | Testing | Docs
- **Tool:** <tool / model>
- **Prompt:** <what was asked>
- **AI output:** <summary of the response>
- **Decision:** Accepted | Revised | Rejected — <reason>
- **Revisions made:** <what was changed by hand or by follow-up prompt>
- **Verification:** <test, run, review>
```

---

## Entries

### 2026-12-16 — Scenario selection and AI log setup
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "I choose Scenario A and now create for me file docs/ai-log.md to record prompts, decisions, and revisions made to AI outputs."
- **AI output:** Read the challenge brief and created this log with a reusable entry template.
- **Decision:** Accepted.
- **Revisions made:** None yet.
- **Verification:** Checked that the template covers the brief's evaluation criterion "AI Engineering & Verification" (directing, verifying, owning AI output).

**Scenario A requirements (from brief), tracked for later verification:**
1. Resource-constrained booking: request an appointment for a vehicle, service type and dealership at a desired time.
2. Real-time availability: a ServiceBay **and** a qualified Technician must both be free for the entire service duration.
3. Confirmed appointment record: persist an Appointment linking customer, vehicle, technician and service bay.

**Open decisions (to settle and log):**
- Backend or frontend as the fully implemented layer.
- Tech stack.
- How to prevent double-booking under concurrent requests.

### 2026-12-16 — Requirement analysis and system architecture (two agents in parallel)
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5): `plan` agent + `java-architect` agent, run in parallel, read-only
- **Prompt:** "Let plan and java-architect agents analyze the requirement and give me the plan and system architecture first." `plan` was asked for acceptance criteria, ambiguities with assumptions, scope and a phased plan; `java-architect` for diagrams, data model, concurrency options, API contract, stack, observability and package layout.
- **AI output:** Both chose Java 21 + Spring Boot + PostgreSQL + Flyway + Testcontainers, server-side auto-assignment of technician and bay, duration from ServiceType, half-open `[start, end)` intervals, and PostgreSQL exclusion constraints (`btree_gist` + `tstzrange`) as the guarantee against double-booking.
- **Where the agents disagreed:**
  - *Concurrency:* `plan` locks the dealership row (`SELECT … FOR UPDATE`) with the constraint as a backstop, so no retry loop is needed. `java-architect` uses the constraint alone, retrying up to 3 times on SQLSTATE `23P01`, and picks the least-loaded technician.
  - *Scope:* `java-architect` added an idempotency key, an availability endpoint, cancel, catalog GETs, an optional Jaeger profile and a JaCoCo gate. `plan` kept the MVP to POST/GET, with cancel as a stretch goal.
- **Decision:** Revised. Concurrency: chose the `plan` agent's Option A (dealership row lock + exclusion constraints as backstop, no retry) because it is simpler and dealership volume makes per-dealership serialisation harmless; constraint + retry kept as the documented upgrade path. Scope: kept cancel and the availability endpoint; moved idempotency key, catalog GETs, Jaeger profile, JaCoCo gate and least-loaded assignment to Future work.
- **Revisions made:** None yet.
- **Verification:** Checked both outputs against the three brief requirements and the Part 1 checklist (diagram, components, data flow, tech justification, observability, GenAI section).

### 2026-12-16 — Implementation rules and System Design Document
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "I choose Option A: lock + constraint, then put this implementation requirement as the rules for agent to implement for this project": all booking operations transactional; clean, maintainable, appropriately layered; integration tests for concurrent booking requests; verify PostgreSQL constraints reject overlapping appointments even when inserts bypass the application service; avoid unnecessary complexity and premature optimization.
- **AI output:** `CLAUDE.md` with the five rules and the settled decisions (stack, Option A, intervals, assignment, error model, scope), so every implementing agent loads them. `docs/system-design.md` combining both agents' output under Option A: assumptions, architecture and ER diagrams, booking sequence, options compared, API, tech choices, observability, NFRs, future work, testing strategy, GenAI section.
- **Decision:** Accepted, pending human review of the design doc.
- **Revisions made:** Vehicle double-booking was not in the brief. Added a vehicle exclusion constraint for it, because the dealership lock does not cover the same vehicle booked at two dealerships at once.
- **Verification:** Checked the design doc against the Part 1 checklist. Checked `CLAUDE.md` rules 3 and 4 against the `ConcurrentBookingIT` and `AppointmentConstraintIT` rows of the testing strategy.

### 2026-12-16 — Rule: clear error messages
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "When throw an error, there must throw a clearly message error, for example, error 404, the message should be 'Something does not exist', put this into rules of this project."
- **AI output:** Added rule 6 to `CLAUDE.md`: every `ProblemDetail.detail` names the resource and value, with examples for 400, 404, 409 and 422. A 500 shows only a generic message plus the `traceId`. Tests must assert the message. The error-model section of `docs/system-design.md` was updated to match.
- **Decision:** Accepted.
- **Verification:** Checked that the examples match the error codes in the design doc's error table.

### 2026-12-16 — Rules: Lombok, MapStruct, TDD
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "Also use Lombok and MapStruct for this project, and using TDD for implementation for this project."
- **AI output:**
  - Added Lombok and MapStruct to the stack in `CLAUDE.md`, with usage guidance under rule 2.
  - Added rule 7: TDD (red → green → refactor), with no production code unless a test required it.
  - Updated the tech table and testing strategy in `docs/system-design.md`.
- **Decision:** Revised. This overrides the architect agent's earlier "no Lombok/MapStruct" choice, which was removed from the design doc.
- **Revisions made:** Added two safeguards the prompt did not mention:
  - Never use `@Data`/`@EqualsAndHashCode`/`@ToString` on JPA entities, because they break lazy loading and entity identity.
  - Register the annotation processors in order: `lombok`, then `lombok-mapstruct-binding`, then `mapstruct-processor`, or MapStruct cannot see Lombok-generated accessors.
- **Verification:** Checked `CLAUDE.md` and the design doc for leftover contradictions (the "Deliberately not used" line was removed).

### 2026-12-16 — Phased TDD implementation plan
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "Before starting implementation, give me the plan for each implementation phase."
- **AI output:** `docs/implementation-plan.md` has 8 phases (skeleton → schema/constraints → pure allocator → booking API → concurrency → cancel/availability → observability → packaging/docs). Each phase has red tests, green work and a done-when gate. It also has a requirement → test traceability table.
- **Decision:** Accepted, pending human review.
- **Revisions made:**
  - Split TDD roles: `test-writer` writes the failing tests and `backend-developer` makes them pass without editing them, so the implementer cannot weaken a test.
  - Deliberately left the dealership lock out of Phase 3, so the capacity-2 concurrency test in Phase 4 fails first and justifies the lock (genuine red → green).
- **Verification:** Checked the toolchain. JDK 17.0.12 is installed but not 21; Docker 29.9.3 is running; Maven is not needed because of the wrapper. The JDK gap was raised with the user.

### 2026-12-16 — Java version: 17 instead of 21
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "Why we need JDK 21, not JDK 17?" then "ok go with Java 17".
- **AI output:** Explained that nothing in the design needs Java 21. Virtual threads are unused, because the app is bound by the DB connection pool. Records, text blocks and `instanceof` patterns are all in 17. Spring Boot 4's baseline is 17. Recommended 17: it is already installed and is the lowest requirement for reviewers.
- **Decision:** Revised. This overrides the architect agent's Java 21 choice. The architect picked 21 for being the newer LTS, not for a feature the design uses.
- **Revisions made:** Changed the Java version in `CLAUDE.md`, the system design tech table and the implementation plan, and the Dockerfile base image to `eclipse-temurin:17-jre`.
- **Verification:** Grepped the docs for leftover "Java 21" / "temurin:21" references; none remain.

### 2026-12-16 — Phase 0: project skeleton (TDD)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with the `test-writer` agent for the red step and the `backend-developer` agent for green
- **Prompt:** "Start Phase 0". Claude generated the skeleton from start.spring.io (Boot 4.2.0, the latest GA, so the docs' "4.0.x" was updated; Java 17). Then it briefed `test-writer` to write failing tests and `backend-developer` to make them pass without editing the tests.
- **AI output:**
  - **Red.** `ServiceSchedulerApplicationIT` has 6 tests: health, liveness, readiness, open-in-view off, DB session in UTC, JVM zone in UTC. Three failed for the intended reasons (`expected "UTC" but was "Asia/Saigon"`; open-in-view not set). Two more changes came with it: a shared `postgres:17-alpine` Testcontainer, and Failsafe so `*IT` runs on `verify`.
  - **Green.** Added `application.yml`, MapStruct 1.6.3 with processor order lombok → lombok-mapstruct-binding → mapstruct-processor, and `compose.yaml`. Added an `EnvironmentPostProcessor` that sets the JVM zone to UTC.
- **Decision:** Accepted.
- **Revisions made / issues caught:**
  - The first run of the generated test failed on this machine with `FATAL: invalid value for parameter "TimeZone": "Asia/Saigon"`. pgjdbc sends the Windows JVM zone to PostgreSQL. We turned this into explicit UTC tests rather than patching around it.
  - The orchestrating prompt suggested a static initializer on the application class. `backend-developer` traced the startup and found it was wrong: under `@SpringBootTest` it runs after Hikari has opened its first connection, so the JVM test passed while the DB session stayed in Asia/Saigon. It used an `EnvironmentPostProcessor` instead, which runs before the context in both production and tests. This is a case where the test caught a wrong AI suggestion.
  - A shortcut was rejected: `-Duser.timezone=UTC` in the Failsafe argLine would only have fixed the tests, not production.
  - A local Windows PostgreSQL service already occupies port 5432 on this machine. `compose.yaml` now exposes `POSTGRES_PORT` (default 5432) and the datasource reads `DB_URL`. The README must mention this.
- **Verification:**
  - Claude reran `./mvnw -B verify` independently: 6 tests, 0 failures, BUILD SUCCESS.
  - Reviewed the diff: processor order and the spring.factories key for Boot 4 (`org.springframework.boot.EnvironmentPostProcessor`).
  - `backend-developer` ran the packaged jar against compose Postgres; health, liveness and readiness all returned UP.

### 2026-12-16 — Phase 1: schema, constraints and seed data (TDD + review)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with three agents: `test-writer` (red), `backend-developer` (green), `code-reviewer` (review)
- **Prompt:** "Start Phase 1."
  - `test-writer` was briefed to write `AppointmentConstraintIT` with plain JDBC that bypasses the app (rule 4), and `PersistenceMappingIT` for the entities and seed data.
  - `backend-developer` was briefed to implement the V1 schema, the demo seed and the entities without editing tests.
  - `code-reviewer` was briefed to review against design §4 and the CLAUDE.md rules.
- **AI output:**
  - **Red.** There were 17 constraint cases. All 17 failed with `relation "dealership" does not exist`, which is the intended reason. The mapping test failed to compile because the entities were missing. Each constraint test asserts the SQLSTATE and the constraint name, and only one resource is shared per test, so exactly one guard can fire.
  - **Green.**
    - `V1__init.sql` adds `btree_gist`, three partial exclusion constraints on `tstzrange(start, end, '[)')`, check constraints, composite FKs (technician and bay must belong to the dealership) and indexes.
    - The demo seed sits in a separate Flyway location: London and Berlin, with mixed skills and no appointments.
    - Entities use Lombok `@Getter/@Setter/@NoArgsConstructor` only.
    - 29/29 tests passed on the first green run.
- **Decision:** Revised after review. The review found no blockers. I applied these findings test-first:
  - **Version collision.** The seed was `db/demo/V2__…`, and the next schema migration `V2` would have collided with it (Flyway versions are global across locations). Renamed it to `V1_1__demo_data.sql`.
  - **Unnamed FKs.** The composite FKs had no names, so the tests asserted `null`. Named them and asserted the names; this went red with `appointment_technician_id_dealership_id_fkey`, then green.
  - **Opening hours.** Added `ck_dealership_hours` (`opens_at < closes_at`). The new test went red first.
  - **Speculative indexes (rule 5).** Removed three indexes no query uses yet: the dealership GiST, `customer_id,start_time`, and `vehicle.customer_id`. They will be added in Phase 3 alongside the query that needs them.
  - **Seed ordering.** Added `ORDER BY` to the vehicle seed so ids are deterministic.
  - **Setters.** Put `@Setter(AccessLevel.NONE)` on `id`, `version` and `createdAt`. A stray `setVersion` would silently defeat optimistic locking.
  - **ER diagram.** Added the missing `version` column.
- **Skipped findings:**
  - Adding an inactive technician and a "service not offered" case to the seed. Tests build their own fixtures, so this was left out.
  - Mapping the skills collection on `Technician`. Deferred to Phase 3, where it is first needed.
- **Issue caught during verification:** after the rename, a plain `verify` failed with a duplicate key in `V2__demo_data.sql`. The stale copy in `target/classes` was still on the classpath, because Maven does not delete removed resources. `./mvnw clean verify` fixed it. Lesson: use `clean` after renaming migrations.
- **Verification:**
  - Ran `./mvnw -B clean verify` independently: 31 tests, 0 failures, BUILD SUCCESS.
  - Read the schema and `Appointment` entity by hand.

### 2026-12-16 — Data model review: customer_id on appointment
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "Give me the data model diagram, I need to review again", then "Now we have customer_id in both table vehicle and appointment, and appointment also has vehicle_id. Why?"
- **AI output:**
  - Rendered the ER diagram from the actual `V1__init.sql`, with a table of DB-enforced rules and app-enforced rules.
  - Explained that `appointment.customer_id` is a snapshot of who booked at that time, while `vehicle.customer_id` is the car's current owner. Without the snapshot, selling the car would rewrite service history.
  - Offered three options:
    - A: keep both IDs in the request, with an ownership check returning 422.
    - B: derive the customer from the vehicle owner, but still store it.
    - C: drop the column.
- **Decision:** Accepted A (user: "keep the current design"). With no auth in scope, the ownership check is the only thing stopping a request from booking another customer's vehicle.
- **Verification:** Diagram columns cross-checked against `V1__init.sql` after the Phase 1 review fixes.

### 2026-12-16 — Phase 2: pure allocation core (TDD + review)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red), `backend-developer` (green) and `code-reviewer` agents
- **Prompt:** "Keep the current design, start Phase 2". Claude gave both agents the exact API, so tests and code would match:
  - `Interval`, `OpeningHours`, `BookedSlot`, `Allocation`
  - `ResourceAllocator.allocate` / `freeSlots`
- **AI output:**
  - **Red:** 52 plain-JUnit tests covering:
    - overlap shapes in both directions
    - opening hours, including a DST pair: the same UTC slot is inside hours on 30 Mar and outside on 27 Mar
    - lowest-id selection, with ids passed unsorted
    - unqualified technicians never being chosen
    - free-slot generation
  - **Red evidence:** the build first failed only on the missing types. Then, against throwaway stubs, 37 of 52 tests failed on assertions; the 15 that passed are the negative cases. The agent also deleted the stubs' compiled classes from `target/`, so stale classes could not hide the red.
  - **Green:** pure Java with no Spring/JPA/Lombok. 52/52 tests passed on the first run.
- **Decision:** Revised after review (no blockers).
  - **Infinite loop:** `freeSlots(step <= 0)` never terminated. Claude spotted it while reading the code, and the reviewer independently flagged it too. Fixed the lazy way: the step is fixed at 15 min by the design, so the parameter became a constant `SLOT_STEP`. That removes the whole class of bad input.
  - **Test blind spot:** technician ids (1–3) and bay ids (10+) never collided, so an allocator that matched bookings on *either* id would still pass. In the real DB both start at 1. Added `bookingOfTechnicianDoesNotBlockBayWithTheSameId`.
  - **Weak test:** `returnsSlotsInChronologicalOrder` proved nothing, because the booking had no effect. Replaced it with an exact `containsExactly(08:00, 08:15, … 09:00)`.
  - **DST coverage:** added a `freeSlots` DST test for 29 Mar (first slot 07:00Z) and 25 Oct (08:00Z), which is the case Phase 5 availability will hit.
  - **Formatting:** converted the three test files from 4 spaces to tabs, to match the codebase.
  - **Skipped:** sharing test helpers between test classes (optional; duplication is small).
  - **Noted for Phase 3:** `BookedSlot` has no vehicle. A same-vehicle double booking is caught by the DB constraint, which Phase 3 must test explicitly (409 `VEHICLE_ALREADY_BOOKED`).
- **Verification:**
  - Removing `step` made the tests fail to compile first (red), and the constant made them green.
  - `./mvnw -B clean verify`: 55 unit and 31 integration tests, 0 failures, BUILD SUCCESS.

### 2026-12-16 — Phase 3: booking API (TDD, two review rounds)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red, twice), `backend-developer` (green, twice), `code-reviewer` and `qa-subagent` (in parallel)
- **Prompt:** "Commit and start Phase 3". Before any test was written, Claude fixed the full API contract up front:
  - JSON shapes
  - every error `code` and its exact `detail` text
  - the order in which the checks run

  It also told `test-writer` not to make the API tests `@Transactional`. With open-in-view off, a test transaction would hide lazy-loading bugs.
- **Round 1:**
  - **Red:** `AppointmentApiIT` with 33 runs. All failed with 404 because the endpoint did not exist yet.
  - **Green:**
    - `AppointmentController`, `BookingService` (one `@Transactional book`, response mapped inside the transaction), and a MapStruct `AppointmentMapper`
    - the `ApiException` hierarchy and `ApiExceptionHandler`
    - JPQL queries with a half-open overlap
    - `Technician.skills` mapping
  - Result: 119/119 tests passed.
- **Reviews (both in parallel). One blocker, in error handling: framework errors had no `code` (rule 6). The booking logic itself had no blockers:**
  - `code-reviewer`:
    - **Blocker (B1):** Spring's own errors (type mismatch, unknown route, 405, 415, framework 5xx) returned no `code` and leaked text such as "No static resource …", violating rule 6. Fixed in round 2.
    - The new V2 index led with the wrong column, and no query needed it at this scale.
  - `qa-subagent`: removing any of these query filters left every test green:
    - `active`
    - `status = CONFIRMED`
    - the dealership filter
    - the overlap shapes inside the query filters
- **Round 2 (review-driven):**
  - **Red:** 24 new tests.
    - 12 failed and exposed **two real bugs**:
      - `"dealershipId": 1.9` was truncated to 1 and **created a booking**.
      - `"startTime": 4102470000` was accepted as epoch seconds.
    - Seconds in `startTime` (`09:00:30Z`) were silently booked.
    - Spring's own errors had no `code`.
    - The other 12 passed straight away. They guard filters the code already applied correctly: cancelled rows, inactive technicians and bays, another dealership, partial overlaps, DST span, check precedence.
  - **Green:**
    - `accept-float-as-int: false`.
    - A small `JacksonConfig` that rejects non-string Instants. The agent verified that Jackson 3 has no setting for this before writing code.
    - A `@WholeMinute` constraint.
    - One `handleExceptionInternal` override, so every framework error gets a `code` and every 5xx is generic.
    - Field-named `VALIDATION_FAILED` for bad values.
    - The V2 index removed.
- **Decisions made by Claude, communicated to the user:**
  - Start times must be on a whole minute (added to design §2).
  - Unknown JSON fields are still ignored.
  - "No active bay" returns 409 while "no active qualified technician" returns 422. This is documented in §6.
  - `traceId` is deferred to Phase 6.
  - A booking-horizon rule is left as future work. Until then, an absurd year returns a clean 500.
- **Docs fixed:**
  - The CLAUDE.md rule 6 examples now match the real messages.
  - The test class name in the plan and the design is now `AppointmentApiIT`.
  - Untested handler branches are carried to Phase 4 (500 path) and Phase 5 (query-parameter 400s).
- **Verification:** ran `./mvnw -B clean verify` myself: 55 unit and 88 integration tests, 0 failures. Read `BookingService`, `ApiExceptionHandler` and `JacksonConfig`.
- **Correction (same day):** the first version of this entry said "no blockers in the booking logic". That understated the review, which had one blocker (B1). The user spotted the inconsistency, and the entry was corrected.

### 2026-12-16 — Frontend test harness
- **Phase:** Implementation (between Phases 3 and 4)
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red) and `backend-developer` (green). Claude wrote the page itself.
- **Prompt:** the user asked for a minimal, modern UI for manual testing, because raw API calls give no overview. They asked for a README note that the frontend is a testing and demonstration interface, that the backend is the primary deliverable, and that the client must not be over-engineered or hold business logic.
- **Decisions:**
  - The page is a single static `index.html` served by Spring Boot at `/`: plain HTML, CSS and JS, no framework and no build step.
  - The UI holds no business rules. It sends requests and shows the status, `code` and `detail` exactly as the API returns them. Its only logic is presentation: converting the dealership's local wall time to a UTC instant, and drawing the timeline.
  - The vehicle picker lists every vehicle with its owner, so the "vehicle not owned by customer" 422 can still be tested from the UI.
  - The rule was recorded as CLAUDE.md rule 8, plus a README section and a note in design §6.
- **Backend additions the UI needed, done with TDD:**
  - Read-only endpoints: `GET /dealerships` (with bays, technicians and skills), `/service-types`, `/customers` (with vehicles), and `/appointments?dealershipId=&date=` (all statuses, local day in the dealership's zone).
  - Red: 23 new tests, all failing with 404 or 405.
  - Green: MapStruct mappers per feature, and Spring method validation so that missing query parameters are all reported in one VALIDATION_FAILED. This also covers the query-parameter 400 branches carried over from Phase 3.
- **Verification:**
  - `./mvnw -B clean verify`: 55 unit and 111 integration tests, 0 failures.
  - Ran the app against compose PostgreSQL on port 55432 and drove the page in a browser. Every result matched the API's exact message:
    - booking → 201, shown on the timeline
    - full service for another customer → 409 NO_CAPACITY
    - same vehicle again → 409 VEHICLE_ALREADY_BOOKED
    - 17:45 tyre rotation → 422 OUTSIDE_OPENING_HOURS
    - lookup `abc` → 400 VALIDATION_FAILED

### 2026-12-16 — Business rules written into the README, and a new project rule
- **Phase:** Documentation
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** the user asked whether they could choose the technician and bay, or whether the choice was random. Claude explained that the server assigns them deterministically: the lowest-id free qualified technician and the lowest-id free bay. The user then asked for every piece of business logic to be noted in the README, and for this to become a project rule.
- **Outcome:**
  - The README has a new "Business rules" section: the booking rules in plain language, the order of checks with the status and `code` each one returns, and the rules planned for Phases 4 and 5.
  - New CLAUDE.md rule 9: any change that adds or changes a business rule updates the README in the same change.
  - The phase gate in `docs/implementation-plan.md` now checks this.
- **Verification:** each rule in the README was checked against `BookingService`, `ResourceAllocator` and the design doc §2. Each one is covered by an existing test in `AppointmentApiIT` or `ResourceAllocatorTest`.

### 2026-12-16 — README restructured to the assessment's requirements, and rule 9 widened
- **Phase:** Documentation
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** the user pasted the brief's README requirements: build/run/test instructions, a dedicated AI Collaboration Narrative (strategy, verification, quality), and a test suite for the core business logic. They asked whether business rules belong in the README. Claude advised keeping them, but short and below the required sections. The user then asked for the README to be restructured now, and for the requirements to become a project rule.
- **Outcome:**
  - The README now has these sections, in order: Overview, Build/run/test, Business rules (short), Tests, Frontend test harness, AI Collaboration Narrative (Strategy, Verification, Quality).
  - CLAUDE.md rule 9 now lists the required sections and their order. It says every README command must be run successfully before it is written down, and the narrative must never claim anything the log does not show.
  - The phase gate checks the README against rule 9.
- **Revisions made:** Claude's first draft of the narrative was written in the first person and credited the user with things the AI did: the static-initializer suggestion and the manual browser test. It was reworded to state accurately who did what.
- **Verification:** each command was run before it was kept:
  - `./mvnw test`: 55 tests passed.
  - `./mvnw spring-boot:test-run`: health UP, demo data served. The app process was stopped afterwards.
  - The PowerShell cURL example: 201 on the first call, 409 `VEHICLE_ALREADY_BOOKED` on the second.
  - `./mvnw clean verify` and Compose with `POSTGRES_PORT`/`DB_URL` were verified earlier the same day.

### 2026-12-16 — Phase 4: concurrency hardening (TDD, review-driven second round)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red, three times), `backend-developer` (green), and `code-reviewer` and `qa-subagent` run in parallel
- **Prompt:** "Commit, then Phase 4". Claude committed Phase 3 as `c3ce75c`, then briefed the red step. The brief fixed one contract decision in advance: a database rejection (`23P01`) returns the **same** `code` and `detail` as the pre-check (`NO_CAPACITY` / `VEHICLE_ALREADY_BOOKED`), not the `BOOKING_CONFLICT` code the plan had named. That way clients get one consistent answer.
- **Red:** `ConcurrentBookingIT` sends 20 real HTTP requests, released together by latches, and repeats each scenario 5 times. All 20 race repetitions failed with 500s. `test-writer` read the server log and found that the 500s were **not only unmapped `23P01`s but also `40P01` deadlocks**, because PostgreSQL checks exclusion constraints after inserting the index entry. It also pointed out something the plan had missed: the dealership lock cannot prevent this for the same vehicle booked at two dealerships at once.
- **Decision (Claude):** take a vehicle row lock after the dealership lock. The order is always dealership → vehicle, one of each, so no cycle is possible. Keep the `23P01` mapping as a backstop, still with no retry. The user was told this extends the agreed Option A. It is now recorded in CLAUDE.md and design §5.
- **Green:** `findByIdForUpdate` on the dealership and vehicle repositories, plus the backstop in `BookingService`. `backend-developer` found that Hibernate 7.4 cannot extract the constraint name for `23P01`: its extractor calls `Integer.parseInt` on the SQLSTATE. So the backstop reads the name from `PSQLException`, which required moving the PostgreSQL driver to compile scope. `code-reviewer` confirmed this from the Hibernate bytecode. Result: every race repetition passed on two consecutive clean builds.
- **Reviews:**
  - Both reviewers found no blockers. `code-reviewer` verified the lock SQL (`FOR NO KEY UPDATE`), that there is no stale cached entity, that no lock cycle is possible, the reliance on READ COMMITTED, and that rollback is clean.
  - **Both reviewers independently caught the same flaw in the test strategy:** because the backstop returns the same 409 as the pre-check, the race tests would probably still pass if either lock were removed. The tests did not prove the locks were needed, which breaks rule 7.
  - QA also found stale docs: the sequence diagram showed the wrong lock order and a `BOOKING_CONFLICT` code that does not exist.
- **Round 2:**
  - `ConstraintBackstopApiIT` spies on the repository to skip the pre-checks, so the database rejects the insert itself (vehicle, technician and bay constraints). The tests failed with 500 when the backstop was removed.
  - Two **deterministic lock tests**:
    - Test A: a JDBC transaction holds the dealership lock with an uncommitted booking. The waiting request must get the *second* technician and bay. With the lock removed, it gets 409.
    - Test B: a JDBC transaction holds the vehicle lock. The request must wait on it. With the lock removed, it doesn't wait.
  - Both were proven by mutation runs. `test-writer` caught a subtle point here: the JDBC holder must use `FOR NO KEY UPDATE`, not `FOR UPDATE`. Otherwise the insert's foreign-key check would wait as well, and test B would pass even without the vehicle lock.
  - Two more races: partly overlapping slots at capacity 1, and back-to-back slots, where both bookings must succeed.
- **Docs:**
  - Design §5 rewritten: lock order, why no cycle is possible, READ COMMITTED, and the corrected sequence diagram. `BOOKING_CONFLICT` removed.
  - CLAUDE.md Option A now records the vehicle lock.
  - README: the concurrency rule moved from "planned" to built, and a Concurrency row was added to the tests table.
  - `lock_timeout` and a 503 for lock or pool timeouts added to future work.
- **Verification:** ran `./mvnw -B clean verify` myself twice: 55 unit and 147 integration tests, 0 failures. `test-writer` also ran `ConcurrentBookingIT` alone three times with no flakiness.

### 2026-12-16 — Business clarification: guest online booking (design only)
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** while using the frontend harness, the user noticed that the customer and vehicle dropdowns show every customer and every car. They asked how a *new* customer would book, and said that booking online normally means filling in your own name, phone, email and car. They asked to discuss the business first and not implement anything. They also asked for the Scenario A brief to be saved so they do not have to repeat it each session.
- **AI output and decisions, in order:**
  1. Claude explained that the dropdowns are deliberate: the page is a test harness (rule 8), and listing every vehicle with its owner lets a tester trigger `VEHICLE_NOT_OWNED_BY_CUSTOMER`. It separated two actors, a service advisor (staff) and a customer booking online, and **recommended keeping the MVP on the staff channel**.
  2. The brief was saved verbatim in `CLAUDE.md`, which every session loads.
  3. **The user corrected Claude's reading.** "Replace manual booking systems" means customers can book online without phoning or visiting the dealership. Claude agreed that this is the more natural reading (the "Ownership" domain is the after-sale customer journey) and noted that the brief does not say "online" literally, so it is recorded as an explicit assumption.
  4. The user decided: **guest booking** (contact details, no account), **match a returning customer by phone**, and **reject a plate owned by another customer with 422**, with no ownership transfer (the DMS/CRM owns that).
  5. Claude flagged four gaps these decisions opened, each with a recommendation:
     - A: read literally, the 422 rule would also reject a plate nobody owns, so a first-time customer could never book.
     - B: phone numbers need one format (E.164), and existing records must not be overwritten.
     - C: real email confirmation is out of scope.
     - D: sequential appointment ids would let guests read or cancel strangers' bookings.
  6. The user accepted all four, adding: update the system-boundary text (production integrates with the DMS/CRM, while the MVP may create customers and vehicles), store only a hash of the booking reference, never expose sequential ids publicly, and document rate limiting.
- **Revisions made:** Claude's first recommendation (staff channel only, then "document DMS ownership" with no code) was the narrow reading of the brief. The user's reading was adopted instead.
- **Outcome (docs only; no application code changed):** `docs/system-design.md` updated with a status banner saying guest booking is designed but not built:
  - §1 scope and §2 assumptions: channel, customer identity, vehicle identity, records created during booking, confirmation, booking reference.
  - §3: new system-boundary subsection.
  - §4: ERD and a migration sketch (unique E.164 phone, unique normalised plate, email no longer unique, VIN nullable, reference hash, dealership country for phone parsing).
  - §5: find-or-create with `INSERT … ON CONFLICT DO NOTHING` inside the booking transaction; lock order dealership → customer → vehicle.
  - §6: new endpoints, request and confirmation examples, removed endpoints (`/appointments/{id}`, `/customers`), error messages that avoid leaking the reference or the other owner.
  - §7: libphonenumber.
  - §8: no phones, plates or references in logs.
  - §10 split into 10.1 open risks (unverified phone, plate probing, no rate limiting, unrecoverable reference, reference in URL, public staff endpoints, worldwide plate uniqueness, data retention) and 10.2 future work.
  - §11: planned tests.
- **Verification:** design review only. Each decision in the doc was checked against the user's messages and the three brief requirements. The schema sketch was checked against `V1__init.sql` (for example the default constraint name `customer_email_key`), and the "today" notes against `AppointmentResponse` and `AppointmentController`. Not yet updated: README, `CLAUDE.md` "Decisions already made" (it still says customers are seeded and lists the id-based endpoints) and `docs/implementation-plan.md`; these are listed as open items.
- **Caught in the consistency check:** Claude first labelled the new work "Phase 6", but `docs/implementation-plan.md` already uses Phase 6 for observability. Claude's first status banner also said cancel was built; it is Phase 5 and not built yet. Both were corrected: the work is now labelled "guest booking", and the banner states what exists today.

### 2026-12-16 — Guest booking decisions applied to CLAUDE.md, README and implementation plan (docs only)
- **Phase:** Design / Docs
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** the user confirmed the remaining decisions and asked for `CLAUDE.md`, the README and the implementation plan to match `docs/system-design.md`, the source of truth, before any code is written:
  - guest booking before cancel, with retrieval and cancel by booking reference only and no id-based cancel;
  - libphonenumber with the dealership's country;
  - required fields: name, phone, plate, make, model; optional: email, VIN;
  - plate as the vehicle key, with its limits documented;
  - a lost reference accepted as unrecoverable;
  - demo phones and plates, plus four README test scenarios.
- **Outcome:**
  - `docs/system-design.md`:
    - The status note names Phase 5 (guest booking) and Phase 6 (cancel by reference).
    - New "Required fields" assumption. libphonenumber and the dealership's country are in the identity assumption.
    - The migration sketch is now three files: `V2` adds the columns; the demo file `V2_1` back-fills them; `V2_2` makes them NOT NULL. Applied migrations are never edited.
    - New order of checks: the phone check (400) runs after the dealership lookup, because it needs the dealership's country; START_IN_PAST and OUTSIDE_OPENING_HOURS run before finding or creating the customer.
    - New risk row for personalised plates, plate transfers and plate reuse; SMS/email verification added to future work.
    - Planned test classes named.
  - `CLAUDE.md`:
    - The design doc is declared the source of truth, with a current-state note.
    - Rules 1, 3, 4, 6, 8 and 9 extended for guest booking.
    - "Decisions already made" now records guest booking, the identity rules, the booking reference, migrations, the lock order dealership → customer → vehicle, the target API, data ownership and what is out of scope. The old scope line (id-based endpoints, "reference data is seeded") was removed.
  - `docs/implementation-plan.md`:
    - New Phase 5, guest booking: red tests (including moving the existing tests to the new contract), migrations, libphonenumber, the frontend form, the demo data table and a "done when".
    - Cancel and availability became Phase 6 (by reference); observability Phase 7; packaging Phase 8.
    - Traceability table updated.
  - `README.md`:
    - The overview says the online guest-booking design is approved but not built. The runnable id-based cURL example is kept and labelled as today's contract.
    - New "Planned, not built yet" subsection: the rules, the order of checks, demo phones and plates, and the four scenarios (new customer, returning customer, another customer's plate, invalid phone) with request bodies marked "not run".
    - The planned tests, the frontend change and a narrative bullet about this business clarification were added.
- **Decisions made by Claude, to confirm:**
  - make and model are required in every request, because the client cannot know whether a plate is new;
  - phone and plate validation returns 400 after the dealership's 404, because it needs the dealership's country;
  - rule 9 now lets planned, not-run examples appear only in the README's labelled "planned" part, so the user's request for example bookings does not break the "every command was run" rule.
- **Verification:** grep across `CLAUDE.md`, README, plan and design doc for id-based endpoints, `customerId`, "seeded" customers, old phase numbers and "8 phases". Every remaining hit is either labelled as today's code or as removed in Phase 5. No file under `src/` and no `pom.xml` line was edited in this step. The `src/` and `pom.xml` changes `git status` shows are the uncommitted Phase 4 work, which were already there when the session started.

### 2026-12-16 — Phase 5: guest booking (TDD, review-driven second round)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red, three rounds), `backend-developer` (green, two rounds), and `code-reviewer` and `qa-subagent` run in parallel
- **Prompt:** "do the next phase", after the user confirmed the three open calls: make and model required in every request; the phone check returns 400 after the dealership's 404; README scenarios stay "planned" until run.
- **Baseline:** `./mvnw -B clean verify` on the committed Phase 4 code: 202 tests, 0 failures.
- **Caught before red:** Claude checked the planned demo phone numbers against libphonenumber 9.0.45 itself. The UK "drama" numbers it had put in the docs (`07700 900xxx`) are **invalid** in libphonenumber. They were replaced with numbers from its example ranges (`07400 …`, `0151 23456789`) in every doc before any test used them.
- **Red (round 1):** the existing API, concurrency, backstop and constraint tests moved to the guest-booking request. New tests: `GuestBookingApiIT` (83), `PhoneNumberNormalizerTest`, `RegistrationPlateTest`, `BookingReferenceTest`, two first-time-guest races, and JDBC tests for the new unique and CHECK constraints.
  - Compilation failed only on the three missing pure classes.
  - With throwaway stubs and a probe schema (deleted afterwards), every new test failed on an assertion, not on wiring.
  - `test-writer` found three gaps the contract did not cover, each a 500 today: text longer than the columns, a lower-case VIN, and a new plate with another vehicle's VIN. Claude decided: length limits, VIN in any case stored upper case, and 422 `VIN_ALREADY_REGISTERED`. These were documented first, then tested.
  - It also found that a race on the same new phone at **one** dealership never reaches the unique index, because the dealership lock serialises it. So the first-time races alternate between two dealerships.
- **Green (round 1):**
  - `backend-developer` added migrations V2 / V2_1 (demo) / V2_2, libphonenumber, and the pure normalisers and `BookingReference`.
  - Find-or-create uses native `INSERT … ON CONFLICT DO NOTHING`. The vehicle insert has no conflict target, so a VIN clash is skipped as well.
  - Also: lookup by reference hash, a day view without personal data, and the guest form in the harness. `CustomerController` and `GET /appointments/{id}` were removed.
  - Result: 94 unit and 254 IT green. Claude re-ran the build independently (348 green) and compared file timestamps to show no test changed after green began.
- **Reviews:** neither reviewer found a correctness bug in the booking path. `code-reviewer` traced every wait point and found no deadlock (40P01), no 23505 reaching the client, and no stale first-level cache. Findings:
  - **A valid long German number gave a 500.** Claude confirmed it with libphonenumber: `030 1234567890123` is valid, but its E.164 form is 18 characters, longer than `varchar(16)`.
  - **NUL in a name gave a 500**, and a newline was accepted.
  - **Phone and plate had no size cap**, and both were echoed in full in the 400 (`detail` and `errors`).
  - **A blank email was stored as `''`.**
  - **The phone error named the dealership's country** even for `+49 …` input.
  - **`country_code` had no CHECK.**
  - **Missing tests:** the race cases (same new plate with different phones, same VIN on different plates, one guest with many plates), several order-of-checks pairs, a plate of only separators, and VIN edge cases.
  - Both found that the README and design doc still described the id-based build.
- **Red/green (round 2):**
  - 25 new tests failed for the expected reasons. The rest passed at once and were kept as regression pins: the three races, the order-of-checks pairs, the VIN cases, and the 404 not echoing the reference.
  - Green added the E.164 length check, the country-free message for `+` numbers, `@Size` caps on phone (32) and plate (20), a no-control-characters rule, blank email → NULL, and `ck_dealership_country_code` (added to V2 itself, which was not yet committed). It also fixed two harness nits.
  - Claude fingerprinted every test file (SHA-1) before green and confirmed afterwards that all 20 were byte-identical.
- **Gate (Claude):**
  - `./mvnw -B clean verify` twice: 97 unit and 305 integration tests, 0 failures, both runs.
  - Ran the app with `spring-boot:test-run`, on a throwaway database so the user's Compose data was not migrated.
  - Ran README scenarios a–d with cURL. Each response matched the expected status, `code` and `detail`, and they are now in the README word for word. The PowerShell form `curl.exe … -d "@d.json"` was run as well.
  - Checked by hand: GET by reference returns 200; `/appointments/1` and `/customers` return 404; the day view has no customer or vehicle data.
  - Booked through the harness's guest form in the browser.
- **Docs:**
  - Design doc: §5 rewritten as the single built flow (with the two-stage 400 and the reason the VIN inference holds); §2 and §6 updated with the new rules and messages; §10.1 VIN probing; the "not built" labels removed.
  - README: guest booking moved into Build/run/test (verified cURL and scenarios a–d, demo data, endpoints), Business rules, Tests and Harness, plus two Verification examples.
  - `CLAUDE.md`: the current-state line and decisions updated. Plan: status set to Phases 0–5 built.

### 2026-12-17 — Phase 6: cancel by booking reference, and availability
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red, two rounds), `backend-developer` (green, two rounds), and `code-reviewer` and `qa-subagent` in parallel
- **Prompt:** "Start Phase 6".
- **Contract first (Claude):** the design doc already defined cancel and the availability endpoint. Claude added three decisions it judged the user would not need to weigh in on, and recorded them in §2, §5 and §6 before any test:
  - Cancel locks the appointment row (`PESSIMISTIC_WRITE`) instead of using `@Version`. A second concurrent cancel then waits and gets the normal 409, with no optimistic-lock exception to map, and no migration is needed.
  - An appointment that has already started cannot be cancelled: 422 `APPOINTMENT_ALREADY_STARTED`, so a past record is never rewritten.
  - Availability for a service nobody there can do gives 422 `SERVICE_NOT_OFFERED`, as booking does.
- **Red (round 1):** `CancelAppointmentApiIT`, `AvailabilityApiIT` and two cancel races in `ConcurrentBookingIT`: 58 tests, all failing on the missing endpoints (0 errors). Claude checked the failure reasons in the log and that `src/main` was untouched.
- **Green (round 1):** `BookingService.cancel` and `availability` (reusing the pure `ResourceAllocator.freeSlots`), `AvailabilityController`, and a Cancel button and Free times list in the harness. 97 unit + 363 IT green; Claude's independent build agreed, and SHA-1 fingerprints showed no test file changed.
- **Reviews:** no logic bug in cancel or availability. Findings:
  - **A 500 from extreme dates:** `date=+999999999-12-31` overflows `plusDays`, and `+300000-01-01` is outside PostgreSQL's `timestamptz`. The same happened in the day view and for a booking `startTime`.
  - **The booking reference was repeated** in the 405/404 "method not supported" / "no endpoint" details, e.g. `GET …/{ref}/cancel`.
  - **The lock scope depended on Hibernate:** the cancel's locking query also fetched three associations; only Hibernate's `FOR NO KEY UPDATE OF a1_0` kept the lock on one row.
  - **A wrong sentence in the design doc** said a booking waits for an uncommitted cancel. Under READ COMMITTED the pre-check sees the committed row and answers 409 at once.
  - **Smaller items:** untested contract sentences (empty list for a full day or no active bay, a far-offset zone, a booking from the previous local day, every listed slot being bookable), odd references, a time-of-day flake in one test, a hand-written DTO mapping (rule 2), and harness polish.
- **Decisions (Claude):** dates and start times are limited to years 0001–9999 (400). The first path segment after `/appointments/` is masked as `{reference}` in every such detail; the test-writer updated the one existing pin (`DELETE /appointments/1`). An injectable `Clock` was declined as more machinery than the one flaky test needed; a tolerance fixed that test instead.
- **Red/green (round 2):** 12 new failing runs plus the updated pin. The rest passed straight away and stay as pins, including three deterministic lock tests:
  - a cancel is not blocked by a booking's dealership and vehicle locks;
  - a second cancel waits behind an uncommitted one and gets 409;
  - a booking does not wait on an uncommitted cancel.

  Green added `SupportedYears` (Bean Validation), the masked path, the `dealershipId` path name, a MapStruct `toAvailability`, removed the fetch from the locking query, and fixed the harness. No test changed (fingerprints).
- **Gate (Claude):**
  - `./mvnw -B clean verify` twice: 97 unit + 394 IT, 0 failures, no `40P01`.
  - On a throwaway database: availability (39 slots), booking, cancel (200), cancelling again (409), rebooking the slot (201), the 405 with the masked path, the 400 for a year-300000 date, and a past date (empty list). Availability and cancel were also run from PowerShell.
  - In the browser harness: Free times → pick 10:00 → Book → Cancel showed CANCELLED.
- **Docs:** the design doc is marked Phase 6 built, with the new rules, messages, lock reasoning and test table; README sections for cancel and availability use the examples as run; the `CLAUDE.md` current state and the plan status are updated.

### 2026-12-18 — Phase 7: observability and the API contract
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), with `test-writer` (red, three rounds), `backend-developer` (green, three rounds), and `code-reviewer` and `qa-subagent` in parallel
- **Prompt:** "Start Phase 7".
- **Contract first (Claude):** design §8 already listed the metrics, logging and tracing. Claude pinned what was still open before any test:
  - which response counts as which `outcome` (`confirmed`, `no_capacity`, `conflict`, `rejected`, `error`);
  - that a request failing Bean Validation never reaches the booking timer;
  - the fields of the one INFO line per booking;
  - that `docs/openapi.yaml` is kept equal to the generated document by a test.
- **Red (round 1):** 18 failing tests in `ObservabilityApiIT`, `OpenApiContractIT` and `UnexpectedErrorApiIT`. Before writing them, the test-writer probed Boot 4.2's real ECS output: the level sits under `log.level`, and MDC and key-value pairs are top-level keys. It also found the Boot 4 test annotations (`@AutoConfigureMetrics`).
  - Claude checked the log: one test was an *error*, not a failure, but it was the missing `traceId` (a JSON-path exception), so it failed for the right reason.
- **Green (round 1):**
  - Dependencies: the Prometheus registry; Micrometer Tracing with the OTel bridge, chosen over the OpenTelemetry starter because the starter would bundle an OTLP exporter; springdoc 3.3.0.
  - A booking timer and log line in `BookingService`.
  - `traceId` on every `ProblemDetail`, read from the `Tracer`.
  - The generated `docs/openapi.yaml`.
  - Result: 97 unit + 412 IT green. Claude's own build agreed, and the SHA-1 fingerprints showed no test changed.
- **Reviews:** the booking transaction was unchanged in behaviour: exceptions are rethrown as the same instance, and the 23P01 backstop is labelled correctly. Findings:
  - **The contract file was not a usable contract:** it said 200 instead of 201, `*/*` media types, no error responses, `list_1` operation ids, and a VIN pattern stricter than the server (springdoc drops the case-insensitive flag).
  - **A failure after the insert would be counted `confirmed`:** the metric was recorded before the response was mapped.
  - **PostgreSQL's error detail ("Failing row contains (…, name, phone)") could reach the 500 log.**
  - **No latency histogram**, so the timer could not serve the SLO §8 claims.
  - **The raw booking reference is a span attribute (`http.url`).** That is harmless while nothing is exported, so Claude documented a warning instead of adding code.
  - **Smaller items:** test gaps on refusal-path log privacy, unmatched paths in the scrape, and more framework errors.
- **Mistakes caught in round 2:**
  - Claude expected Hibernate to log an ERROR on a handled constraint conflict and planned to silence it. The test showed it doesn't in Boot 4.2, so no config was added and the doc sentence was corrected.
  - The test-writer's PostgreSQL-detail test put the personal data in the SQL text as literals, so no driver setting could ever make it pass. Claude spotted this before green, and the test was changed to bind parameters, as production uses. It then failed only on PostgreSQL's `Detail`.
- **Red/green (round 2):** 9 failing tests, plus pins for every other finding. Green added:
  - `ApiProblem` (a documentation-only schema), per-operation error responses, 201 with `Location`, JSON media types and stable operation names;
  - recording the outcome after mapping, and `Booking failed` for errors;
  - SLO buckets;
  - `logServerErrorDetail=false`.
  - Result: 97 unit + 431 IT, with no test changed.
- **Gate (Claude):**
  - `./mvnw -B clean verify` twice, both green, no `40P01`, and no "Failing row" anywhere in the logs.
  - Ran the README's regenerate command in PowerShell.
  - On the running app:
    - the 400 carried a `traceId`, and the "Booking refused" JSON log line had the same id;
    - a `traceparent` header's id came back on a 404;
    - the scrape showed the outcome series;
    - Swagger UI redirected to the UI and booked a guest (201).
  - Swagger UI's generated request example was gibberish (built from the validation patterns). Claude added a third small red/green round: a test POSTs the documented example and expects 201, and the example is README scenario a.

### 2026-12-18 — Manual test guide
- **Phase:** Docs
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** the user asked Claude to start the app for manual testing and to explain how to test it, then to save the instructions in a markdown file and link it from the README.
- **AI output:** `docs/manual-testing.md` (steps with exact values and expected results) and a "Test manually" section in the README.
- **Decision:** Accepted the request as given. The guide links to the README's business rules instead of repeating them.
- **Revisions made:** the version given in chat used a date three days ahead and had not been run step by step. For the repository, Claude changed the date to 6 January 2099, so the guide does not expire and does not clash with the README's cURL examples on 5 January.
- **Verification:** Claude sent every booking, availability, lookup and cancel step to a fresh `spring-boot:test-run` app through the API; every status, `code`, technician and bay matched. On the page itself only the Berlin time hint was checked. `ConcurrentBookingIT` was run with the guide's command: 70 tests, 0 failures.

### 2026-12-18 — Missing assumption: dealership data is seeded and read-only
- **Phase:** Docs
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** the user asked whether the API can create a dealership, then whether that assumption is written down, because the brief says to document assumptions in the System Design Document.
- **AI output:** the design doc stated it under scope (§1) and system boundary (§3), but not in the assumptions table (§2), and the README's "Not built" list did not mention it.
- **Decision:** Added to both, and to future work (§10.2), because the README says everything on its "Not built" list is there. No behaviour changed.
- **Verification:** checked against the brief, the controllers (no write endpoint for this data) and both documents.

### 2026-12-18 — Assumptions audit
- **Phase:** Docs
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** the user asked Claude to recheck everything for assumptions that were made but not written down, and to note them.
- **AI output:** Claude compared the brief, the booking code, the schema and the demo data with design doc §2. The behaviour was all deliberate or harmless, but many of the assumptions behind it were not stated.
- **Decision:** Added 12 new rows to §2 (services per appointment, how far ahead, bookings per customer, who can book a vehicle, shared records, service and vehicle match, changing a booking, no free slot, after the booking, later changes to resources, price, volume) and made 8 existing rows explicit (for example, weekends and holidays count as working days, and a booking may start between the suggested 15-minute times). README "Not built" and §10.2 updated to match. No behaviour changed.
- **Found on the way:** design doc §9 claims a partial GiST index on `(dealership_id, tstzrange)` and statement and transaction timeouts. Neither exists in the migrations or the configuration: the index had been removed in the Phase 1 and Phase 3 reviews, but the documents were never updated. Claude asked whether to correct the text or build both; the user chose to correct it. §4, §9, §10.2 and the implementation plan now say what exists.
- **Verification:** each row was checked against the code or the schema. No tests were run, because only documentation changed.

### 2026-12-18 — Phase 8, part 1: Docker packaging
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "start phase 8 with the Docker packaging"
- **AI output:** a two-stage `Dockerfile` (built with the Maven wrapper, run as a non-root user on a Java 17 runtime), a `.dockerignore` that sends only the build inputs, and an `app` service in `compose.yaml` with a health check and an `APP_PORT` variable. The README now has three ways to run the app.
- **Decision:** Kept small on purpose: no layered jar, JVM tuning or registry publishing, because nothing needs them. Tests are not part of the image build, because Testcontainers needs Docker.
- **Found on the way:** `mvnw` was committed without its executable bit, so `./mvnw` failed with "Permission denied" on a fresh Linux clone. Development on Windows had hidden this. Reproduced in a Linux container, fixed in Git, and checked again there.
- **Also changed:** `docker compose up -d` now starts the app too, so the README's database-only command became `docker compose up -d postgres`.
- **Verification:**
  - Every step of `docs/manual-testing.md` was sent to the containerised app through the API, with the expected results. Twenty parallel bookings for one slot gave one 201 and nineteen 409s.
  - Bookings survived `docker compose down` and `up`, and the app shut down cleanly.
  - In a fresh clone, the README's Compose commands worked (with other ports, because 5432 and 8080 were in use) and `clean verify` passed: 97 unit and 432 integration tests.
- **Still to do in Phase 8:** the whole-codebase review, the README example check, and the final clean-clone check after them.

### 2026-12-18 — Phase 8, part 2: final code review (findings, nothing fixed yet)
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5), in the main session. The `code-reviewer` and `qa-subagent` runs the plan names were not used.
- **Prompt:** "Start the review"
- **AI output:** a review of the production code, schema, configuration, test page, README and design doc against the brief and the project rules. The tests were reviewed by name, and only `AppointmentApiErrorsIT` was read in full. Suspicions were tried with 24 odd requests against a throwaway Docker stack.
- **Main finding, reproduced:** `POST /appointments` with `Accept: application/xml` answers 406, but the appointment is saved and counted as confirmed. Cancel has the same fault: it answers 406 and still cancels. The response type is only checked after the transaction has committed. No test covered 406.
- **Smaller findings:**
  - An id too large for a `long` in the body gives "not valid JSON" instead of naming the field.
  - A URL Tomcat rejects itself (for example `%2F` in a reference) gets an HTML page without `code` or `traceId`.
  - Names accept a no-break space alone and Unicode line separators, and an unpaired surrogate is stored as `?`.
  - libphonenumber accepts text around a number and drops an extension, which no assumption mentions.
  - A query string on the booking URL is copied into `Location`.
- **Documentation findings:** a blank line breaks the technology table in design doc §7; §3 says controllers map DTOs, but the service does; the sequence diagram names a `NoCapacityException` that does not exist; the README has no example response for `NO_CAPACITY` or for several other errors, and no cURL command for the four other GET endpoints.
- **Verification:** no overlap, locking or rollback fault was found by reading the code. The test suite was not run again, because no code changed.

### 2026-12-18 — Phase 8, part 3: fixing the review findings
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "Fix all"
- **Red:** 22 tests failed for the expected reason. Eight of them were existing control-character cases whose message changed. Four new cases passed straight away and stay as pins: three for lenient phone parsing, one for a name with accents and an emoji.
- **Green:**
  - The controllers declare `produces = application/json`, so a client that does not accept JSON gets 406 before a booking or cancel runs.
  - An id too large for 64 bits gives `dealershipId is out of range`.
  - Tomcat's own HTML error page is replaced by the normal problem format, without a `traceId` (`TomcatErrorConfig`).
  - Free text also refuses Unicode line breaks and unpaired surrogates, and Unicode spaces alone count as blank.
  - `Location` no longer copies the query string.
- **Decision:** lenient phone parsing (text around the number, extensions) was documented as an assumption and pinned by a test, not made stricter.
- **Documentation:** the README gained cURL commands for the other GET endpoints, a `NO_CAPACITY` scenario and a table of other errors. The design doc's broken table, component roles and sequence diagram were corrected. `docs/openapi.yaml` was regenerated; only the text pattern changed.
- **Verification:** every new README request was sent to a throwaway Docker stack and the answers copied from it. `./mvnw clean verify` passed: 100 unit and 447 integration tests.
- **Still to do in Phase 8:** the final clean-clone check.

### 2026-12-18 — Phase 8, part 4: clean-clone check
- **Phase:** Implementation
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "Run the check"
- **AI output:** a fresh clone of `main` from GitHub (commit `2545852`) in a temporary folder, following only the README. The working copy was not deleted, as the plan had suggested; it was simply not used.
- **Verification:**
  - `./mvnw clean verify` with an empty Maven cache passed: 100 unit and 447 integration tests. The README's other Maven commands passed too, and the regenerated `docs/openapi.yaml` was unchanged.
  - The app started with all three run options, and a script sent the README's documented requests to each. It took the request bodies and expected answers from the README itself, and every answer matched.
  - Steps 1 to 5 of `docs/manual-testing.md` gave the expected results through the API, and one booking was made on the test page. Bookings survived `docker compose down` and `up`.
  - The links between the documents work, and the diagrams render on GitHub.
- **Not checked:** the default ports 8080 and 5432, because both were in use on this PC. The README's port variables were used for Docker, and `SERVER_PORT` for the Maven options.
- **Decision:** no code change was needed. The brief's deliverables are ticked off in `docs/implementation-plan.md`; only the video is left.
