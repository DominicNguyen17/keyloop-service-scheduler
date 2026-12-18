# Keyloop Unified Service Scheduler

Keyloop technical assessment, **Scenario A: The Unified Service Scheduler**. This is a Spring Boot backend that books a dealership service appointment for a vehicle **only if a qualified technician and a service bay are both free for the whole service duration**. It then saves an appointment that links the customer, vehicle, technician and bay.

The brief asks for a scheduler that **replaces manual booking**, so customers book **online, as guests**: they give their name, phone number and car, without phoning or visiting the dealership, and get a booking confirmation with a private booking reference.

The backend is the deliverable. A small test-harness UI is included to try it out (see [Frontend test harness](#frontend-test-harness)).

| Document | Contents |
|---|---|
| [`docs/system-design.md`](docs/system-design.md) | System Design Document, the source of truth for the design: assumptions, system boundary, architecture and data flow diagrams, data model, API, open risks, technology choices, observability, GenAI use |
| [`docs/implementation-plan.md`](docs/implementation-plan.md) | The phased TDD plan and the requirement → test traceability table |
| [`docs/manual-testing.md`](docs/manual-testing.md) | Step-by-step manual test guide for the test page, with the expected result of each step |
| [`docs/ai-log.md`](docs/ai-log.md) | A record of every meaningful AI interaction: prompts, decisions, and what was revised |

**Stack:** Java 17, Spring Boot 4.2, Spring Data JPA, PostgreSQL 17, Flyway, Lombok, MapStruct, Google libphonenumber, Spring Boot Actuator, Micrometer (Prometheus registry; tracing through the OpenTelemetry bridge, with no exporter), springdoc-openapi, JUnit 5, Testcontainers, Docker Compose, Maven wrapper.

## Build, run and test

### Prerequisites

- **Docker**, running. The database, the integration tests and the packaged app use it.
- **JDK 17** or newer, to build, test or run outside Docker. Option 1 below needs only Docker.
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

The API contract is committed as `docs/openapi.yaml`, and `OpenApiContractIT` fails when it no longer matches the code. After an intended API change, regenerate it (the quotes are needed in PowerShell):

```powershell
./mvnw verify "-Dtest=NONE" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dit.test=OpenApiContractIT" "-Dopenapi.write=true"
```

### Run the application

**Option 1: everything in Docker.** This builds the app image, starts it with PostgreSQL, and returns when both are healthy. No JDK is needed, and data persists between runs.

```powershell
docker compose up -d --build --wait
```

Read the app's log with `docker compose logs app`. Stop everything with `docker compose down`; add `-v` to delete the data too.

**Option 2: a throwaway database.** This runs the app with the local JDK and starts a temporary PostgreSQL in Docker through Testcontainers. Data is lost when you stop it.

```powershell
./mvnw spring-boot:test-run
```

**Option 3: the app with the local JDK, PostgreSQL in Docker Compose.** It uses the same stored data as option 1:

```powershell
docker compose up -d postgres
```

```powershell
./mvnw spring-boot:run
```

Flyway creates the schema and loads demo data on startup: 2 dealerships, their bays and technicians with skills, 4 service types, and 3 customers with 5 vehicles (phone numbers and plates are listed under [Demo data](#demo-data)). Then open:

- `http://localhost:8080/`: the frontend test harness
- `http://localhost:8080/swagger-ui.html`: Swagger UI, the API client stub (the contract is also committed as [`docs/openapi.yaml`](docs/openapi.yaml))
- `http://localhost:8080/actuator/health`: health check (`/liveness` and `/readiness` for orchestrators)
- `http://localhost:8080/actuator/prometheus`: metrics, including `scheduler_booking_seconds` by `outcome` and `scheduler_appointments_cancelled_total`

The console log is JSON (ECS format), one object per line, each with a `traceId` while a request is running. Every error response from the application carries the same `traceId`, so an error a client reports can be found in the logs. (A malformed URL or header that Tomcat refuses gets the same error format without a `traceId`, because tracing has not started.) An incoming W3C `traceparent` header is honoured. Logs never contain names, emails, phone numbers, plates, VINs or booking references.

> **If port 5432 is already in use** (for example by a local PostgreSQL), publish the database on another port. For option 1:
>
> ```powershell
> $env:POSTGRES_PORT=55432; docker compose up -d --build --wait
> ```
>
> For option 3, the app needs the new port too:
>
> ```powershell
> $env:POSTGRES_PORT=55432; docker compose up -d postgres
> ```
>
> ```powershell
> $env:DB_URL="jdbc:postgresql://localhost:55432/scheduler"; ./mvnw spring-boot:run
> ```
>
> **If port 8080 is already in use**, set `APP_PORT` the same way for option 1, for example `$env:APP_PORT=8081`, and open that port instead.

| Variable | Default | Used by |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/scheduler` | application |
| `DB_USERNAME` / `DB_PASSWORD` | `scheduler` / `scheduler` | application |
| `POSTGRES_PORT` | `5432` | `compose.yaml`: the database's port on your machine |
| `APP_PORT` | `8080` | `compose.yaml`: the app's port on your machine |

### Test manually

To test the application by hand, follow [`docs/manual-testing.md`](docs/manual-testing.md). It gives the exact values to enter on the test page and the result to expect for booking, conflicts, vehicle ownership, cancelling and time zones.

### Try the API with cURL

Save this request body as `a.json` (dealership 1 is Keyloop London; service type 1 is an oil change):

```json
{ "dealershipId": 1, "serviceTypeId": 1, "startTime": "2099-01-05T09:00:00Z",
  "customer": { "name": "Ana Silva", "phone": "07400 111222", "email": "ana@example.com" },
  "vehicle":  { "registration": "ab12 cde", "make": "Tesla", "model": "Model 3" } }
```

Then, in Windows PowerShell:

```powershell
curl.exe -i -X POST http://localhost:8080/api/v1/appointments -H "Content-Type: application/json" -d "@a.json"
```

In bash or Git Bash:

```bash
curl -i -X POST http://localhost:8080/api/v1/appointments -H 'Content-Type: application/json' -d @a.json
```

The response is `201 Created` with the booking confirmation. The reference is random, so yours will differ:

```json
{"bookingReference":"idp3HjKMREZ_IhrLNMZzsg","status":"CONFIRMED","dealership":{"id":1,"name":"Keyloop London","timeZone":"Europe/London"},"vehicle":{"registration":"AB12CDE","make":"Tesla","model":"Model 3"},"serviceType":{"id":1,"code":"OIL_CHANGE","name":"Oil change","durationMinutes":30},"startTime":"2099-01-05T09:00:00Z","endTime":"2099-01-05T09:30:00Z"}
```

A new customer (phone `+447400111222`) and a new vehicle (`AB12CDE`) were created. Look the booking up with `GET http://localhost:8080/api/v1/appointments/<bookingReference>`. Send the same request again and you get `409` `VEHICLE_ALREADY_BOOKED`.

#### Cancel and free start times

Cancel with the reference from the confirmation (PowerShell, then bash; replace `<bookingReference>`):

```powershell
curl.exe -i -X POST http://localhost:8080/api/v1/appointments/<bookingReference>/cancel
```

```bash
curl -i -X POST http://localhost:8080/api/v1/appointments/<bookingReference>/cancel
```

The response is `200` with the confirmation and `"status":"CANCELLED"`; the slot is free again at once. Cancelling again gives:

```json
{"detail":"This appointment is already CANCELLED","status":409,"title":"Conflict","code":"INVALID_STATE","traceId":"0558a9cc9b457a4f6f610b87e9ca64f4"}
```

Free start times for an oil change at Keyloop London on 5 January 2099:

```powershell
curl.exe -s "http://localhost:8080/api/v1/dealerships/1/availability?serviceTypeId=1&date=2099-01-05"
```

```bash
curl -s 'http://localhost:8080/api/v1/dealerships/1/availability?serviceTypeId=1&date=2099-01-05'
```

On an empty day this lists 39 start times, 08:00 to 17:30 local (UTC in winter). The start of the response:

```json
{"dealershipId":1,"serviceTypeId":1,"date":"2099-01-05","timeZone":"Europe/London","durationMinutes":30,"slots":[{"startTime":"2099-01-05T08:00:00Z","endTime":"2099-01-05T08:30:00Z"},{"startTime":"2099-01-05T08:15:00Z","endTime":"2099-01-05T08:45:00Z"}, ...]}
```

#### Other read requests

A booking by its reference (replace `<bookingReference>`), a dealership's day, and the reference data. In bash, use `curl` instead of `curl.exe`:

```powershell
curl.exe -i http://localhost:8080/api/v1/appointments/<bookingReference>
```

```powershell
curl.exe -s "http://localhost:8080/api/v1/appointments?dealershipId=1&date=2099-01-05"
```

```powershell
curl.exe -s http://localhost:8080/api/v1/dealerships
```

```powershell
curl.exe -s http://localhost:8080/api/v1/service-types
```

#### Test scenarios

Each body below is sent the same way (`-d "@b.json"` and so on). These are the exact responses from a fresh start (`./mvnw spring-boot:test-run`) after running scenario a.

**b. Returning customer, another appointment.** John Carter's number in international format, with his Jaguar and a different first name:

```json
{ "dealershipId": 1, "serviceTypeId": 1, "startTime": "2099-01-05T11:00:00Z",
  "customer": { "name": "Johnny Carter", "phone": "+44 7400 123456" },
  "vehicle":  { "registration": "LD21 JGX", "make": "Jaguar", "model": "XE" } }
```

`201`, with `"vehicle":{"registration":"LD21JGX","make":"Jaguar","model":"XE"}`. No customer or vehicle is created, and John's stored name and email stay unchanged.

**c. A plate owned by another customer.** A new phone number with John Carter's Ford:

```json
{ "dealershipId": 1, "serviceTypeId": 1, "startTime": "2099-01-05T13:00:00Z",
  "customer": { "name": "Sam Taylor", "phone": "07400 333444" },
  "vehicle":  { "registration": "LD19 KXP", "make": "Ford", "model": "Focus" } }
```

```json
{"detail":"Vehicle LD19KXP is registered to another customer. Ownership changes are made by the dealership, not through online booking.","status":422,"title":"Unprocessable Content","code":"VEHICLE_NOT_OWNED_BY_CUSTOMER","traceId":"96fda9fa3994a030b7519b5051cf4cfe"}
```

Nothing is written: no customer, vehicle or appointment.

**d. An invalid phone number:**

```json
{ "dealershipId": 1, "serviceTypeId": 1, "startTime": "2099-01-05T15:00:00Z",
  "customer": { "name": "Ana Silva", "phone": "12345" },
  "vehicle":  { "registration": "AB12 CDE", "make": "Tesla", "model": "Model 3" } }
```

```json
{"detail":"Request has invalid fields: customer.phone '12345' is not a valid phone number for GB (the dealership's country)","status":400,"title":"Bad Request","code":"VALIDATION_FAILED","traceId":"f2f33687924a73379f40898ba1f35fdf","errors":[{"field":"customer.phone","message":"'12345' is not a valid phone number for GB (the dealership's country)"}]}
```

The `traceId` differs on every request. The same id is on the JSON log line for that booking:

```json
{"@timestamp":"2026-12-18T04:39:02.344480200Z","log":{"level":"INFO","logger":"com.keyloop.scheduler.booking.BookingService"},"process":{"pid":41884,"thread":{"name":"http-nio-8080-exec-9"}},"service":{"name":"service-scheduler"},"message":"Booking refused","traceId":"f2f33687924a73379f40898ba1f35fdf","spanId":"9f38f17d092524fb","outcome":"rejected","dealershipId":1,"serviceTypeId":1,"durationMs":38,"code":"VALIDATION_FAILED","ecs":{"version":"8.11"}}
```

**e. No technician free.** Alice is London's only technician for a full service (type 3, 120 minutes), and scenario a booked her at 09:00:

```json
{ "dealershipId": 1, "serviceTypeId": 3, "startTime": "2099-01-05T09:00:00Z",
  "customer": { "name": "Maria Rossi", "phone": "07400 654321" },
  "vehicle":  { "registration": "MR68 FIA", "make": "Fiat", "model": "500" } }
```

```json
{"detail":"No qualified technician and service bay are both free from 09:00 to 11:00 (Europe/London) on 2099-01-05 at dealership 1","status":409,"title":"Conflict","code":"NO_CAPACITY","traceId":"0a3c6d9b1974a7e05c873939426aa2ad"}
```

**Other errors.** Change `a.json` as shown and send it again:

| Change | Status and `code` | `detail` |
|---|---|---|
| none (the same request again) | 409 `VEHICLE_ALREADY_BOOKED` | `Vehicle AB12CDE already has a confirmed appointment overlapping the requested time` |
| `"dealershipId": 7` | 404 `NOT_FOUND` | `Dealership with id 7 does not exist` |
| `"startTime": "2020-01-06T09:00:00Z"` | 422 `START_IN_PAST` | `Requested start time 2020-01-06T09:00:00Z is in the past` |
| `"startTime": "2099-01-05T17:45:00Z"` | 422 `OUTSIDE_OPENING_HOURS` | `Requested time 17:45-18:15 is outside opening hours 08:00-18:00 (Europe/London)` |
| `"startTime": "2099-01-05T11:00:00Z"`, `"registration": "ZZ99 ZZZ"`, and add `"vin": "WF0XXXGCDX1234567"` to the vehicle | 422 `VIN_ALREADY_REGISTERED` | `VIN WF0XXXGCDX1234567 is already registered to another vehicle` |
| cut the body short: `{"dealershipId": 1,` | 400 `MALFORMED_REQUEST` | `Request body is missing or is not valid JSON` |
| add the header `Accept: application/xml` | 406 `NOT_ACCEPTABLE` | `The Accept header does not allow application/json, the only format this endpoint returns` |

Looking up or cancelling an unknown reference gives 404 `NOT_FOUND`, `No appointment matches this booking reference`. Two errors cannot be produced with the demo data: 422 `SERVICE_NOT_OFFERED` (both dealerships offer every service) and, without waiting for a booking to start, 422 `APPOINTMENT_ALREADY_STARTED`. `AppointmentApiIT` and `CancelAppointmentApiIT` cover them.

#### Demo data

| Customer | Phone | Vehicles (plate: make model) |
|---|---|---|
| John Carter | `+447400123456` (UK: `07400 123456`) | `LD19 KXP`: Ford Focus; `LD21 JGX`: Jaguar XE |
| Maria Rossi | `+447400654321` (UK: `07400 654321`) | `MR68 FIA`: Fiat 500 |
| Lena Fischer | `+4915123456789` (Germany: `0151 23456789`) | `B-LF 1234`: Volkswagen Golf; `B-LF 5678`: BMW 3 Series |

Dealership 1 is Keyloop London (`GB`, 08:00–18:00), dealership 2 is Keyloop Berlin (`DE`, 07:30–17:30). The numbers are libphonenumber's example ranges.

#### Endpoints

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/appointments` | Book as a guest; returns the confirmation with the booking reference |
| POST | `/api/v1/appointments/{reference}/cancel` | Cancel the booking; returns the confirmation with `status: CANCELLED` |
| GET | `/api/v1/dealerships/{id}/availability?serviceTypeId=&date=` | Free start times for a service on a dealership's local date |
| GET | `/api/v1/appointments/{reference}` | The booking confirmation, by booking reference |
| GET | `/api/v1/appointments?dealershipId=&date=` | A dealership's day for the harness: times, service, technician, bay, status. No customer or vehicle data |
| GET | `/api/v1/dealerships`, `/api/v1/service-types` | Read-only demo reference data |

There is no endpoint that takes a sequential appointment id (so no cancel by id), and no customer list: ids are guessable and the list would expose personal data.

Errors use RFC 9457 `application/problem+json` with a machine-readable `code` and a human-readable `detail`. The full contract is in [`docs/system-design.md` §6](docs/system-design.md).

## Business rules

The rules the backend enforces. Each rule has a test. The reasoning behind each assumption is in [`docs/system-design.md` §2](docs/system-design.md), and the order of checks in §5.

**Booking as a guest**
- **No account and no ids.** The request carries the customer's name and phone (required) and email (optional), and the car's plate, make and model (required) and VIN (optional). The client never sends a customer id or a vehicle id.
- **Returning customers are matched by phone number.** It is normalised to E.164 with Google's libphonenumber. A number without a country code is read in the dealership's country (London `GB`, Berlin `DE`), so `07400 123456` and `+44 7400 123456` are the same customer. A matched customer's stored name and email are **never overwritten**. The phone number is **not verified** (no SMS code in the MVP). Text around the number and an extension are ignored: `07400 123456 ext 5` is the same customer.
- **Vehicles are identified by registration plate**, normalised to upper case without spaces or hyphens (`ab12 cde` → `AB12CDE`). An unknown plate creates a vehicle for this customer. A plate of **another customer** is rejected (422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`); ownership is **never transferred**. A matched vehicle is never overwritten, and a VIN sent with it is ignored. A new plate whose VIN is already on another vehicle is rejected (422 `VIN_ALREADY_REGISTERED`). VINs are accepted in any case and stored in upper case.
- **Input limits:** name 100, email 254, make 50, model 50, phone 32 and plate 20 characters. No control characters, line breaks or invalid Unicode in name, email, make or model, and spaces alone count as blank. A blank email counts as none. A number whose E.164 form has more than 15 digits is invalid.
- **A rejected booking keeps nothing:** no customer or vehicle is left behind.
- **Confirmation and booking reference:** the `201` returns a random booking reference (22 characters), the dealership, vehicle, service type and times. The reference is shown **once**; only its SHA-256 hash is stored, so **a lost reference cannot be recovered**. No email or SMS is sent. An unknown reference gives 404 `No appointment matches this booking reference`, without repeating the reference.

**Scheduling**
- **Duration comes from the service type.** `end = start + duration`. The client never sends the duration or the end time.
- **The server assigns the technician and the bay.** The client cannot choose them. The choice is not random: the server takes the **lowest-id free** qualified technician and the **lowest-id free** bay, so the same request against the same schedule always gives the same result.
- **Qualified technician:** works at that dealership, is active, and has the skill for the service type. **Bay:** any active bay at the dealership.
- **Free for the whole duration.** Any overlap blocks the booking. Times are half-open `[start, end)`, so back-to-back bookings (one ends at 10:00, the next starts at 10:00) are allowed.
- **Opening hours** are checked in the dealership's own time zone. The appointment must start and end inside them on the same local day. Daylight-saving changes are handled.
- **The start time** must be in the future, an ISO-8601 timestamp with an offset (e.g. `2099-01-05T09:00:00Z`), and on a whole minute.
- **A vehicle cannot have two overlapping confirmed appointments**, at any dealership.
- **Cancelled appointments never block**, and **inactive technicians and bays are never used**.

**Cancelling**
- **By booking reference only.** `POST /api/v1/appointments/{reference}/cancel` sets the status to `CANCELLED` and frees the technician and bay straight away; the record is kept.
- **Only a confirmed appointment that has not started** can be cancelled. Checks, in order: unknown reference → 404 (the reference is never repeated); already cancelled → 409 `INVALID_STATE`; start time passed → 422 `APPOINTMENT_ALREADY_STARTED`, worded in the dealership's time zone.

**Free start times (availability)**
- `GET /api/v1/dealerships/{id}/availability?serviceTypeId=&date=` lists start times **every 15 minutes from opening time** on the dealership's local date, where the whole service fits in opening hours, the start is not in the past, and a qualified technician and a bay are both free: the booking rules, minus the vehicle.
- It is **advisory and reserves nothing**; booking remains the authority.
- A past date, a full day or a dealership with no active bay gives 200 with an empty list. Unknown dealership or service type gives 404; a service no active technician there can do gives 422 `SERVICE_NOT_OFFERED`; a missing or malformed `serviceTypeId` or `date` gives 400, one entry each.
- **Dates** (here and in the day view) and booking start times must be in the years 0001–9999, otherwise 400.

The booking checks run in this order, and the first failure is returned:

| # | Check | Status | `code` |
|---|---|---|---|
| 1 | Request is well formed: required fields, limits, formats | 400 | `VALIDATION_FAILED` / `MALFORMED_REQUEST` |
| 2 | Dealership and service type exist | 404 | `NOT_FOUND` |
| 3 | Phone number is valid (read in the dealership's country); plate is valid | 400 | `VALIDATION_FAILED` |
| 4 | Start time is in the future | 422 | `START_IN_PAST` |
| 5 | Fits in opening hours | 422 | `OUTSIDE_OPENING_HOURS` |
| 6 | A new plate's VIN is not on another vehicle; the plate is not another customer's | 422 | `VIN_ALREADY_REGISTERED` / `VEHICLE_NOT_OWNED_BY_CUSTOMER` |
| 7 | An active technician at the dealership has the skill | 422 | `SERVICE_NOT_OFFERED` |
| 8 | Vehicle has no overlapping confirmed appointment | 409 | `VEHICLE_ALREADY_BOOKED` |
| 9 | A qualified technician and a bay are both free | 409 | `NO_CAPACITY` |

Before any of these, a client whose `Accept` header does not allow JSON gets 406 `NOT_ACCEPTABLE`, and nothing is booked or cancelled. Step 3 needs the dealership's country, so it runs after step 2. A request with a format error *and* an invalid phone number therefore gets two 400s in turn: first the format error, then the phone.

**Concurrent requests:** when many requests race for the last free slot, exactly one wins and the rest get the same 409 the normal check would give (`NO_CAPACITY` or `VEHICLE_ALREADY_BOOKED`). No request gets a 500, and no booking is lost. Bookings at one dealership run one at a time, while different dealerships run in parallel. The same vehicle can never be double-booked, even at two dealerships at once. First-time bookings that race with the same new phone number or plate never create a duplicate customer or vehicle. Racing cancels of one booking give one 200 and the rest 409 `INVALID_STATE`, and a cancel never waits for a booking's locks.

### Not built (out of scope for the MVP)

Endpoints to create, change or delete dealerships, bays, technicians and service types (Flyway seeds them and the API only reads them), authentication and staff logins, SMS one-time codes and email verification, real email or SMS confirmations, rate limiting, vehicle ownership transfer and DMS/CRM integration. Also not modelled: technician shifts, leave, per-weekday hours, bay types, choosing a technician or bay, changing a booking (cancel and book again instead), several services in one appointment, a minimum notice or latest date for bookings, waiting lists, parts, prices and no-shows. The design doc covers these under assumptions (§2) or future work (§10.2), and the accepted risks of guest booking in §10.1. The app is packaged as a Docker image and the final code review is done; the last clean-clone check is still to do (`docs/implementation-plan.md`, Phase 8). A load test is planned after the MVP (design doc §10.2).

## Tests

The suite validates the core business logic at three levels:

| Level | Classes | What it proves |
|---|---|---|
| Unit (pure logic, milliseconds) | `IntervalTest`, `OpeningHoursTest`, `ResourceAllocatorTest`, `PhoneNumberNormalizerTest`, `RegistrationPlateTest`, `BookingReferenceTest` | Overlap rules, opening hours across time zones and DST, lowest-id assignment, free-slot generation; phone numbers read in the dealership's country and too-long numbers rejected; plate normalisation; booking references that are random, 22 characters and stored only as a SHA-256 hash |
| Database constraints | `AppointmentConstraintIT`, `PersistenceMappingIT` | PostgreSQL itself rejects overlapping appointments for a technician, bay or vehicle (SQLSTATE `23P01`), **even when inserts bypass the application**. It also rejects a duplicate phone, plate, VIN or booking-reference hash (`23505`), and a phone, plate or country code that is not normalised (`23514`). The demo data is checked row by row |
| Concurrency | `ConcurrentBookingIT`, `ConstraintBackstopApiIT` | 20 real HTTP requests released together, each scenario repeated 5 times: exact 201/409 counts and no 500s. Two deterministic tests prove the dealership lock and the vehicle lock are each required. First-time guests racing with the same new phone, plate or VIN never create a duplicate and never get a 500. When the database itself rejects an overlap, the client still gets a clean 409, and a just-created customer and vehicle are rolled back. Cancel: twenty racing cancels give one 200; a cancel racing twenty bookings never double-books; deterministic lock tests prove a cancel never waits for a booking's locks and a second cancel waits for the first |
| API (end to end) | `GuestBookingApiIT`, `CancelAppointmentApiIT`, `AvailabilityApiIT`, `AppointmentApiIT`, `AppointmentApiErrorsIT`, `AppointmentListApiIT`, `ReferenceDataApiIT`, `UnexpectedErrorApiIT`, `ServiceSchedulerApplicationIT` | Every business rule and error above, including scenarios a–d, a 406 that books and cancels nothing, the order of checks, cancel, and availability (time zones, DST, a far-offset zone, and a test that books every listed quarter hour and is refused every unlisted one), with the exact status, `code` and message. Each failed request is also checked to write no appointment, customer or vehicle. No response contains an internal id |
| Observability and contract | `ObservabilityApiIT`, `BookingFailureObservabilityIT`, `OpenApiContractIT`, plus cases in `UnexpectedErrorApiIT` and `ConstraintBackstopApiIT` | Each booking outcome is counted under the right `outcome` (including the database backstop and a failure after the insert); every error response, framework errors included, carries a `traceId`, and an incoming `traceparent` is kept; one JSON log line per booking with ids only; no personal data or booking reference in logs or metrics, on success and refusal paths; the OpenAPI document shows 201, JSON and the `problem+json` errors per operation, and `docs/openapi.yaml` matches it |

Integration tests run against real PostgreSQL, never H2, because H2 cannot enforce exclusion constraints.

## Frontend test harness

A single page served at `http://localhost:8080/` (`src/main/resources/static/index.html`, plain HTML/CSS/JS, no build step). It lets you book as a guest (name, phone, optional email, plate, make, model, optional VIN), see the booking confirmation with its reference, look a booking up by reference and cancel it, list free start times and pick one, view a dealership's day as a timeline per technician and bay, and see every API response and error exactly as returned. It never shows other customers' data.

- The frontend is intended primarily as a testing and demonstration interface for the backend, not a full production frontend.
- The backend is the primary deliverable. The frontend is deliberately simple, with no business logic in the client: it sends requests and shows the API's answers unchanged.

## AI Collaboration Narrative

The full step-by-step record is in [`docs/ai-log.md`](docs/ai-log.md). This section summarises it.

### Strategy: how I guided the AI

- **Design before code.** Two agents analysed the brief in parallel: `plan` (requirements, assumptions, phases) and `java-architect` (architecture, data model, concurrency). I compared where they disagreed and made the calls myself:
  - **Concurrency:** a dealership row lock plus PostgreSQL exclusion constraints, with no retry loop. The red run of the concurrency tests later showed that a vehicle lock was also needed, for the same vehicle at two dealerships.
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
- **Business questions settled before code.** Using the harness, I noticed that it listed every customer and car, and asked how a new customer would book. The AI first recommended keeping the MVP for dealership staff. I read "replace manual booking systems" as customers booking online themselves, and the AI agreed that was the more natural reading. I then decided the rules (guest booking, phone as the matching key, 422 for another customer's plate, no ownership transfer). The AI pointed out the gaps those rules left (a first-time customer could never book, guessable appointment ids) and I approved its fixes. Everything was written into the design before any code.
- **Small phases with separate roles.** The work is split into 9 phases (0–8). In each phase:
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
- **Claims checked against the real library, not taken on trust.** In Phase 5 the AI first picked UK "drama" numbers (`07700 900xxx`) as demo phones. Running them through libphonenumber before any test was written showed they are rejected as invalid, so the docs were changed first. Later a reviewer suspected that a valid long German number would cause a 500. The same check confirmed it (`030 1234567890123` is valid but 18 characters in E.164), and it became a failing test before the fix.
- **Two reviews, one red/green round.** After Phase 5 went green, `code-reviewer` and `qa-subagent` reviewed it in parallel. Their findings became new tests first. 25 of them failed and were then fixed: two 500s, unbounded input echoed in errors, a blank email stored as `''`, and a misleading country in phone errors. The rest passed straight away and stay as regression pins: three races, order-of-checks pairs, and the 404 that must not echo a booking reference.
- **Phase 6 had the same loop.** Reviewers found that a date such as `+999999999-12-31` gave a 500 on availability, on the day view and on booking, and that a "method not supported" error repeated a booking reference from the URL. Both became failing tests, then fixes. QA also noticed that the design doc wrongly said a booking waits for an uncommitted cancel; a deterministic test showed it answers 409 at once, and the doc was corrected.
- **Phase 7: tests caught two of the AI's own mistakes.** Claude planned to silence a Hibernate ERROR line for handled constraint conflicts. A test showed Boot 4.2 never logs one, so nothing was added. A test meant to prove PostgreSQL's row detail stays out of the logs put the personal data in the SQL text itself, so no fix could ever make it pass. It was rewritten to use bind parameters, as production does. Reviewers also found that the generated `docs/openapi.yaml` documented a booking as 200 with no error responses; it now shows 201, the `problem+json` errors per operation, and an example that a test proves actually books.
- **The final review still found a bug.** With every test green, Claude reviewed the finished code and sent odd requests to a running copy. A booking sent with `Accept: application/xml` got a 406 error but was saved anyway, and a cancel did the same. The tests and reviews of the earlier phases had missed it. It became a failing test first, then a one-line fix per controller, along with the smaller findings.
- **Honest log.** Mistakes are kept visible. One example: an AI summary that understated a review blocker was corrected in the log, with a note explaining the correction.

### Quality: how I ensured the final quality

- The core rule ("no double-booking") does not rest on application code alone. PostgreSQL exclusion constraints enforce it, and tests prove those constraints work with plain JDBC.
- The allocation logic is a pure class with no Spring or database dependencies, covered by fast unit tests, including daylight-saving edge cases.
- Every error has a clear, tested message: it names the resource, the value and the local time.
- Complexity was kept down on purpose: no caching, messaging or retries, and no interfaces with a single implementation. Deferred ideas are recorded under future work instead of being built.
