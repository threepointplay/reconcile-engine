# Clerklet Windows candidate

## Design checkpoint

Verified feature/standalone-windows at 158ea4cd, including the first directory read retry fix. Existing untracked AGENTS.md, .vscode and docs/phase-1 belong to the owner. Reviewed V3 architecture, V4 deployment and advice, Phase 4.1 plan, verification and startup investigation, the prior acceptance script, Docker launcher, packaging, processor, Angular routes and regression suites. No previous acceptance stack needed.

- Keep the Compose launcher and its workflow. Build a native WinForms entry point sharing the icon, settings validation and .NET runtime approach. One small window owns startup, reopening, backup, restore and quit. No tray or embedded browser. Scope children to a Windows job.
- Spring Boot can serve production files with a profile and explicit forwards for Angular routes. Remove the native Nginx race and wait for a real recent-workspaces read plus processor and UI readiness. Keep the existing frontend recovery. Preserve the browser origin across restarts for preferences.
- Retain PostgreSQL 17, Flyway and the production Python processor. V3 imports and V4 advice require Python. Starting it alongside Java keeps failure detection simple. Use per-user storage outside the bundle, SCRAM, Windows user protection and logical dumps. Restore into a separate database before switching. Never replace an existing cluster.
- Guard desktop HTTP separately from Docker, including Host, Origin, browser request context, private processor authentication and disabled diagnostic routes. Keep settings and usage IDs out of financial backups. Retain the separate V3 text and V4 structured-feature permissions.
- PostHog Capture v1 has a batch contract and mandatory metadata. No production configuration supplied. Use a controlled receiver, no invitation in the default package.

Next implement the native profile, lifecycle and backup. Then integrate Ask Clerklet and opt-in usage, assemble and verify an unsigned ZIP and record measurements, licensing and remaining acceptance gates. Cached PostgreSQL 17.9 needs updating. Clean Windows testing, live AI and production analytics are unverified.

## Native lifecycle checkpoint

Built the desktop Spring profile, WinForms window, restricted process job, isolated PostgreSQL bootstrap and dump/restore, and a local packaging prototype. The launcher starts production Python in isolated mode with the existing WSGI contract. Java serves static content and Angular routes. Settings travel through private process pipes. EDB 17.12 archive downloaded from get.enterprisedb.com, SHA-256 pinned in the assembler.

Initial checks found missing DuckDB version metadata, stale DirectoryInfo attributes after creation and an inherited output pipe that blocked pg_ctl completion. Corrected all three. DPAPI needs a normal user profile on this host. Ran the staged integration harness outside the sandbox against disposable data. Fresh startup, empty backup, validation, new database restore, second readiness check and shutdown succeeded. No owner data accessed.

Next check the expanded financial round trip, finish the settings UI and opt-in analytics, then build the release from fresh production outputs. ZIP, full integrated checks, abnormal shutdown, performance, notices and clean-machine testing remain open.

Expanded integration harness passed 8 checks with no failures or skips. A real synthetic sample retained its full JSONL bytes after restore and another restart. A later workspace disappeared only in the restored copy. Corrupt input was rejected, bad Host and Origin were denied, and a workspace history deep link returned Angular.

## Optional features and package checkpoint

Added Ask Clerklet in Settings and saved proposal review, V3 text disclosure and atomic provider/key reads. Standalone builds default to Off without developer credentials. Usage sharing requires explicit release configuration, a deliberate click in an imported non-sample workspace and opt-in. This build has no production token or invitation. Tested Capture v1 locally including HTTP 503, offline failure, consent, daily deduplication, withdrawal and fresh opt-in. No external provider was contacted by the app.

Maven verify passed 55 including integration and migration tests on temporary PostgreSQL 17.12 with mock advice. Initial sandbox JUnit cleanup denied access to the default temp directory. The verified run used a disposable repository temp directory. Angular passed 16 existing tests plus two targeted desktop tests. Production build and lint passed. Python passed 28 targeted checks and the Compose launcher passed six scenario groups. Both Compose configurations validate. Docker Desktop engine unavailable. No failed or skipped checks in the final runs above.

Assembled 4.2.0-rc.1 with EDB 17.12-4 checked against the published hash. The desktop HTML loads the prod stylesheet directly to avoid CSP blocking the inline loader. Next inspect .tools/standalone/extracted.log, finish GUI recovery and browser checks, document results and licensing gaps. Do not publish.

## Local evaluation checkpoint

Native lifecycle milestone 2f3a699f and optional features 48b62f48 are complete. Hardened interrupted first initialization and backup path handling before assembly. The unsigned ZIP and checksum are under dist/standalone. See [verification](verification.md) for exact artifact hashes, timing, recovery evidence, test counts, wrapper warning and pending gates.

The extracted EXE opened normally with a restricted PATH. The three launches took 31.4, 17.3 and 18.8 seconds. Verified the real setup dialog, second launch, deep link, normal and abnormal restart, unchanged sample exports, loopback listeners, disabled docs and unauthenticated processor rejection. Stopping the isolated processor produced recovery instructions. Test instances were shut down. Playwright recorded a pass for the scheduled 15 scenarios. A warning interrupted the PowerShell report and the wrapper now removes conflicting color variables. Expanded checks on the extracted runtime passed 14 of 14 including protected credentials, controlled failure, port conflict and restoration. No changes to financial calculations.

