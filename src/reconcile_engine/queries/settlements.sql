-- Executed as both the production settlement query and an EXPLAIN ANALYZE example.
WITH linked_groups AS (
    SELECT invoice_source_row, count(*) AS payment_count, sum(payment_minor) AS linked_minor
    FROM payment_routes
    WHERE route = 'linked'
    GROUP BY invoice_source_row
),
invoice_balances AS (
    SELECT i.source_row AS invoice_source_row, i.amount_minor AS invoice_minor,
           g.payment_count, g.linked_minor
    FROM accepted_invoices i
    INNER JOIN linked_groups g ON i.source_row = g.invoice_source_row

    UNION ALL

    SELECT i.source_row, i.amount_minor, 0, 0
    FROM accepted_invoices i
    ANTI JOIN linked_groups g ON i.source_row = g.invoice_source_row
),
classified AS (
    SELECT *,
        CASE
            WHEN linked_minor = 0 THEN 'unmatched'
            WHEN linked_minor < invoice_minor THEN 'partial'
            WHEN linked_minor = invoice_minor THEN 'settled'
            ELSE 'overpaid'
        END AS status
    FROM invoice_balances
)
SELECT *,
    CASE WHEN status = 'overpaid' THEN 0 ELSE linked_minor END AS confirmed_minor,
    CASE WHEN status <> 'overpaid' THEN invoice_minor - linked_minor END AS outstanding_minor,
    greatest(linked_minor - invoice_minor, 0) AS overpayment_minor
FROM classified;
