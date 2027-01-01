# First page startup follow-up

Reproduced on bug/startup-error-msg at d5f075a6 using the previous acceptance build, a disposable PostgreSQL cluster and headless Edge. The native helper starts Nginx alongside Java. Its final readiness check waits for health and a real workspace read, but users can reach the static page earlier. The Docker launcher separately checks service health and the proxied workspace API before opening the browser.

Three original browser reads of /api/v4/workspaces/recent?page=0 returned 502 with connection refused, followed by successful reads. On the last start PostgreSQL accepted connections at 19:32:17, Nginx returned 502 at 19:32:25, Flyway confirmed V7 at 19:32:26 and Tomcat started at 19:32:33. The helper read succeeded at 19:32:34. In the isolated reproduction Flyway completed seven migrations at 10:50:10, Edge got the same 502 and generic error at 10:50:15, Tomcat started at 10:50:19 and the helper read succeeded at 10:50:20.

The directory made one attempt and stayed in its error state. Next bound transient retries on the initial read, provide explicit recovery and verify startup against the isolated stack.

## Resolution and verification

The initial directory GET doubles as the readiness check. Its read-only transaction queries PostgreSQL including the V7 payment review table. Spring completes Flyway startup before serving the request. No extra readiness endpoint, global interceptor or launcher delay is needed. Connection failures and HTTP 502, 503 and 504 retry with backoff from half a second to three seconds. A 90-second deadline covers all attempts and cancels a stalled request. Leaving the directory cancels polling. Other errors surface immediately. Try again starts a fresh read. Paging and writes keep single attempts.

The production frontend build and ESLint passed. Angular passed 16 tests with zero failures or skips, including three targeted tests covering gateway recovery, a stalled retry hitting the deadline and succeeding on manual retry, and immediate HTTP 500 detail. The final loading markup uses the existing intro styling and keeps the welcome selector exclusive to the loaded directory.

Native Edge checks used a disposable cluster, the existing acceptance JAR and Harbour CSVs, and the rebuilt UI on 127.0.0.1 port 22645.

- Fresh database and cold start. Five 502 responses while starting. All seven migrations finished at 10:53:29, Tomcat started at 10:53:36 and the same page opened at 10:53:39. Imported both files, matched and saved the workspace export for comparison.
- Warm browser opening against running services. One 200, Continue opened Harbour and the export matched byte for byte.
- Final cold restart with Java deliberately held back ten seconds in the disposable harness. Six 502 responses, then a 200 and the returning directory on the original page. Continue reopened the same balances and the full workspace export matched again. Both cold checks showed the loading message and no alert. The test stack shut down cleanly.

Verification is complete for the initial directory. Permanent failure handling was exercised with Angular HTTP tests, without breaking a real database or migration. No backend, database, financial or launcher changes. Docker, standalone packaging, direct deep links and broader financial suites were outside this check. The prior personal acceptance copy still contains its original static build. Use the rebuilt frontend in the next package. A slow startup beyond the deadline requires Try again.
