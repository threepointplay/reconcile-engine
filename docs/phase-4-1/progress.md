# Phase 4.1 checkpoint

1. Inventory and design complete. See [plan](design.md). Branch and baseline checked. Existing untracked editor, instructions and audit files excluded. Previous native test stack on 19645–19648 reserved for the owner. New synthetic stack under ignored .tools/p41 on 20645–20648.
2. Next implement and test append-only Leave and Reopen events with material evidence checks.
3–8. Pending authoritative completion, directory and imports, review language and attribution, contextual editor, motion and integrated regression with screenshots. No live provider or release testing planned.

## Backend checkpoint

2–3. Added V7 immutable payment decisions, lock and request replay, contextual evidence, payment-scoped preview freshness, read-only source and eligible invoice queries, current-work completion and workspace JSONL history. Positive balances and financial revision stay unchanged. Once a payment has a Leave decision its explicit references require review even after reopening. This conservatively protects against automatic reapplication. Only assessed actionable payments qualify. Blocked reference issues and rejected evidence remain visible.

Offline Maven verify and Spotless passed, 52 tests with zero failures or skips. Populated the V6 synthetic sample and upgraded it to V7. Workspace JSONL, original run JSONL and controls had identical SHA-256 before and after. Next connect Angular status and preferences, then review and manual workflows.

## Workspace and review checkpoint

3–5. Added completion and export alongside unchanged per-currency progress, returning Continue with latest workspace status, advanced verified source selection, editable reviewer memory, live leave and reopen controls, register and decision history, and an optional ranking disclosure. Local preferences are scoped by workspace on this browser. No financial drafts stored persistently. Initial production build, lint and 13 Angular tests passed. Next implement the contextual manual editor, adapt browser selectors and verify the whole path.

## Manual and acceptance checkpoint

6–7. Implemented the single payment view, compatible invoice choices with paging, empty state, explicit advanced lines, retained draft handling, revised review hierarchy and reduced-motion feedback. All 12 pre-existing Edge scenarios passed with the first build. Python 107, Angular 13 and launcher 6 passed with no skips. Two new scenarios passed individually after correcting selectors for the reason select and saving receipt. Observed CAD 240/255, 15 unapplied, 40 outstanding and separate USD 35. Read-only mock ranking recommended Maple and abstained on the ambiguous sample. The live provider remains untouched.

8. In progress. Adjusted the two-currency layout to show completion higher up, tightened ranking eligibility to exclude held lines, and clarified selection in a group. Next check final-mvn.log, rebuild the test stack using backend/target/workspace.jar, compare restart hashes for the verified Harbour fixture and run Edge with advice off and mock. Preserve original .tools/p34/ux. Capture final images, finish docs and test owner startup and shutdown.


The final Java run passed all 53 tests and Spotless. Ranking now checks current eligible proposals before and after provider access, including when the saved group contains a held payment. The new advisory regression verifies abstention before contacting a provider for held cash. The offline acceptance copy is under .tools/p41-acceptance on ports 21645–21648. Next verify both local advisory modes and inspect final screenshots.

## Offline verification

The three new Edge scenarios passed with advisory off. They exercised the full acceptance fixture, a stale Leave form, custom reasons, individual group members and explicit source choice. Angular 13, production build, lint and final Prettier check passed. Verified the native acceptance helper starts an empty isolated instance at 127.0.0.1:21645 and stops it. After a complete test-stack restart, the original Harbour fixture retained five decisions and Review complete. Workspace and original run JSONL, payment reviews and payment CSV matched byte for byte. Next check final-e2e.log on the fresh finalbrowser database in mock mode and document results.

## Integrated verification

8. All 15 Edge scenarios passed on the final mock rerun. An intermediate run had two ambiguous manual link selectors and an off-mode assertion against the mock processor. The rerun targets the links by role and uses the matching test configuration. The three new scenarios also passed with advice disabled. The native test stack shut down cleanly. Ports 19645–19648, 20645–20648 and 21645–21648 are clear. Next finish the acceptance record, check screenshot references and commit documentation.

## Ready for personal acceptance

Milestones 1–8 complete. Local commits cover the plan (5b10f102), review events and API (93483677), workflow and status (82506c43), ranking eligibility (3250128f), manual editor and browser coverage (5970f424), and final regression selectors (b75fe352). See the [acceptance record](README.md) for the 28 screen captures, verification, migration checks, limitations and commands. 194 tests passed with zero failures or skips in the final suites. The live provider, Docker, independent usability and standalone deployment remain unverified here.

Next start the isolated personal copy and try the Harbour walkthrough. Wait for personal approval before beginning standalone packaging.
