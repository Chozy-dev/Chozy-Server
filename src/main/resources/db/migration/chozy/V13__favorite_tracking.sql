ALTER TABLE chozy.member_favorites
  ADD COLUMN tracking_lease timestamptz,
  ADD COLUMN tracking_source text NOT NULL DEFAULT 'MANUAL'
      CHECK (tracking_source IN ('MANUAL','OWNERCLAN','DOMEME')),
  ADD COLUMN source_product_id text,
  ADD COLUMN product_image_url text,
  ADD COLUMN purchase_url text,
  ADD COLUMN supplier_name text,
  ADD COLUMN option_id text,
  ADD COLUMN option_name text,
  ADD COLUMN current_price numeric,
  ADD COLUMN current_stock numeric,
  ADD COLUMN current_score numeric,
  ADD COLUMN current_supply_score numeric,
  ADD COLUMN current_market_score numeric,
  ADD COLUMN search_volume numeric,
  ADD COLUMN fee_rate numeric,
  ADD COLUMN market_price numeric,
  ADD COLUMN supply_at timestamptz,
  ADD COLUMN market_at timestamptz,
  ADD COLUMN market_price_at timestamptz,
  ADD COLUMN next_supply_at timestamptz,
  ADD COLUMN next_market_at timestamptz;

-- Existing manual favorites retain their registration snapshot. Schedule only those
-- with a stored keyword and a usable fee, without rewriting historical sale results.
UPDATE chozy.member_favorites f
SET current_price=f.wholesale_price,
    fee_rate=(r.snapshot #>> '{internalDiagnosis,profitability,feeRate}')::numeric,
    next_market_at=now()+interval '7 days'
FROM chozy.manual_analysis_reports r
WHERE f.report_id=r.id AND f.deleted_at IS NULL AND nullif(btrim(f.keyword),'') IS NOT NULL
  AND jsonb_typeof(r.snapshot #> '{internalDiagnosis,profitability,feeRate}')='number';

CREATE INDEX ix_favorite_supply_due ON chozy.member_favorites(next_supply_at, id)
  WHERE deleted_at IS NULL AND next_supply_at IS NOT NULL;
CREATE INDEX ix_favorite_market_due ON chozy.member_favorites(next_market_at, id)
  WHERE deleted_at IS NULL AND next_market_at IS NOT NULL;

CREATE TABLE chozy.favorite_observations (
  favorite_id bigint NOT NULL REFERENCES chozy.member_favorites(id),
  observed_at timestamptz NOT NULL,
  price numeric NOT NULL CHECK (price > 0),
  stock numeric CHECK (stock >= 0),
  PRIMARY KEY (favorite_id, observed_at)
);

ALTER TABLE chozy.member_notifications
  ADD COLUMN email_due_at timestamptz,
  ADD COLUMN email_attempts integer NOT NULL DEFAULT 0,
  ADD COLUMN emailed_at timestamptz;
CREATE INDEX ix_notification_email_due ON chozy.member_notifications(email_due_at, id)
  WHERE email_due_at IS NOT NULL;
