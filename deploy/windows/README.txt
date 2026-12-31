
Clerklet for Windows x64
Reconciliation made simple.

Requirements
------------
Use a 64-bit Windows version supported by Docker Desktop. Install Docker
Desktop from https://docs.docker.com/desktop/setup/install/windows-install/
and start it in Linux containers mode. The launcher includes its .NET
runtime. The executable is unsigned.

Start the application
---------------------
1. Extract the entire ZIP into a local folder.
2. Double-click Clerklet.exe and select Start Application.
3. Wait for readiness. Your default browser opens automatically.
4. Name your workspace to begin or select Open sample workspace to explore synthetic invoices and payments.

The first start requires internet access to download the pinned images from
GitHub Container Registry and Docker Hub. Later starts reuse local images.
Use Open Application to reopen the browser. The Launch Clerklet.bat
and Stop Clerklet.bat files are independent fallback entry points.
Keep all extracted files together.

AI advisory
-----------
AI Settings starts in Disabled mode. To use Groq, select Live and Groq, enter
your API key, then select Test Connection. The test sends synthetic data to
openai/gpt-oss-120b. Save to update the processor if it is running, or apply
these settings on the next start.

Select Offline mock to try advisory without a provider. Custom uses your own
Chat Completions endpoint and model. The test runs from Windows, and the
application needs to reach the endpoint from the processor container.
Select Disabled to turn off V4 advisory. Live advisory sends candidate
features to the provider. Keep the local .env file private.

Stop, back up and upgrade
------------------------
Select Stop Application in the launcher. Closing the browser or the
launcher leaves the services running. The database is stored in the
reconcile-v3_workspace-db Docker volume, outside the extracted folder.
Stopping the services preserves that volume. Retain the volume and take
regular PostgreSQL dumps. Treat backups, exports and logs as financial data.

Before upgrading, follow the backup steps below. Stop the application, then
extract the new release into its own directory. Copy your local .env settings
if you created them. Open the new launcher. It uses the existing database
volume and Flyway applies pending migrations.

For advanced backup, start the application and run these from the extracted
folder in PowerShell. Store the resulting reconcile.dump in secure storage.

  docker --context desktop-linux compose exec -T database pg_dump -U reconcile -d reconcile -Fc -f /tmp/reconcile.dump
  docker --context desktop-linux compose cp database:/tmp/reconcile.dump ./reconcile.dump

Restore first in a separate Compose project. See the deployment guide at
https://github.com/threepointplay/reconcile-engine/blob/main/docs/v4-deployment.md

Troubleshooting
---------------
Docker unavailable     Start Docker Desktop and wait for the Linux engine.
Download failed        Check internet access and registry package access.
Port 8080 occupied     Copy .env.example to .env and set RECONCILE_PORT to
                       a free port, such as 8081. Then click Start again.
Missing configuration  Re-extract the entire ZIP and keep compose.yaml
                       in the same folder as the executable.
Unhealthy services     Open View Logs and check database and backend logs.
                       For an existing database, keep the original password
                       in RECONCILE_DB_PASSWORD if you customized it.

The browser is served on the Windows loopback interface (127.0.0.1).
Use the workspace with trusted local operators. Keep the database and
internal services on the Compose network.

checksums.txt contains SHA-256 hashes for the files in this ZIP.
The DOTNET license and notices files cover the bundled .NET runtime.
