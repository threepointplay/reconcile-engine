# Workspace tour

These screens show the running V3 application with the bundled synthetic invoice and payment exports. [Run the demo](../README.md#run-the-application)

## Import and run history

![Import form with both synthetic CSVs selected and options for the candidate date window and AI recommendations](screenshots/v3-import.png)

*Import. Select the invoice and payment files, set the review window, and optionally request LLM recommendations from the configured provider.*

![Run history showing completed and failed imports and their finish times](screenshots/v3-run-history.png)

*Run history. Filter by status and reopen completed or failed imports. Each run preserves its source files and processing outcome.*

## Review and audit history

![Audit log showing the authorized USD 77.00 exact settlement, the review note, and the processing lifecycle](screenshots/v3-audit.png)

*Audit log. The operator’s note, settlement reason, and USD 77.00 allocation appear alongside the job lifecycle. The allocation is reflected in the current balances in the [overview](../README.md#the-workspace).*
