-- Partner-loan handovers to Knight Fintech (KFT / Aurix): a borrower who picks a Business or Personal loan
-- gives consent on our screen and is redirected to KFT's UTM journey. One row per handover attempt
-- (SENT, or FAILED with the KFT error code) so staff can see who was sent where, from Customer 360 -> Activity
-- and the Admin dashboard's "Partner loans" tab. No FKs (repo convention); mobile is the OTP-verified login mobile.
-- The `kft-referral` flag is seeded ON; the real gates are the SSM secret and the mobile allowlist
-- (navix.kft.*), and ADMIN can flip the flag from Staff -> Settings.
create table kft_referral (
    id                  bigserial primary key,
    customer_id         bigint       not null,
    partner_customer_id varchar(40)  not null,
    mobile              varchar(10)  not null,
    product             varchar(20)  not null check (product in ('BUSINESS', 'PERSONAL')),
    source              varchar(20)  not null check (source in ('SIGNUP', 'DASHBOARD')),
    consent_version     varchar(40)  not null,
    consent_at          timestamptz  not null,
    utm_code            varchar(80),
    status              varchar(10)  not null check (status in ('SENT', 'FAILED')),
    error_code          varchar(80),
    created_at          timestamptz  not null default now()
);

create index idx_kft_referral_customer on kft_referral (customer_id);
create index idx_kft_referral_created  on kft_referral (created_at);

insert into feature_flag (flag_key, enabled, description, created_at)
values ('kft-referral', true,
        'Partner loans: offer Business/Personal loans from KFT (Aurix) partner lenders. Flipped by ADMIN from Staff -> Settings.',
        now())
on conflict (flag_key) do nothing;
