-- Demo reference data. Lives outside db/migration so production can drop it from spring.flyway.locations.
-- Ids are looked up by natural key, never hard-coded (identity columns are GENERATED ALWAYS).

INSERT INTO dealership (name, time_zone, opens_at, closes_at) VALUES
    ('Keyloop London', 'Europe/London', '08:00', '18:00'),
    ('Keyloop Berlin', 'Europe/Berlin', '07:30', '17:30');

INSERT INTO service_type (code, name, duration_minutes) VALUES
    ('OIL_CHANGE',    'Oil change',    30),
    ('BRAKE_SERVICE', 'Brake service', 90),
    ('FULL_SERVICE',  'Full service',  120),
    ('TYRE_ROTATION', 'Tyre rotation', 45);

INSERT INTO service_bay (dealership_id, name, active)
SELECT d.id, b.name, true
FROM dealership d CROSS JOIN (VALUES ('Bay 1'), ('Bay 2'), ('Bay 3')) AS b (name)
ORDER BY d.id, b.name;

INSERT INTO technician (dealership_id, name, active)
SELECT d.id, t.name, true
FROM (VALUES
        ('Keyloop London', 'Alice Smith'),
        ('Keyloop London', 'Bob Jones'),
        ('Keyloop London', 'Carol White'),
        ('Keyloop Berlin', 'Dieter Müller'),
        ('Keyloop Berlin', 'Eva Schmidt'),
        ('Keyloop Berlin', 'Felix Wagner')) AS t (dealership, name)
JOIN dealership d ON d.name = t.dealership
ORDER BY d.id, t.name;

-- Mixed skills: only Alice and Dieter can do a FULL_SERVICE, only Bob and Eva brakes.
INSERT INTO technician_skill (technician_id, service_type_id)
SELECT t.id, s.id
FROM (VALUES
        ('Alice Smith',   'OIL_CHANGE'),
        ('Alice Smith',   'FULL_SERVICE'),
        ('Alice Smith',   'TYRE_ROTATION'),
        ('Bob Jones',     'OIL_CHANGE'),
        ('Bob Jones',     'BRAKE_SERVICE'),
        ('Carol White',   'TYRE_ROTATION'),
        ('Dieter Müller', 'OIL_CHANGE'),
        ('Dieter Müller', 'FULL_SERVICE'),
        ('Eva Schmidt',   'BRAKE_SERVICE'),
        ('Eva Schmidt',   'TYRE_ROTATION'),
        ('Felix Wagner',  'OIL_CHANGE')) AS k (technician, service)
JOIN technician t ON t.name = k.technician
JOIN service_type s ON s.code = k.service;

INSERT INTO customer (name, email) VALUES
    ('John Carter', 'john.carter@example.com'),
    ('Maria Rossi', 'maria.rossi@example.com'),
    ('Lena Fischer', 'lena.fischer@example.com');

INSERT INTO vehicle (customer_id, vin, make, model)
SELECT c.id, v.vin, v.make, v.model
FROM (VALUES
        ('john.carter@example.com',  'WF0XXXGCDX1234567', 'Ford',       'Focus'),
        ('john.carter@example.com',  'SAJAA01T5HA123456', 'Jaguar',     'XE'),
        ('maria.rossi@example.com',  'ZFA31200000123456', 'Fiat',       '500'),
        ('lena.fischer@example.com', 'WVWZZZ1KZ8W123456', 'Volkswagen', 'Golf'),
        ('lena.fischer@example.com', 'WBA8E9C50GK123456', 'BMW',        '3 Series')) AS v (email, vin, make, model)
JOIN customer c ON c.email = v.email
ORDER BY v.vin;
