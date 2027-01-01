# First page startup follow-up

Reproduced on bug/startup-error-msg at d5f075a6 using the previous acceptance build, a disposable PostgreSQL cluster and headless Edge. The native helper starts Nginx alongside Java. Its final readiness check waits for health and a real workspace read, but users can reach the static page earlier. The Docker launcher separately checks service health and the proxied workspace API before opening the browser.

Three original browser reads of /api/v4/workspaces/recent?page=0 returned 502 with connection refused, followed by successful reads. On the last start PostgreSQL accepted connections at 19:32:17, Nginx returned 502 at 19:32:25, Flyway confirmed V7 at 19:32:26 and Tomcat started at 19:32:33. The helper read succeeded at 19:32:34. In the isolated reproduction Flyway completed seven migrations at 10:50:10, Edge got the same 502 and generic error at 10:50:15, Tomcat started at 10:50:19 and the helper read succeeded at 10:50:20.

The directory made one attempt and stayed in its error state. Next bound transient retries on the initial read, provide explicit recovery and verify startup against the isolated stack.
