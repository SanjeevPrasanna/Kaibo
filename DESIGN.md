# Kaibo v0.1 — implementation contract

## Architectural choice

Use one Java 17-compatible Maven build for the JVM agent, collector, and CLI; a small React + TypeScript + Vite frontend with Cytoscape.js (or equivalent established graph library), embedded as static assets in the local server. Choose a dependency version proven compatible with the actual Ozone JDK and Maven environment. Support Java 17 first, and verify any newer JDK actually used by the local services. Do not add Rust, JNI, a separate message broker or a database in this version.

ASM is the preferred instrumentation library: it exposes method bytecode and original source-line metadata. Use a current compatible ASM version and shade/relocate it and other agent dependencies so they cannot conflict with Ozone. Byte Buddy is an acceptable alternative if it supplies equivalent metadata and correct exceptional exits. Use one, not both unless necessary. Prefer JDK HTTP facilities and a small JSON library over a large backend framework.

Suggested structure (adapt only when genuinely useful):

```
kaibo/
  AGENTS.md
  DESIGN.md
  PROGRESS.md
  README.md              # real install/run guide, written as implementation lands
  pom.xml
  agent/                 # premain, transformer, trace runtime, correlation hooks
  core/                  # shared protocol/model, source mapping, report assembly
  cli/                   # command launcher, local collector and HTTP server
  web/                   # React/TypeScript UI
  bin/kaibo              # executable shell launcher
```

The final build must produce a self-contained agent JAR and usable Kaibo launcher/server with compiled UI. Pin dependency versions. Keep the Maven build independent of Ozone's reactor. Do not ship a dev server as the normal user workflow.

## Data path

```
           one-time premain agent options
               |          |          |
  Ozone CLI    OM         SCM        Datanode(s)
   [agent]   [agent]    [agent]      [agent]
       |        |          |           |
       +--------+----------+-----------+  events + causal links
                         |
                loopback collector
                         |
            session files / derived graph
                         |
                     local UI

  kaibo run -- <command>
      start session -> arm agents -> spawn command
      -> correlate -> drain -> finalize -> print/open URL
```

Services can start before the collector exists; agents should reconnect/register on a bounded backoff and be cheap when idle. The CLI must wait for needed registered agents to acknowledge readiness before starting a full capture, or explicitly report degraded/missing service coverage. A missing required service is a setup error, not a reason to fake its trace. Avoid requiring SCM/DN participation for a metadata-only command. Recognize agent instance UUIDs, not just PIDs. Make the agent runtime reachable from instrumented app classloaders without leaking dependencies.

## Instrumentation

- Install a ClassFileTransformer in premain. Match package scope and never instrument tracing internals. Select eligible implemented methods; use verifier-safe bytecode transformations and preserve stack frames, constructor safety and exceptional paths.
- Inject entry and exit hooks, including exceptions escaping the method. Pair calls through a thread-local stack and assign unique invocation IDs. Do not count an ordinary caught exception as the outer method failing.
- Guard reentrancy (the tracing runtime can itself call instrumented code) and isolate instrumentation failures. A failure that leaves methods uninstrumented must be reported. Never allow a tracing failure to crash otherwise healthy application work after startup.
- Metadata dictionary: original binary class name, method and JVM descriptor, source-file attribute, first meaningful source line, code source/classloader identity, repo path and mapping status. Store metadata once per method rather than copying full strings with every event.
- Runtime: inexpensive disabled path; buffer compact events and batch-write on dedicated workers; bounded queues with explicit drop counters. No synchronous network or disk I/O for every method, no stack-walking for every call, no unbounded thread-local or cross-session state. Configure a bounded capture event budget; if exceeded, keep the result but flag it incomplete. Defaults should be practical for small Ozone commands, revisited after real verification.
- Use monotonic clocks for within-process timings; record wall-clock anchor for display. Across processes or threads, rely on recorded causal links (not timestamp sorting) for ordering. Show independent branches as concurrent or unordered.

## Correlation: correctness-critical Ozone adapter

This is the difficult part. Implement it before investing heavily in UI. A generic agent alone cannot know which server-side method belongs to a particular shell command.

