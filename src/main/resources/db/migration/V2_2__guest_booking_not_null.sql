-- Runs after the V2_1 demo back-fill when demo data is loaded, and on empty tables when it is not.
ALTER TABLE dealership ALTER COLUMN country_code SET NOT NULL;
ALTER TABLE customer ALTER COLUMN phone SET NOT NULL;
ALTER TABLE vehicle ALTER COLUMN registration SET NOT NULL;
ALTER TABLE appointment ALTER COLUMN booking_reference_hash SET NOT NULL;
