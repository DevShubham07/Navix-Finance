-- V113 — customer complaints (grievance register).
--
-- A borrower can raise a complaint from the Support page, and the collections desk / recovery agency can
-- log one on a customer's behalf (a call where the borrower complained about conduct). One row per
-- complaint; ticket_no is DBC-<yyyyMM>-<id>, assigned right after insert. sla_due_at = created + 30 days.
-- against_staff_id names the staffer a HARASSMENT_CONDUCT complaint is about, so that person can never be
-- the resolver (SoD, enforced in ComplaintService). raised_by is the staff id that logged it (null when the
-- borrower raised it). No FK constraints - the repo convention; indexes only.

create table complaint (
    id               bigserial primary key,
    ticket_no        varchar(32)   not null unique,
    customer_id      bigint        not null,
    loan_id          bigint        null,
    source           varchar(10)   not null check (source in ('BORROWER', 'STAFF')),
    category         varchar(24)   not null check (category in
                         ('HARASSMENT_CONDUCT', 'PAYMENT', 'CHARGES', 'DATA_PRIVACY', 'OTHER')),
    description      varchar(2000) not null,
    against_staff_id bigint        null,
    status           varchar(16)   not null default 'OPEN' check (status in
                         ('OPEN', 'IN_PROGRESS', 'RESOLVED', 'CLOSED')),
    raised_by        bigint        null,
    assigned_to      bigint        null,
    resolution       varchar(2000) null,
    sla_due_at       timestamptz   not null,
    resolved_at      timestamptz   null,
    resolved_by      bigint        null,
    created_at       timestamptz   not null default now(),
    updated_at       timestamptz   not null default now()
);

create index idx_complaint_customer on complaint (customer_id);
create index idx_complaint_status on complaint (status);
create index idx_complaint_loan on complaint (loan_id);
