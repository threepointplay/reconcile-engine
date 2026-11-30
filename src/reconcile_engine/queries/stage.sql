-- Parse a bound JSON array into typed rows without per-row INSERTs or float coercion.
CREATE TEMP TABLE source_rows AS
SELECT unnest(
    json_transform_strict($rows, '[{
        "record_kind": "VARCHAR",
        "source_file": "VARCHAR",
        "source_row": "BIGINT",
        "record_id": "VARCHAR",
        "identifier": "VARCHAR",
        "invoice_reference": "VARCHAR",
        "reference_key": "VARCHAR",
        "customer_id": "VARCHAR",
        "customer_key": "VARCHAR",
        "event_date": "DATE",
        "raw_currency": "VARCHAR",
        "currency": "VARCHAR",
        "raw_amount": "VARCHAR",
        "amount_minor": "BIGINT",
        "validation_error": "VARCHAR",
        "raw_record": "VARCHAR"
    }]'),
    recursive := true
);
