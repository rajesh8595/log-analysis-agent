# log-analysis-agent

The Log Analysis Agent is an AI-powered service that watches application logs in Elasticsearch or OpenSearch and, for every new error pattern it finds, produces a report that helps support teams, developers and SREs identify and resolve the issue:

- **Error summary** – what is failing, how often, and the impact
- **Likely root cause** – with the evidence from the logs, and a confidence level
- **Affected service** – which may be a failing dependency rather than the service that logged the error
- **Relevant log lines** – quoted from the logs
- **Suggested troubleshooting steps** – ordered, starting with the fastest check

**Stack:** Java 21, Spring Boot 4.1, Elasticsearch/OpenSearch (REST API), Kafka, Claude (Anthropic Java SDK), Docker/Kubernetes.

## How it works

```mermaid
flowchart LR
    ES[(Elasticsearch /<br/>OpenSearch<br/>logs-*)] -- "1. poll new error logs" --> M[LogMonitor]
    M -- "2. group by fingerprint" --> T1[[Kafka<br/>log-agent.incidents]]
    T1 --> P[IncidentProcessor]
    ES -- "3. surrounding logs<br/>of the service" --> P
    P -- "4. analyse" --> LLM[Claude]
    P -- "5. store" --> R[(log-analysis-reports)]
    P -- "5. publish" --> T2[[Kafka<br/>log-agent.reports]]
    R --> API[REST API]
```

1. **Poll.** Every 30 s `LogMonitor` reads the error-level logs written since the last checkpoint. The checkpoint is stored in the search engine (`log-agent-state`), so a restart continues where it stopped.
2. **Group.** Each log is reduced to a fingerprint: service + exception type + the message with ids, numbers, IPs and timestamps removed. A thousand repeats of one failure become a single incident with a count and a few samples. A fingerprint that already raised an incident is not raised again for 15 minutes.
3. **Queue.** Incidents go to Kafka. Monitoring therefore never waits for the LLM, and a failed analysis is retried with back-off (up to 10 minutes) before the incident is parked on `log-agent.incidents-dlt`.
4. **Analyse.** `IncidentProcessor` fetches what the service logged just before and after the incident (all levels) and sends incident, samples and context to the LLM, which must answer in a fixed JSON schema.
5. **Deliver.** The report is indexed into `log-analysis-reports` and published to `log-agent.reports`, where alerting, ticketing or chat integrations can consume it.

Example report:

```json
{
  "id": "5d1c0f0e-8a43-4a43-9d57-1f2a6f0b9a11",
  "generatedAt": "2026-11-26T10:15:42Z",
  "errorSummary": "payment-service failed to charge 4 payments in 15 seconds because it could not get a database connection...",
  "likelyRootCause": "The HikariCP pool (10 connections) is exhausted. A settlement job started at 10:14:50 and a 12.8 s UPDATE on settlements holds connections...",
  "affectedService": "payment-service",
  "severity": "HIGH",
  "confidence": "HIGH",
  "relevantLogLines": ["... WARN [payment-service] HikariPool-1 - Pool stats (total=10, active=10, idle=0, waiting=41)"],
  "troubleshootingSteps": ["Check pg_stat_activity for long-running statements on settlements ...", "..."],
  "reportingService": "payment-service",
  "fingerprint": "9f2c41d07ab35e61",
  "exceptionType": "java.sql.SQLTransientConnectionException",
  "occurrences": 4,
  "firstSeen": "2026-11-26T10:15:12Z",
  "lastSeen": "2026-11-26T10:15:27Z",
  "model": "claude-opus-5-5"
}
```

## Quick start (Docker)

