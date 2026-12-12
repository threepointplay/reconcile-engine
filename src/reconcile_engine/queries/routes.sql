CREATE TEMP TABLE payment_routes AS
WITH invoice_directory AS (
    SELECT identifier, count(*) AS row_count, max(disposition) AS disposition
    FROM classified_rows
    WHERE record_kind = 'invoice' AND identifier IS NOT NULL
    GROUP BY identifier
)
SELECT
    p.source_row AS payment_source_row,
    i.source_row AS invoice_source_row,
    p.amount_minor AS payment_minor,
    CASE
        WHEN p.reference_key IS NULL THEN 'missing_reference'
        WHEN d.identifier IS NULL THEN 'invalid_reference'
        WHEN d.row_count > 1 THEN 'ambiguous_invoice_reference'
        WHEN d.disposition = 'invalid' THEN 'invalid_invoice_record'
        WHEN p.currency <> i.currency THEN 'currency_mismatch'
        -- A missing payment customer still permits an otherwise eligible link.
        WHEN p.customer_key <> i.customer_key THEN 'customer_mismatch'
        ELSE 'linked'
    END AS route
FROM accepted_payments p
LEFT JOIN invoice_directory d ON p.reference_key = d.identifier
LEFT JOIN accepted_invoices i ON p.reference_key = i.identifier;
