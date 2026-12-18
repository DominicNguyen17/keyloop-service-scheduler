# System Design: Unified Service Scheduler (Keyloop Scenario A)

> **Status, 2026-12-18.** This document is the source of truth for the design. Phases 0–7 of `docs/implementation-plan.md` are built: guest booking (Phase 5), cancel by booking reference and availability (Phase 6), and observability with the API contract (Phase 7). An id-based cancel will never be built. Phase 8 is in progress: the Docker packaging and the final code review are done; the clean-clone check is next.

## 1. Problem and scope

The scheduler replaces manual booking of service appointments at car dealerships. **Customers book online themselves**, so they no longer need to phone the dealership or visit the showroom. A customer asks for a service for their vehicle at a dealership at a chosen time. The system confirms the appointment only if a **service bay** and a **qualified technician** are both free for the **whole service duration**. It then stores an appointment that links the customer, vehicle, technician and bay.

**Layer implemented:** the backend (REST API and PostgreSQL). The client side is stubbed with the OpenAPI spec and Swagger UI, plus cURL examples in the README.

**In scope:**
- book an appointment as a guest: no account, just contact details and the vehicle's registration plate
- find the returning customer by phone number, or create the customer and the vehicle during the booking
- return a booking confirmation with an unguessable booking reference
- get an appointment by its booking reference
- cancel an appointment by its booking reference
- list available start times for a day

**Out of scope (see §10):**
- authentication, customer accounts and staff logins
- verifying that the customer owns the phone number (SMS one-time code)
- create/update/delete endpoints for dealerships, bays, technicians and service types (they are seeded)
- vehicle ownership transfer (the DMS/CRM handles it, see §3)
- technician shifts and holidays
- notifications: no email or SMS confirmation
- rate limiting (see §10.1)
- idempotency keys
- the frontend

## 2. Assumptions

The brief leaves these points open. Each one is the assumption we made.

