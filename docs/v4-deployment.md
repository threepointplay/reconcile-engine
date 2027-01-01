
# Run and operate Clerklet

For the standalone Windows x64 candidate see the [quick start](../deploy/standalone/Start%20here.txt) and [packaging and recovery notes](standalone/README.md). The Compose and native development instructions below are separate.

Use Docker with the Compose v2 plugin. The release images target Linux `amd64` containers. The Windows x64 release includes an unsigned, self-contained WinForms launcher, independent batch fallbacks, a pinned `compose.yaml` and a sample environment file. A source checkout is available for development.

## Start

Run this command from a source checkout.

```sh
docker compose up --build --wait
```

Docker launcher builds use `Clerklet.exe` alongside `compose.yaml`. Start Docker Desktop in Linux containers mode and extract the entire folder. Use **Start Application**. The current redesign requires a source build until updated images ship.

For the historical Windows package, start Docker Desktop with Linux containers, extract
`reconcile-engine-v4.1.1-windows-x64.zip` into a local directory, double-click
`ReconcileEngine.exe` and select **Start Application**. The launcher downloads
missing images and opens the browser after Compose and the loopback API are
ready. Select **View Logs** to inspect the four services. The two batch files
provide a terminal fallback. The published `compose.yaml` also works directly
from the extracted directory on a Docker host with Linux `amd64` containers.

```sh
docker compose pull
docker compose up --wait
```

Open `http://127.0.0.1:8080`. Choose **Open sample workspace** to load synthetic transactions, an ambiguous case, a committed many-to-many group, a subsequent import and a reversal. The example works with advisory disabled. Copy `.env.example` to `.env` to set local options. Set `RECONCILE_DEMO_ENABLED=false` to disable seeding and set `RECONCILE_PORT` if port 8080 is occupied. Finance records are stored in a Docker volume. The Compose project remains named `reconcile-v3` so a V3 installation opened under the default project name uses its existing `workspace-db` volume. If the existing installation uses `docker compose -p`, keep its project name when upgrading.

The proxy publishes on loopback. The application uses an operator-entered identity and assumes trusted local users. Treat source files, database backups and exports as financial data. Keep the application local to the Docker host.

## Verify and troubleshoot

```sh
docker compose ps
docker compose logs backend processor
docker compose logs database frontend
```

The Nginx health endpoint is `http://127.0.0.1:8080/health`. The backend readiness check includes PostgreSQL. Flyway applies pending migrations at startup. For database authentication errors, verify that `RECONCILE_DB_PASSWORD` matches the password that initialized the volume. PostgreSQL initialization variables set the password only on a fresh data directory. The backend emits JSON structured logs in Compose. Review import validation messages and download the original batch for source-level issues. Optional live advisory calls require an endpoint implementing structured Chat Completions. [Advisory configuration and failure behavior](v4-advisory.md)

On Windows, use **Stop Application** to stop the containers and retain
database data and container logs. Closing the browser or launcher leaves the
services running. The database lives in `reconcile-v3_workspace-db`. On a
Docker host, `down` removes containers and retains the database volume.

```sh
docker compose down
```

## Back up and restore

Create a consistent custom-format PostgreSQL backup and copy the binary file out of the container.

```sh
docker compose exec -T database pg_dump -U reconcile -d reconcile -Fc -f /tmp/reconcile.dump
docker compose cp database:/tmp/reconcile.dump ./reconcile.dump
```

Restore first into a fresh Compose project. Stop the original application if both projects would use the same loopback port.

```sh
docker compose -p reconcile-restore up --wait database
docker compose -p reconcile-restore cp ./reconcile.dump database:/tmp/reconcile.dump
docker compose -p reconcile-restore exec -T database pg_restore -U reconcile -d reconcile --no-owner --exit-on-error /tmp/reconcile.dump
docker compose -p reconcile-restore up --wait
```

Open representative workspaces and verify their currency controls and history before switching to the restored project. Keep the previous volume and backup while validating an upgrade. To return to an earlier version after a migration, restore a pre-upgrade dump with that version and a separate volume.

## Upgrade and release

Back up first. Stop the application and extract the new release into its own
directory. Copy your existing `.env` settings if you customized them and start
the new executable. Keep the same Compose project name and Docker Desktop
installation. With a source checkout, load the approved source revision and
run `docker compose up --build --wait`. Flyway upgrades V3 data in place and
leaves legacy runs accessible alongside V4 workspaces.

Build the review package from the repository root on Windows with the pinned
.NET SDK. The script writes the ZIP, a standalone ZIP SHA-256 checksum and the
extracted release folder to `dist/windows`. [Launcher build instructions](../launcher/README.md)

```powershell
./scripts/package-windows.ps1
./scripts/test-windows-package.ps1 -ZipPath dist/windows/clerklet-v4.1.1-windows-x64.zip
```

The **Prepare Windows release** workflow checks source versions. Align the frontend, backend, processor and launcher versions before building a new release. Its default
dispatch builds, verifies and retains review artifacts. To publish images,
configure approval and allowed branches on the `release-publication`
environment and dispatch from the verified release branch with **publish**
selected. The gated job pushes the tested versioned images and verifies the
packaged configuration against GHCR. When resuming an interrupted publication,
pass verified existing digests as a JSON object in **retained_images** using
the Compose service names. Make the packages public and verify
anonymous downloads and the extracted package on Windows before creating the
tag and GitHub release. [Release workflow](../.github/workflows/release.yml)

## Native development

Use Java 21, Maven, PostgreSQL 17, Python 3.12 and Node.js 24. Create a local PostgreSQL database and role for `reconcile` and set `RECONCILE_DB_PASSWORD` or a matching JDBC configuration. Open one terminal per process.

```sh
python -m venv .venv
# Activate the virtual environment for your shell.
python -m pip install '.[dev,processor]'
waitress-serve --listen=127.0.0.1:8090 reconcile_engine.processor:application
```

```sh
mvn -f backend/pom.xml spring-boot:run
```

```sh
cd frontend
npm ci
npm start
```

Open `http://127.0.0.1:4200`. The Angular development proxy forwards API requests to the backend on port 8080. The legacy developer guide also describes the native test configuration variables and ports. [V3 development](https://github.com/threepointplay/reconcile-engine/blob/main/docs/v3-development.md)
