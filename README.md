# Kaibo

Kaibo is a local execution explorer for Java applications. It runs a real command, records method invocations in its JVM and participating services, and opens a browser report. Apache Ozone is the first supported distributed application.

Kaibo captures method entries, exits, exceptions, call identities, source locations, and verified request handoffs. Each session retains its full event data and reports missing coverage. The UI provides a call graph, invocation tree, key method filter, and chronological service view.

> **Status:** v0.1 targets a built, non-HA Apache Ozone 2.4.0-SNAPSHOT checkout at revision `48cfd1b3f0` with Ratis 3.3.1. The verified IntelliJ workflow includes a client-to-OM metadata request. A four-participant key write was verified on an isolated copy of cluster data. Other Ozone revisions and topologies remain unverified. See [Verification and limits](#verification-and-limits).

## Architecture

```mermaid
flowchart LR
    User[Developer terminal] --> CLI[kaibo run]
    CLI -->|starts command with agent| Client[Ozone client JVM]
    Client -->|native Ozone RPC and trace context| OM[OM JVM with agent]
    OM -.->|when exercised| SCM[SCM JVM with agent]
    Client -.->|when exercised| DN[DN JVM with agent]
    CLI -->|begin and finish| Collector[Local collector]
    Client -->|method events| Collector
    OM -->|method events| Collector
    SCM -->|method events| Collector
    DN -->|method events| Collector
    Collector --> Store[(Saved session)]
    Store --> UI[Local browser report]
```

Ozone services run in your existing IntelliJ configurations. They need the Kaibo startup agent and one restart. Later captures reuse those JVMs. `kaibo run` starts the requested **client command** and the local collector. It does not start or attach to Ozone services.

Kaibo instruments eligible methods at class load time within the configured package scope. Cross-process links use observed Ozone trace context, RPC identities, Ratis identities, and selected asynchronous handoffs. It draws a causal edge only when the identity is matched on both sides.

```mermaid
sequenceDiagram
    actor Developer
    participant CLI as kaibo run
    participant Collector as Local collector
    participant Client as Ozone client + agent
    participant OM as OM + agent
    participant SCM as SCM + agent
    participant DN as DN + agent
    Developer->>CLI: kaibo run -- ozone sh ...
    CLI->>Collector: Begin capture
    CLI->>Client: Launch real command
    Client->>OM: Ozone RPC with trace context
    Client-->>Collector: Method events and request identity
    OM-->>Collector: Method events and matching identity
    opt Key write paths, when exercised
        OM->>SCM: Block or pipeline request
        SCM-->>Collector: Correlated events
        Client->>DN: Container or chunk request
        DN-->>Collector: Correlated events
    end
    Client-->>CLI: stdout, stderr, exit status
    CLI->>Collector: Finish after bounded drain
    Collector-->>CLI: Session health and report URL
```

## Requirements

| Component | Verified or required environment |
| --- | --- |
| Host | macOS, including Apple Silicon, for the verified workflow |
| Build | JDK 17 or newer, Maven 3.9, Node.js 20, npm 10 |
| Ozone | Existing built non-HA checkout of the revision above, with SCM, OM, and at least one Datanode configured |
| Browser | A modern browser for the local report |

The agent and client have been exercised on Temurin 17 and 21. Kaibo requires no Docker, remote backend, or external tracing collector.

## Build

From the Kaibo checkout:

```sh
mvn clean package
export PATH="$PWD/bin:$PATH"
```

The build produces `agent/target/kaibo-agent.jar`, `cli/target/kaibo-cli.jar` with the bundled UI, and the `bin/kaibo` launcher. Maven runs `npm ci` against the checked-in lockfile. Keep these artifacts together when running from a source checkout. Add the absolute `bin` path to your shell configuration if you want `kaibo` in new terminals.

## Configure an existing Ozone cluster

### 1. Configure the client

Point Kaibo at an existing built checkout:

```sh
export OZONE_REPO=/absolute/path/to/ozone
export PATH="$OZONE_REPO/hadoop-ozone/dist/target/ozone-2.4.0-SNAPSHOT/bin:$PATH"
kaibo setup --repo "$OZONE_REPO"
```

`setup` validates the checkout and build, saves its path in `~/.kaibo/repo`, and prints the service agent options. It does not edit Ozone files. Kaibo can resolve `ozone` from the saved checkout if an older terminal has a stale `PATH`.

Set `OZONE_CONF_DIR` to a client configuration directory for the **same cluster** as your IntelliJ services. In that directory's `ozone-site.xml`, enable Ozone's native trace context:

```xml
<property><name>ozone.tracing.enabled</name><value>true</value></property>
<property><name>ozone.tracing.sampler</name><value>0</value></property>
```

Leave `ozone.tracing.span.sampling` unset. A private copy of the client configuration avoids changing Ozone's tracked configuration. Preserve the cluster's addresses and other settings. For this checkout, the zero sampler retains the context needed for correlation without exporting sampled spans. Kaibo records method events independently of span export. See [Ozone's tracing documentation](https://ozone.apache.org/docs/next/administrator-guide/operations/observability/distributed-tracing/).

### 2. Configure the services in IntelliJ

In **Run → Edit Configurations**, append one VM option to each existing non-HA configuration. Use the absolute path to the agent built above.

| IntelliJ configuration | VM option |
| --- | --- |
| `StorageContainerManager` | `-javaagent:/absolute/path/to/Kaibo/agent/target/kaibo-agent.jar=SCM` |
| `OzoneManager` | `-javaagent:/absolute/path/to/Kaibo/agent/target/kaibo-agent.jar=OM` |
| `Datanode1` and other participating Datanodes | `-javaagent:/absolute/path/to/Kaibo/agent/target/kaibo-agent.jar=DN` |

Append this to each configuration's **Program arguments**:

```text
--set ozone.tracing.enabled=true --set ozone.tracing.sampler=0
```

Keep the existing `-conf`, module, storage directories, and other arguments. Stop and rerun SCM, OM, and the Datanodes **once in IntelliJ**. An already running JVM without the startup agent cannot be instrumented retroactively. Recon and S3 Gateway are not required for the initial workflows.

For a one-Datanode development cluster, check `ozone admin safemode status --verbose`. This Ozone checkout defaults to a three-Datanode safe-mode minimum. If your cluster is intentionally one-Datanode, set `--set hdds.scm.safemode.min.datanode=1` on SCM and use a suitable bucket replication configuration, such as RATIS ONE. Do not reinitialize existing SCM or OM data.

### 3. Check readiness

```sh
kaibo doctor
```

`doctor` checks the agent artifact, saved checkout, Ozone launcher, client tracing settings, local collector, and registered SCM, OM, and DN agents. It distinguishes a missing service from a running JVM without a registered agent.

## Capture a request

Run from any directory. Relative input paths refer to your current directory.

```sh
kaibo run -- ozone sh volume info /existing-volume
kaibo run -- ozone sh bucket info /existing-volume/existing-bucket
kaibo run -- ozone sh key put /existing-volume/existing-bucket/example.txt ./example.txt
kaibo view
```

The volume, bucket, and input file must already exist. A key write can replace an existing key, so choose a safe destination. Kaibo never creates cluster resources. A fully qualified path to `ozone` also works.

`kaibo run [--out DIR] [--no-command] -- <command> [args...]` preserves argument boundaries and passes stdout and stderr to the terminal. It returns the wrapped command's exit status where practical. `--out` places the session in a chosen directory. `--no-command` omits the command line from the saved report. Kaibo permits one capture at a time and retains older sessions.

The report separates the command's exit code from capture health. **Complete within scope** means the expected instrumented participants and verified boundaries were observed without known loss. It does not include every JDK, native, or operating-system call. Missing agents, unmatched handoffs, event loss, unfinished calls, and timeouts produce an **Incomplete** report.

## Explore the report

`kaibo view` opens the latest saved session. `kaibo view <session-id>` opens a specific one. It prints the local URL even if the browser does not open. Set `KAIBO_NO_OPEN=1` to print the URL only. After rebuilding, run `kaibo view --reload <session-id>` to restart only the Kaibo collector and load the new bundled UI. Reload when no capture is active.

| View | What it shows |
| --- | --- |
| **Call graph** | Aggregated method identities, directed call counts, observed RPC and asynchronous edges, pan, zoom, focus, and edge drill-down. It limits the visible subgraph and reports hidden nodes. |
| **Call trace** | Individual invocations in recorded parent and child order, including repeats, threads, durations, exceptions, and source locations. |
| **Key methods** | A heuristic selection of command, request handler, transport, storage, handoff, and error calls. The full trace remains available. Intervening graph context is dimmed to preserve exact links. |
| **Service chronology** | Individual key invocations in service lanes, ordered by estimated local wall time. Lines connect observed handoffs when both endpoints are on the current page. Independent cross-JVM work has no guaranteed total order. |

Search and service or thread filters change the presentation, not the stored events. Selecting an invocation opens its signature, source location, caller, children, timing, outcome, and boundary evidence. Capture details include health information and downloads for the full session data.

## Data and privacy

Sessions live under `~/.kaibo/sessions/<id>/` by default or `DIR/<id>/` with `--out`. Each has `session.json` and `events.ndjson`. The collector binds to `127.0.0.1` and serves the report from the shipped artifact. There is no hosted service or telemetry upload.

Kaibo does not record method arguments, return values, request bodies, or environment secrets. The command line is saved by default and may contain sensitive values. Credential redaction is best effort, so use `--no-command` when needed and treat saved traces and report URLs as private. Source locations are marked exact, ambiguous, external, or unavailable. Kaibo does not guess missing paths or lines.

## Verification and limits

A real Java fixture verified nested, repeated, overloaded, recursive, and throwing calls. A metadata request on a local Java 21 IntelliJ Ozone cluster recorded 12,235 client and OM invocations with two matched RPC receives and no reported capture gaps. A small key write on an isolated copy of Ozone data reached client, OM, SCM, and DN and exercised RPC, Ratis, and asynchronous paths. Shared OM and SCM database batch commits remain explicitly uncovered because their work cannot be assigned to one request. A successful key write on the current IntelliJ cluster has not been verified. [PROGRESS.md](PROGRESS.md) records the verification commands and results.

Other Ozone revisions, HA clusters, arbitrary transports, and all background executor paths are unverified. Constructors are recorded only where bytecode instrumentation is safe. Native, abstract, JDK, and excluded package methods are outside the default scope. Large traces are indexed in memory. The tree expands lazily, and the graphs limit visible nodes while retaining the full event file. Browser visual interaction for the latest UI changes remains unverified.

For other Java code, override the package scope:

```sh
KAIBO_INCLUDE=com.example KAIBO_EXCLUDE=com.example.noise KAIBO_REPO="$PWD" \
  kaibo run -- java -cp target/classes com.example.Main
```

The default scope covers `org.apache.hadoop.ozone`, `org.apache.hadoop.hdds`, and relevant `org.apache.ratis` packages. Generic Java correlation beyond the launching thread and supported callbacks has limited verification.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| `Cannot run program "ozone"` | Run `kaibo setup --repo /absolute/path/to/built/ozone` and check its `bin/ozone`. A full executable path also works. |
| `running without a registered agent` | Add the correct VM option in IntelliJ and restart that service. Check `kaibo doctor` again. |
| Command succeeds but capture is incomplete | Read **Capture details** for missing agents, unmatched boundaries, event loss, or drain timeout. |
| `VOLUME_NOT_FOUND` or `BUCKET_NOT_FOUND` | Check `OZONE_CONF_DIR` and resources in the target cluster. Kaibo does not provision them. |
| Report fails after rebuilding | Run `kaibo view --reload <session-id>` when no capture is active. This restarts Kaibo's collector only. |

For collector failures, inspect `~/.kaibo/server.log`. For service failures, inspect the IntelliJ run console. Keep the client and services pointed at the same initialized Ozone cluster.

## Project structure

| Path | Responsibility |
| --- | --- |
| `agent/` | Startup agent, bytecode instrumentation, event recording, Ozone correlation hooks |
| `core/` | Shared local protocol and event types |
| `cli/` | Command wrapper, collector, persistence, source mapping, bundled report server |
| `web/` | Browser report and graphs |
| `bin/kaibo` | Source checkout launcher |

## License

Kaibo's original source and documentation are available under the [MIT License](LICENSE). Bundled third-party dependencies retain their own licenses.