| Topic | Assumption |
|---|---|
| Qualified technician | The technician works at the requested dealership, is active, and has a skill for the service type (the `technician_skill` table). Certification levels and expiry are not modelled. A technician works at one dealership only. |
| Service bay | Any active bay at the dealership can host any service. Bay types are not modelled. A technician and a bay are the only resources checked: parts, tools and courtesy cars are assumed to be available. |
| Service duration | All dealerships share one catalog of service types. Each type has a fixed duration, the same at every dealership, for every vehicle and for every technician. The server computes `end = start + duration`; the client never sends it. |
| Choosing the technician and bay | The system assigns both automatically, picking the free candidate with the lowest id so the result is deterministic. Clients do not choose. |
| Opening hours | Each dealership has one daily `opens_at`–`closes_at` window and an IANA time zone. An appointment must start and end within that window on the same local day. The window applies every day of the year: weekends and public holidays are not treated differently. |
| Technician availability | Technicians work all of the dealership's opening hours. No rosters, breaks or leave. |
| Time handling | The API takes ISO-8601 timestamps with an offset; a timestamp without an offset is rejected. Start times must be on a whole minute (no seconds), so the stored value always equals the requested one. Dates and start times must fall in the years 0001–9999; anything outside is a 400, because PostgreSQL's `timestamptz` cannot hold every date Java parses. Times are stored as `timestamptz` (UTC). Opening hours are checked in the dealership's zone, so daylight-saving changes are handled. |
| Interval semantics | Intervals are half-open `[start, end)`. An appointment ending at 10:00 does not conflict with one starting at 10:00. No cleaning or handover time is added between jobs: the service duration is assumed to include it. |
| Dealership data | The brief asks to book at a dealership, not to manage dealerships. Dealerships, bays, technicians, skills and service types are therefore assumed to exist already: Flyway seeds them, and the API only reads them. There are no endpoints to create, change or delete them, which would also need staff logins (out of scope, §1). |
| Booking channel | "Replace manual booking systems" means customers book online themselves, as **guests**: they give contact details and no account or login is needed. A customer never sees other customers or their vehicles. |
| Customer identity | The **phone number is the matching key**. It is normalised to E.164 (for example `+447400123456`) before every lookup and before it is stored. Parsing uses Google's libphonenumber: a number without a country code is read in the **dealership's country** (`dealership.country_code`), and a number with one (`+49…`) keeps it. A number that libphonenumber does not accept as valid, or whose E.164 form has more than 15 digits (libphonenumber accepts some longer German numbers), is rejected with 400 `VALIDATION_FAILED`. The message names the dealership's country only when it was used: `'07400 12' is not a valid phone number for GB (the dealership's country)`, but `'+49 123' is not a valid phone number`. If a customer with that phone number exists, that record is reused, and **its stored name and email are never overwritten** by what the booking form says. If not, a new customer is created. libphonenumber is lenient, and this is accepted: text around a number (`call me 07400 123456`) and an extension (`ext 5`) are ignored, so people sharing a number with different extensions count as one customer. The phone number is **not verified** in the MVP (see §10.1). |
| Vehicle identity | A vehicle is identified by its **registration plate**, normalised to upper case without spaces or hyphens (`ab12 cde` → `AB12CDE`). Unknown plate: a new vehicle is created and linked to the matched or new customer. Plate already linked to this customer: that vehicle is used, and its stored make and model are not overwritten. Plate linked to **a different customer**: the booking is rejected with 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`. The scheduler **never transfers ownership**. The normalised plate is the vehicle's unique key in this MVP; the VIN is optional. Plates are not permanent, which has known limits (personalised plates, plate transfers, plate reuse: see §10.1). |
| Required fields | Customer: **name and phone required**, email optional. Vehicle: **plate required**; **make and model required** in every request, because the client cannot know whether the plate is new (they are stored only when it is); VIN optional (17 letters and digits without I, O or Q; accepted in any case, stored upper case). Length limits: name 100, email 254, make 50, model 50, phone 32 and plate 20 characters (the last two cap what an error message can echo). Name, email, make and model must not contain control characters (PostgreSQL rejects a NUL byte), line breaks (including Unicode line and paragraph separators) or invalid Unicode (an unpaired surrogate). Spaces alone, including no-break spaces, count as blank. An empty or blank email counts as no email and is stored as NULL. A missing, too-long or invalid field gives 400 `VALIDATION_FAILED`, one entry per field. A **new** plate submitted with a VIN that already belongs to another vehicle gives 422 `VIN_ALREADY_REGISTERED`. When an existing customer or vehicle is matched, **none of the submitted details overwrite the stored ones**. |
| Records created during booking | The customer, the vehicle and the appointment are written in one transaction. If the booking is rejected (409 or 422), nothing is kept: no customer or vehicle is left behind without an appointment. |
| Booking confirmation | The `201` response is the confirmation: booking reference, dealership, vehicle, service type, start and end time. No email or SMS is sent. The frontend shows it. |
| Booking reference | A cryptographically random token (128 bits from `SecureRandom`, Base64url, 22 characters) is created for each booking and returned **once**, in the `201` response. Only its SHA-256 hash is stored. Customers view and cancel their booking with it; sequential appointment ids are never a public identifier. A lost reference cannot be recovered by the system (see §10.1). |
| Vehicle double-booking | A vehicle cannot be in two confirmed appointments that overlap, at any dealership. |
| "Real-time" | Availability is checked synchronously inside the booking transaction. Nothing is held or reserved before confirmation. When several customers want the last slot, the first request to get the dealership lock wins; no customer has priority. |
| Cancellation | The customer cancels with the booking reference; there is no cancel by id. Cancelling sets `status = CANCELLED`, which frees the technician and bay straight away, and the row is kept as a record. Only a `CONFIRMED` appointment that has **not started yet** can be cancelled: a cancelled one gives 409 `INVALID_STATE`, and one whose start time has passed gives 422 `APPOINTMENT_ALREADY_STARTED`, so a past appointment's record is never rewritten. Until then, cancelling needs no notice, has no fee and asks for no reason. |
| Availability | Free start times are offered every 15 minutes from opening time, for one service type on one local date. A start time is listed when the whole service fits inside opening hours, it is not in the past, and a qualified technician and a bay are both free for the whole duration: the same rules as booking, minus the vehicle (which the query does not know). The list is advisory and reserves nothing. The 15-minute step only limits what is suggested: a booking may start on any whole minute, for example 09:07. |
| Services per appointment | One appointment is for one service type, done by one technician in one bay from start to finish. Two services need two appointments, which cannot overlap because it is the same vehicle. |
| How far ahead | A start time only has to be in the future. There is no minimum notice and no business limit on how late the date may be (only the technical limit, the year 9999), so a booking one minute from now, or decades ahead, is accepted. |
| Bookings per customer | No limit. A customer may have several upcoming appointments, also at the same time if they are for different vehicles. |
| Who can book a vehicle | A vehicle belongs to exactly one customer, and only that customer's phone number can book it. A family member or colleague who uses another number gets 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`. |
| Shared customer records | All dealerships in the system belong to one group and share customer and vehicle records: a customer who booked in London is recognised in Berlin. |
| Service and vehicle match | Any service can be booked for any vehicle. The system does not check that the service suits the car (for example, an oil change for an electric car), or that the make and model are real. |
| Changing a booking | An appointment cannot be edited. To change the time, service or vehicle, the customer cancels and books again, so the old slot can be lost in between. |
| When no slot is free | The 409 states the reason but suggests no other time; the client asks the availability endpoint. There is no waiting list. |
| After the booking | The only statuses are `CONFIRMED` and `CANCELLED`. Arrival, completion, no-shows, early finishes and overruns are not recorded, so a job is assumed to take exactly its planned time. |
| Later changes to resources | The technician and bay are fixed when the booking is confirmed. If one becomes inactive, or the opening hours change, existing appointments are not moved, cancelled or flagged; only new bookings follow the new data. |
| Price and payment | Not part of the booking. No price is shown or stored, and no deposit is taken. |
| Expected volume | A few dozen bookings per dealership per day. This is why bookings at one dealership may run one at a time (§5). |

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
| `AppointmentController`, `AvailabilityController` | Handle HTTP and apply Bean Validation. They accept and return DTOs only, and contain no business logic. |
| `ApiExceptionHandler` | Turns exceptions into RFC 9457 `ProblemDetail` responses that carry a stable `code` and the `traceId`. |
| `BookingService` | Owns the transaction. It locks the dealership, finds or creates the customer and the vehicle, applies the business rules, asks the allocator for a technician and bay, and saves the result. It also handles cancel, lookup by reference, availability and the day view. It maps entities to DTOs with MapStruct inside the transaction, because the associations are lazy. |
| `ResourceAllocator` | Pure function with no Spring or database dependencies. It detects overlaps and picks a free qualified technician and a free bay. Booking and the availability endpoint both use it. Its unit tests run in milliseconds. |
| Repositories | Spring Data JPA, plus a query that loads a dealership's confirmed appointments overlapping an interval. |
| PostgreSQL | Stores the data and is the final guard: exclusion constraints make overlapping appointments impossible. |
| Flyway | Versioned SQL migrations for the schema, the constraints and the demo seed data. |
| Actuator / Micrometer | Health probes, Prometheus metrics, and the trace ids written into the logs. |

### System boundary: who owns customer and vehicle data

