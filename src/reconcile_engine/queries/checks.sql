-- An empty result is the only passing result. Check record identity and money independently.
WITH source_coverage AS (
    SELECT record_kind, source_row
    FROM (
        SELECT record_kind, source_row, 1 AS delta FROM source_rows
        UNION ALL
        SELECT record_kind, source_row, -1 FROM classified_rows
    ) coverage
    GROUP BY record_kind, source_row
    HAVING count(*) <> 2 OR sum(delta) <> 0
),
payment_coverage AS (
    SELECT source_row
    FROM (
        SELECT source_row, 1 AS delta FROM accepted_payments
        UNION ALL
        SELECT payment_source_row, -1 FROM confirmed_links
        UNION ALL
        SELECT payment_source_row, -1 FROM unresolved_payments
    ) coverage
    GROUP BY source_row
    HAVING count(*) <> 2 OR sum(delta) <> 0
),
invoice_coverage AS (
    SELECT source_row
    FROM (
        SELECT source_row, 1 AS delta FROM accepted_invoices
        UNION ALL
        SELECT invoice_source_row, -1 FROM settlements
    ) coverage
    GROUP BY source_row
    HAVING count(*) <> 2 OR sum(delta) <> 0
),
eligible_groups AS (
    SELECT i.source_row, count(*) AS payment_count, sum(p.amount_minor) AS linked_minor
    FROM accepted_invoices i
    INNER JOIN accepted_payments p
        ON i.identifier = p.reference_key AND i.currency = p.currency
        AND (p.customer_key IS NULL OR p.customer_key = i.customer_key)
    GROUP BY i.source_row
),
confirmed_groups AS (
    SELECT invoice_source_row, sum(payment_minor) AS confirmed_minor
    FROM confirmed_links
    GROUP BY invoice_source_row
),
invoice_balances AS (
    SELECT s.*, i.amount_minor AS original_minor,
        coalesce(e.payment_count, 0) AS expected_count,
        coalesce(e.linked_minor, 0) AS expected_linked,
        coalesce(c.confirmed_minor, 0) AS actual_confirmed
    FROM settlements s
    INNER JOIN accepted_invoices i ON s.invoice_source_row = i.source_row
    LEFT JOIN eligible_groups e ON i.source_row = e.source_row
    LEFT JOIN confirmed_groups c ON i.source_row = c.invoice_source_row
),
expected_exceptions AS (
    SELECT record_kind, source_row FROM classified_rows WHERE disposition <> 'accepted'
    UNION ALL
    SELECT 'invoice', invoice_source_row FROM settlements WHERE status <> 'settled'
    UNION ALL
    SELECT 'payment', payment_source_row FROM unresolved_payments
),
exception_coverage AS (
    SELECT record_kind, source_row
    FROM (
        SELECT record_kind, source_row, 1 AS delta FROM expected_exceptions
        UNION ALL
        SELECT record_kind, source_row, -1 FROM exception_index
    ) coverage
    GROUP BY record_kind, source_row
    HAVING count(*) <> 2 OR sum(delta) <> 0
)
SELECT 'source coverage' AS check_name, record_kind || ':' || source_row AS record_key
FROM source_coverage
UNION ALL
SELECT 'payment partition', source_row::VARCHAR FROM payment_coverage
UNION ALL
SELECT 'invoice partition', source_row::VARCHAR FROM invoice_coverage
UNION ALL
SELECT 'exception coverage', record_kind || ':' || source_row FROM exception_coverage
UNION ALL
SELECT 'accepted duplicate', r.record_kind || ':' || r.source_row
FROM classified_rows r
INNER JOIN duplicate_identifiers d USING (record_kind, identifier)
WHERE r.disposition <> 'duplicate'
UNION ALL
SELECT 'confirmed evidence', c.payment_source_row::VARCHAR
FROM confirmed_links c
LEFT JOIN accepted_payments p ON c.payment_source_row = p.source_row
LEFT JOIN accepted_invoices i ON c.invoice_source_row = i.source_row
WHERE i.source_row IS NULL OR p.source_row IS NULL OR p.reference_key IS NULL
    OR p.reference_key IS DISTINCT FROM i.identifier OR p.currency IS DISTINCT FROM i.currency
    OR (p.customer_key IS NOT NULL AND p.customer_key IS DISTINCT FROM i.customer_key)
    OR c.payment_minor IS DISTINCT FROM p.amount_minor
UNION ALL
SELECT 'unresolved amount', u.payment_source_row::VARCHAR
FROM unresolved_payments u
LEFT JOIN accepted_payments p ON u.payment_source_row = p.source_row
WHERE u.payment_minor IS DISTINCT FROM p.amount_minor
UNION ALL
SELECT 'orphan reference', r.payment_source_row::VARCHAR
FROM payment_routes r
INNER JOIN accepted_payments p ON r.payment_source_row = p.source_row
ANTI JOIN classified_rows i ON i.record_kind = 'invoice' AND p.reference_key = i.identifier
WHERE p.reference_key IS NOT NULL AND r.route <> 'invalid_reference'
UNION ALL
SELECT 'accepted input domain', record_kind || ':' || source_row
FROM classified_rows
WHERE disposition = 'accepted' AND (
    validation_error IS NOT NULL OR identifier IS NULL OR event_date IS NULL
    OR amount_minor IS NULL OR amount_minor <= 0 OR currency IS NULL OR currency NOT IN ('CAD', 'USD')
)
UNION ALL
SELECT 'invoice balance', invoice_source_row::VARCHAR
FROM invoice_balances
WHERE invoice_minor IS DISTINCT FROM original_minor
    OR payment_count IS DISTINCT FROM expected_count
    OR linked_minor IS DISTINCT FROM expected_linked
    OR confirmed_minor IS DISTINCT FROM actual_confirmed
    OR status IS DISTINCT FROM CASE
        WHEN expected_linked = 0 THEN 'unmatched'
        WHEN expected_linked < original_minor THEN 'partial'
        WHEN expected_linked = original_minor THEN 'settled'
        ELSE 'overpaid'
    END
    OR CASE WHEN status = 'overpaid' THEN
        confirmed_minor <> 0 OR outstanding_minor IS NOT NULL
        OR overpayment_minor IS DISTINCT FROM expected_linked - original_minor
    ELSE
        confirmed_minor IS DISTINCT FROM expected_linked OR overpayment_minor <> 0
        OR outstanding_minor IS DISTINCT FROM original_minor - expected_linked
    END
UNION ALL
SELECT 'financial control', record_kind || ':' || coalesce(currency, '(blank)')
FROM financial_controls
WHERE raw_records IS DISTINCT FROM accepted_records + invalid_records + duplicate_records
    OR raw_records IS DISTINCT FROM raw_quantified_records + raw_unquantified_records
    OR coalesce(raw_minor, 0) IS DISTINCT FROM accepted_minor + invalid_minor + duplicate_minor
    OR (record_kind = 'payment' AND (
        accepted_records <> confirmed_records + unresolved_records
        OR accepted_minor <> confirmed_minor + unresolved_minor
    ))
ORDER BY check_name, record_key;
