# Getting started with Clerklet

**Reconciliation made simple.** Free, private invoice and payment reconciliation.

[Windows quick start and recovery](../deploy/standalone/Start%20here.txt) · [Launch from source](../README.md#launch-clerklet) · [Docker backup and restore](v4-deployment.md#back-up-and-restore)

## Open your books

Give your workspace a name, such as your business name, then choose **Start reconciliation**. Next time choose **Continue** to reopen the last workspace on this browser. Pick another from **Recent workspaces**, or choose **New workspace**. Use one workspace per set of books. **Open sample workspace** uses separate records. Changes to the sample stay there.

![First launch](phase-4-1/launch.png)

For the standalone Windows evaluation build, extract the entire ZIP and double-click **Clerklet.exe**. Keep the small window open and use **Quit Clerklet** when finished. [Windows quick start and backup instructions](../deploy/standalone/Start%20here.txt)

In a Clerklet Docker package, extract the whole folder and run **Clerklet.exe → Start Application** with Docker Desktop running. Use **Stop Application** to stop services. Closing the Docker launcher leaves them running. Earlier packages show the old interface.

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

- Keep each invoice number and payment ID unique and stable. Under **Advanced import options**, keep **Source** the same for related files and future exports. Clerklet starts with books, reuses an established source or asks you to choose when several are in use and this browser has no saved choice. Changing it can make a repeat look like a new record.
- Use original totals. Clerklet accounts for payments already applied. Use positive amounts with up to two decimal places, CAD or USD, and dates in YYYY-MM-DD format.
- Payments can omit the customer or invoice reference. Missing information can require manual review. Separate multiple invoice references with semicolons.
- Standard headings are recognized automatically. For custom headings, pair each required field with a different column. Check sample values and optional fields. Verified choices can be reused with the same headings, source and file type while you keep this workspace open.

![Checking the headings of two files](phase-4-1/mapping.png)

**Import both files** saves each independently. If one needs correcting, check the result on each side. Replace only the failed file. Identical records are skipped. Changed details under an existing ID reject the entire file. Check the original in **History → Imports**. A preview alone saves nothing. **Record rejected batch** deliberately keeps rejected evidence visible in Review, even after a corrected import.

## Match and review

When both sides are ready, check **Apply eligible invoice references automatically**. With this on, **Match payments** can immediately apply eligible references without another confirmation. Other suggestions require review. Uncheck it for review only. Open the date window to adjust how far apart the dates can be. You can come back through Overview at any time.

![Reviewing a payment and invoice together](phase-4-1/review.png)

Compare the customer, amounts, dates and references with your bank records. If several invoices fit, check the alternatives before choosing.

- Choose **Review match** for a balance preview. Check **Reviewed by**, enter a specific review reason and confirm the intended match. Clerklet remembers the last saved name in this browser for this workspace. This editable name does not authenticate you. Always check whose name will be recorded.
- Use **Not the right match** with your name and reason to reject a suggestion. **Other review options → Close saved case** closes the saved matching evidence only. Both keep unallocated money and source issues visible.
- **Match manually** starts with the selected payment and shows open invoices for its customer and currency when known. Choose an invoice and amount. **Search other invoices** opens the full editor. **Split or use multiple payments** opens the same editor with the existing line. Use **Add line** for each additional pair. The whole group is previewed and confirmed together. Customer and currency restrictions still apply.
- After saving, check the receipt. A partial payment stays visible. If another person changes the balances, check the updated records and preview again. If the connection fails, check History before starting a different action. Retrying an unchanged submission from the same screen reuses its request.
- A draft is temporary. Leaving the workspace or reloading clears unsaved input. If you return to the same payment with unchanged evidence, Clerklet can restore a draft within the open workspace. Confirmations always require a preview.

### When there is no suitable invoice

Choose **Leave unapplied** on an eligible payment. For a group, select the individual payment first. Check the name, choose a reason or write your own, then **Save review**. The full remaining amount is still available. No money is applied, refunded or written off.

![A reviewed overpayment](phase-4-1/leave.png)

Open **Review → Reviewed payments** to check a decision or **Reopen review**. Record why and confirm. **History → Decisions** and the payment in **Balances** retain the earlier entries. A change such as a new invoice for the same customer in that currency, a changed balance or a reversal can bring work back automatically. Check the payment yourself before reapplying it. Clerklet keeps it out of automatic posting after a Leave decision.

Blocked references, missing evidence, unassessed items and rejected imports remain visible. Check the original payment or file and obtain the missing information. There is no clearance action for a recorded rejected batch.

### Optional second opinion

On Windows, choose **Settings → Set up Ask Clerklet**. On an eligible saved suggestion, expand **Need a second pair of eyes? Ask Clerklet**. Read the disclosure before choosing **Ask Clerklet**. It can suggest an order, abstain or be unavailable. In live mode that request sends match labels, evidence types, line counts and day gaps to the configured provider. You decide what to apply after checking the evidence and preview. Ordinary review, export and allocation work offline with advice disabled.

## Read the result and correct a mistake

**Review complete** means there are no remaining payment or evidence issues to review. You may still have money available to apply and customers who owe you money. Those balances stay on your reports.

![Review complete with money still available](phase-4-1/residual.png)

The percentage measures received payment value allocated in **one currency**. Even at 100%, invoices may be unpaid or source problems may remain. Open a total to see the corresponding records. **Balances** lets you search by number or customer, filter open, partial and closed records, and inspect history. **Review** includes blocked items and records that matching could not assess.

To undo an allocation, open the group in **History → Allocations** and select **Reverse allocation**. Check each restored payment and invoice balance. Enter your name and reason and confirm once. Reversal affects every line of that group. Other transactions remain in place. Return to Review for reopened items. The original entry stays in History.

## Take a report home

**Export** offers current invoice and payment balances, the allocation history, payments to review and a summary by currency. Each download is a fresh read. Reversals are negative changes. A record can appear under several review issues, so use the summary for totals. Import long identifiers and unusually large amounts as text in spreadsheets. Formula-like text has a protective leading apostrophe. Original files in History are unchanged, so check their source before opening.

**History → Matching** keeps dated original reports. Technical downloads include workspace JSONL and review status JSON. None can restore your books. Keep these files private. Before upgrades choose **Back up your work** in the standalone window or follow the [Docker backup and restoration steps](v4-deployment.md#back-up-and-restore). If the application cannot open your data, keep your data folder or database volume intact.
