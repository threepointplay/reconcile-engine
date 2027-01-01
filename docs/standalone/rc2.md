# Clerklet 4.2.0-rc.2 for Windows x64

Unsigned local evaluation on 2027-01-01. Built from b66b8405 on feature/standalone-windows. No production telemetry, external AI calls, system-wide installation, release upload or user financial data.

- [ZIP](../../dist/standalone/Clerklet-4.2.0-rc.2-windows-x64.zip) and [checksum](../../dist/standalone/Clerklet-4.2.0-rc.2-windows-x64.zip.sha256) under dist/standalone. SHA-256 `1af4ca91f60bd8c7c1058f432919aa9c110e9b5c6fd3f677a39e391e1c94e6db`.
- [Tested executable](../../.tools/standalone/Extracted%20RC2/Clerklet-4.2.0-rc.2-windows-x64/Clerklet.exe) under .tools/standalone/Extracted RC2. SHA-256 `99a55da4916e62c4ab8e1c422304cc077ce001946e8e2eaceef03fe4086e30e2`. Keep its runtime folder alongside it.
- Compared all 1,632 ZIP entries with the extracted files. The packaging screen found no .env, user access files, provider configuration, sharing.txt, dumps, backup files, source maps, node_modules, PDBs or Python caches. Rechecked the [RC1 hash](verification.md). The binaries are local build outputs and are excluded from Git.

## What to try

Use disposable work for restore. Opening an upgraded profile in RC1 is unsupported.

1. Double-click Clerklet.exe. Check the stage message and moving indicator, then the automatic handoff. Close the browser, reopen from the notification area and try a second launch.
2. Create a workspace. Use its three dots to rename, archive and unarchive it. Confirm records remain available. The built-in sample is separate.
3. Use Menu with the keyboard. Open Settings. In the sample, choose Review and Multiple possible matches. Check the disabled setup action, try Offline demo and turn it off again.
4. Back up all work, make a recognizable test change and select the earlier file to restore. Check the date and warning, save a second copy with Back up current work, then restore. Check the later change is absent and verify balances and history.
5. Type a manual allocation without posting. Check the draft warning and cancel quit. Finish or discard the draft. Quit with two tabs open, then reopen and verify committed work. Check the notification icon and Troubleshooting on your own display.

## Screens from the Windows evaluation

| Startup | Application menu | Workspace actions |
| --- | --- | --- |
| [![Startup](rc2/startup.png)](rc2/startup.png) | [![Menu](rc2/menu.png)](rc2/menu.png) | [![Manage](rc2/workspaces.png)](rc2/workspaces.png) |
| Settings | Provider setup with a dummy key | All-workspace restore |
| [![Settings](rc2/settings.png)](rc2/settings.png) | [![Setup](rc2/setup.png)](rc2/setup.png) | [![Restore](rc2/restore.png)](rc2/restore.png) |
| Ask Clerklet collapsed | Offline demo on an ambiguous payment | Accepted quit |
| [![Collapsed](rc2/ask-collapsed.png)](rc2/ask-collapsed.png) | [![Expanded](rc2/ask-expanded.png)](rc2/ask-expanded.png) | [![Closing](rc2/closed.png)](rc2/closed.png) |

## Measurements

One comparable run of each extracted EXE on this development computer, with a disposable LOCALAPPDATA, Windows-only launcher PATH, JAVA_HOME and DOTNET_ROOT cleared, and a different working directory. The browser opened only after an authenticated processor health check, a database-backed directory read and the app HTML. No filesystem cache flush. These are observations, not performance guarantees.

