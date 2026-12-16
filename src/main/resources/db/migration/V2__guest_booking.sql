-- Guest booking (design §4): customers are matched by E.164 phone, vehicles by normalised plate, and bookings are
-- found by the SHA-256 hash of an unguessable reference. Columns are nullable here so V2_1 (demo data) can back-fill
-- them; V2_2 makes them NOT NULL.

ALTER TABLE dealership ADD COLUMN country_code char(2); -- ISO 3166-1 alpha-2, reads national phone numbers
ALTER TABLE dealership ADD CONSTRAINT ck_dealership_country_code CHECK (country_code ~ '^[A-Z]{2}$');

ALTER TABLE customer ADD COLUMN phone varchar(16); -- E.164: '+' then at most 15 digits
ALTER TABLE customer ADD CONSTRAINT ck_customer_phone_e164 CHECK (phone ~ '^\+[1-9][0-9]{1,14}$');
ALTER TABLE customer ADD CONSTRAINT uq_customer_phone UNIQUE (phone);
ALTER TABLE customer DROP CONSTRAINT customer_email_key; -- email is contact data, not identity
ALTER TABLE customer ALTER COLUMN email DROP NOT NULL;

ALTER TABLE vehicle ADD COLUMN registration varchar(15); -- upper case, no spaces or hyphens
ALTER TABLE vehicle ADD CONSTRAINT ck_vehicle_registration CHECK (registration ~ '^[A-Z0-9]{1,15}$');
ALTER TABLE vehicle ADD CONSTRAINT uq_vehicle_registration UNIQUE (registration);
ALTER TABLE vehicle ALTER COLUMN vin DROP NOT NULL; -- optional; still unique when present

ALTER TABLE appointment ADD COLUMN booking_reference_hash bytea; -- SHA-256 of the token, never the token
ALTER TABLE appointment ADD CONSTRAINT uq_appointment_booking_reference UNIQUE (booking_reference_hash);
-- existing appointments get the hash of a random value nobody knows
UPDATE appointment SET booking_reference_hash = sha256(convert_to(gen_random_uuid()::text, 'UTF8'));
