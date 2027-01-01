# Windows 4.2.0-rc.1 acceptance record

Local candidate built on Windows x64 on 2027-01-01 from feature/standalone-windows, based on 158ea4cd. This was a development computer. No clean VM, Windows reboot, machine-wide install, production credentials, actual invoices or remote release were used.

- ZIP under dist/standalone named Clerklet-4.2.0-rc.1-windows-x64.zip. SHA-256 `096594a531e8a7523f2962f3e82f5968f5d763a858e407abc378039201e41f2f`. Verified independently with Get-FileHash.
- Tested executable under .tools/standalone/Extracted RC/Clerklet-4.2.0-rc.1-windows-x64/Clerklet.exe. SHA-256 `4d110c2da26a100c2df267de7682316b3c2e2ebb1baceafbe3a1651c512c4eb4`.
- 1,631 entries, all extracted sizes match. No .env, keys, dumps, browser source maps, Python caches, PDBs, node_modules, test tree or sharing.txt found by the package screen.
- Static import inspection of packaged Windows executables, DLLs and Python extensions found no obvious non-system library name missing from the bundle. It does not prove DLL resolution on a fresh host or cover dynamically loaded libraries.
- The desktop version is independent of the backend and Compose image labels. The SDK included the then-current commit 2f3a699f in the executable's informational version while work on RC1 was still in the tree. Use the archive hash above to identify this candidate. Build a public release from a clean, approved revision.

## Measurements

One run using the real extracted executable with an isolated LOCALAPPDATA folder, an unrelated working directory, Windows-only PATH, and JAVA_HOME and DOTNET_ROOT cleared for the launcher. No manual refresh. Times are observations on this host, not performance guarantees.

| Measurement | Result |
| --- | ---: |
| ZIP | 202,659,799 bytes (193.3 MiB) |
| Extracted files | 377,768,861 bytes (360.3 MiB) |
| First process launch through successful directory probe | 31.41 s |
| Initializing data through database ready, included above | 11.42 s |
| Process restart after clean quit | 17.26 s |
| Process restart after forced launcher exit | 18.79 s |
| Fresh Edge navigation through visible workspace directory, measured separately after readiness | 438 ms |
| Idle summed working sets, excluding browser | 658.6 MiB |
| Idle summed private bytes, excluding browser | 434.1 MiB |
| Two normal shutdown observations | 1.96 s and 0.69 s |

The browser measurement starts at navigation, excluding browser process launch. Default-browser click-to-interactive was not directly instrumented. Working sets double-count shared pages. Private bytes are committed memory, not resident memory. Cold process starts did not flush Windows filesystem caches. Idle snapshot follows readiness before importing files. Java accounted for about 289 MiB private. The JVM startup and first read take most of a restart. The linked JRE is about 117 MB, backend 76 MB, Python 69 MB, PostgreSQL 63 MB and compressed launcher 52 MB. Production packaging omits the JDK tools, pgAdmin, StackBuilder, Node, frontend server and container machinery. No attempt to replace the engine or tune durability. Startup and memory remain material for a small utility.

## Evidence

| Check | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| Maven verify including 39 database integration tests and two local Capture API checks | 55 | 0 | 0 |
| Python processor, AI provider and group advice | 28 | 0 | 0 |
| Angular including two desktop privacy tests | 18 | 0 | 0 |
| Docker launcher scripted scenario groups | 6 | 0 | 0 |
| Standalone .NET checks with a copy of the extracted production runtime | 14 | 0 | 0 |
| Edge Playwright regression scenarios, advice off | 15 | 0 | 0 |

Production Angular build, lint and backend Spotless passed. The Angular privacy tests ran separately after the original 16. A sandbox JUnit cleanup failure was resolved by using a disposable project temp directory with a normal Windows account. DPAPI required that profile too. The full Java run used disposable native PostgreSQL 17.12 and mock advice. Both Compose files validated. The Docker Desktop Linux engine was unavailable so no container stack was run.

The real EXE waited for the database-backed read, signaled the existing window on second launch and listened only on three IPv4 loopback ports. Independent Edge smoke without injected Origin verified the styled directory, Settings, disabled sharing, sample opening and history reload, with no browser errors or off-origin requests observed. An exported synthetic workspace matched byte for byte after clean restart and forced launcher termination. The browser suite includes legacy processing, import, preview conflicts, posting, reversal, audit and export. It explicitly supplies Origin for direct Playwright API writes. PowerShell treated a Node color warning as an error while collecting the report, so the wrapper exited 1. Playwright's own onEnd result in frontend/test-results/.last-run.json reported passed with no failed tests. The launch report scheduled 15 tests and there were no skip directives. The disposable profile contained the expected 13 workspaces. Cleared the conflicting color settings in the script. No redundant rerun of the full suite.

Verified Windows UI Automation bounds for Open, Back up, Restore, Settings, Show logs and Quit, and the native Ask Clerklet setup triggered by the settings endpoint. The launcher detected the loss of its processor, displayed recovery instructions and quit. Unauthenticated processor health returned 403. Actuator health, Swagger UI and API docs returned 404. Host and origin failures were rejected. The port collision test preserved the unrelated listener.

The standalone harness saved a synthetic sample with partial and grouped allocations and reversal history, rejected damaged input, created a later workspace, restored the earlier dump on a new origin and compared the complete JSONL after restore and restart. The later workspace was absent in the restored database. Settings checks covered Off, local simulated abstention, protected credential round trip, unavailable loopback provider, disabling and unchanged evidence. Existing Python tests covered supported rankings, unknown aliases, invalid evidence and controlled failures. No live AI calls or production analytics. The sender was exercised against a local receiver including a 503, a closed port, exact payload, UTC rollover, restart deduplication, withdrawal and re-consent.

## Remaining gates and personal acceptance

- On a clean Windows 11 x64 account, verify extraction, first page without refresh, normal shutdown, relaunch, reboot and offline behavior. Check display scaling and the default browser. Personal acceptance should use the actual executable.
- Import synthetic records, match, preview, post and compare balances, original files, history and reports. Exercise the visible backup and restore pickers using disposable data. Recovery logic was tested through the launcher classes, not all file picker interactions.
- Confirm pending migration backup and recovery on a populated prior standalone version when available. V3-to-current Flyway upgrade coverage runs in Java, not through a prior standalone distribution. Binary replacement, interrupted first initialization, disk exhaustion and cross-deployment restore remain unverified.
- Check Ask Clerklet in offline simulation, switch it off and check that ordinary work continues. Provider credentials, provider quality, production project settings, retention and dashboard behavior remain unverified.
- Complete the [redistribution gates](README.md#redistribution-gates) and delivery review before any public distribution. The executable is unsigned. No automatic updates or publication.
