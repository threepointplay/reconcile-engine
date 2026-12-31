# Getting started with Clerklet

**Reconciliation made simple.** Free, private invoice and payment reconciliation.

[Launch from source](../README.md#launch-clerklet) · [Back up or restore](v4-deployment.md#back-up-and-restore)

## Open your books

Give your workspace a name, such as your business name, then choose **Start reconciliation**. Next time, open it from the list, ordered by recent activity. Use one workspace per set of books. **Open sample workspace** uses separate records. Changes to the sample stay there.

![First launch](phase-3-4/launch.png)

The current source build uses Docker. In a Clerklet Docker package, extract the whole folder and run **Clerklet.exe → Start Application** with Docker Desktop running. Use **Stop Application** to stop services. Closing a window leaves them running. Earlier packages show the old interface.

## Import one file or both

Drop the CSV onto Invoices or Payments, or use **Choose a CSV file**. Each file can contain up to 10,000 rows and 2 MiB. Use a comma-separated UTF-8 file with a heading row. Examples for the same customer follow.

```csv
invoice_id,customer_id,invoice_date,amount,currency
INV-41,Maple,2026-10-01,80.00,CAD
```

```csv
payment_id,customer_id,payment_date,amount,currency,invoice_reference
PAY-41,Maple,2026-10-05,80.00,CAD,
```

- Keep each invoice number and payment ID unique and stable. Keep **Source** the same for related files and future exports. Changing it can make a repeat look like a new record.
- Use original totals. Clerklet accounts for payments already applied. Use positive amounts with up to two decimal places, CAD or USD, and dates in YYYY-MM-DD format.
- Payments can omit the customer or invoice reference. Missing information can require manual review. Separate multiple invoice references with semicolons.
- Standard headings are recognized automatically. For custom headings, pair each required field with a different column. Check sample values and optional fields. Verified choices can be reused with the same headings, source and file type while you keep this workspace open.

![Checking the headings of two files](phase-3-4/mapping.png)

**Import both files** saves each independently. If one needs correcting, check the result on each side. Replace only the failed file. Identical records are skipped. Changed details under an existing ID reject the entire file. Check the original in **History → Imports**. A preview alone saves nothing. **Record rejected batch** deliberately keeps rejected evidence visible in Review, even after a corrected import.

## Match and review

When both sides are ready, check **Apply eligible invoice references automatically**. With this on, **Match payments** can immediately apply eligible references without another confirmation. Other suggestions require review. Uncheck it for review only. Open the date window to adjust how far apart the dates can be. You can come back through Overview at any time.

![Reviewing a payment and invoice together](phase-3-4/review.png)

Compare the customer, amounts, dates and references with the bank advice. If there are several possibilities, check the lines for each. Optional advice in **Other review options** cannot post payments. Leave it disabled for local work. Live advice sends matching features to the configured provider.

- **Preview proposal** shows what would remain. Enter your operator name and a specific reason, then confirm only the intended proposal. Rejecting or dismissing a suggestion leaves any money and source issues visible.
- **Enter manual allocation** lets you adjust the amount, search open records or add lines for splits. Preview the whole group and check every balance before confirming. Never guess where surplus cash belongs. Leave the excess unapplied until you have instructions.
- After saving, check the receipt. A partial payment stays visible. If another person changes the balances, check the updated records and preview again. If the connection fails, check History before starting a different action. Retrying an unchanged submission from the same screen reuses its request.
- A draft is temporary. Leaving the workspace or reloading clears unsaved input. If you return to the same payment with unchanged evidence, Clerklet can restore a draft within the open workspace. Confirmations always require a preview.

## Read the result and correct a mistake

The percentage measures received payment value allocated in **one currency**. Even at 100%, invoices may be unpaid or source problems may remain. Open a total to see the corresponding records. **Balances** lets you search by number or customer, filter open, partial and closed records, and inspect history. **Review** includes blocked items and records that matching could not assess.

To undo an allocation, open the group in **History → Allocations** and select **Reverse allocation**. Check each restored payment and invoice balance. Enter your name and reason and confirm once. Reversal affects every line of that group. Other transactions remain in place. Return to Review for reopened items. The original entry stays in History.

## Take a report home

**Export** offers current invoice and payment balances, the allocation history, current work and a summary by currency. Each download is a fresh read. Reversals are negative changes. A record can appear under several review issues, so use the summary for totals. Import long identifiers and unusually large amounts as text in spreadsheets. Formula-like text has a protective leading apostrophe. Original files in History are unchanged, so check their source before opening.

**History → Matching** keeps dated original reports. Technical downloads include workspace JSONL and current work JSON. None can restore your books. Keep these files private and follow the [backup and restoration steps](v4-deployment.md#back-up-and-restore) before upgrades. If the application cannot open your data, keep the database volume intact and check [startup and recovery guidance](v4-deployment.md#verify-and-troubleshoot).
