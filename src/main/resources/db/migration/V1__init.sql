-- btree_gist lets bigint columns (WITH =) share a GiST exclusion constraint with a range (WITH &&)
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE dealership (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       varchar(100) NOT NULL,
    time_zone  varchar(64)  NOT NULL, -- IANA zone id, e.g. Europe/London
    opens_at   time         NOT NULL,
    closes_at  time         NOT NULL,
    CONSTRAINT ck_dealership_hours CHECK (opens_at < closes_at) -- one window per local day
);

CREATE TABLE service_bay (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dealership_id  bigint       NOT NULL REFERENCES dealership (id),
    name           varchar(100) NOT NULL,
    active         boolean      NOT NULL DEFAULT true,
    UNIQUE (id, dealership_id) -- target of appointment's composite FK
);

CREATE TABLE technician (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dealership_id  bigint       NOT NULL REFERENCES dealership (id),
    name           varchar(100) NOT NULL,
    active         boolean      NOT NULL DEFAULT true,
    UNIQUE (id, dealership_id) -- target of appointment's composite FK
);

CREATE TABLE service_type (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code              varchar(50)  NOT NULL UNIQUE,
    name              varchar(100) NOT NULL,
    duration_minutes  int          NOT NULL CHECK (duration_minutes > 0)
);

CREATE TABLE technician_skill (
    technician_id    bigint NOT NULL REFERENCES technician (id),
    service_type_id  bigint NOT NULL REFERENCES service_type (id),
    PRIMARY KEY (technician_id, service_type_id)
);

CREATE TABLE customer (
    id     bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name   varchar(100) NOT NULL,
    email  varchar(254) NOT NULL UNIQUE
);

CREATE TABLE vehicle (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id  bigint      NOT NULL REFERENCES customer (id),
    vin          varchar(17) NOT NULL UNIQUE,
    make         varchar(50) NOT NULL,
    model        varchar(50) NOT NULL
);

CREATE TABLE appointment (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dealership_id    bigint      NOT NULL REFERENCES dealership (id),
    customer_id      bigint      NOT NULL REFERENCES customer (id),
    vehicle_id       bigint      NOT NULL REFERENCES vehicle (id),
    service_type_id  bigint      NOT NULL REFERENCES service_type (id),
    technician_id    bigint      NOT NULL,
    service_bay_id   bigint      NOT NULL,
    start_time       timestamptz NOT NULL,
    end_time         timestamptz NOT NULL,
    status           varchar(20) NOT NULL,
    version          int         NOT NULL DEFAULT 0,
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_appointment_interval CHECK (end_time > start_time),
    CONSTRAINT ck_appointment_status   CHECK (status IN ('CONFIRMED', 'CANCELLED')),
    -- technician and bay must belong to the appointment's dealership
    CONSTRAINT fk_appointment_technician_dealership
        FOREIGN KEY (technician_id,  dealership_id) REFERENCES technician (id, dealership_id),
    CONSTRAINT fk_appointment_bay_dealership
        FOREIGN KEY (service_bay_id, dealership_id) REFERENCES service_bay (id, dealership_id),
    -- no two CONFIRMED appointments may overlap for the same technician, bay or vehicle; [) allows back-to-back
    CONSTRAINT appointment_technician_no_overlap EXCLUDE USING gist
        (technician_id  WITH =, tstzrange(start_time, end_time, '[)') WITH &&) WHERE (status = 'CONFIRMED'),
    CONSTRAINT appointment_bay_no_overlap EXCLUDE USING gist
        (service_bay_id WITH =, tstzrange(start_time, end_time, '[)') WITH &&) WHERE (status = 'CONFIRMED'),
    CONSTRAINT appointment_vehicle_no_overlap EXCLUDE USING gist
        (vehicle_id     WITH =, tstzrange(start_time, end_time, '[)') WITH &&) WHERE (status = 'CONFIRMED')
);

CREATE INDEX ix_technician_dealership_active ON technician (dealership_id) WHERE active;
CREATE INDEX ix_service_bay_dealership_active ON service_bay (dealership_id) WHERE active;
CREATE INDEX ix_technician_skill_service_type ON technician_skill (service_type_id);
