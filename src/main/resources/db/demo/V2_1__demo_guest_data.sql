-- Guest-booking back-fill of the V1_1 demo rows: country codes, E.164 phones and normalised plates.
-- Rows are matched by natural key (name, email, VIN), never by id. The numbers are fictional but valid.

UPDATE dealership d SET country_code = v.country_code
FROM (VALUES
        ('Keyloop London', 'GB'),
        ('Keyloop Berlin', 'DE')) AS v (name, country_code)
WHERE d.name = v.name;

UPDATE customer c SET phone = v.phone
FROM (VALUES
        ('john.carter@example.com',  '+447400123456'),
        ('maria.rossi@example.com',  '+447400654321'),
        ('lena.fischer@example.com', '+4915123456789')) AS v (email, phone)
WHERE c.email = v.email;

UPDATE vehicle t SET registration = v.registration
FROM (VALUES
        ('WF0XXXGCDX1234567', 'LD19KXP'),
        ('SAJAA01T5HA123456', 'LD21JGX'),
        ('ZFA31200000123456', 'MR68FIA'),
        ('WVWZZZ1KZ8W123456', 'BLF1234'),
        ('WBA8E9C50GK123456', 'BLF5678')) AS v (vin, registration)
WHERE t.vin = v.vin;
