CREATE TEMP VIEW exception_index AS
WITH candidate_counts AS (
    SELECT payment_source_row, max(candidate_count) AS candidate_count
    FROM review_candidates
    GROUP BY payment_source_row
),
payment_exceptions AS (
    SELECT
        'payment' AS record_kind,
        u.payment_source_row AS source_row,
        u.invoice_source_row,
        CASE
            WHEN c.candidate_count > 1 THEN 'ambiguous_candidates'
            WHEN c.candidate_count = 1 THEN 'review_candidate'
            ELSE u.category
        END AS category
    FROM unresolved_payments u
    LEFT JOIN candidate_counts c USING (payment_source_row)
)
SELECT
    record_kind, source_row, NULL::BIGINT AS invoice_source_row,
    coalesce(duplicate_category, 'invalid_record') AS category
FROM classified_rows
WHERE disposition <> 'accepted'

UNION ALL

SELECT 'invoice', invoice_source_row, NULL::BIGINT, status || '_invoice'
FROM settlements
WHERE status <> 'settled'

UNION ALL

SELECT * FROM payment_exceptions;

CREATE TEMP TABLE financial_controls AS
WITH raw_imports AS (
    SELECT
        record_kind,
        currency,
        count(*) AS raw_records,
        count(amount_minor) AS raw_quantified_records,
        count(*) FILTER (WHERE amount_minor IS NULL) AS raw_unquantified_records,
        sum(amount_minor) AS raw_minor
    FROM source_rows
    GROUP BY record_kind, currency
),
dispositions AS (
    SELECT
        record_kind,
        currency,
        count(*) FILTER (WHERE disposition = 'accepted') AS accepted_records,
        count(*) FILTER (WHERE disposition = 'invalid') AS invalid_records,
        count(*) FILTER (WHERE disposition = 'duplicate') AS duplicate_records,
        coalesce(sum(amount_minor) FILTER (WHERE disposition = 'accepted'), 0) AS accepted_minor,
        coalesce(sum(amount_minor) FILTER (WHERE disposition = 'invalid'), 0) AS invalid_minor,
        coalesce(sum(amount_minor) FILTER (WHERE disposition = 'duplicate'), 0) AS duplicate_minor
    FROM classified_rows
    GROUP BY record_kind, currency
),
payment_controls AS (
    SELECT p.currency,
        count(*) FILTER (WHERE c.payment_source_row IS NOT NULL) AS confirmed_records,
        count(*) FILTER (WHERE u.payment_source_row IS NOT NULL) AS unresolved_records,
        coalesce(sum(c.payment_minor), 0) AS confirmed_minor,
        coalesce(sum(u.payment_minor), 0) AS unresolved_minor
    FROM accepted_payments p
    LEFT JOIN confirmed_links c ON p.source_row = c.payment_source_row
    LEFT JOIN unresolved_payments u ON p.source_row = u.payment_source_row
    GROUP BY p.currency
)
SELECT coalesce(r.record_kind, d.record_kind) AS record_kind,
    coalesce(r.currency, d.currency) AS currency,
    r.* EXCLUDE (record_kind, currency), d.* EXCLUDE (record_kind, currency),
    CASE WHEN r.record_kind = 'payment' THEN coalesce(p.confirmed_records, 0) END
        AS confirmed_records,
    CASE WHEN r.record_kind = 'payment' THEN coalesce(p.unresolved_records, 0) END
        AS unresolved_records,
    CASE WHEN r.record_kind = 'payment' THEN coalesce(p.confirmed_minor, 0) END
        AS confirmed_minor,
    CASE WHEN r.record_kind = 'payment' THEN coalesce(p.unresolved_minor, 0) END
        AS unresolved_minor
FROM raw_imports r
FULL OUTER JOIN dispositions d
    ON r.record_kind = d.record_kind AND r.currency IS NOT DISTINCT FROM d.currency
LEFT JOIN payment_controls p ON r.record_kind = 'payment' AND r.currency = p.currency;