Requires Docker and an [Anthropic API key](https://platform.claude.com/).

```bash
export ANTHROPIC_API_KEY=sk-ant-...        # PowerShell: $env:ANTHROPIC_API_KEY="sk-ant-..."
docker compose up --build                  # OpenSearch + Kafka + agent
./scripts/seed-logs.sh                     # in a second terminal: writes a sample incident
curl -s localhost:8080/api/v1/reports      # reports appear within about a minute
```

## Run against your own cluster

Requires JDK 21. Maven is downloaded by the wrapper.

```bash
export ANTHROPIC_API_KEY=sk-ant-...
export SEARCH_URL=https://my-cluster:9200 SEARCH_USERNAME=agent SEARCH_PASSWORD=...
export KAFKA_BOOTSTRAP_SERVERS=my-kafka:9092
./mvnw spring-boot:run
```

The search user needs read access to the log indices and read/write access to `log-analysis-reports` and `log-agent-state`.

### Tell the agent what your logs look like

The defaults expect documents like `{"@timestamp": ..., "level": "ERROR", "service": "orders", "message": "...", "stack_trace": "..."}`. For other layouts set the field names, for example for ECS:

```bash
AGENT_SEARCH_LEVEL_FIELD=log.level
AGENT_SEARCH_SERVICE_FIELD=service.name
AGENT_SEARCH_STACK_TRACE_FIELD=error.stack_trace
```

## Configuration

All settings live in [application.yml](src/main/resources/application.yml). Any of them can be overridden with an environment variable (`agent.monitor.poll-interval` → `AGENT_MONITOR_POLL_INTERVAL`).

| Setting | Default | Meaning |
|---|---|---|
| `agent.search.base-url` (`SEARCH_URL`) | `http://localhost:9200` | Elasticsearch or OpenSearch endpoint |
| `agent.search.username` / `password` / `api-key` | – | Basic auth, or an Elasticsearch API key |
| `agent.search.index-pattern` | `logs-*` | Indices to monitor |
| `agent.search.*-field` | see above | Names of the timestamp, level, service, message and stack trace fields |
| `agent.search.error-levels` | `ERROR,FATAL,CRITICAL` | Levels that count as errors (case-insensitive) |
| `agent.monitor.poll-interval` | `30s` | How often to look for new errors |
| `agent.monitor.initial-lookback` | `15m` | How far back the very first poll reads |
| `agent.monitor.min-occurrences` | `1` | Repeats needed within one poll before an incident is raised |
| `agent.monitor.cooldown` | `15m` | Silence period per error pattern after an incident |
| `agent.monitor.max-events-per-poll` | `1000` | Cap on logs read per poll; during an error storm counts become a lower bound |
| `agent.monitor.context-window` / `context-lines` | `2m` / `40` | Surrounding logs given to the LLM |
| `agent.llm.model` | `claude-opus-5-5` | Claude model |
| `agent.llm.effort` | `medium` | Reasoning depth: `low`, `medium`, `high`, `xhigh`, `max` |
| `agent.llm.refusal-fallback` | `true` | If a safety classifier declines a request, let the API retry it on a fallback model |
| `agent.kafka.incident-topic` / `report-topic` | `log-agent.incidents` / `log-agent.reports` | Topic names |
| `spring.kafka.bootstrap-servers` (`KAFKA_BOOTSTRAP_SERVERS`) | `localhost:9092` | Kafka brokers |

Cost is driven by `cooldown` and `min-occurrences`: one LLM call is made per distinct error pattern per cooldown period, regardless of how many times the error repeats.

## REST API

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/api/v1/reports?service=&size=20` | Latest reports, newest first; `service` matches the affected or reporting service |
| `GET` | `/api/v1/reports/{id}` | One report |
| `POST` | `/api/v1/analyze` | Analyse pasted log lines on demand (not stored) |
| `GET` | `/actuator/health` | Health, with `/liveness` and `/readiness` probes |

```bash
curl -s localhost:8080/api/v1/analyze -H 'Content-Type: application/json' -d '{
  "service": "orders",
  "logLines": ["2026-11-26 10:15:01 ERROR OrderService - Could not save order 42: connection timed out"]
}'
```

## Kubernetes

Build and push the image, then follow the header of [k8s/log-analysis-agent.yaml](k8s/log-analysis-agent.yaml): create the secret, adjust the ConfigMap to your cluster, apply.

Run a single replica. The poll checkpoint and the cooldown list are held per instance, so several replicas would raise duplicate incidents.

## Development

```bash
./mvnw test
```

`PipelineIntegrationTest` runs the whole flow with an embedded Kafka broker, a small fake of the search REST API and a stubbed LLM, so no external services or API key are needed.

To use a different LLM provider, implement [LogAnalyzer](src/main/java/com/loganalysis/agent/analysis/LogAnalyzer.java) as a Spring bean and set `agent.llm.provider` to anything other than `claude`.

## Things to know

- Logs are sent to the Anthropic API for analysis. If your logs contain personal or confidential data, mask it before it is indexed or check that this is acceptable under your data policies.
- Messages and stack traces longer than `agent.llm.max-log-chars` (6000) are shortened before being sent, and marked as truncated.
- The agent only talks to the search engine through `_search` and `_doc` REST calls that are identical in Elasticsearch 7.10+/8.x and OpenSearch 1.x/2.x.
- Keep the agent's own logs out of the monitored index pattern, or exclude its service name, so it does not analyse its own errors.
