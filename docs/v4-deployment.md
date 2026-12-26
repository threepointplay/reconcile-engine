# Run and operate Reconcile Engine V4

Use Docker with the Compose v2 plugin. The release images target Linux `amd64` containers. On Windows or macOS, Docker Desktop runs the containers. A source checkout is useful for development. A published release bundle contains a standalone `compose.yaml`, an example environment file and this guide.

## Start

Run this command from a source checkout.

```sh
docker compose up --build --wait
```

For a published release, extract `reconcile-engine-v4.0.0.zip` into a local directory. Run these commands from that directory.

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

Stop services with `down` to retain the database volume.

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

Back up first. Run `docker compose down`, replace the release bundle's `compose.yaml` with the approved new version and run `docker compose pull` and `docker compose up --wait`. Keep the project name and environment settings. With a source checkout, load the approved source revision and run `docker compose up --build --wait`. Flyway upgrades V3 data in place and leaves legacy runs accessible alongside V4 workspaces.

The maintainer can manually dispatch **Release images** on `main` with `v4.0.0`, after approving publication. The workflow runs the full verification workflow, publishes three versioned GHCR images, runs a fresh install using those images and creates a draft GitHub release containing `compose.yaml` and `reconcile-engine-v4.0.0.zip`. Before publishing the draft for anonymous downloads, make the matching GHCR packages available to the intended audience. Use a GitHub token with package read permission and `docker login ghcr.io` for private packages.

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
