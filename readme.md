# Java / Spring Boot — Managed API Service scaffold (minimal)

The Spring Boot REST API scaffold for the Pellerex **Managed API Service** product. Provisioning
clones this repo, tokenises it, builds the image, and deploys it with Helm — exactly the same
17-step chain every other language runs. Nothing in the engine is Java-aware.

## What it is

| Concern | How |
|---|---|
| Framework | Spring Boot 4.2 (REST, embedded Tomcat), JDK 21 |
| Port | The `<port-number>` token (`server.port`, Dockerfile `EXPOSE`, Helm `targetPort`), provisioned platform-wide |
| Health | Plain `@RestController` at `/health/{startup,live,ready}` (root, no `/api`, not Actuator), answering `Healthy` (200) or `Unhealthy` (503) from the health test `HealthTester` runs once a minute; one log line per test. A new app has nothing to test: add a `HealthCheck` bean for what it cannot work without. The chart's Kubernetes checks take a pod out of traffic after two failed checks and restart it after five. Beside them, `/health/database` asks the app's database one read-only query (`SELECT 1`, within 5 seconds) on each call (`DatabaseReachTester`) and answers `{"database": "reached"}` (200), `{"database": "not-reached"}` (503) or, for an app with no connection string, `{"database": "none"}` (200); why it failed is in one warning line only. It is not part of the health test, so a database that is down never restarts the app or takes it out of traffic. Only Pellerex's move job is meant to call it, and refusing everyone else is the front door's job (ProxyApi), so the app checks no caller |
| Config | `application-{profile}.yml` + `@Validated @ConfigurationProperties` → **fail-fast at boot** |
| Secrets | CSI tmpfs **file mount** read via `spring.config.import=configtree:/mnt/secrets-store/` — no `secretObjects`, no env-var secrets |
| Telemetry | **Codeless** App Insights Java agent (`-javaagent`), `APPLICATIONINSIGHTS_CONNECTION_STRING` from the tokenised env. Every request is recorded, however busy the app is (`sampling.percentage` 100 in `applicationinsights.json`, in place of the agent's default of about 5 a second), except calls to the three health addresses (sampling overrides in the same file). No request record and no outgoing call record keeps the part of the address after the question mark (an attribute processor in the same file deletes `url.query` and cuts `url.full` at the `?`) |
| Traces and log lines to a node collector | On a shard whose values name a node collector (`nodeCollectorEndpoint` in the chart, which becomes `OTEL_EXPORTER_OTLP_ENDPOINT`; on AWS `http://customer-apps-collector.monitoring:4317`, the collector for customers' apps), `start-app.sh` starts the app with the **OpenTelemetry Java agent** in place of the App Insights one, and the app sends its traces and its log lines there over OTLP gRPC, under the app's name (`opentelemetry.properties`) and its environment (`deployment.environment`, the Spring profile), and no figures. The traces are the span of every call it serves and of every call it makes (HTTP and the database). The lines are the ones it sends on Azure: from `INFO` up, with the same names beside the text (`CorrelationId`, `RequestPath`, `LoggerName` and the others). The app's extension to the agent (`com.pellerex.api.telemetry`, its own jar) keeps the App Insights rules (every call kept but the three health addresses, and no query text) and adds two things: `RequestOperation`, the name of the request such as `GET /v1/orders/{id}`, on the request's span, on every call the app makes meanwhile and on every line written meanwhile; and a limit on what goes in one call, since the collector refuses one over 4 MB whole (at most 50 records, a line's text and an exception's stack cut at 32,768 bytes and any other value at 4,096, each ending in `[cut]`). Every values file leaves the address empty, so the app runs with the App Insights agent exactly as before; a collector that does not answer never slows the app's answers |
| Logging | Spring Boot **structured logging** (ECS JSON) fan-out: console + daily-rolling `log-<date>.log`/`.json` files + App Insights (agent ships Logback records); config-driven level; `X-Correlation-Id` on every record |
| Image | Multi-stage Temurin 21 JDK build → `eclipse-temurin:21-jre`, layered jar, non-root |
| Hardening | Read-only root FS + writable `/tmp` emptyDir, drop ALL caps, no-priv-esc, runAsNonRoot, seccomp `RuntimeDefault`, no service account token in the pod (`automountServiceAccountToken: false`) |
| Browser websites (CORS) | `app.allowed-origins` is empty in every environment, so no reply carries an origin header. To let a browser call the app, list the websites (comma-separated) in that environment's `application-{profile}.yml`, or set `APP_ALLOWED_ORIGINS` in the `env` list of that environment's chart values file, which wins over the file. Only the listed websites are allowed, with any method and any header and never credentials; a browser call from any other website is refused (403) |
| Caching | Every reply says `Cache-Control: no-store` (`NoStoreFilter`), health and error replies included |
| Supply chain | Pinned deps; Pellerex's dependency vulnerability scan checks the libraries for known security holes |
| Shutdown | A leaving pod waits 15 seconds before the app is told to stop (a `preStop` sleep in the chart), so the front door stops sending to it first and the calls it holds finish, their records with them. Then `server.shutdown=graceful`: on `SIGTERM` Tomcat finishes any call still in hand, for up to 20 seconds (`spring.lifecycle.timeout-per-shutdown-phase`). On a shard with a node collector the OpenTelemetry agent waits as long for those calls before it sends its last records, so theirs go out too (`OpenCallAwaitingSpanProcessor`). The pod has 120 seconds in all (`terminationGracePeriodSeconds`) before Kubernetes stops it outright |

## Layout

```
pom.xml                       # Spring Boot 4.2, pinned deps
Dockerfile                    # multi-stage, layered jar, App Insights and OpenTelemetry agents, non-root, unit-tests stage
applicationinsights.json      # agent self-diagnostics -> console (read-only FS friendly), every request recorded but the health calls, no query text in records
start-app.sh                  # the image's entrypoint: starts Java with the App Insights agent, or the OpenTelemetry agent when a node collector is named
opentelemetry.properties      # the OpenTelemetry agent's settings: the app's name, OTLP over gRPC, traces and log lines, at most 50 in a call
src/main/java/com/pellerex/api # Application, controllers, config, web advice, model, telemetry (the OpenTelemetry agent extension)
src/main/resources             # application.yml + application-{staging,production,qualityassurance}.yml
src/test/java/com/pellerex/api # health, sample+validation, error answers, configtree secret, website list, no-store, node collector traces and log lines tests
acceptance-tests/              # black-box tests of the running app, a Maven project of their own; no part of the app or its image
infrastructure/
  Helm/                        # Deployment+Service(ClusterIP 80-><port-number>)+ServiceAccount, health probes; reached only through the Pellerex gateway inside the cluster, no public address
  secret-provider-class-*.yaml # CSI SecretProviderClass per env (file mount only)
  aws/secret-provider-class-*.yaml # the same secrets, in files with the same names, for an app that runs on AWS
  azure-containers-pipelines.yml # unit tests -> test-coverage artifact -> docker build -> push
```

## Run locally

Secrets live under the Pellerex local-secrets convention — `~/.pellerex/secrets/<product>/`, one
file per secret, selected by `SECRETS_MOUNT_PATH` (the same env var every non-.NET scaffold uses).
`run-local.sh` exports it and seeds the dir on first run, so Spring reads it through the exact
`configtree:` path the pod uses.

```bash
./start/setup-secrets.sh     # seed ~/.pellerex/secrets/<product>/ (DbConnectionString)
./start/run-local.sh         # mvn spring-boot:run on http://localhost:<port-number>
```

```bash
curl http://localhost:<port-number>/health/ready
curl http://localhost:<port-number>/v1/hello
```

## Logging (Serilog parity)

Structured logging via Spring Boot's **native structured logging** (ECS JSON) + Logback, fanned
out to three sinks like the .NET scaffold's Serilog — zero extra dependencies:

1. **Console** — ECS JSON to stdout (always; collected by the platform).
2. **Files** — daily-rolling `log-<date>.log` (text) + `log-<date>.json` (ECS JSON) under
   `LOG_FILE_DIRECTORY` (default `logs` locally, `/var/log/app` in-cluster on a writable
   `emptyDir` — the read-only root FS stays intact), pruned after `LOG_RETENTION_DAYS`.
3. **Azure Application Insights** — the codeless `-javaagent` captures Logback records (INFO+)
   and ships them with trace↔log correlation; no appender or SDK code needed. On a shard that names
   a node collector, the OpenTelemetry agent does the same and sends them there instead (see
   "Traces and log lines to a node collector" above).

Every ECS record carries `service.name` / `service.version` / `service.environment` (per profile).
`CorrelationIdFilter` takes an inbound `X-Correlation-Id` as sent when it is at most 128 characters
of ASCII letters, digits, hyphens, underscores and dots (any other, or none, is replaced with a new
UUID), echoes it on the response, puts it in the MDC (so it lands on every record in every sink),
and emits one structured line per request, except calls to the three health addresses. Level
precedence: `LOG_LEVEL` env > profile yml > `INFO`. The health test's line (`com.pellerex.api.health`)
is the one exception: it is written at `INFO` in every environment, production included.

## Build the image

Mount the local secrets dir read-only at `/mnt/secrets-store` — the same path the CSI driver uses
in-cluster — so the container reads its secret the same way (`SECRETS_MOUNT_PATH` stays unset, so
the app's `/mnt/secrets-store` default is used, exactly as in prod).

```bash
docker build -t pellerex/managed-api-java:dev .
docker run --rm -p <port-number>:<port-number> \
  -e SPRING_PROFILES_ACTIVE=production \
  -v "$HOME/.pellerex/secrets/RepoUniqueNormalisedIdentifier:/mnt/secrets-store:ro" \
  pellerex/managed-api-java:dev
```

The image build does not run the tests: both pipelines run them first, in the Dockerfile's
`unit-tests` stage, publish the JUnit and JaCoCo XML as the `test-coverage` artifact, and stop when
a test fails. The same run on your machine writes the results under `target/unit-test-results/`:

```bash
docker buildx build --target unit-test-results --output type=local,dest=target/unit-test-results .
```

## Acceptance Tests

`acceptance-tests/` holds the app's acceptance tests: black-box tests that call the running app over HTTP, as any client does, and never load its code. It is a Maven project of its own, not a module of the app's `pom.xml`, so nothing it uses reaches the app, its image or `lockfile.json`.

- **The machinery is one package.** `com.pellerex:testing`, Pellerex's testing library for Java, holds in its acceptance part the client the tests call the app with, set-up and tear-down, the program that runs the tests, the checks every run makes, and the adapter that writes the result file. It brings JUnit with it. `acceptance-tests/pom.xml` pins its version, so moving to a new version changes that one number, and names the feed it comes from, which the app's own `pom.xml` does not need. The package's code and its own tests live in the `pellerex.ecosystem.sdk.testing.java` repository.
- **Every test has a type.** Mark the test or its class `@Tag(TestTags.RELEASE)`, `@Tag(TestTags.ACCEPTANCE)`, or both. Release tests are the only ones that ever run against a deployed copy, so they must be safe on live: light, and touching only data they create. Acceptance tests run only against a local copy. A test with no type, or with any other tag, makes the run an error.
- **Every test has a name of its own.** The result file keeps a test by its name alone, so two tests with one name, even in different classes, make the run an error.
- **Run a set** against a running copy of the app, with a Java 21 JDK and Maven installed:
  ```bash
  acceptance-tests/run.sh --type Acceptance --target http://localhost:<port-number> --out result.json
  ```
  It ends with 0 when every test passed, 1 when a test failed, and 2 when the run itself broke. The result file holds every test with every request it sent and every response it got, with secrets taken out. It fetches the pack's packages first, since the adapter comes in the package; when they cannot be fetched, the run ends with 2 and Maven's errors, and no result file.
- **Call the app** with `TestRun.client()`, using paths without a leading slash, such as `v1/hello`. When the run has a credential, a folder of files named in `ACCEPTANCE_TESTS_CREDENTIALS`, the client sends it.
- **Set-up and tear-down.** Name each record a test creates with `TestData.name("kind")`, create it through the app's API, and register how to remove it with `TestData.removeAfterTest(name, client -> client.delete(...))`. Tear-down removes it after the test, even when the test fails. A record it could not remove fails the test, and the run's result names it, so it can be found by the run's id and removed by hand.
- **Examples** are in `acceptance-tests/src/test/java/acceptancetests/examples`: one Release test, one Acceptance test, and one of both.
- **`standup.yaml`** tells the stand-up tool how to start this app in a container for a local run.

## Provisioning tokens

The platform tokeniser substitutes (among others) `RepoUniqueNormalisedIdentifier`,
`<secret-provider-class-enabled>`, the three `<{env}-namespace>` / `<{env}-keyvault-name>` /
`<azure-app-insights-connection-string-in-{env}>` tokens, `<identity-id>`, `<tenant-id>` and
`<target-branch>`. The port is the `<port-number>` token, provisioned platform-wide.
