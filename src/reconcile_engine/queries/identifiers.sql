CREATE TEMP TABLE classified_rows AS
WITH identified AS (
    SELECT
        *,
        count(*) OVER identity_group AS identifier_count,
        count(DISTINCT record_id) OVER identity_group AS original_id_count,
        count(DISTINCT raw_record) OVER identity_group AS payload_count
    FROM source_rows
    WHERE identifier IS NOT NULL
    WINDOW identity_group AS (PARTITION BY record_kind, identifier)
),
profiled AS (
    SELECT * FROM identified
    UNION ALL
    SELECT *, 0, 0, 0 FROM source_rows WHERE identifier IS NULL
)
SELECT
    *,
    CASE
        WHEN identifier_count > 1 THEN 'duplicate'
        WHEN validation_error IS NOT NULL THEN 'invalid'
        ELSE 'accepted'
    END AS disposition,
    CASE
        WHEN original_id_count > 1 THEN 'normalization_collision'
        WHEN payload_count > 1 THEN 'conflicting_' || record_kind || '_id'
        WHEN identifier_count > 1 THEN 'duplicate_' || record_kind || '_id'
    END AS duplicate_category
FROM profiled;

CREATE TEMP VIEW accepted_invoices AS
SELECT * FROM classified_rows WHERE record_kind = 'invoice' AND disposition = 'accepted';

CREATE TEMP VIEW accepted_payments AS
SELECT * FROM classified_rows WHERE record_kind = 'payment' AND disposition = 'accepted';

CREATE TEMP VIEW duplicate_identifiers AS
SELECT record_kind, identifier
FROM classified_rows
WHERE identifier IS NOT NULL
GROUP BY record_kind, identifier
HAVING count(*) > 1;
