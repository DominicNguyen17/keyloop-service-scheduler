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
