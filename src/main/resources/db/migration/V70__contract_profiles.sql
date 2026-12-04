alter table "user" add column contract_profile jsonb;

alter table cooperation_econtract_attempt drop constraint cooperation_econtract_attempt_state_check,
  add constraint cooperation_econtract_attempt_state_check
    check (state in ('PREPARING','DRAFT','SUBMITTING','SIGNING','COMPLETED','VOIDED','FAILED','SUPERSEDED','DECLINED'));
