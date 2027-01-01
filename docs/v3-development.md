# Develop and verify the V3 workspace

## Compose

Start Docker with the Compose v2 plugin. From the repository root, run `docker compose up --build` and open `http://127.0.0.1:8080`. If the default port is in use, copy [.env.example](../.env.example) to `.env` and set `RECONCILE_PORT`. The browser origin serves the Angular app, `/api/v1`, and Swagger UI at `/swagger-ui/index.html`. Compose publishes only the loopback frontend port. PostgreSQL persists inputs, results, and audit history in the `workspace-db` volume. Ordinary `docker compose down` keeps that volume.

The default configuration is deterministic. To enable the Chat Completions-compatible client, set `RECONCILE_AI_ENDPOINT`, `RECONCILE_AI_MODEL`, and the hosted HTTPS `RECONCILE_AI_API_KEY` in the processor environment. Compose reads these values from `.env` or the shell. Use a Chat Completions endpoint such as `https://provider.example/v1/chat/completions`. For HTTP, the provider must be reachable on the processor's own loopback interface. For a model running on the host, the local component setup below lets Python reach a host loopback endpoint such as Ollama. Select **Request AI recommendations** at import. The workspace caps calls at five per run and uses `RECONCILE_AI_TIMEOUT` up to a 20-second limit per request. Provider failures produce unavailable advisory results while the deterministic job can complete. [LLM integration and provider settings](llm-evaluation.md)

## Run the components locally

The development stack uses Java 21, Maven, PostgreSQL 17, Python 3.12, and Node 24. Create a local PostgreSQL database called `reconcile` and a login named `reconcile` that owns it. Export `RECONCILE_DB_PASSWORD` for your login, or set `RECONCILE_DB_URL` and `RECONCILE_DB_USER` for an alternate local database. Flyway runs at backend startup.

From the repository root, prepare the processor and start it in a dedicated terminal.

```bash
python -m venv .venv
source .venv/bin/activate
# Windows PowerShell uses .\.venv\Scripts\Activate.ps1
python -m pip install -e ".[dev,processor]"
waitress-serve --listen=127.0.0.1:8090 --max-request-body-size=6291456 reconcile_engine.processor:application
```

Start Java and Angular from separate terminals.

```bash
mvn -f backend/pom.xml spring-boot:run
```

```bash
cd frontend
npm ci
npm start
```

Open `http://127.0.0.1:4200`. Angular's development proxy sends API requests to port 8080. The Java service's Swagger UI runs on port 8080. Local health endpoints are `/actuator/health` on the Java port and `/health` on the Python port. Run `docker compose logs backend processor` for container diagnostics. Java job logs carry run ID, job ID, attempt, and failure code. Audit history records lifecycle events.

## Verify

```bash
ruff check .
ruff format --check .
mypy
python -m pytest
```

```bash
RECONCILE_TEST_PROCESSOR_URL=http://127.0.0.1:8090 mvn -f backend/pom.xml verify
```

The Java suite uses Testcontainers when a Docker engine is available. Set `RECONCILE_TEST_REQUIRE_POSTGRES=true` to require that path. Alternatively, set `RECONCILE_TEST_DB_URL` to a JDBC URL for an isolated local PostgreSQL database and supply `RECONCILE_TEST_DB_USER` and `RECONCILE_TEST_DB_PASSWORD` as needed. The test suite creates a random schema and resets test tables inside it. Set the processor URL to enable real cross-language tests. On PowerShell, assign these values to `$env:VARIABLE` before invoking Maven.

```bash
cd frontend
npm ci
npm run lint
npm run format:check
npm run typecheck
npm test
npm run build
npx playwright install chromium
npm run e2e
```

Playwright defaults to the local Angular development origin. Set `WORKSPACE_BASE_URL=http://127.0.0.1:8080` to verify the Compose origin or `PLAYWRIGHT_CHANNEL=chrome` to use installed Chrome. Browser tests create synthetic runs in the target workspace.

Run `mvn -f backend/pom.xml spotless:apply` and `npm run format` in the frontend directory to apply formatting. Ruff formats the Python code.

## Recorded verification

The V3 release commit `4d89f02` passed all five hosted jobs. The backend job ran Java against Testcontainers PostgreSQL and the live Python processor. The Compose job built the service images, waited for health checks, and passed both Playwright workflows through the running stack. [GitHub Actions run](https://github.com/threepointplay/reconcile-engine/actions/runs/48919092454) · [Compose job steps](https://github.com/threepointplay/reconcile-engine/actions/runs/48919092454/job/150453449461)

The local release suites covered **134 distinct automated tests**. The Python dependency matrix repeats the same 96 tests.

| Subsystem | Local result |
| --- | --- |
| Python 3.12 and DuckDB | 96 pytest tests passed with DuckDB 1.5.6 and 1.4.1. Ruff and mypy passed in both environments. The built wheel generated the sample reports on installation. The processor and standalone CLI produced byte-identical deterministic CSVs with the same logical filenames. The deterministic and offline advisory benchmark smoke runs completed. |
| Java 21 and PostgreSQL 17.9 | Maven verification passed 9 unit and 22 integration tests against local PostgreSQL and the Python processor. Coverage includes strict review command tokens, source-backed candidate validation, job leases, publication rollback, competing allocations, and audit consistency. |
| Angular | 5 tests passed, along with ESLint, Prettier, TypeScript checks, and the production build. |
| Playwright and Nginx | Both workflows passed in Chrome with the production Angular bundle and local Java, PostgreSQL, and Python services behind Nginx. Coverage includes failed CSV imports and history, stale review refresh, exact settlement, invoice-side allocation filtering and detail, audit, and byte-identical report download after settlement. Swagger UI and OpenAPI responded through Nginx. |
| Docker | Compose configuration and workflow lint passed locally. The Windows verification host lacked a Docker daemon. Runtime coverage comes from the hosted run above. |

The AI-disabled run, the run configured with an unreachable provider, and the bounded local Ollama/Llama 3 attempt all completed through the workspace. The latter two recorded provider unavailability. All three produced identical balances and six deterministic CSVs. Successful live V3 structured inference remains unverified. [Historical live standalone LLM experiments](llm-evaluation.md#historical-measured-benchmark-results)

## Dependency decisions

Java 21 is the application compilation and runtime target. Spring Boot 4.1 manages the application, Spring JDBC, Flyway, PostgreSQL JDBC, and test dependencies. springdoc 3.x supplies Swagger and OpenAPI. PostgreSQL 17 is the transactional target used by Compose and the real database integration tests. [Spring Boot 4.1.3](https://spring.io/blog/2026/11/20/spring-boot-4-1-3-available-now/) · [springdoc compatibility](https://springdoc.org/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot).

Java uses Apache Commons CSV to read the submitted records for candidate verification. ICU4J 73.2 supplies Unicode 15.0 case folding to match the Python 3.12 processor.

Angular 21 is an LTS release. The application pins Angular, TypeScript 5.9, RxJS 7, and Playwright in the npm lockfile. Node 24 is used in development, CI, and Docker. [Angular version compatibility](https://angular.dev/reference/versions).

The standalone CLI keeps its existing dependency ranges, including the minimum-dependency CI job. The processor container resolves only its runtime dependencies and verifies the hashes in [processor-requirements.txt](../deploy/processor-requirements.txt). Regenerate intentionally with the command in the lockfile header. Compose uses a named data volume and multi-stage Java and Angular builds.
