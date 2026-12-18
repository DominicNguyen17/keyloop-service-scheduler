# Manual test guide

How to check the booking rules by hand on the test page. The rules themselves are in the README, under [Business rules](../README.md#business-rules).

## Before you start

1. Start the app as described in the README, under [Run the application](../README.md#run-the-application). For a clean start every time, use the throwaway database:

   ```powershell
   ./mvnw spring-boot:test-run
   ```

2. Open `http://localhost:8080/`.
3. Choose **Keyloop London** and set the date to **6 January 2099**.

Follow the steps **in order**: later steps depend on earlier bookings. The technicians and bays below are right only if the day was empty when you started. All times are the dealership's local time.

After each step, check:

- **Booking confirmation:** the result, or the error code and message.
- **Day schedule:** the assigned technician and bay.
- **Last response:** the exact request and the API's answer, including the HTTP status and, for errors, a `traceId` that you can find in the console log.

## 1. Basic booking

Use name `Nguyen Van A`, phone `07400 111222`, plate `51F-12345`, make `Toyota`, model `Vios`, service **Oil change** (30 minutes).

| Step | Do this | Expect |
|---|---|---|
| 1.1 | Click **Free times** | 39 times, from 08:00 to 17:30, every 15 minutes |
| 1.2 | Book 09:00 | 201, Alice Smith, Bay 1 |
| 1.3 | Click **Book** again | 409 `VEHICLE_ALREADY_BOOKED` |
| 1.4 | Change the time to 09:30 and book | 201: back-to-back bookings are allowed |
| 1.5 | Change the time to 17:45 and book | 422 `OUTSIDE_OPENING_HOURS`: it would end at 18:15 |
| 1.6 | Set any past date, time 09:00, and book | 422 `START_IN_PAST` |
| 1.7 | Set the date back to 6 January 2099, time 10:00, phone `12345`, and book | 400 `VALIDATION_FAILED`, naming `customer.phone` |

## 2. No technician available

Select **Brake service** (90 minutes). In London only Bob Jones can do it, so one booking uses all the capacity.

| Step | Do this | Expect |
|---|---|---|
| 2.1 | Book 11:00 for `John Carter`, `07400 123456`, `LD19 KXP`, `Ford`, `Focus` | 201, Bob Jones, Bay 1. **Copy the booking reference**: step 4 needs it |
| 2.2 | Click **Free times** | Nothing from 09:45 to 12:15 |
| 2.3 | Book 12:00 for `Maria Rossi`, `07400 654321`, `MR68 FIA`, `Fiat`, `500` | 409 `NO_CAPACITY` |
| 2.4 | Change the time to 12:30 and book | 201, Bob Jones, Bay 1 |

## 3. Vehicle ownership and VIN

Select **Oil change**. Use name `Sam Taylor`, phone `07400 333444`.

| Step | Do this | Expect |
|---|---|---|
| 3.1 | Book 15:00 with John's car: `LD19 KXP`, `Ford`, `Focus` | 422 `VEHICLE_NOT_OWNED_BY_CUSTOMER`. The message names the plate, never the owner |
| 3.2 | Book 15:00 with plate `TEST 001`, `Honda`, `Accord`, VIN `1HGCM82633A004352` | 201, Alice Smith, Bay 1 |
| 3.3 | Change the plate to `TEST 002`, keep the same VIN, and book 15:30 | 422 `VIN_ALREADY_REGISTERED` |

## 4. Look up and cancel

Under **Manage booking**, replace the reference with John's from step 2.1. The page fills this box with the latest booking, so check it before you cancel.

| Step | Do this | Expect |
|---|---|---|
| 4.1 | Click **Get** | 200, John's booking |
| 4.2 | Click **Cancel** | 200, status `CANCELLED` |
| 4.3 | Click **Cancel** again | 409 `INVALID_STATE` |
| 4.4 | Clear the VIN, select **Brake service** and repeat step 2.1 | 201 with a new reference: the slot is free again |
| 4.5 | Enter `abc` as the reference and click **Get** | 404 `NOT_FOUND`. The message does not repeat the reference |

## 5. Another country and time zone

Choose **Keyloop Berlin** and **Oil change**. Book 07:30 for `Lena Fischer`, `0151 23456789`, `B-LF 1234`, `Volkswagen`, `Golf`.

Expect 201 with Dieter Müller, Bay 1. The German number works without `+49` because it is read in the dealership's country. The page shows `Sent as startTime 2099-01-06T06:30:00Z`, because Berlin is one hour ahead of UTC in winter.

## 6. Simultaneous bookings

This cannot be tested by hand. Run the automated tests, which send parallel requests to a separate PostgreSQL in Docker:

```powershell
./mvnw verify "-Dtest=NONE" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dit.test=ConcurrentBookingIT"
```

## Testing again

With the throwaway database, restart the app. With the Docker Compose database, bookings are kept, so:

- use another empty date in January (in summer, step 5 shows `05:30:00Z` instead);
- in step 3.2, use a new plate and a new VIN, because `TEST 001` and its VIN are already registered.
