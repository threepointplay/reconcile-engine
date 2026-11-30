CREATE TEMP VIEW confirmed_links AS
SELECT
    r.invoice_source_row,
    r.payment_source_row,
    r.payment_minor,
    CASE
        WHEN s.status = 'partial' THEN 'partial_reference'
        WHEN s.payment_count > 1 THEN 'split_reference'
        ELSE 'exact_reference'
    END AS matching_rule
FROM payment_routes r
INNER JOIN settlements s USING (invoice_source_row)
WHERE r.route = 'linked' AND s.status IN ('settled', 'partial');

CREATE TEMP VIEW unresolved_payments AS
SELECT r.*,
    CASE WHEN r.route = 'linked' THEN 'overpaid_payment' ELSE r.route END AS category
FROM payment_routes r
ANTI JOIN confirmed_links c USING (payment_source_row);
