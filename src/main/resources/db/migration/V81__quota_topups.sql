CREATE TABLE quota_topup_offer (
  kind varchar(32) PRIMARY KEY,
  units integer NOT NULL DEFAULT 0,
  price numeric(19,2) NOT NULL DEFAULT 0,
  active boolean NOT NULL DEFAULT false,
  CONSTRAINT ck_topup_offer_units CHECK (units >= 0),
  CONSTRAINT ck_topup_offer_price CHECK (price >= 0)
);
INSERT INTO quota_topup_offer(kind) VALUES ('CAMPAIGN'), ('RECOMMENDATION'), ('REFRESH');

ALTER TABLE payment ADD COLUMN topup_kind varchar(32);
ALTER TABLE payment ADD COLUMN topup_units integer;
ALTER TABLE payment ADD COLUMN topup_applied boolean NOT NULL DEFAULT false;
ALTER TABLE payment ADD CONSTRAINT ck_payment_topup CHECK
  ((topup_kind IS NULL AND topup_units IS NULL) OR
   (topup_kind IN ('CAMPAIGN', 'RECOMMENDATION', 'REFRESH') AND topup_units > 0));
