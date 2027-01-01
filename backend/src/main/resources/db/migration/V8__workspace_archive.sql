-- Archiving affects directory membership only. Financial history stays append-only.
ALTER TABLE reconciliation_workspace ADD COLUMN archived boolean NOT NULL DEFAULT false;
