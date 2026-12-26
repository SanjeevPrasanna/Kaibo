# Kaibo — agent instructions

## Mission

Build Kaibo v0.1: a local, command-driven Java execution explorer for developers learning large codebases. Apache Ozone is the first supported distributed application and is the acceptance target, not a hardcoded demo.

From an existing, built Ozone checkout on macOS (Apple Silicon included), the developer should be able to run:

```sh
kaibo run -- ozone sh volume info /tracevol
kaibo run -- ozone sh key put /tracevol/bucket/a.txt ./a.txt
```

Kaibo executes the real command, records its actual method invocations in the client and participating Java services, and produces a local browser report. The developer must not need to know which methods to instrument, set breakpoints, manually join service logs, or start a profiler for each request.

The service JVMs require a one-time agent setup and restart. After that, repeated commands must work without restarting or rebuilding Ozone. Do not claim to trace an uninstrumented running JVM.

## How to work

- Read this file, DESIGN.md and PROGRESS.md before changing code. AGENTS.md controls scope; DESIGN.md defines the implementation contract.
- Inspect the existing repository before creating modules or dependencies. If empty, initialize the minimal structure in DESIGN.md.
- Make implementation decisions independently within this scope. Resolve ambiguity with the simplest working implementation.
- Build a real vertical slice, then extend it to actual Ozone cross-service requests. Prioritize tracing correctness over visual polish, then finish the UI.
- Read the real Ozone checkout and upstream API documentation where compatibility matters. Do not invent methods, wire fields, class names or script options.
- Update PROGRESS.md after substantive milestones: actual changes, verification commands/results, blockers and next action. Never mark unverified work complete.
- Do not modify the user's Ozone source or tracked configuration automatically. Do not erase data, run SCM/OM initialization again, or rebuild the entire Ozone reactor without a concrete reason.
- Keep commits/change sets focused; do not introduce unused abstractions, placeholder features, fake data, or scaffolding that will never execute.
- If a real environment is unavailable, continue implementing what can be verified locally and record exactly what remains unverified. Do not claim Ozone support was verified.

## Mandatory v0.1 features

### 1. Minimal CLI and setup

- `kaibo setup --repo /path/to/ozone`: validate the checkout/build/configuration and install or print the exact one-time local agent options for IntelliJ's existing SCM, OM and Datanode run configurations. Explain the client setup, including the actual Ozone tracing configuration needed for that checkout. Do not edit files silently.
- `kaibo doctor`: check the agent artifact, Java compatibility, repo location, collector, registered service JVMs, connector readiness and required tracing settings. Distinguish missing services from services not instrumented. Print actionable errors.
- `kaibo run [--out DIR] -- <command> [args...]`: run the real command directly, with argument boundaries, cwd, environment, stdout/stderr, exit status and signals preserved as far as practical. Start/connect to the local collector automatically; enable the client agent through the verified launcher mechanism. Start recording before the command; finalize after correlated work drains or a bounded timeout.
- `kaibo view [session-id]`: open a persistent report for a saved session. With no ID, open the latest. The URL must be printed even if opening the browser fails.
- One capture at a time for v0.1; refuse overlapping captures explicitly. Preserve old traces. No repeated Java attach attempts or manual process IDs.

The two example commands assume `ozone` is on PATH and the supplied volume/bucket exists. A fully qualified executable path must work too. Never secretly create cluster resources for the user.

### 2. Real, method-level recording

- Use JVM bytecode instrumentation at class-load time (a startup Java agent). Record method entry, exit, and thrown exceptions; retain repeated calls, nested calls, recursion and overloaded methods.
- Capture all eligible executable Java methods in the selected application scope during the correlated execution, not just a sample, selected annotations, logs or manually configured breakpoints.
- Default Ozone scope: `org.apache.hadoop.ozone.*`, `org.apache.hadoop.hdds.*`, and relevant `org.apache.ratis.*` methods. Add a simple package-include/exclude override for other Java codebases and noise reduction.
- For every invocation, retain the fully qualified class, method, JVM descriptor, source filename and line when available, service/JVM identity, thread, invocation ID, parent invocation ID, order, elapsed time and outcome.
- Resolve repository-relative source paths using original bytecode metadata plus an index of the actual checkout. Distinguish exact, ambiguous, external and unavailable source locations. Never guess a path or line.
- Constructors may be recorded only at verifier-safe locations; native/abstract methods and uninstrumentable code are not promised. Exclude JDK internals, Kaibo itself, unrelated libraries and unrelated periodic tasks by default.
- Preserve application semantics. Do not modify requests, swallow application exceptions, or log arguments, return values, environment secrets or payload bodies.

