# Kaibo

Kaibo records Java method calls during a local command and opens a searchable call graph and invocation tree. Each report separates the command result from recording health. The Ozone adapter targets a non-HA 2.4.0-SNAPSHOT checkout at `48cfd1b3f0` with Ratis 3.3.1.

## Build on macOS

Use JDK 17, Maven 3.9 and Node 20 with npm. From the Kaibo root, run

```sh
mvn clean package
export PATH="$PWD/bin:$PATH"
```

Maven installs the locked web dependencies and embeds the production bundle. Keep `bin/kaibo`, `agent/target/kaibo-agent.jar` and `cli/target/kaibo-cli.jar` in place. No frontend server, external telemetry collector or runtime downloads are needed.

## One-time Ozone setup

Set `repo` to your existing built checkout. For the verified snapshot, the following creates a private client configuration copy. Keep any existing site-specific cluster settings. If you already have a configured client directory, use it instead of copying the distribution defaults.

```sh
repo="$HOME/OpenSource/ozone"
dist="$repo/hadoop-ozone/dist/target/ozone-2.4.0-SNAPSHOT"
export PATH="$dist/bin:$PATH"
export OZONE_CONF_DIR="$HOME/.kaibo/ozone-conf"
mkdir -m 700 -p "$OZONE_CONF_DIR"
cp -Rn "$dist/etc/hadoop/." "$OZONE_CONF_DIR/"
kaibo setup --repo "$repo"
```

Setup records the checkout path in `~/.kaibo/repo` and prints the exact VM options. It leaves Ozone files untouched. Inside the client's `ozone-site.xml`, add or update these properties within `<configuration>` and leave `ozone.tracing.span.sampling` empty.

```xml
<property><name>ozone.tracing.enabled</name><value>true</value></property>
<property><name>ozone.tracing.sampler</name><value>0</value></property>
```

Ozone initializes its own OpenTelemetry provider. With this checkout the zero ratio preserves W3C trace and span IDs while suppressing sampled span exports. Kaibo records method calls independently. See [Ozone distributed tracing](https://ozone.apache.org/docs/next/administrator-guide/operations/observability/distributed-tracing/).

In IntelliJ, append the corresponding VM option printed by setup to **StorageContainerManager**, **OzoneManager** and each **Datanode** configuration. The suffixes are `=SCM`, `=OM` and `=DN`. Keep the original program parameters, including the storage directories, and append

```text
--set ozone.tracing.enabled=true --set ozone.tracing.sampler=0
```

Start or restart these services once. Use the existing initialized data. For a single-Datanode development cluster, check `ozone admin safemode status --verbose`. This checkout defaults to three Datanodes. If appropriate for that topology, append `--set hdds.scm.safemode.min.datanode=1` to the SCM program parameters and use a RATIS ONE bucket. Wait for normal safe mode exit.

```sh
kaibo doctor
kaibo run -- ozone sh volume info /tracevol
kaibo run -- ozone sh key put /tracevol/bucket/a.txt ./a.txt
kaibo view
```

Use an existing volume and bucket, a small local file and an expendable key name. Ozone put can overwrite a key. Kaibo never provisions the prerequisites. An absolute path to `bin/ozone` also works. Keep the PATH and client configuration exports for subsequent terminals. The wrapper appends its client option to `OZONE_CLIENT_OPTS` only for the wrapped process. Service agents reconnect automatically. A running JVM without the startup option needs a restart.

## Explore and retain a capture

Select a method or double-click a graph node to focus. Click an edge to step through its exact calls. **Key methods** narrows the method list using a visible heuristic for command, request handler, transport, storage, handoff and error calls. The call graph keeps intervening context dimmed so it does not invent edges. **Handoffs only** finds cross-thread and service transitions. **Service chronology** shows individual key invocations in service lanes, ordered by estimated local wall time. It draws only observed handoffs whose endpoints are on the current page. Across JVMs, times are approximate and independent branches have no guaranteed total order. **Show in trace** opens the selected invocation's ancestry. Direct siblings follow recorded order. Capture details link to the session metadata and full event download.

- `kaibo view <session-id>` reopens a saved capture. The URL is always printed. Set `KAIBO_NO_OPEN=1` to skip launching the browser. After a Kaibo rebuild, use `kaibo view --reload <session-id>` to restart only the Kaibo collector and load the new bundled UI. Do this when no capture is running.
- Sessions live under `~/.kaibo/sessions/<uuid>/` or `kaibo run --out DIR -- ...` under `DIR/<uuid>/`. Keep the local index for lookup. The loopback collector and reports share a process. Treat report URLs as private.
- `session.json` contains scope, health, agents and command status. `events.ndjson` contains method definitions, paired entry and exit sequences, monotonic timestamps, local and verified causal parents, and exception classes. Missing exits remain open. Source paths use package and class-file metadata against the checkout, including generated sources. External, ambiguous and unavailable files are labeled.
- Use `--no-command` before `--` for sensitive commands. Argument redaction is best effort. Method arguments, payloads and values are never recorded. Child stdout and stderr go directly to the terminal.
- One capture at a time. Default bounds are 500,000 invocations per JVM, a 65,536-event queue and 4,000 ms drain plus bounded flush. Set `KAIBO_BUDGET` or `KAIBO_DRAIN_MS` for a run. Drops, missing agents, unmatched sends, ambiguous identities and unfinished calls degrade health independently of the exit code.

## Other Java code and limitations

```sh
KAIBO_INCLUDE=com.example KAIBO_EXCLUDE=com.example.noise KAIBO_REPO="$PWD" \
  kaibo run -- java -cp target/classes com.example.Main
```

Use comma-separated package prefixes. JVM properties `-Dkaibo.include=...` and `-Dkaibo.exclude=...` override the environment at agent startup. Defaults cover Ozone, HDDS and Ratis excluding its shaded third-party code. A generic Java capture follows the launching thread and supported one-shot callbacks. Direct Java launches receive a JVM option. Other launchers use child-only `JAVA_TOOL_OPTIONS`. Native, abstract, uninstrumentable code, constructor work before safe initialization and arbitrary worker pools are outside guaranteed coverage.

**Verified locally** on Apple Silicon with Temurin 17 and an IntelliJ cluster on Java 21. The IntelliJ `/s3v` metadata operation correlated CLIENT and OM with 12,235 calls. Small key writes ran on an isolated copy of a stopped cluster with a test bucket and the built service launchers. A successful write on the current IntelliJ cluster is unverified. See [PROGRESS.md](PROGRESS.md) for evidence.

The adapter joins W3C traceparent plus operation at RPC boundaries, Ratis group/client/call identities at submit and apply, and observed task or response identities for selected handoffs. Shared database commits and periodic work cannot be assigned to an individual request. Writes reaching shared buffers explicitly report incomplete coverage. Repeated indistinguishable RPCs stay separate. HA, arbitrary transports, other versions and all background executor paths are unverified. Large captures are indexed in memory.

If a service is missing, check its startup log and `kaibo doctor`. Confirm all processes use the same OS user and `KAIBO_HOME` (default `~/.kaibo`). Check the active client site and whether the matching service agent registered before launch. A JVM class-sharing warning can appear when the agent makes hooks available to application classloaders. On collector errors, inspect `~/.kaibo/server.log` and retry `kaibo view` for saved sessions. A collector crash can lose an in-flight capture.
