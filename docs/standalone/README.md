# Standalone Windows 4.2.0-rc.1

Local unsigned evaluation only. [Start here](../../deploy/standalone/Start%20here.txt) covers setup, backup, recovery and troubleshooting. See [verification](verification.md), [optional activity](usage.md) and the [checkpoint](progress.md).

## Architecture

Keep Docker and the Compose launcher on their existing paths. The separate WinForms entry point shares their icon, AI form and input validation. Combining launch modes would burden customers with Docker prompts or autodetection. One window owns lifetime and gives access to quit, logs and backups even when a tab has closed. No tray, service, browser runtime, installer or automatic updater.

The desktop Spring profile serves compiled assets from runtime/ui. Index forwards cover workspaces, runs, legacy and import routes without taking over the API. The desktop build replaces Angular's inline stylesheet loader to satisfy the script policy. Nginx remains in Compose. The launcher checks a per-launch response header, a recent-workspaces read, index and authenticated processor health before opening the browser. The frontend retains 158ea4cd recovery. A second launch signals the first window. The database selection stores the browser port to preserve origin-scoped preferences. Conflicts ask the user to free the address. Database and processor use private transient ports.

The backend still owns transactions, Flyway and the ledger. Python starts alongside Java because V3 jobs can already be waiting. Lazy startup would need another readiness and retry path. No new accounting rules, schema or altered proposal validation. Desktop requests require the expected Host. Writes require the exact Origin, and foreign fetch contexts are rejected. API docs and management endpoints are disabled. The app does not authenticate other programs running as the same Windows user. Browser controls are not a defense against compromised accounts.

The launcher sanitizes child environments. The processor receives a per-launch bearer secret and settings via its environment and private stdin respectively. Browser Settings requests only open the native dialog. Live setup validates locally. Credentials are protected by user-scoped Windows DPAPI. Enabling or changing settings affects subsequent requests. An in-flight transmission cannot be recalled. V3 imports and retries have [different disclosure requirements](../v4-advisory.md). No provider or project credentials ship.

A Windows job closes owned processes on launcher death. Normal closure first closes Java stdin to trigger context shutdown, then ends the stateless processor and asks pg_ctl for fast database shutdown. A killed launcher can require PostgreSQL WAL recovery. A failed or interrupted operation can leave staging directories or a spare database. Keep the whole folder, including access files. Avoid manual deletion based on a PID alone.

## Data, recovery and migration

%LOCALAPPDATA%\Clerklet belongs to the Windows user. Database contains a private PostgreSQL 17 cluster with checksums, SCRAM and a separate non-superuser application login. Access.bin protects generated credentials. Current.json selects the database. Advice.bin, Sharing.json if configured, Logs and Backups are separate. Browser storage holds last-workspace, reviewer and source preferences. The same Windows account and origin preserve them across ordinary restarts. A restore changes the origin to isolate old tabs. Browser preferences and secrets are excluded from financial backups.

