# Help Clerklet grow

## What ships

No token, configuration file, release invitation or outbound analytics in 4.2.0-rc.1 or 4.2.0-rc.2. Ordinary startup, health checks, Docker, development and sample-only use never count. Ask Clerklet has its own settings and permissions. No analytics SDK, cookies, fingerprint, recording, page history, crash upload or queue.

An enabled release counts participating installations. The signal comes from a trusted click on Export or a workspace section after the workspace has saved changes. Empty workspaces, the sample and WebDriver sessions are excluded. This misses some real use including offline sessions, single-screen work and earlier V3 runs. The ID is per Windows data folder. Shared profiles, reinstallation and renewed consent affect these metrics. They cannot measure unique people or businesses.

The first eligible click on a configured installation requests an invitation locally. The app remembers presenting it even if ignored. Both buttons have equal weight. Allow generates a random UUID. Only a subsequent qualifying action can send an event. No financial attributes flow into the sender. It reserves the UTC date in Sharing.json outside PostgreSQL before one asynchronous attempt, including across tabs and restarts. A four-second deadline, no redirects and no application retries favor undercounting. Withdrawal cancels outstanding delivery where possible and replaces the saved choice with no identifier. Already received or in-flight events cannot be recalled. A later opt-in generates a fresh ID.

## Operator setup before a configured build

1. Create a separate PostHog project in the chosen region. Set project timezone to UTC. Configure one-year event retention to match the disclosure. Disable person processing where available, default GeoIP and other enrichment transformations, bot enrichment, destinations and unnecessary integrations. Turn on **Settings → Project → IP data capture configuration → Discard client IP data**. Use no cookieless server hashing. The [data storage policy](https://posthog.com/docs/privacy/data-storage) explains the distinction between dropping stored IPs and processing network addresses. PostHog receives the IP during transport. Infrastructure logs, delayed deletion and backup retention may extend processing. No claim of complete anonymity.
2. Check [event pricing](https://posthog.com/product-analytics/pricing) and set billing limits. At review the first million monthly product events were free, with the next anonymous tier starting at USD 0.00005 per event. Confirm current pricing and plan retention before enabling.
3. In a dedicated release process set CLERKLET_RELEASE_REGION to eu or us and CLERKLET_RELEASE_PROJECT_TOKEN to the public phc_ project token before packaging. Never use a personal or secret key. With no token the packager emits neither the sharing marker nor runtime/sharing.txt. The release token is public and can be spoofed. Limit distribution of test builds and keep their data separate.
4. Use a controlled installation and a test project to check the stored event, properties, region, retention, profiles and transformations before shipping. Confirm removal of IP data with the operator and provider. Verify disabling stops delivery. Do not enable production until these steps and the privacy disclosure are approved. The local HTTP fixture verifies the request contract only.

The [Capture v1 API](https://posthog.com/docs/api/capture-v1) uses HTTPS POST to the regional ingestion host under /i/v1/analytics/events. A one-item batch sends active_day, a random distinct_id, a UUIDv7 event ID and midnight UTC timestamp. The only properties are app_version, activity_date and $geoip_disable. Options suppress profile processing and skew correction. Required transport fields include the public bearer token, client version, attempt, request ID and creation and delivery timestamps. These reveal actual send time. Provider ingestion can derive fields such as library name and version. No financial records, counts, names, currencies, machine IDs, diagnostics, credentials or provider prompts are included.

## PostHog dashboard

In Product Analytics create a Trends insight for active_day. Choose unique users as the aggregation, using only the random distinct IDs. Save three copies with day, week and month intervals on a single dashboard. Label each as participating installations. These are calendar buckets. For rolling windows, use a single total of distinct IDs in the last 1, 7 or 30 UTC days. Never sum daily uniques to get a weekly or monthly total. Validate against a distinct_id count in SQL, especially if project identity processing changes.

```sql
SELECT toStartOfWeek(timestamp, 1, 'UTC') AS week_start,
       uniqExact(distinct_id) AS participating_installations
FROM events
WHERE event = 'active_day'
GROUP BY week_start
ORDER BY week_start
```

This example uses Monday as the first day of the week. The dashboard and query require a configured project and have not been run against PostHog Cloud.
