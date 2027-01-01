# Clerklet 4.1 acceptance record

[Design and inventory](design.md) · [Checkpoint](progress.md) · [Customer guide](../clerklet.md) · [Baseline](../phase-3-4/README.md)

## Native Windows acceptance

These commands use the prepared local development copy on this machine, on feature/phase-3-4-clerklet. The helper, cached dependencies, built frontend, JAR, password and private test data are ignored local files. A new checkout needs its own [native development setup](../v4-deployment.md#native-development). This is a test build with no installer or startup service.

Start in PowerShell and wait for readiness.

```powershell
Set-Location 'E:\Work\Repositories\reconcile-engine'
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\.tools\p41-acceptance\ux\clerklet.ps1 start
```

Open [Clerklet locally](http://127.0.0.1:21645/). Use the synthetic `invoices.csv` and `payments.csv` in `.tools\p41-acceptance\ux`. Try `mapped-invoices.csv` in place of the standard invoice file in another workspace. Keep real books separate. Only this local copy's PostgreSQL cluster is used. The old Phase 3–4 data stays under its own directory. This helper uses loopback Nginx on 21645, Java on 21646, Python with advice off on 21647 and PostgreSQL on 21648.

After saving, let any pending work finish and stop the stack in PowerShell.

```powershell
Set-Location 'E:\Work\Repositories\reconcile-engine'
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\.tools\p41-acceptance\ux\clerklet.ps1 stop
```

Closing the browser leaves the processes running. Stop closes Nginx, terminates the helper's tracked Java and Python processes and shuts PostgreSQL down in fast mode. Start reuses the test data. Neither command updates system policy. If startup fails, check the local logs in the helper directory. Keep the data directory intact.

## Try it yourself

1. Start a workspace and import both files. Run matching with automatic references enabled. Expect CAD 120 and USD 35 posted, with three remaining review items.
2. Check Maple's CAD 80 against INV-41. Use **Review match**, check the before and after figures, enter a reviewer and reason, then confirm. Compare Cedar's two CAD 40 choices. For this synthetic exercise assume the customer specified INV-43. Verify that line before confirming. The name should remain editable and the reason should start empty.
3. For Harbour PAY-42, check that **Match manually** shows no open CAD invoice. Choose **Leave unapplied**, select a reason and save. Verify Review complete, CAD 240 of 255 allocated (94.1%), CAD 15 unapplied and CAD 40 of invoices outstanding. Check USD separately. Download the summary and payments CSVs.
4. Open **History → Decisions**, follow PAY-42 to its balance, then reopen from Reviewed payments. Verify the reason, date and reviewer in history. Leave it again. Restart and use Continue. Repeat matching without changing the files and check the decision stays in force. Then import an invoice for Harbour in CAD under the original source. Check that the payment returns to Review.
5. Try review-only matching in a new workspace, preview a split and reverse one committed group. Check its original report. Repeat with a competing edit in another tab. Try keyboard-only use, 200% browser zoom and a screen reader. Confirm that disabled advice leaves the evidence and controls usable.

For an independent trial, supply only the files, the Cedar remittance and the instruction to retain the overpayment. Ask the participant to reconcile, explain remaining money and debt, export a report and find how to reopen a decision. Record pauses, mistakes, accidental postings, assistance and elapsed time. No five-minute or ease-of-use claim follows from automation.

## Capability and workflow comparison

| Verified path | Phase 3–4 | 4.1 |
| --- | --- | --- |
| Directory | Recent list beside creation | Continue with live status, other workspaces, secondary New workspace and isolated sample |
| Paired standard import to matching | Three action clicks | Three on first launch. One more to reveal creation when returning. No routine source entry |
| Mapped Maple through manual posting and receipt | Six action clicks and ten other inputs | Six actions, two files, five mapping choices and three text fields. Known payment, selected invoice and editable amount visible without the general editor |
| Harbour after paying INV-42 | Dismissal could only close saved evidence | Two actions from the selected payment, plus one reason choice with reviewer remembered. Reopen from reviewed items without a financial reversal |
| Repeat attribution | Lost on workspace exit | Last committed name per workspace in this browser. Fresh reasons required. No authentication claim |
| Review | Group queue, filters, search, proposals, manual, dismissal and optional advice | Retained. Clear alternatives, direct preview, separate payment decision, history and secondary ranking. Search accepts both category codes and displayed terms |
| Advanced allocation | Available-balance paging, independent and grouped lines | Same validations, split, many-to-one and many-to-many posting. Extra disclosure from the focused editor. Standalone Manual allocation remains accessible |
| Controls and evidence | Currency registers, totals, history, reversals, rejected imports, V3 and technical downloads | Retained. Payment history appears in Decisions, payment detail and workspace JSONL. Current work CSV lists active conditions. Payments and summary CSVs keep all balances |

Clicks count buttons, links and disclosures in the Edge scenarios, excluding typing, file assignment, option selection, scrolling and waiting. The six Maple actions are Start reconciliation, Import both files, Match payments, Match manually, Preview balances and Confirm allocation group. The original Phase 1 path used 13 clicks to post and 15 to inspect. No preview or confirmation was removed.

## Payment review contract

V7 adds only `workspace_payment_review`, a payment and currency foreign key, history indexes and the existing immutability trigger. Prior `workspace_review` requires a saved exception and its decisions affect a whole historical case. A current payment may have no saved case or share a group. No prior dismissal is converted. No ledger or matching algorithm is replaced.

All routes below are relative to `/api/v4/workspaces/{workspace}`.

- `GET /current-work` adds paymentContexts and reviewComplete. Active counts exclude only covered payments and exclude proposals requiring those payments. Review totals include payment events. Actionable, assessed payments with a positive balance get a token. Blocked references, integrity issues and unassessed work never receive a clearance decision.
- `POST /payments/{payment}/reviews` accepts requestId, token, LEAVE or REOPEN action, actor and reason. It locks the workspace, checks for exact replay, rebuilds evidence and writes only a review event. The last event ID participates in freshness. A changed or invalid decision returns a conflict. No financial revision increment or change to either control equation follows.
- The latest LEAVE applies while the payment amount, payment activity, compatible customer and currency invoice portfolio, category and relevant deterministic allocation lines still agree. Portfolio evidence includes invoice identities, balances and activity across sources because manual matching can use these compatible invoices. Counts include reversed activity to detect a balance changing back. Changes elsewhere, duplicates, revision increments and equivalent matching runs do not by themselves reopen work. A changed projection reactivates work on read and preserves the original decision. Only explicit decisions append history. After Leave, automatic references require review for that payment even if later reopened.
- `GET /payment-reviews` pages history, optionally by payment. `GET /payments/{payment}/invoices` pages compatible open invoices. `GET /sources` returns established record sources. The last successful browser source is reused only if still known. With several sources and no recognized preference, choose explicitly. Mappings and drafts remain in memory.
- Allocation previews include paymentReviewVersion. Send it with manual and proposal confirmations. The latest sequence among affected payments is checked alongside financial revision under lock. Before any payment decision, omitted versions still work. An outdated caller must re-preview and supply the version for affected payments. Existing replay identity is retained when the field is absent.
- Review completion requires valid controls, actual payments, complete live assessment, no remaining active conditions, no reported matching limit and coverage of every positive payment by a current Leave. Outstanding invoices do not block it. Financial progress remains allocated divided by received per currency, truncated to tenths for display. A stale run is distinct from a fresh current assessment.

## Optional advice

**Optional advice on these matches** remains a disclosure beside saved, open suggestions. Opening the disclosure made zero advice requests. Explicitly requesting a ranking produced a simulated recommendation on Maple and abstention for equally supported alternatives. Eligibility is checked on both sides of the processor call, excluding held lines. A disabled request showed the disabled state and the operator could finish normally. No advice posted money. The existing preview, reason, explicit confirmation and server validation still applied. Python exercises invalid aliases, extra fields, changed evidence, provider failures and disabled or missing configuration. See [provider settings and payload](../v4-advisory.md). No live endpoint, key or third-party request was used. Live compatibility, model quality and latency remain unverified here.

## Screens

Full-page Edge captures use synthetic data. The main viewport was 1366 × 768. The first visual pass put the primary proposal action below the fold and used a full-width radio input. Compact single-line evidence and a properly sized radio fixed those. On larger screens the currencies now sit side by side. The residual export action was checked in the laptop viewport. Narrow screens stack content.

| Moment | Screens |
| --- | --- |
| Directory | [First launch](launch.png) · [Continue](returning.png) |
| Import | [Initial](import.png) · [Source](source.png) · [Mapping](mapping.png) · [Invalid file](invalid.png) · [Conflict](conflict.png) |
| Matching | [Automatic](matched.png) · [Review only](review-only.png) · [Suggested match](review.png) · [Cedar alternatives](cedar.png) · [Optional ranking](advice.png) |
| Manual | [Eligible](manual.png) · [No outstanding invoices](no-invoices.png) · [Multi-line](split.png) · [Preview](preview.png) · [Stale preview](stale.png) |
| Review | [Overpayment](overpayment.png) · [Leave](leave.png) · [Stale decision](stale-decision.png) · [Decisions](decisions.png) · [Reopen](reopen.png) |
| Results | [Residual balances](residual.png) · [Overview](overview-residual.png) · [Fully allocated](complete.png) · [Reversal](reversal.png) · [Export](export.png) · [Narrow](narrow.png) |


## Regression evidence

| Final suite | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| Python pytest | 107 | 0 | 0 |
| Java, including PostgreSQL integration, Maven verify | 53 | 0 | 0 |
| Angular | 13 | 0 | 0 |
| .NET launcher checks | 6 | 0 | 0 |
| Playwright in Edge with offline simulated rankings | 15 | 0 | 0 |
| Total | 194 | 0 | 0 |

Three of the same Edge scenarios also passed with the processor set to off. No live provider was contacted. Production build, type checks, ESLint, Prettier and Spotless passed. During development the new browser checks needed a more specific reason selector and a unique receipt. An intermediate integrated run passed 12 of 15. Two locators also selected help text and one assertion expected disabled advice from a mock processor. Targeting the links by role and matching the assertion mode to the running service resolved these failures. The final rerun exercised all 15 scenarios. Browser coverage includes keyboard input, narrow layout, interrupted submissions, preview conflicts, grouped decisions, CSV values and formula protection, sample isolation and legacy runs.

- On a populated synthetic V6 database the V7 upgrade preserved controls, workspace JSONL and the historical run JSONL byte for byte. A separate new database exercised migrations from scratch.
- After a full native stack restart, five payment decisions and review completion persisted. SHA-256 comparisons matched across restart for payment review history, the payments CSV, workspace JSONL and the original run export.
- The Harbour fixture changed from one active issue to zero on Leave with the same control amounts. Both CSV reports retained CAD 15 unapplied. CAD 40 remained outstanding and USD 35 of 35 remained allocated. Integration tests cover stale decisions, replay, related invoices, reversals, unrelated changes and blocked evidence.
- The separate personal acceptance instance served the application at HTTP 200, returned an empty directory, passed backend and processor health checks and accepted PostgreSQL connections. Its JAR and frontend index matched the verification copy. Both stacks were stopped and the local ports checked.

## Scope and follow-up

Use synthetic workspaces for personal acceptance before considering packaging. The native helper and screenshots do not qualify an installer, a clean Windows machine or the Docker deployment. No Docker daemon, live model, production data, assistive technology or independent participant trial was used. Check browser zoom, screen reader announcements, realistic record volumes and shared-computer reviewer attribution during acceptance. Local browser preferences can be cleared. A reviewed payment needs human attention for future allocations even when a new invoice carries an exact reference. Browser clients integrating directly with the API need to handle the preview version after a review decision.

Local milestones on feature/phase-3-4-clerklet follow baseline `84ce1be5`. The [progress log](progress.md) records the sequence. Use `git log --oneline 84ce1be5..HEAD` for the complete local history including this report.