Next use the [personal acceptance checklist](verification.md#remaining-gates-and-personal-acceptance) and complete the [redistribution review](README.md#redistribution-gates). Production analytics stays unconfigured. The old acceptance stack was never restarted. Nothing pushed or published.

## RC2 planning

RC1 passed personal acceptance and remains in dist/standalone. On feature/standalone-windows, keep the browser as the normal interface. Use narrowly typed desktop requests over the supervisor's existing private pipes, with no new listener. The native process owns credentials, pickers, database selection and shutdown. V5 and V7 guard append-only history, so use reversible archive for real workspaces. Avoid idle shutdown because suspended tabs, disconnections and pending edits are indistinguishable from abandonment without ongoing tracking.

In progress: profile the isolated RC1 startup and implement supervisor coordination. Next verify the lifecycle, add browser controls, workspace management and advice presentation, then package, exercise the extracted candidate and capture actual screens. No production sharing or live advice.

## RC2 directory checkpoint

V8 adds an archive flag. Conditional row updates share the posting lock and reject stale names, states and revisions. Sample remains separate. Browser directory includes Rename, Archive and Unarchive. Maven ran 56 tests with no failures or skips including the new directory regression, and the production frontend built. Browser exercise is pending.

RC1 profile on disposable data measured 17.2 s repeat startup, of which 16.2 s was in the workspace wait. Hibernate on the sole read-only V3 view took about 5 s. Deferred boot still took roughly 17 s. Next measure a focused change to read the same view using the surrounding Spring JDBC code and verify the desktop bridge.

## RC2 supervisor checkpoint

Directory commit 7c807c65. The same run_overview view now uses Spring JDBC in RunQueries, avoiding initialization of an ORM for three reads. Maven verify passed 56/56 with PostgreSQL and offline mock. Desktop session capability and gate, staged restore to a new origin, protected settings, startup indication, hide/tray fallback, and bounded Windows end-session handling implemented. Launcher build passed with warnings treated as errors. Native services passed 16/16 on the test runtime, including rejection of unauthorized commands and paused writes, unchanged restored export, protected settings and restart.

Next wire browser UX to these capabilities, then exercise the actual packaged EXE. Native forms, full browser exchange and Windows session messages still need qualification.

## Browser and staged interruption checkpoint

Implemented Menu, Settings with write-only key replacement, native pickers, restore confirmation with prior backup, About and quit. Added the optional mode-only read for Compose and desktop. A stale offline request cannot invoke a live provider. Draft warning covers manual allocations. A foreground connection check distinguishes an interruption from an accepted quit. Active tabs exchange state changes without background heartbeats.

Staged Edge tests passed keyboard/focus, credential save and removal using only a dummy key, workspace lifecycle, disabled and simulated ambiguous advice. Windows Save and Open used different dialog IDs. After fixing test automation, the first restore reproduced a 403 on the new port despite exact export recovery. Added a one-use restored-document allowance restricted to top-level navigation. Repeated with forced termination during initdb, no orphaned processes, successful setup retry, browser backup, later edit, pre-restore backup, restore and matching JSONL. Old tab retired and two-tab quit confirmed with process exit. Python targeted tests passed 19/19. Angular 18/18 passed before a further reconnect test. Lint findings corrected.

Next build RC2, test extracted lifecycle and verify the actual release evidence. Test the V7 upgrade on disposable data and record measured resource use and remaining gates.

## Assembly checkpoint

Local implementation commit b66b8405. Final Angular tests passed 19/19 and lint passed. Compose config validated for both manifests. Docker Desktop's engine pipe was unavailable. Packaged in dist/standalone and extracted in .tools/standalone/Extracted RC2 with the wrapper's individual commands. No execution policy changes. ZIP SHA-256 1af4ca91f60bd8c7c1058f432919aa9c110e9b5c6fd3f677a39e391e1c94e6db. RC1 retained.

Current work is the extracted EXE performance and recovery run and focused browser tests. Next check file contents and V7 upgrade, capture final screens and finish verification notes.

## RC2 local acceptance handoff

RC2 is built, extracted and checked. See [the verification record, gallery and acceptance checklist](rc2.md). All 1,632 entries matched and the RC1 checksum remains unchanged. Measured first / repeat / post-crash startup 25.98 / 11.69 / 12.16 s and idle private memory 383.7 MiB. The native harness passed 17/17. The extracted GUI workflow passed with the real native pickers and synthetic data. A WinForms host exercised tray actions. Nine focused Playwright cases passed across the initial run and one selector correction and rerun. The populated RC1 upgrade produced a pre-upgrade backup and unchanged JSONL. The same checks passed after simulated end-session and restart. No test supervisor or local server remains.

The next step is personal acceptance of the changed areas, then separate public qualification. Windows Explorer interaction, real shutdown and power loss, fresh-machine tests, running Compose, live services and distribution rights remain open as detailed in the verification record. Nothing merged, pushed, signed or published.
