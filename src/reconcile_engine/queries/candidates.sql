-- Review only previously unmatched invoices. A candidate never enters confirmed_links.
WITH eligible AS (
    SELECT
        p.source_row AS payment_source_row,
        i.source_row AS invoice_source_row,
        abs(date_diff('day', i.event_date, p.event_date)) AS date_distance_days
    FROM unresolved_payments u
    INNER JOIN accepted_payments p ON u.payment_source_row = p.source_row
    INNER JOIN accepted_invoices i
        ON p.currency = i.currency
        AND p.amount_minor = i.amount_minor
        AND (p.customer_key IS NULL OR p.customer_key = i.customer_key)
    INNER JOIN settlements s ON i.source_row = s.invoice_source_row
    WHERE u.category = 'missing_reference' AND s.status = 'unmatched'
      AND abs(date_diff('day', i.event_date, p.event_date)) <= $review_window_days
    -- workspace limit
)
SELECT *, count(*) OVER (PARTITION BY payment_source_row) AS candidate_count
FROM eligible;