- **In production**, customer and vehicle master data belongs to the dealer's DMS/CRM. The scheduler would look customers and vehicles up there (or keep a synchronised copy) and would not be the system of record. Ownership transfer, for example when a car is sold, is done and verified in the DMS/CRM.
- **In this standalone MVP** there is no DMS to integrate with. The scheduler therefore stores customers and vehicles itself, and **guest booking creates them**. They are no longer read-only seeded data. Dealerships, bays, technicians, skills and service types remain seeded and read-only.
- **The scheduler never changes who owns a vehicle.** A plate that belongs to another customer is rejected, never moved.
- Replacing the local tables with a DMS/CRM integration is future work (§10.2). The booking rules above do not change when that happens; only where the customer and vehicle come from does.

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
    char country_code "ISO 3166, CHECK ^[A-Z]{2}$"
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
    varchar phone UK "E.164"
    varchar email "no longer unique" }
  VEHICLE { bigint id PK
    bigint customer_id FK
    varchar registration UK "normalised plate"
    varchar vin UK "nullable"
    varchar make
    varchar model }
  APPOINTMENT { bigint id PK
    bigint dealership_id FK
    bigint customer_id FK
    bigint vehicle_id FK
    bigint service_type_id FK
    bigint technician_id FK
    bigint service_bay_id FK
    bytea booking_reference_hash UK "SHA-256"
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
- **`dealership_id` on the appointment** is deliberate denormalisation. It lets the composite foreign keys check that the technician and bay belong to the dealership, and it lets the per-dealership queries filter without a join.
- **Checked in the application, not by database constraints:**
  - The technician is qualified for the service. A foreign key here would block revoking a skill from a technician who has past appointments.
  - The vehicle belongs to the customer. Ownership changes would break historical rows.

### Guest booking schema changes (Phase 5)

Applied migrations are never edited. Phase 5 added three Flyway files:

`db/migration/V2__guest_booking.sql`: new columns and constraints, nullable for now.

```sql
ALTER TABLE dealership  ADD COLUMN country_code char(2);       -- ISO 3166-1 alpha-2, for national phone numbers
ALTER TABLE dealership  ADD CONSTRAINT ck_dealership_country_code CHECK (country_code ~ '^[A-Z]{2}$');
ALTER TABLE customer    ADD COLUMN phone varchar(16);          -- E.164: '+' then at most 15 digits
ALTER TABLE customer    ADD CONSTRAINT ck_customer_phone_e164 CHECK (phone ~ '^\+[1-9][0-9]{1,14}$');
ALTER TABLE customer    ADD CONSTRAINT uq_customer_phone UNIQUE (phone);
ALTER TABLE customer    DROP CONSTRAINT customer_email_key;    -- email is contact data, not identity
ALTER TABLE customer    ALTER COLUMN email DROP NOT NULL;      -- email is optional
ALTER TABLE vehicle     ADD COLUMN registration varchar(15);
ALTER TABLE vehicle     ADD CONSTRAINT ck_vehicle_registration CHECK (registration ~ '^[A-Z0-9]{1,15}$');
ALTER TABLE vehicle     ADD CONSTRAINT uq_vehicle_registration UNIQUE (registration);
ALTER TABLE vehicle     ALTER COLUMN vin DROP NOT NULL;        -- optional; still unique when present
ALTER TABLE appointment ADD COLUMN booking_reference_hash bytea;
ALTER TABLE appointment ADD CONSTRAINT uq_appointment_booking_reference UNIQUE (booking_reference_hash);
UPDATE appointment SET booking_reference_hash = sha256(convert_to(gen_random_uuid()::text, 'UTF8'));
```

`db/demo/V2_1__demo_guest_data.sql`: back-fills the demo rows: `GB` for Keyloop London, `DE` for Keyloop Berlin, and a phone number and plate for each seeded customer and vehicle (values in `docs/implementation-plan.md`, Phase 5).

`db/migration/V2_2__guest_booking_not_null.sql`: `country_code`, `phone`, `registration` and `booking_reference_hash` become `NOT NULL`. It runs after the demo back-fill when demo data is loaded, and on empty tables when it is not.

- **Unique phone and unique registration** are the database's guarantee that matching cannot create duplicates, including when two first-time bookings race (§5).
- **Email loses its unique constraint.** Phone is the identity now. If email stayed unique, a new customer whose email is already on another record would fail with a database error.
- **The CHECK constraints** stop a value that skipped normalisation from being stored, on every write path.
- **`booking_reference_hash`** stores SHA-256 of the token, never the token. A fast hash is enough because the token is 128 random bits: it cannot be guessed, so there is nothing to brute-force offline. Seeded appointments get the hash of a random value nobody knows.

## 5. Booking and concurrency

### Overlap rule

`[s1, e1)` and `[s2, e2)` overlap when `s1 < e2 && s2 < e1`. The allocator and PostgreSQL's `&&` on `'[)'` ranges use the same rule, so the application and the database cannot disagree.

### Strategy: lock the dealership and the vehicle, with exclusion constraints as backstop (Option A)

Each booking runs in **one transaction**, under PostgreSQL's default READ COMMITTED isolation. The request carries contact details and a registration plate, never a customer id or vehicle id. The checks run in this order, and the first failure is returned:

1. **Well-formed request** (Bean Validation in the controller): required fields present, length limits, no control characters or line breaks, email well-formed when given, VIN format, start time with an offset. Otherwise 400 `VALIDATION_FAILED`, one entry per invalid field.
2. **Lock the dealership row** (`@Lock(PESSIMISTIC_WRITE)`, which Hibernate renders as `FOR NO KEY UPDATE` on PostgreSQL). This serialises bookings within that dealership. An unknown dealership is a 404 before any lock is taken. Then load the service type (404 if unknown).
3. **Normalise the phone number** with libphonenumber, reading national numbers in the dealership's country, and **normalise the plate**. An invalid phone number or plate gives 400 `VALIDATION_FAILED`, with both entries when both are invalid. This step needs the dealership's country, so it runs after step 2. The 400 is therefore **two-stage**: a request with a Bean Validation error and an invalid phone number first gets only the Bean Validation entry, and the phone entry once that is fixed.
4. **Rules that do not depend on the customer:** start in the future (422 `START_IN_PAST`), inside opening hours (422 `OUTSIDE_OPENING_HOURS`).
5. **Customer:** `INSERT … ON CONFLICT (phone) DO NOTHING`, then read the row by phone. An existing customer is used as stored; nothing is updated.
6. **Vehicle:** `INSERT … ON CONFLICT DO NOTHING` for this customer, with **no conflict target**, so a clash on the plate *or* on the VIN is skipped. Then read the row by plate **with the vehicle lock** (`FOR NO KEY UPDATE`). No row with this plate means the insert was skipped because the VIN belongs to another vehicle: 422 `VIN_ALREADY_REGISTERED`. A row of a different customer: 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`. An existing vehicle of this customer is used as stored; nothing is updated, and a submitted VIN is ignored. The vehicle lock also covers the one case the dealership lock cannot: the same vehicle booked at two dealerships at once. Without it, those two inserts could deadlock on the vehicle exclusion constraint (`40P01`), as the Phase 4 red run showed.
7. **Service offered** (422 `SERVICE_NOT_OFFERED`), then **vehicle overlap** (409 `VEHICLE_ALREADY_BOOKED`). Then load the qualified active technicians, the active bays and the confirmed appointments that overlap the requested interval. Because of READ COMMITTED, a request that waited on a lock sees the winner's committed rows here.
8. `ResourceAllocator.allocate(...)` picks the lowest-id free technician and the lowest-id free bay. If there is no pair, the response is 409 `NO_CAPACITY`.
9. Generate the booking reference, insert the `CONFIRMED` appointment with the reference's hash, commit (which releases the locks), and return the reference in the response.

**No lock cycle:** the order is always dealership → customer → vehicle, at most one of each. A booking only ever waits on a row of the step it is in, held by a booking that is already past that step, so no cycle is possible. Technicians and bays belong to one dealership through composite foreign keys, so the dealership lock covers them. Nothing else takes row locks. Cancel (Phase 6) must keep this order, or take no locks.

**Why find-or-create is safe under concurrency:**
- **Two first-time bookings with the same new phone or plate** (a double click, or two dealerships at once): the unique constraints let only one insert win. Under READ COMMITTED the other `INSERT … ON CONFLICT` waits for the winner, then does nothing, and the following `SELECT` sees the winner's row. If the winner rolls back instead, PostgreSQL lets the waiting insert go ahead. No duplicate customer or vehicle is possible, and no unique-violation error reaches the client.
- **"No row with this plate after the insert" can only mean a committed VIN clash**, because vehicle rows are never updated or deleted. If a later phase ever deletes vehicles or changes plates, this inference must be revisited.
- **A rejected booking rolls back everything**, including a customer or vehicle it just created.

Bookings for other dealerships still run in parallel. If the exclusion constraints ever reject an insert (SQLSTATE `23P01`), which is only possible on a code path that skips the locks, the error is mapped to the **same** 409 the pre-check gives. The vehicle constraint gives `VEHICLE_ALREADY_BOOKED`; the technician or bay constraint gives `NO_CAPACITY`. The constraint name comes from the PostgreSQL driver (`PSQLException`), because Hibernate 7 does not extract it for SQLSTATE `23P01`. That is why the driver is on the compile classpath.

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
  C->>C: Bean Validation (400)
  C->>S: book(request)
  Note over S,DB: one @Transactional boundary
  S->>DB: lock dealership row, load service type (404 if missing)
  S->>S: normalise phone (dealership's country) and plate (400)
  S->>S: rules: future start, opening hours (422)
  S->>DB: INSERT customer ON CONFLICT (phone) DO NOTHING, read by phone
  S->>DB: INSERT vehicle ON CONFLICT DO NOTHING, read by plate FOR NO KEY UPDATE
  S->>S: VIN of another vehicle / plate of another customer (422)
  S->>S: service offered (422)
  S->>DB: vehicle overlap? (409 VEHICLE_ALREADY_BOOKED)
  S->>DB: qualified techs, active bays, overlapping CONFIRMED appointments
  S->>A: allocate(interval, techs, bays, bookings)
  alt no free tech + bay pair
    A-->>S: empty
    S-->>C: ConflictException (NO_CAPACITY)
    C-->>Client: 409 NO_CAPACITY
  else pair found
    A-->>S: technicianId, bayId
    S->>DB: INSERT appointment (exclusion constraints check)
    alt 23P01 (backstop)
      DB-->>S: violation, rollback
      C-->>Client: 409 (same code as the pre-check: VEHICLE_ALREADY_BOOKED / NO_CAPACITY)
    else commit
      DB-->>S: committed, lock released
      C-->>Client: 201 Created + Location /appointments/{reference}
    end
  end
```

### Cancel flow

`POST /appointments/{reference}/cancel` runs in one `@Transactional` method:

1. Hash the reference and load the appointment with a row lock (`PESSIMISTIC_WRITE`). No row gives 404, without echoing the reference.
2. Not `CONFIRMED` gives 409 `INVALID_STATE`. A start time that is not in the future gives 422 `APPOINTMENT_ALREADY_STARTED`.
3. Set `status = CANCELLED` and return the confirmation with the new status.

Cancel locks only the appointment row, and waits for no other lock while holding it, so it cannot form a cycle with a booking. The locking query fetches nothing else, so the lock cannot spread to the dealership or vehicle rows whatever SQL Hibernate writes. A booking does not wait on an uncommitted cancel: under READ COMMITTED its pre-check still sees the committed `CONFIRMED` row and answers 409 `NO_CAPACITY`, and a retry after the cancel commits succeeds. Two concurrent cancels of the same booking are serialised by the row lock: the second sees `CANCELLED` and gets the normal 409. The `version` column is not used for this.

### Availability query

`GET /dealerships/{id}/availability?serviceTypeId=&date=` is read-only and takes no locks. It loads the dealership, the service type, the active qualified technicians, the active bays and the day's confirmed appointments once, then calls the pure `ResourceAllocator.freeSlots`. That function generates candidate start times every 15 minutes from opening time and keeps those that fit in opening hours, are not in the past, and where `allocate` finds a pair.

The result is advisory and reserves nothing; `POST /appointments` remains the authority. Errors follow booking: unknown dealership or service type gives 404, and no active qualified technician gives 422 `SERVICE_NOT_OFFERED`. A past date, or a day with nothing free, gives 200 with an empty list.

## 6. REST API

Base path `/api/v1`. Bodies are JSON and times are ISO-8601 with an offset. The full contract is in `docs/openapi.yaml`, generated by springdoc, and Swagger UI is served at `/swagger-ui.html`.

### Endpoints

| Method | Path | Purpose | Success |
|---|---|---|---|
| POST | `/appointments` | Guest booking: find or create the customer and vehicle, check availability, assign a technician and bay | 201 + `Location: /api/v1/appointments/{reference}` |
| GET | `/appointments/{reference}` | The booking confirmation, looked up by booking reference | 200 |
| POST | `/appointments/{reference}/cancel` | Cancel by booking reference; frees the technician and bay | 200 |
| GET | `/dealerships/{id}/availability?serviceTypeId=&date=` | Free start times on a local date | 200 |
| GET | `/appointments?dealershipId=&date=` | Dealership day view for the harness: times, service, technician, bay and status. **No customer data, no vehicle data, no ids that act as booking identifiers, no booking references.** | 200 |
| GET | `/dealerships`, `/service-types` | Read-only seeded reference data (unchanged) | 200 |

**Removed in Phase 5:**
- `GET /appointments/{id}`. Cancel will be built by reference only (Phase 6), never by id. Sequential ids are guessable, so anyone could read or cancel other people's bookings.
- `GET /customers`. It lists every customer's personal data and vehicles to anyone.

The day view and reference-data endpoints exist for the frontend test harness (`src/main/resources/static/index.html`, served at `/`). It is a testing and demonstration interface, not a production frontend. It contains no business rules: it sends requests and shows the API's answers, errors included, unchanged. The harness books with a guest form (contact details, plate, make, model, optional VIN), shows the confirmation with its booking reference, and has a "manage booking" box that looks a booking up by reference.

**Request**:

```json
{
  "dealershipId": 1,
  "serviceTypeId": 3,
  "startTime": "2026-12-21T09:00:00+00:00",
  "customer": { "name": "Ana Silva", "phone": "07400 111222", "email": "ana@example.com" },
  "vehicle":  { "registration": "ab12 cde", "make": "Tesla", "model": "Model 3", "vin": null }
}
```

- Required: `customer.name`, `customer.phone`, `vehicle.registration`, `vehicle.make`, `vehicle.model`. Optional: `customer.email`, `vehicle.vin`.
- `customer.phone` is normalised to E.164 with libphonenumber, using the dealership's country for national numbers: `07400 111222` at Keyloop London (`GB`) becomes `+447400111222`; `0151 23456789` at Keyloop Berlin (`DE`) becomes `+4915123456789`.
- `vehicle.registration` is normalised: `ab12 cde` becomes `AB12CDE`.
- For a returning customer or a known vehicle, the submitted name, email, make and model are **not** used to update the stored record.
- The client never sends a customer id, a vehicle id, a technician, a bay or an end time.

**Response (201), the booking confirmation:**

```json
{
  "bookingReference": "q8Zt3VbN1xKc7LmP2rYw4A",
  "status": "CONFIRMED",
  "dealership":  { "id": 1, "name": "Keyloop London", "timeZone": "Europe/London" },
  "vehicle":     { "registration": "AB12CDE", "make": "Tesla", "model": "Model 3" },
  "serviceType": { "id": 3, "code": "FULL_SERVICE", "name": "Full service", "durationMinutes": 120 },
  "startTime": "2026-12-21T09:00:00Z",
  "endTime":   "2026-12-21T11:00:00Z"
}
```

- The `bookingReference` is shown **only in this response**. The server keeps only its hash.
- `GET /appointments/{reference}` returns the same shape. `POST /appointments/{reference}/cancel` returns it too, with `status` `CANCELLED`.
- The assigned technician and bay are recorded on the appointment (requirement 3) and shown in the staff day view. The customer's confirmation leaves them out because they are internal.
- No internal appointment, customer or vehicle id is returned.

**Availability response** (`GET /dealerships/1/availability?serviceTypeId=1&date=2099-01-05`), with times in UTC:

```json
{
  "dealershipId": 1,
  "serviceTypeId": 1,
  "date": "2099-01-05",
  "timeZone": "Europe/London",
  "durationMinutes": 30,
  "slots": [
    { "startTime": "2099-01-05T08:00:00Z", "endTime": "2099-01-05T08:30:00Z" },
    { "startTime": "2099-01-05T08:15:00Z", "endTime": "2099-01-05T08:45:00Z" }
  ]
}
```

It contains no customer or vehicle data.

**Error model:** `ProblemDetail` with `code` and `traceId`. Every `detail` is a clear, human-readable message that names the resource and the value involved, for example `Dealership with id 7 does not exist`. Responses never include stack traces or SQL. Two deliberate privacy exceptions: the response to an unknown booking reference never contains the reference anywhere in its body (in a "no endpoint" or "method not supported" detail, the path segment after `/appointments/` is shown as `{reference}`), and a 422 for a vehicle owned by someone else does not name the other customer. A 400 may echo the client's own phone or plate, which is why both have a length limit.

A malformed URL or header that Tomcat refuses before Spring runs (for example an encoded slash, `%2F`, in a reference) gets the same format with `MALFORMED_REQUEST` and `The server cannot process this request's URL or headers`, but no `traceId`, because tracing has not started.

| Status | `code` | When |
|---|---|---|
| 400 | `MALFORMED_REQUEST` / `VALIDATION_FAILED` | The JSON cannot be parsed, or a field is missing or invalid. Guest booking adds, for example: `customer.name must not be blank`, `customer.name must be at most 100 characters`, `customer.name must not contain control characters, line breaks or invalid Unicode`, `dealershipId is out of range` (more than a 64-bit number), `customer.phone must be at most 32 characters`, `customer.phone '+49 123' is not a valid phone number`, `customer.phone must not be blank`, `customer.phone '12345' is not a valid phone number for GB (the dealership's country)`, `vehicle.registration must not be blank`, `vehicle.registration 'AB-12-CDÉ' must contain only letters, digits, spaces and hyphens`, `vehicle.make must not be blank`, `customer.email must be a well-formed email address`, `vehicle.vin must be 17 letters and digits (no I, O or Q)`. Query and path parameters, one entry each: `serviceTypeId is required`, `date is required`, `date must be a date in ISO format, e.g. 2099-01-05`, `serviceTypeId must be a whole number`, `dealershipId must be a whole number`, `date must be between 0001-01-01 and 9999-12-31`; in the body, `startTime must be between 0001-01-01T00:00:00Z and 9999-12-31T23:59:59Z`. |
| 404 | `NOT_FOUND` | Unknown dealership or service type (`Dealership with id 7 does not exist`), or no appointment for a booking reference (`No appointment matches this booking reference`; any value, including a numeric id). |
| 406 | `NOT_ACCEPTABLE` | The client's `Accept` header does not allow JSON. Refused before the booking or cancel runs, so nothing is written. |
| 409 | `NO_CAPACITY` | No free qualified technician and bay together for the whole duration (also when the dealership has no active bay). If no *active* technician holds the skill at all, the answer is 422 `SERVICE_NOT_OFFERED` instead. |
| 409 | `VEHICLE_ALREADY_BOOKED` | The vehicle already has an overlapping confirmed appointment: `Vehicle LD19KXP already has a confirmed appointment overlapping the requested time` |
| 409 | `INVALID_STATE` | Cancelling an appointment that is not confirmed: `This appointment is already CANCELLED` |
| 422 | `START_IN_PAST`, `OUTSIDE_OPENING_HOURS`, `SERVICE_NOT_OFFERED` | Business-rule failures. `SERVICE_NOT_OFFERED` is also the answer to an availability query for a service no active technician there can do. |
| 422 | `APPOINTMENT_ALREADY_STARTED` | Cancelling an appointment whose start time has passed: `This appointment started at 09:00 (Europe/London) on 2026-12-14 and can no longer be cancelled` |
| 422 | `VIN_ALREADY_REGISTERED` | A new plate was submitted with a VIN that belongs to another vehicle. Detail: `VIN WVWZZZ1KZ8W123456 is already registered to another vehicle`. |
| 422 | `VEHICLE_NOT_OWNED_BY_CUSTOMER` | The plate is registered to a different customer. Detail: `Vehicle AB12CDE is registered to another customer. Ownership changes are made by the dealership, not through online booking.` |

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
| Docker Compose, Maven Wrapper | One command runs PostgreSQL and the app. The app image is built in two stages with the Maven wrapper, so only Docker is needed, and it contains just a Java 17 runtime and the jar, run as a non-root user. Tests are not part of the image build, because Testcontainers needs Docker; they run with `./mvnw verify`. |
| Google libphonenumber | Parses national and international phone numbers into E.164 for each country. Phone formats differ too much between countries (the UK and Germany are already seeded) for a hand-written regex to be correct. |

**Deliberately not used:** Redis, Kafka, Spring Retry. No requirement needs them.

## 8. Observability

**Logging**
- Spring Boot structured logging writes JSON to stdout.
- Every line carries `traceId`/`spanId` from Micrometer Tracing. An incoming W3C `traceparent` header is honoured.
- The trace id is returned in every `ProblemDetail` the application produces as `traceId` (32 lowercase hex characters), including framework errors such as 404 "no endpoint" and 405, so a support ticket links straight to the logs. With an incoming `traceparent`, it is that trace's id.
- One INFO line per booking that reaches the service, with `outcome`, `dealershipId`, `serviceTypeId` and `durationMs`; a confirmed booking adds `appointmentId`, `technicianId` and `bayId`, and a refused one adds the error `code`. These are structured key-value fields, not text in the message. A request that fails Bean Validation never reaches the service and is counted only by `http.server.requests`.
- No personal data in logs: ids only, never names, emails, phone numbers, plates or VINs. The PostgreSQL driver is told not to put the server's error detail (which can quote a whole row) in exception messages (`logServerErrorDetail=false`). An unexpected failure is still logged with its stack trace by the error handler; a handled constraint conflict (the 409 backstop) logs no ERROR line.
- The booking metric and log line are written after the confirmation is mapped, inside the transaction. A failure at commit itself (rare) would still count as confirmed.
- Never log a booking reference. Paths that contain one are logged only in templated form (`/appointments/{reference}`), which is what Micrometer's `uri` tag already does.

**Metrics** at `/actuator/prometheus`:

| Metric | Type | Use |
|---|---|---|
| `scheduler.booking` | timer, tag `outcome`: `confirmed` (201), `no_capacity` (409 `NO_CAPACITY`), `conflict` (409 `VEHICLE_ALREADY_BOOKED`), `rejected` (a 404, a 400 raised by the service such as an invalid phone, or any 422), `error` (an unexpected failure) | Booking latency SLO (histogram buckets at 100 ms, 250 ms, 500 ms, 1 s and 2 s) and outcome rates. Every outcome series exists at 0 from startup. A rising `no_capacity` share is the business signal that a dealership needs more capacity. |
| `scheduler.appointments.cancelled` | counter, one per successful cancel | Cancellation churn |
| `http.server.requests`, `hikaricp.connections.*`, `jvm.*` | auto | Golden signals and connection-pool saturation |

**Tracing**
- Micrometer Tracing with the OpenTelemetry bridge.
- The sampling rate is configurable (`management.tracing.sampling.probability`, 1.0). Spans can be exported over OTLP to any collector when one exists; export is off by default and nothing is bundled.
- **Before adding an exporter**, mask the `http.url` span attribute: it holds the raw request URI, which for a lookup or cancel contains the booking reference.

**API contract**
- springdoc generates the OpenAPI document at `/v3/api-docs` and serves Swagger UI at `/swagger-ui.html`, which is the client stub.
- The document shows the real status codes (201 with `Location` for a booking), JSON media types, and for each operation its error statuses as `application/problem+json` with `code`, `traceId` and `errors`.
- `docs/openapi.yaml` is the committed copy. A test compares it with what the running code generates (ignoring `servers`), so the file cannot drift from the API.

**Health**
- `/actuator/health` checks the database.
- Liveness and readiness probes are enabled for container orchestrators.
- In Docker Compose the app waits for a healthy database, and its own health check calls `/actuator/health`.

## 9. Non-functional considerations

- **Scalability.** The app is stateless and the database guarantees correctness, so instances scale horizontally. The known ceiling is that bookings for one dealership are serialised. The upgrade path, in order:
  1. Constraint plus bounded retry, without the lock.
  2. A read replica for availability queries.
  3. Partitioning by `dealership_id`, which is the natural shard key.
- **Performance.** A booking is a small, fixed number of statements. Lookups by id, phone, plate and booking reference use primary-key or unique indexes. The queries that read a dealership's appointments (the booking check, availability and the day view) have **no index of their own**: they filter the `appointment` table by dealership and time. That is fast at the expected volume (§2), but slows down as the table grows, because past appointments are kept. The index, and database timeouts, are deliberately left for later (§10.2).
- **Reliability.**
  - The schema is versioned by Flyway and validated at startup.
  - Constraints guard against bugs and manual SQL.
  - Cancel locks the appointment row, so concurrent cancels cannot lose an update.
  - Shutdown is graceful.
- **Maintainability.**
  - Feature packages (`booking`, `dealership`, `customer`, `common`).
  - The allocation core is pure Java.
  - One exception handler, and no interfaces with only one implementation.

## 10. Open risks and future work

### 10.1 Open risks and security considerations (accepted for the MVP)

These come with guest booking. Each one is accepted on purpose and has a planned fix in §10.2.

| Risk | Impact | Why accepted for the MVP | Mitigation later |
|---|---|---|---|
| **Phone ownership is not verified** | Anyone who knows a customer's phone number can book under that customer's record. A shared family phone joins two people into one customer. | No SMS provider in scope; notifications are out of scope. | SMS one-time code before the booking is confirmed. |
| **Plate ownership and VINs can be probed** | The 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER` tells a caller that a plate belongs to someone other than the given phone number, and 422 `VIN_ALREADY_REGISTERED` tells them a VIN is already in the system. Neither detail names the owner. | The user asked for a clear 422, and the leak is one bit. | Rate limiting, and phone verification before the ownership check. |
| **No rate limiting** | Scripts can create many customers, vehicles and bookings, fill a dealership's capacity, or probe plates. Guessing booking references is not a practical risk: 128 random bits. | Rate limiting belongs at the gateway or reverse proxy, not in the service (rule 5). | Per-IP and per-phone limits on `POST /appointments`, and per-IP limits on the reference endpoints, at the API gateway. |
| **A lost booking reference cannot be recovered** | The server stores only its hash, and no email is sent. A customer who loses it cannot view or cancel online and must contact the dealership, which has no staff tool to cancel either. | Storing only a hash is the safer trade-off; email is out of scope. | SMS or email verification of the customer's contact details, then a confirmation with a "manage your booking" link that can be re-sent; an authenticated staff cancel. |
| **The booking reference travels in the URL** | It can end up in browser history or in proxy access logs. | It is the standard "manage your booking" link pattern; the app logs only the templated path (§8). | Move it to a header or a POST body, or make references expire after the appointment. |
| **Staff endpoints are public** | The day view, Swagger UI, `/v3/api-docs` and `/actuator/prometheus` are open to anyone. None carries personal data, but the metrics show booking and cancellation volumes and the `no_capacity` rate. | Authentication is out of scope. | Staff login (see Authentication below); serve actuator on a separate management port or block it at the gateway. |
| **A plate is not a permanent vehicle identity** | **Personalised plates** move from one car to another; a **plate transfer** on sale or re-registration leaves the plate linked to the old owner here; **plate reuse** (a plate reissued to another vehicle, or kept by the seller) makes the new car look like the old one. The result is a wrong 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`, or a booking attached to the old vehicle record with the old make and model. | The plate is the only identifier a guest reliably knows; the VIN is optional. The scheduler never transfers ownership, so a wrong match blocks a booking instead of moving a car between customers. | The DMS/CRM as the source of vehicle identity (VIN-based, with ownership history), and staff tools to correct a record. |
| **Plates are unique worldwide, not per country** | Two countries could issue the same plate text; the second customer would get 422. Very unlikely with two seeded dealerships. | Keeps one simple unique key. | Unique on `(country_code, registration)`. |
| **Personal data is collected with no retention rule** | Guest bookings create customer records that are never deleted (GDPR). | MVP scope. | A retention policy and deletion job, decided with the DMS/CRM owner. |

### 10.2 Future work (deliberately not built)

- **DMS/CRM integration** for customer and vehicle master data, replacing the local tables as the system of record (§3, system boundary). Ownership transfer stays in the DMS/CRM.
- **SMS one-time code or email verification** to prove the customer owns the contact details before a guest booking is confirmed. Verified contact details also make a lost booking reference recoverable (re-send the link).
- **Email or SMS confirmation** with a "manage your booking" link, through the transactional outbox below.
- **Rate limiting** at the API gateway (§10.1).
- Authentication and authorization: an OAuth2/JWT resource server, with customer accounts scoped to their own appointments, and staff logins for the day view and staff cancel.
- Staff endpoints to manage dealerships, bays, technicians, skills and service types, once staff logins exist (seeded and read-only today, §2).
- An `Idempotency-Key` header so clients can safely retry `POST /appointments`.
- Technician shifts and leave, opening hours per weekday, holidays, bay types, and buffer time between jobs.
- Rescheduling in one step, a minimum notice and a latest date for bookings, and several services in one appointment.
- A transactional outbox that emits `AppointmentConfirmed` for notifications and DMS integration.
- Slot holds: a `HELD` status with a TTL, for "reserve, then confirm" flows.
- Assigning the least-loaded technician instead of the lowest id.
- An index on `appointment` for the per-dealership queries, for example a partial GiST index on `(dealership_id, tstzrange(start_time, end_time))`, added when the load test or production data shows it is needed.
- A `statement_timeout`, a `lock_timeout` on booking transactions, and a 503 for lock or connection-pool timeouts. Today a transaction stuck holding a dealership lock would block that dealership's bookings until it ends, and enough of them could take all pooled connections. Lock timeouts and deadlocks currently surface as a generic 500.
- **A load (stress) test, after the MVP.** The suite proves correctness under contention (`ConcurrentBookingIT`: 20 simultaneous requests per scenario), not capacity. A small k6 or Gatling script, run by hand against the running app and kept out of `./mvnw verify`, should measure bookings per second and latency at one dealership and across dealerships, find where the per-dealership lock and the connection pool start to queue, and confirm no 500s under sustained load. Its results would decide whether the retry-based design in §5 is needed.

## 11. Testing strategy

The code is built test-first (TDD). Each behaviour starts as a failing test drawn from the acceptance criteria. Then comes the minimum code to make it pass, then a refactor with the tests green.

| Test | Type | Proves |
|---|---|---|
| `ResourceAllocatorTest` | pure JUnit, parameterised | Back-to-back bookings are allowed. Every overlap shape is rejected (start, end, containing, contained). Technician free but bay busy, and the reverse. An unqualified technician is never picked. Assignment is deterministic. Slot generation respects opening hours. |
| `AppointmentApiIT` | `@SpringBootTest` + Testcontainers + MockMvc | 201 happy path with a persisted record. The 404, 409 and 422 cases. |
| `AppointmentApiErrorsIT` | Testcontainers + MockMvc | Missing, malformed and out-of-range fields, and the framework errors 404, 405, 406 and 415, each with an exact detail and no row written. |
| `ConcurrentBookingIT` | Testcontainers, real HTTP, `ExecutorService` + `CountDownLatch`, each race `@RepeatedTest(5)` | 20 parallel requests for one slot: capacity 1 gives exactly one 201 and nineteen 409s; capacity 2 gives exactly two, on distinct technicians and bays. The same vehicle at two dealerships gives exactly one 201. Two dealerships do not block each other. Partly overlapping and back-to-back slots race correctly. Two deterministic tests hold a dealership or vehicle lock from JDBC, proving each lock is required. Cancel races: twenty cancels of one booking give one 200 and nineteen 409s; a cancel racing twenty bookings for the freed slot never double-books. Deterministic cancel lock tests: a cancel is not blocked by a booking's dealership and vehicle locks, a second cancel waits and gets 409, and a booking does not wait on an uncommitted cancel. |
| `ConstraintBackstopApiIT` | Spy on the repository to skip the pre-checks | When the database constraint itself rejects the insert, the client gets the same 409 the pre-check gives, and no row is written. |
| `AppointmentConstraintIT` | Testcontainers, plain JDBC | Inserting overlapping rows while **bypassing the service** fails with SQLSTATE `23P01` for technician, bay and vehicle. Back-to-back rows and cancelled rows are accepted. |

**Guest booking (Phase 5), cancel and availability (Phase 6).** The existing API, concurrency and backstop tests were moved to the guest-booking request; their scheduling assertions did not change.

| Test | Type | Proves |
|---|---|---|
| `PhoneNumberNormalizerTest`, `RegistrationPlateTest` | pure JUnit, parameterised | National and international forms of one number give the same E.164 value, using the dealership's country. Invalid numbers are rejected. Plates are upper-cased with spaces and hyphens removed. |
| `BookingReferenceTest` | pure JUnit | References are 22 Base64url characters, differ every time, and the stored hash matches the token. |
| `GuestBookingApiIT` | Testcontainers + MockMvc | First booking creates a customer and a vehicle. A returning phone number in another format reuses the customer and leaves the stored name and email unchanged. A returning customer with a new plate gets a new vehicle. A known plate of the same customer is reused without changing make or model. A plate of another customer gives 422 with the exact detail and writes nothing. An invalid phone number gives 400 with the exact detail. Each missing required field gives 400. A 409 or 422 leaves no new customer or vehicle behind. Get works by reference; an unknown reference (including a numeric id) gives 404. `GET /customers` is gone. No response contains an internal appointment, customer or vehicle id. The stored appointment links customer, vehicle, technician and bay. |
| `CancelAppointmentApiIT` | Testcontainers + MockMvc | Cancel by reference returns `CANCELLED` and frees the slot for the same vehicle or another booking; cancelling twice gives 409 `INVALID_STATE`; an appointment that has started gives 422 `APPOINTMENT_ALREADY_STARTED` in the dealership's zone; an unknown, numeric, near-miss or odd reference gives 404 without echoing it; a failed cancel changes no row, including a 406. A URL that Tomcat refuses still gets a `problem+json`. |
| `AvailabilityApiIT` | Testcontainers + MockMvc | Slots every 15 minutes inside opening hours in the dealership's zone, across DST changes and a far-offset zone. Busy technicians or bays, bookings from the previous local day, cancelled appointments and inactive resources are handled. Past slots, a full day, no active bay and a too-long service give an empty list. Every listed quarter hour can be booked and every unlisted one cannot. The 404, 422 and 400 cases, including dates outside years 0001–9999. |
| `ObservabilityApiIT`, `BookingFailureObservabilityIT` | Testcontainers + MockMvc, `@AutoConfigureMetrics`, output capture | Each booking outcome is counted under the right `outcome`, including the constraint backstop and a failure after the insert; SLO buckets exist; every `ProblemDetail` (framework errors included) has a `traceId`, and an incoming `traceparent` is kept; one ECS JSON line per booking with ids, `traceId` and `spanId`; no personal data, PostgreSQL row detail or booking reference in logs or in the Prometheus scrape; no span exporter. |
| `OpenApiContractIT` | Testcontainers + MockMvc | Every endpoint is documented with its real status codes, JSON media types and `problem+json` errors per operation; operation ids are stable; the documented VIN pattern accepts what the server accepts; the documented example books (201); `docs/openapi.yaml` equals the generated document. |
| Concurrent first bookings | added to `ConcurrentBookingIT` | Parallel first-time bookings with the same new phone and plate create exactly one customer row and one vehicle row, with no 500s. |
| Constraint tests | added to `AppointmentConstraintIT`, plain JDBC | A duplicate phone, plate or booking-reference hash is rejected (SQLSTATE `23505`), and a phone or plate that is not normalised is rejected by the CHECK (SQLSTATE `23514`). The overlap constraints still give `23P01`. |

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
