ALTER TABLE campaign_items
    ADD COLUMN simulation_base NUMERIC(12,2),
    ADD COLUMN reference_base NUMERIC(12,2);

-- Planned offers compare each modality with its own normal plan, rather than
-- requiring every financed total to be below the retail cash price.
DO $$
DECLARE rule RECORD;
BEGIN
    FOR rule IN SELECT conname FROM pg_constraint
        WHERE conrelid = 'campaign_items'::regclass AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%offer_price%'
    LOOP
        EXECUTE format('ALTER TABLE campaign_items DROP CONSTRAINT %I', rule.conname);
    END LOOP;
END $$;
ALTER TABLE campaign_items ADD CONSTRAINT campaign_items_positive_offer CHECK (offer_price > 0);

CREATE TABLE campaign_plans (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP,
    campaign_item_id BIGINT NOT NULL REFERENCES campaign_items(id),
    name VARCHAR(100) NOT NULL,
    frequency VARCHAR(10) CHECK (frequency IN ('DAILY','WEEKLY','MONTHLY')),
    installment_count INTEGER NOT NULL CHECK (installment_count BETWEEN 1 AND 365),
    multiplier NUMERIC(8,4) NOT NULL CHECK (multiplier > 0),
    cash_installment NUMERIC(12,2) NOT NULL CHECK (cash_installment > 0),
    transfer_installment NUMERIC(12,2) NOT NULL CHECK (transfer_installment >= cash_installment),
    normal_cash_installment NUMERIC(12,2),
    normal_transfer_installment NUMERIC(12,2),
    normal_installment_count INTEGER,
    CHECK (frequency IS NOT NULL OR installment_count = 1)
);
CREATE INDEX idx_campaign_plans_item ON campaign_plans(campaign_item_id, id);
ALTER TABLE sale_items
    ADD COLUMN campaign_plan_id BIGINT REFERENCES campaign_plans(id),
    ADD COLUMN campaign_plan_name VARCHAR(100);
