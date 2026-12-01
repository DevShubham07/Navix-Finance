-- V114 — structured communication address on customer_profile.
--
-- The free-text `address` (geo step / DigiLocker / self-edit) stays exactly as it is and keeps feeding the
-- geo ADDRESS check. These columns are a separate, structured "communication address" the borrower or
-- staff type in (house no., building, street, landmark, city, district, state, PIN) so the KFS and
-- collections letters carry a complete postal address. All nullable: customers onboarded earlier have
-- none until they (or staff) fill it in. Deliberately NOT wired into VerificationInvalidationService.
-- application_event.action has no CHECK constraint, so AADHAAR_CAPTURED / AADHAAR_ATTEMPT /
-- COMM_ADDRESS_UPDATED need no schema change.
alter table customer_profile add column if not exists comm_house_no  varchar(120);
alter table customer_profile add column if not exists comm_building  varchar(120);
alter table customer_profile add column if not exists comm_street    varchar(120);
alter table customer_profile add column if not exists comm_landmark  varchar(120);
alter table customer_profile add column if not exists comm_city      varchar(120);
alter table customer_profile add column if not exists comm_district  varchar(120);
alter table customer_profile add column if not exists comm_state     varchar(120);
alter table customer_profile add column if not exists comm_pincode   varchar(6);
