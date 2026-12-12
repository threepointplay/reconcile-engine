CREATE TEMP VIEW summary_report AS
WITH imports AS (
    SELECT
        count(*) FILTER (WHERE record_kind = 'invoice') AS invoice_count,
        count(*) FILTER (WHERE record_kind = 'payment') AS payment_count,
        count(*) FILTER (WHERE record_kind = 'invoice' AND disposition = 'accepted')
            AS accepted_invoices,
        count(*) FILTER (WHERE record_kind = 'payment' AND disposition = 'accepted')
            AS accepted_payments,
        count(*) FILTER (WHERE disposition = 'invalid') AS invalid_records,
        count(*) FILTER (WHERE disposition = 'duplicate') AS duplicate_records
    FROM classified_rows
),
duplicates AS (
    SELECT count(*) AS duplicate_groups FROM duplicate_identifiers
),
invoices AS (
    SELECT
        count(*) FILTER (WHERE status = 'settled') AS fully_settled_invoices,
        count(*) FILTER (WHERE status = 'partial') AS partially_settled_invoices,
        count(*) FILTER (WHERE status = 'overpaid') AS overpaid_invoice_groups,
        count(*) FILTER (WHERE status = 'unmatched') AS unmatched_invoices
    FROM settlements
),
payments AS (
    SELECT
        count(*) AS unresolved_payments,
        count(*) FILTER (WHERE category <> 'overpaid_payment') AS unmatched_payments,
        count(*) FILTER (WHERE category = 'overpaid_payment') AS overpaid_payments
    FROM unresolved_payments
),
confirmed AS (
    SELECT count(*) AS confirmed_payments FROM confirmed_links
),
ambiguity AS (
    SELECT count(*) AS ambiguous_records
    FROM exception_index
    WHERE category IN ('ambiguous_invoice_reference', 'ambiguous_candidates', 'normalization_collision')
),
combined AS (
    SELECT * FROM imports, duplicates, invoices, payments, confirmed, ambiguity
)
UNPIVOT combined ON COLUMNS(*) INTO NAME metric VALUE count;

CREATE TEMP VIEW matches_report AS
SELECT
    i.record_id AS invoice_id,
    p.record_id AS payment_id,
    p.invoice_reference,
    p.currency,
    i.amount_minor AS invoice_minor,
    c.payment_minor AS confirmed_payment_minor,
    c.matching_rule,
    i.source_file AS invoice_source_file,
    i.source_row AS invoice_source_row,
    p.source_file AS payment_source_file,
    p.source_row AS payment_source_row
FROM confirmed_links c
INNER JOIN accepted_invoices i ON c.invoice_source_row = i.source_row
INNER JOIN accepted_payments p ON c.payment_source_row = p.source_row;

CREATE TEMP VIEW invoice_status_report AS
SELECT
    i.record_id AS invoice_id,
    i.customer_id,
    i.event_date AS invoice_date,
    i.currency,
    s.invoice_minor,
    s.payment_count AS linked_payment_count,
    s.linked_minor AS linked_payment_minor,
    s.confirmed_minor AS confirmed_payment_minor,
    s.outstanding_minor,
    s.overpayment_minor,
    s.status,
    i.source_file,
    i.source_row
FROM settlements s
INNER JOIN accepted_invoices i ON s.invoice_source_row = i.source_row;

CREATE TEMP VIEW exceptions_report AS
SELECT
    e.category,
    CASE e.category
        WHEN 'invalid_record' THEN r.validation_error
        WHEN 'duplicate_invoice_id' THEN 'Identical rows share this invoice ID.'
        WHEN 'duplicate_payment_id' THEN 'Identical rows share this payment ID.'
        WHEN 'conflicting_invoice_id' THEN 'Different rows share this invoice ID.'
        WHEN 'conflicting_payment_id' THEN 'Different rows share this payment ID.'
        WHEN 'normalization_collision' THEN 'Distinct original IDs share one normalized ID.'
        WHEN 'unmatched_invoice' THEN 'No payment qualifies for allocation by explicit reference.'
        WHEN 'partial_invoice' THEN 'Accepted linked payments cover only part of the invoice.'
        WHEN 'overpaid_invoice' THEN 'Linked payments exceed the invoice. Allocation is pending review.'
        WHEN 'overpaid_payment' THEN 'This payment belongs to an overpaid group. Allocation is pending review.'
        WHEN 'invalid_reference' THEN 'The reference does not identify an imported invoice.'
        WHEN 'invalid_invoice_record' THEN 'The reference identifies an invoice that failed validation.'
        WHEN 'ambiguous_invoice_reference' THEN 'Multiple imported invoice rows share this identifier.'
        WHEN 'currency_mismatch' THEN 'The payment and referenced invoice have different currencies.'
        WHEN 'customer_mismatch' THEN 'The payment and referenced invoice have different customer identifiers.'
        WHEN 'review_candidate' THEN 'One invoice meets the review criteria. A reference is still required.'
        WHEN 'ambiguous_candidates' THEN 'Multiple invoices meet the review criteria.'
        WHEN 'missing_reference' THEN 'The payment has no invoice reference or qualifying candidate.'
    END AS explanation,
    r.record_kind,
    r.record_id,
    r.identifier AS normalized_id,
    r.invoice_reference,
    r.reference_key AS normalized_reference,
    r.raw_amount,
    r.raw_currency,
    r.amount_minor,
    r.validation_error,
    r.source_file,
    r.source_row,
    i.record_id AS related_invoice_id,
    i.source_file AS related_invoice_source_file,
    i.source_row AS related_invoice_source_row,
    r.raw_record
FROM exception_index e
INNER JOIN classified_rows r USING (record_kind, source_row)
LEFT JOIN accepted_invoices i ON e.invoice_source_row = i.source_row;

CREATE TEMP VIEW candidates_report AS
SELECT
    p.record_id AS payment_id,
    i.record_id AS invoice_id,
    p.currency,
    p.amount_minor,
    c.date_distance_days,
    c.candidate_count,
    p.source_file AS payment_source_file,
    p.source_row AS payment_source_row,
    i.source_file AS invoice_source_file,
    i.source_row AS invoice_source_row
FROM review_candidates c
INNER JOIN accepted_payments p ON c.payment_source_row = p.source_row
INNER JOIN accepted_invoices i ON c.invoice_source_row = i.source_row;
