-- The citizen's application fee (plan 20261208-govuk-pay-gateway, decision 2): a Delivery Manager process setting,
-- in whole pence, 1 to 100,000. NULL until a Delivery Manager sets it (Steve, 2026-12-08): nothing here invents an
-- amount, and while it is NULL a citizen cannot start a payment. Each payment freezes the amount it was started with,
-- so a change applies to payments started afterwards only.
ALTER TABLE deedpoll_process_settings
    ADD COLUMN fee_amount_pence integer
        CONSTRAINT deedpoll_process_settings_fee_amount_pence_check CHECK (fee_amount_pence BETWEEN 1 AND 100000);