### 3. Correlated distributed traces

- A CLI execution is one capture session, possibly containing multiple related trace IDs.
- Connect actual client, OM, SCM and Datanode work through Ozone's existing trace context and verified RPC / asynchronous handoff identities. Carry causality across threads and processes. Scope by the real command, not simply by time proximity or an idle cluster.
- Do not draw edges between unrelated work. Keep exact observed parent/child links separate from unresolved boundaries. See DESIGN.md.
- Capture sessions must show participants, missing instrumentation, unknown source locations, uncovered boundaries, dropped events, incomplete calls and final status.
- "Complete" always means complete within the declared instrumentation scope and verified boundaries, not every OS/JDK/native operation. If correlation or recording is incomplete, report it prominently. Do not manufacture a graph to hide a gap.

### 4. Useful local web UI

- Build a real, polished, responsive developer interface served locally from the shipped Kaibo artifact. No hosted backend or external CDN runtime dependency.
- Default view: session summary, service/thread filters, searchable method list, and interactive call graph. Support pan, zoom, collapse/expand, selection and fit-to-view.
- Call trace: expandable invocation tree or forest in actual recorded parent/child order; show service and thread changes, duration, exceptions, source file and line. Preserve repeated invocations.
- Graph: aggregate identical method identities for a readable overview; display directed call counts; distinguish verified RPC/async edges from direct calls. Provide drill-down into the exact invocations behind a node/edge.
- Details pane: class, method signature, service, source location, caller, children, timing, invocation outcome and copyable source path. Show gaps honestly. A click must lead to meaningful detail.
- Show command and result, recording scope, capture health, and incomplete reason. Search/filter should not change the underlying trace or pretend excluded nodes never ran.
- Use a restrained dark developer-tool aesthetic, clear typography, neutral panels, one accent color and consistent service colors. Avoid decorative labels, giant marketing headers, distracting animations, clutter and illegible graph edges.
- Large traces must remain explorable: lazy-expand the tree, limit graph rendering to a focused subgraph, show that nodes were hidden, and retain/export the full captured trace. No arbitrary silent truncation.

## Non-goals

No production observability platform, distributed deployment, Kubernetes, Docker requirement, dynamic JVM attach, continuous monitoring, flamegraph sampling as a substitute for method events, AI explanations, static call graph analysis, arguments/object snapshots, code editor, accounts, database, cloud ingestion, dashboards unrelated to captures, support for non-Java languages, or broad framework compatibility promises. Recon and S3 Gateway are not required for the initial Ozone workflows. HA clusters are out of scope for initial acceptance.

No Playwright, Selenium, Cypress, E2E browser automation, screenshot snapshot tests, coverage targets, extensive test scaffolding, CI setup, or speculative benchmarks. Do not spend time on them. Instead perform a focused real build and smoke verification (below). Small temporary fixtures or targeted regression checks are allowed only when needed to prove a hard correctness invariant. Do not retain a second testing project.

## Definition of done — do not weaken

1. A clean build yields a working Java agent, CLI launcher and bundled UI. Verify them, not just compilation of individual files.
2. Run a small real Java command with nested/repeated/throwing methods; confirm trace events and parent/child identity match the actual execution, including exceptional exits. Verify graph and tree are generated from those events.
3. Run against the user's built, healthy local Ozone cluster (client + OM + SCM + at least one DN). A metadata operation must show correlated client-to-OM work. A small key write must show correlated participants exercised by that operation, including SCM and DN when they actually participate. Inspect real RPC and thread handoffs, including Ratis paths exercised by the operation; record any actual gaps.
4. Repeat captures without service restarts. Verify unrelated activity or a second command does not pollute the selected request. Verify missing agents and event loss produce explicit incomplete status rather than apparent success.
5. Open a real report in the browser or verify its routes and interact with the graph manually if browser access is available; no browser automation. The report must load saved sessions, show filenames, methods, searchable graph/tree and details.
6. Preserve the wrapped command exit code, including failure. Prove basic failure handling and cleanup. No fake success when an agent is missing, a trace is empty, or the collector fails.
7. Provide a concise README with install/build commands, one-time IntelliJ setup, two real Ozone examples, troubleshooting, and actual limitations. Keep PROGRESS.md accurate.

If item 3 cannot be executed on the available machine, mark Ozone integration unverified and give the exact remaining commands. Do not advertise v0.1 as fully verified until real end-to-end acceptance passes.