| Measurement | RC1 | RC2 |
| --- | ---: | ---: |
| First launch to directory probe | 31.41 s | 25.98 s |
| Database initialization, included above | 11.42 s | 11.56 s |
| Repeat process launch after clean exit | 17.26 s | 11.69 s |
| Relaunch after forced exit | 18.79 s | 12.16 s |
| Edge navigation after readiness | 438 ms | 463 ms |
| Combined idle private memory | 434.1 MiB | 383.7 MiB |
| Combined working sets | 658.6 MiB | 603.2 MiB |
| Two quit observations | 0.69–1.96 s | 0.64–1.69 s |
| ZIP / extracted | 193.3 / 360.3 MiB | 168.8 / 332.8 MiB |

Memory sums exclude browsers. Working sets can count shared pages more than once. Private memory after reopening with sample data was 393.3 MiB. Restore temporarily runs two application servers during validation. The Edge measurement starts at navigation and excludes browser launch.

A separate RC1 repeat profile showed about 16.2 s waiting for the workspace, including about 5 s preparing Hibernate for one earlier-run view. Deferred repository bootstrap still took roughly 17 s end to end. Reading that view through the same Spring JDBC client as its other queries removed ORM initialization. All deployments use the same reads, schema and Spring transactions. The initial migration and checks remain enabled. The RC2 repeat workspace wait was about 9.45 s including JVM startup, Spring, Flyway, health checks and the first real read. Python and Java already overlap. Deferring the processor would complicate queued V3 jobs and readiness. We kept the JVM limits and database durability settings. Sub-ten-second launch remains aspirational.

## Verification and limits

- Maven verify with disposable PostgreSQL 17 and an offline processor passed 56 tests with zero failures or skips after the directory and JDBC changes. Subsequent desktop and advice changes compiled and were exercised against the packaged runtime. The targeted Python tests passed 19/19 and Ruff passed. Angular passed 19/19 and ESLint passed.
- The extracted EXE hid after startup, reused its running instance, exposed three loopback-only listeners and stopped its processes on quit. The synthetic sample export was byte-identical after both ordinary and forced exits. In a staged interruption test the launcher was terminated during initdb. No owned processes remained and the next launch completed setup.
- The native test harness with the extracted runtime passed 17/17 including host and origin restrictions, invalid session, paused writes, DPAPI, offline advice, provider failure, port conflict, corrupt file rejection, one-use restore navigation and financial recovery. A WinForms harness invoked the actual tray handlers. Troubleshooting opened, closing it hid the window with services healthy, Open ran and Quit completed. Check Explorer icon placement and double-click interaction manually.
- In Edge the privileged test tab received the equivalent launch fragment for its disposable Windows profile. Keyboard navigation, settings, replacement of a dummy key, no saved key in the response, disabled and simulated suggestions, rename, archive and unarchive passed. The browser used native Save and Open, backed up before restoring and switched to the validated copy. The previous tab cleared, the later workspace disappeared and financial JSONL matched byte for byte. Two tabs retired on accepted quit and the supervisor exited. During development a blocked cross-port navigation exposed the need for a one-use document handoff. The final run included this fix.
- Of nine targeted Playwright regressions, eight passed on the first run. The ninth clicked Next in the outgoing allocation picker before navigation completed. The network trace showed the picker requesting page two while the register was still on page one. Scoping the action to the Invoice balances region and adding a visible draft warning assertion fixed the test. Its isolated rerun passed on the same extracted build. All nine scenarios passed across those runs, none skipped. The browser's own leave prompt was not manually tested.
- A fresh disposable RC1 sample upgraded from V7 to V8 with an automatic backup. The full sample export matched before and after upgrade and again after sending WM_QUERYENDSESSION and WM_ENDSESSION directly to the test window and reopening. The log recorded a clean close. Real Windows session shutdown and abrupt loss of power have different timing and remain untested.
- Both Docker Compose configurations validated. The Docker engine pipe was unavailable. Running containers and cross-deployment transfer remain unverified.

See [architecture and distribution gates](README.md) for known limitations. Test on clean Windows installations, real sign-out, restart and power interruption before publication. No live provider or production analytics qualification. Complete component redistribution, attribution and corresponding-source reviews, decide freeware terms, and review signing and publisher trust before any public release.