A .clerklet archive contains a custom-format pg_dump of the entire selected database, a version and SHA-256 digest. This detects damage, not authorship. Only accept trusted archives. [PostgreSQL warns about code in restores](https://www.postgresql.org/docs/17/app-pgrestore.html). A restore checks the digest and table of contents, restores into a new database in a transaction without ownership or grants, checks the Flyway version, starts the candidate and waits for a real read before changing Current.json. Previous.json records the previous selection. Failed restores can consume disk. Keep spare space for the dump and database copy. Restoring older schemas relies on the packaged Flyway migrations. For a damaged installation, preserve it unchanged and recover a trusted archive in a separate Windows profile. No automatic reset or rollback.

For upgrades within PostgreSQL 17 the launcher checks Flyway history, refuses later schemas and writes a logical backup before pending migrations. The assembler guards the current seven-migration inventory. Update the schema constant and verify an upgrade with populated disposable data when adding migrations. A new PostgreSQL major requires separate logical migration. Never point another major at this cluster.

### Moving from development or Compose

There is no automatic migration. Keep both originals and use a separate Windows test profile. Stop writers and resolve pending jobs. Use the [Docker dump procedure](../v4-deployment.md#back-up-and-restore) or matching PostgreSQL 17 pg_dump -Fc on the trusted development database. Validate the dump by restoring in an isolated database first. Confirm a dedicated application database with the expected public schema, no custom roles or extensions, and successful migrations through V7. Keep AI off. For V7 only, the following developer-side packaging step wraps the verified dump without executing it. Run in the directory containing reconcile.dump.

```python
import hashlib, json, zipfile
with open("reconcile.dump", "rb") as stream:
    digest = hashlib.file_digest(stream, "sha256").hexdigest()
with zipfile.ZipFile("transfer.clerklet", "x") as archive:
    archive.writestr("Clerklet.json", json.dumps({"Schema": 7, "Digest": digest}))
    archive.write("reconcile.dump", "work.dump")
```

Use Restore from a backup. Compare original inputs, decisions, prior runs, per-currency controls and JSONL before adopting it. This cross-deployment procedure has not been exercised in this candidate. Do not copy a raw volume, change flags to conceal incompatible versions or merge two financial databases.

## Offline assembly

Use Windows x64. The source comes with no runtime downloads. Provision the following inputs locally using the project's existing package managers and verified vendor distributions. Keep the build cache private. No credentials, Docker containers or host PATH changes required.

| Input under .tools | Origin and version |
| --- | --- |
| jdk21.zip and jdk21/jdk21.0.13_1 | [Corretto 21.0.13.1.2 Windows x64](https://github.com/corretto/corretto-21/releases/tag/21.0.13.1.2), vendor SHA-256 checked |
| postgresql-17.12-4.zip | [EDB binaries](https://get.enterprisedb.com/postgresql/postgresql-17.12-4-windows-x64-binaries.zip), [vendor checksum](https://get.enterprisedb.com/postgresql/postgresql-17.12-4-windows-x64-binaries.zip.sha256) |
| python/cpython-3.12.16-windows-x86_64-none | [Astral python-build-standalone](https://docs.astral.sh/python-build-standalone/) build 20261124 from the local uv cache, preserving 3.12 Unicode semantics |
| dotnet-10.0.405, v41-nuget, v41-nuget.config | [Microsoft SDK](https://dotnet.microsoft.com/en-us/download/dotnet/10.0), .NET and WindowsDesktop win-x64 packs 10.0.16, offline NuGet config with package sources cleared |
| apache-maven-3.9.12, maven-repository, node-v24.15.0-win-x64 | Maven dependencies from backend/pom.xml and frontend/node_modules from the npm lockfile |

Use .venv with the exact Windows dependencies in deploy/processor-requirements.txt. Ensure existing caches match their sources before building. The assembler checks JDK and PostgreSQL archive hashes, requires installed dependency versions and selects production files only. It does not reauthenticate expanded caches. Discard stale build caches when changing runtimes. The script reuses .tools/standalone/java when present. Build commands used in this candidate were run in stages. The convenience wrapper combines them for future builds. Run scripts in a dedicated PowerShell process from the root.

```powershell
./scripts/package-standalone.ps1
```

Outputs under dist/standalone include the folder, ZIP and .zip.sha256. Preserve old artifacts separately before rebuilding. For future authorized signing, sign the published executable before assembly. Verify signatures and check the final ZIP hash after signing. Do not sign or publish this candidate.

Run Maven verify with a disposable PostgreSQL database and mock processor, Angular tests, Python advisory tests and launcher checks. Extract the ZIP in a separate folder. Run the following with the pinned SDK and Node on this process's PATH, Edge available and existing Clerklet windows closed. The smoke script opens the real browser and kills only its test launcher once. The .NET harness uses the runtime folder copied into a separate test output directory. Use a normal Windows user profile for DPAPI.

```powershell
./scripts/test-standalone.ps1 -Extracted 'path to extracted folder containing Clerklet.exe' -BrowserSuite
dotnet restore launcher/Standalone.Tests --configfile .tools/v41-nuget.config
dotnet build launcher/Standalone.Tests --no-restore -c Release -o .tools/standalone/roundtrip
Copy-Item -LiteralPath 'path to extracted folder containing Clerklet.exe/runtime' -Destination .tools/standalone/roundtrip -Recurse
dotnet .tools/standalone/roundtrip/Standalone.Tests.dll .tools/standalone/financial
```

## Redistribution gates

The package contains EDB server and utility notices, Java module notices and the Corretto texts, Microsoft runtime notices, Python license files, Angular's emitted notices and extracted license entries for nested Java archives. The [bundled notice](../../deploy/standalone/Notices.txt) is an evaluation inventory. The following items remain open before distribution.

- Assemble matching Corretto and LGPL component sources and build instructions. Review [GPLv2 section 3](https://www.gnu.org/licenses/old-licenses/gpl-2.0.en.html), the included Classpath and assembly exceptions, and [LGPLv3 section 4](https://www.gnu.org/licenses/lgpl-3.0.en.html) for EDB's gettext and libiconv. Preserve replacement and debugging rights. Provide the required corresponding source access with the binary distribution. Exceptions for linking do not discharge runtime source obligations.
- Confirm eligibility to distribute the app-local VC runtime files under [Microsoft's terms](https://learn.microsoft.com/en-us/cpp/windows/redistributing-visual-cpp-files?view=msvc-170). Check Astral's runtime and native library notices, wheel provenance and locked versions. Reverify all runtime signatures and supported patch levels at release.
- Review the complete transitive inventory. Some JARs lack their own license entries, including the Logback pair, HikariCP, SnakeYAML and Flyway's PostgreSQL module. Collect missing texts and notices from their matching source releases. Confirm redistribution terms for all components. Decide Clerklet's freeware terms separately. No grant of open-source publication is implied.
- Verify clean-machine compatibility, upgrades, recovery and personal acceptance. No live AI, analytics project, certificate, update service or public distribution has been configured.
