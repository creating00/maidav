ALTER TABLE purchases ALTER COLUMN payment_method DROP NOT NULL;

CREATE TABLE finance_dues (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP,
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('ISSUED_CHEQUE', 'SUPPLIER_CREDIT', 'RECEIVED_CHEQUE')),
    purchase_id BIGINT UNIQUE REFERENCES purchases(id),
    account_id BIGINT REFERENCES credit_accounts(id),
    counterparty VARCHAR(250) NOT NULL,
    amount NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    reference VARCHAR(100),
    operation_token VARCHAR(80),
    registered_on DATE NOT NULL,
    due_on DATE NOT NULL CHECK (due_on >= registered_on),
    registered_by VARCHAR(255) NOT NULL,
    settled_on DATE CHECK (settled_on >= registered_on),
    settled_by VARCHAR(255),
    settlement_method VARCHAR(20),
    credit_payment_id BIGINT UNIQUE REFERENCES credit_payments(id) ON DELETE SET NULL,
    rejected_on DATE,
    rejected_by VARCHAR(255),
    CONSTRAINT finance_dues_source_check CHECK (
        (kind = 'RECEIVED_CHEQUE' AND account_id IS NOT NULL AND purchase_id IS NULL AND operation_token IS NOT NULL)
        OR (kind <> 'RECEIVED_CHEQUE' AND purchase_id IS NOT NULL AND account_id IS NULL)),
    UNIQUE (account_id, operation_token)
);

CREATE INDEX idx_finance_dues_pending ON finance_dues (due_on, id) WHERE settled_on IS NULL AND rejected_on IS NULL;
CREATE INDEX idx_finance_dues_settled_purchase ON finance_dues (settled_on) WHERE purchase_id IS NOT NULL AND settled_on IS NOT NULL;

CREATE TABLE finance_due_revisions (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP,
    due_id BIGINT NOT NULL REFERENCES finance_dues(id),
    previous_date DATE NOT NULL,
    new_date DATE NOT NULL,
    changed_by VARCHAR(255) NOT NULL
);

INSERT INTO permissions (name) VALUES ('FINANCE_DUE_UPDATE') ON CONFLICT (name) DO NOTHING;
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.name = 'FINANCE_DUE_UPDATE'
WHERE r.name = 'ADMIN' ON CONFLICT DO NOTHING;