1. Give each `kaibo run` a new capture UUID. Inject it only into the launched client JVM through agent options or a private env variable. Register the client's Ozone trace context / root operation with the capture. Do not patch wire messages or treat a capture UUID as an Ozone trace ID.
2. Inspect the actual Ozone checkout. Locate CLI dispatch, native tracing initialization, RPC send/receive metadata, service request handlers, executor handoffs and Ratis/data-plane callbacks for the chosen operations. Verify the exact API and on-wire context used at that revision. Ozone's documented OpenTelemetry tracing can be enabled via `ozone.tracing.enabled=true` where supported. Configure existing tracing deliberately with non-sampling for the targeted local recordings where the version supports it; do not require Jaeger or an external collector. Trace SDK spans are correlation anchors, not a substitute for method invocation events.
3. Observe and preserve actual Ozone trace/span IDs, RPC call identities or other stable request identifiers at the send and receive boundaries. Link by identities that can be verified on both sides; store the evidence type. Use the application's tracing context in its own classloader; avoid replacing its global tracer provider or accidentally suppressing built-in initialization.
4. Associate local calls with the relevant operation context; on executor/async handoffs propagate or observe the actual context/identity, and restore the prior context in finally blocks. For Ratis or other paths without an active trace context, bind the appropriate verified request/log identity from submit to application where available. Handle worker reuse and multiple related RPCs. Clean mappings when operations finish or expire.
5. Some methods execute before native context is installed or during a handoff. Capture entry/exit within a bounded candidate operation scope only where necessary, then retain them only when the observed correlation verifies ownership. Never assign all background work during the capture window to the request. If no reliable identity exists, emit an uncovered boundary; no guessed causal edges. Tests on the actual paths decide whether v0.1 meets its coverage goal.
6. After client exit, wait for outstanding known request branches and buffered event flush acknowledgements, subject to a bounded configurable drain timeout. Flag unfinished branches, missing agent acknowledgements and dropped events. Do not claim downstream work ended when the CLI exited. Never wait indefinitely for background services.

Prefer small version-specific boundary hooks in the adapter to a general distributed context propagation framework. Keep the instrumentation layer generic. The first release supports the user's local, non-HA Ozone topology; compatibility with other versions has to be verified explicitly.

## Records and persistence

Use a versioned JSON/NDJSON format. Suggested fields, not a requirement to implement a huge schema:

| Record | Required data |
| --- | --- |
| agent | instance ID, PID, service, Java version, agent version, scope, readiness |
| method | method ID, binary class, name, descriptor, source file/line, path status |
| entry | session ID, agent ID, thread ID, sequence, invocation ID, parent invocation ID, method ID, monotonic time, context reference |
| exit | invocation ID, monotonic time, outcome, exception class if thrown |
| causal link | source and target invocation/context identity, RPC/async type, observed evidence |
| capture health | per-agent counts and sequence gaps, drops, skipped/failed instrumentation, pending calls, unresolved boundaries |
| session | original argv (redacted where needed), repo path, timestamps, command status, participants, scope, completion status/reasons |

Persist sessions atomically under `~/.kaibo/sessions/<session-id>/` by default, or under the specified output directory. Keep raw method records, metadata and links as the source of truth; derive graph/trace views from them. A failed or partial session remains viewable. Never commit local trace artifacts to Ozone. Use per-session IDs and schema versions. Avoid unnecessary serialization of the entire large graph at once.

Invoke the real command using a process API, not string concatenation or a shell eval. For Ozone, inspect the actual launch script and verify that the selected environment/JVM options affect the actual client JVM without overwriting existing options. Do not globally set JAVA_TOOL_OPTIONS in the user's shell. Handle paths with spaces. Do not require an absolute hardcoded repository path.

Local HTTP server: bind to 127.0.0.1 only, protect agent registration/ingestion with a local secret, avoid permissive CORS/arbitrary file APIs, use read-only allowlisted session endpoints, and do not expose arbitrary source paths. Restrict local data to the recording user where practical. No telemetry, external calls or source uploads. Do not record payloads/args/return values from instrumented methods; CLI argv can itself contain secrets, so redact recognized credential values and allow opting out of command persistence.

## Browser report

Use the actual persisted session, not generated sample data. Render:

- Header: command, exit code, duration, participants, completion state and reasons.
- Sidebar: session picker, method search, service/thread filters, optional focus on a method.
- Main: Call Graph and Call Trace views. Aggregated graph has method-identity nodes and observed edge counts; exact trace has distinct invocations and causal transitions. Synthetic display-only roots/grouping must be labeled.
- Details pane: source location, method signature, timings/counts, caller/callee invocations and errors. Source navigation is a copyable repo-relative path plus line; embedded source viewer is not required.
- Large datasets: lazy children, focus graph around selected/root node, pagination or virtualization as necessary. Clearly indicate filtering and hidden work.

Session health means complete *within observed scope*: all expected/participating agents ready, no known event loss, unclosed invocation, unsupported exercised boundary or timeout. Unknown file path is a source-mapping limitation and must be visible. Completion is distinct from command success.

## Reference material to verify while implementing

- Apache Ozone distributed tracing: https://ozone.apache.org/docs/next/administrator-guide/operations/observability/distributed-tracing/
- Java instrumentation and premain: https://docs.oracle.com/en/java/javase/17/docs/api/java.instrument/java/lang/instrument/package-summary.html
- JVM class file source/line attributes: https://docs.oracle.com/javase/specs/jvms/se17/html/jvms-4.html
- ASM: https://asm.ow2.io/
- Cytoscape.js: https://js.cytoscape.org/

The checked-out code, not a guessed example from docs for another version, is authoritative for Ozone-specific hooks. No dependency on external services at runtime.
