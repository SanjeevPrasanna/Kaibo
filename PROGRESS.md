# Kaibo v0.1 progress

## M0 · inspection
- [x] Empty implementation tree. Apple Silicon, Temurin 17.0.21.1, Maven 3.9.11, Node 20.18.2, npm 10.8.2. No ozone on PATH. Found ~/OpenSource/ozone/ozone at 48cfd1b3f0, built hadoop-ozone/dist/target/ozone-2.4.0-SNAPSHOT/bin/ozone. jps -l showed no active services. Existing /tmp/metadata and /tmp/datanode1 with non-HA .run configurations. Neither the dist nor IntelliJ site enables tracing.
- [x] Checked Shell.execute, TracingUtil, TracingConfig (W3C, sampler 0), ozone_add_client_opts, Hadoop3OmTransport, OM and SCM translators, ContainerCommandRequestMessage, XceiverClientRatis, HddsDispatcher, OM/SCM/container state machines and Ratis 3.3.1 sources and javap. Verified upstream instrumentation, JVM, Ozone, ASM and Cytoscape references. Startup flags and actual links still need execution.
- [x] npm install fetched pinned web dependencies.
- Next: build Java agent, recording protocol, launcher and source mapping, then verify real calls. Ozone acceptance, report and packaging pending.

## M1 · recorder
- [x] mvn -o -q -pl agent -am package built the shaded ASM 9.11.1 agent. java -javaagent:agent/target/kaibo-agent.jar=OM -version loaded premain under Java 17, with the expected missing collector at this step.
- Implemented method dictionary, verifier frames, escaping exception handler, per-thread stacks, bounded event queue and worker. Added W3C / Ratis boundary extraction, completion callback propagation, source index and offline candidate filtering. Execution and source-path checks pending.
- Next: connect collector and run a real fixture before Ozone verification.

## M1 · real execution
- [x] mvn -o -q -Dexec.skip=true clean package (backend only). Using an isolated KAIBO_HOME, ran bin/kaibo run --out "<dir with spaces>" -- java -Xverify:all -cp "<fixture dir>" demo.Example 'a b' with KAIBO_INCLUDE=demo. Session ec2f786b recorded 14 invocations, 28 sequenced events, exact demo/Example.java lines, nested constructor, descriptor-distinct overloads, two nested calls each catching the inner IllegalArgumentException, escaping implicit NPE, recursive chain and callback linked to main. Checked raw rows and IDs. No losses or unfinished calls.
- [x] KAIBO_BUDGET=4 retained four, reported ten drops. run --no-command -- /bin/sh -c 'exit 37' returned 37, reported empty and missing agent. setup --repo and doctor found dist and missing JVMs. Full-path ozone sh --help through OZONE_CLIENT_OPTS captured 1087 client calls, observed sampler 0 with private OZONE_CONF_DIR, reported missing OM.
- Sandbox denies loopback by default. Ran checks with local network permission. No tracked Ozone changes made. Next: try the existing non-HA services with diagnostic startup options and verify requests before UI.

## M2 · local Ozone
- The initial all-JAR launch picked incompatible Hadoop filesystem protobuf classes. Switched to dist/bin/ozone scm, om, datanode with OZONE_SERVER_OPTS=-javaagent:...=<role> and private OZONE_CONF_DIR (IntelliJ site plus tracing enabled and sampler 0). Kept existing /tmp/metadata and Datanode1 overrides, no init. One healthy IN_SERVICE DN. CLI startup scripts tested, IntelliJ GUI not exercised.
- [x] doctor verified Java 17.0.21.1, three unique agents, native config, receiver and apply hooks. bin/kaibo run -- ozone sh volume info /tracevol succeeded. bb265df6 saved 8,074 CLIENT + 1,393 OM calls. W3C trace 16c78960dd0b5976e71b77f5bd6b593c and span 77c0551035152617 matched ServiceList and InfoVolume at Hadoop3OmTransport -> OzoneManagerProtocolServerSideTranslatorPB on two IPC threads. Exact OzoneShell.java:49 and OM translator :121. No dropped or pending events, 82 external methods. No SCM or DN activity attributed.
- [x] Repeated without restart alongside ozone sh volume info /vol1. 5559bc64 had only the two matching receives for one fresh trace, 9,236 calls.
- BLOCKED successful put: BUCKET_NOT_FOUND for /tracevol/bucket. ozone sh bucket list returned [] for tracevol, vol1 and s3v. Asked about bucket creation. No successful SCM/DN or Ratis coverage claimed yet.
- Next: inspect failure behavior and build UI from these files.

## M3 · report and failure checks
- [x] mvn -o clean package built both shaded JARs and the Vite bundle including TypeScript checks. Added streaming NDJSON reader, aggregate edges, invocation forest, focused graph, filters, health and detail panes. Route and model checks pending.
- [x] Failed ozone sh key info /tracevol/bucket/a.txt returned 255 and flagged five open calls (JVM exit). Concurrent bin/kaibo run -- /bin/true during a sleep capture refused with status 1. view accepted a prior UUID.
- Inspected Ratis TaskQueue and ContainerStateMachine with javap, added checked-supplier identity lookup and chunk Callable propagation. Stopped the three services started here. Successful write on the original cluster still blocked by missing bucket. Next: use an isolated temporary copy of the stopped metadata and DN storage for write verification. No user bucket or key changes.

## M2–M3 · real four-process run on isolated data
- [x] Copied stopped metadata and Datanode storage under /tmp, checked OM port PID and all storage paths, then used the checkout's actual binaries and a RATIS ONE fixture bucket only there. No initialization. First put hit SCM safe mode (default minimum 3, local DN count 1). Trace 9fdb527e returned 255, flagged repeated ambiguous identity groups and five open calls. Started the copy's SCM with --set hdds.scm.safemode.min.datanode=1 and waited for registration and normal safe mode exit.
- [x] bin/kaibo run -- ozone sh key put /tracevol/bucket/a.txt ./a.txt succeeded on the copy. 9941b154 saved 48,060 invocations (18,678 client, 15,858 OM, 6,143 SCM, 7,381 DN). Verified 9 RPCs including AllocateScmBlock and gRPC Raft WATCH/WRITE, 8 submit-to-apply links (OM 2, SCM 4, DN 2) by group/client/call and 81 callbacks including ChunkWriter and TaskQueue. WriteChunk and PutBlock traceparents matched HddsDispatcher. Zero drops, gaps or open invocations. Found a further per-response OM double-buffer handoff to address. Shared DB batch commits cannot be attributed to a single request.
- [x] HTTP 200 for actual saved metadata, NDJSON, HTML, JS and CSS, 404 for unauthorized POST and attempted non-report file. Transpiled the real UI model in /tmp and asserted tree reachability, aggregate call counts and fixture child order over saved sessions, including 189,805 retry calls. No browser automation. Visual interactions not checked.
- Next: instrument the verified OM response handoff, revisit health and repeat on the private copy. Successful write against original user data remains unverified.

## M2 · final data-path checks
- [x] Implemented OM double-buffer response identity handoff, native span context observation, tracked scheduled one-shot work and pending wire drain. Now flag the distinct shared OM batch commit and SCM database flush boundary when their buffer methods execute. Rebuilt and restarted on private data with the one-DN SCM setting.
- [x] In the default ~/.kaibo store, d88f4af2 saved 9,463 metadata calls. fa25d201-ff4a-43b7-b8bd-8b0b0fc62a07 saved 52,561 key-put invocations across all four JVMs, 9 RPC, 9 Ratis and 88 callback links. Asserted matching identities on both ends of all RPC and Ratis edges and two OMClientResponse.checkAndUpdateDB handoffs from OzoneManagerDoubleBuffer.add. ozone sh key info confirmed 18 bytes, RATIS ONE. Command exit 0, capture incomplete for shared commits. No shared flush assigned to a single request.
- [x] Same agents (SCM 25572, OM 27226, DN 27227), full-path metadata run 5f2fbc90 alongside an unrelated bucket info retained only ServiceList and InfoVolume. Repeated put to repeat.txt in 9752bc75 saved 41,366 calls and four participants. All four runs returned 0, flushed, no gaps, drops or pending calls. The copy used Ozone's real scripts on Java 17, not IntelliJ. Original checkout and tracked configuration untouched. No bucket or test key created in the original cluster.
- Next: finish UI navigation, packaging, README and final smoke checks.

## M4 · packaging
- [x] Added README, tree paging, invocation jump, hook readiness checks, reentrancy guard for config access, and wire drain restricted to reachable operations.
- Reconnection exposed a stale idle registration created before the service had loaded its hooks. Updated idle retry to regenerate readiness and doctor to wait for actual receivers. mvn -o clean package succeeded. Against the already running private service agents (before the idle-only retry change), doctor observed all three after collector restart. The rebuilt client and collector saved 25943ecd (9,462 metadata calls) and ff4fd890 (45,228 write calls, only the two shared-batch gaps). The UI model verified all calls and aggregate edges.
- Next: verify final agent idle registration, saved report reopening, exit/cleanup and final build artifacts.

## Final verification and remaining scope

- [x] Started the three private service JVMs with the rebuilt agent before the collector. The first doctor saw the configured sampler and live receive, Ratis and apply hooks on all three. Without a restart, the final metadata session 82e9693d had 9,462 calls and two RPCs. Successful private key put cb6392b1 had 45,228 calls across all four roles, 88 handoffs and explicit OM and SCM shared-batch gaps. Stopped all test JVMs and removed the private cluster copy, configuration, logs and fixture code. Original services are stopped as found.
- [x] After a small shutdown race fix, mvn -o clean package succeeded. Compared every uncompressed agent JAR entry with the agent used above, identical. Repeated the Java fixture with paths containing spaces. Verified redaction, --no-command, forced event loss, SIGTERM cleanup (143, no surviving sleep), exit 37 and deliberate disposable collector loss (exit 23, explicit INCOMPLETE).
- [x] bin/kaibo view selected the latest saved session. bin/kaibo view fa25d201-ff4a-43b7-b8bd-8b0b0fc62a07 invoked the system opener. Loopback report HTML, compiled JS/CSS, sessions, session.json and 22,750,247-byte events.ndjson served successfully after service shutdown. Unauthorized POST and non-allowlisted paths returned 404. Verified the frontend graph/tree model against the four default sessions and final two isolated sessions. No browser automation. Visual interaction and live IntelliJ launches remain UNVERIFIED.
- [x] README includes one-time client and service settings, commands and limitations. Four real captures retained under ~/.kaibo/sessions. The default checkout path was saved by setup. No Ozone source, tracked IntelliJ or configuration edits.

**Status** · Implemented and built. Original-data metadata passed. Successful write on original data is UNVERIFIED because /tracevol/bucket was absent. Both shared flush boundaries remain deliberately uncovered. Do not label v0.1 fully verified. To finish on the original cluster, configure and restart existing IntelliJ JVMs once per README, confirm a suitable existing bucket, key and input file, then run from the Kaibo root with the configured client on PATH:

```sh
bin/kaibo doctor
ozone admin safemode status --verbose
bin/kaibo run -- ozone sh volume info /tracevol
bin/kaibo run -- ozone sh key put /tracevol/bucket/a.txt ./a.txt
bin/kaibo view
```

Inspect RPC, callback and Ratis links, shared-batch warnings, and pan, zoom, selection, filters and trace navigation manually.

## Persistent setup on the local Mac

- Saved Kaibo and Ozone on the user's zsh PATH. The private client and service configuration is under `~/.kaibo/ozone-conf`. Backed up the shell and three IntelliJ configurations before adding the Java 17 agent settings.
- Copied the stopped cluster's initialized data to `~/.kaibo/ozone-data`. Configured SCM, OM and Datanode1 as macOS user LaunchAgents that start at sign-in. The local service helper supports `kaibo-ozone start`, `stop` and `status`.
- Created the missing RATIS ONE bucket and used `~/kaibo-test/a.txt` for the requested upload. Volume info recorded 9,229 calls in `0bc901bf`. Bucket info recorded 11,075 in `07426553`. The write recorded 49,588 across client, OM, SCM and DN in `886785c7-d9dc-4e24-946f-e4e7b9937854`. All three commands exited 0. The write retained explicit OM and SCM shared-batch coverage gaps.
- Stopped and reloaded all three LaunchAgents. `kaibo view` found the saved session while the services were stopped. After restart, `kaibo doctor` saw all three registered agents, SCM exited safe mode, and the 17-byte `b.txt` was still present. A full macOS reboot and IntelliJ GUI launches were not exercised.

## Checkout relocation

- The checkout moved to `~/OpenSource/ozone`. Updated the saved Kaibo checkout path, zsh PATH entry and three LaunchAgent files with backups. A fresh shell resolved the rebuilt launcher, and a read-only capture invoked it successfully.
- The running IntelliJ JVMs have no Kaibo service agent and use a different initialized cluster under `/tmp`. Its only listed volume was `s3v`, and SCM was in safe mode. The read of `/tracevol` returned 255, and Kaibo saved the client-only capture with the missing OM receiver flagged. The separate saved cluster data remains under `~/.kaibo/ozone-data`. Asked which cluster to use before switching services or configuration.

## IntelliJ-only service correction

- User clarified that Ozone SCM, OM and Datanode must be started in IntelliJ. Booted out and archived the three Kaibo LaunchAgent plists and their `kaibo-ozone` launcher, so they do not start at login. The running IntelliJ JVMs were left running and untouched.
- Backed up the user's current `.run` files under `~/.kaibo/ozone-config-backups/intellij-20261227-041703` and appended the startup agent and Ozone tracing options only to the existing non-HA `StorageContainerManager`, `OzoneManager` and `Datanode1` run configurations. Their existing modules and `/tmp` data paths were preserved. Copied IntelliJ's site settings into the private CLI config and added tracing there. All edited XML parsed.
- Java 21 loaded the agent JAR. A fresh shell resolved `ozone` and `kaibo`, and `ozone sh volume list` reached the running IntelliJ cluster and listed `s3v`. `kaibo doctor` reported the client tracing configured but all three running service JVMs uninstrumented. They require one restart **in IntelliJ** to load the new VM options. No live IntelliJ restart or end-to-end IntelliJ capture has been verified. The IntelliJ cluster does not have `/tracevol`; its existing data was not changed.

## Launcher fallback and IntelliJ configuration limitation

- The user's older terminal still lacked the relocated Ozone distribution on PATH. `kaibo doctor` found it from the saved checkout, but `kaibo run -- ozone ...` failed with exit 127. Updated `run` to resolve `ozone` from PATH and fall back to the single executable distribution in the configured checkout, preserving the displayed command and argument boundaries.
- `mvn -o -q -DskipTests package` passed. With PATH deliberately reduced to `/usr/bin:/bin`, `kaibo run -- ozone sh volume info /s3v` executed the real IntelliJ cluster command with exit 0 and saved 9,549 CLIENT calls in session `9aac8ce0-d3ae-4e55-858a-3e81ea97d71c`. The capture was correctly incomplete because OM was not instrumented, and no OM receiver matched. No service was started or restarted.
- IntelliJ rewrote the three `.run` files while it was open, removing the agent and tracing edits made directly on disk. The files currently do **not** contain Kaibo options. Tried accessing the running IDE through computer use, but the native pipe closed before returning UI state. User must save the VM and program options through IntelliJ's Edit Configurations UI, then restart the three services there. Do not claim the run configurations are ready or that IntelliJ-based distributed tracing has been verified.

## IntelliJ capture and report JAR repair

- User saved agent options through IntelliJ and restarted the services. `kaibo doctor` observed Java 21 SCM, OM and DN with tracing enabled, sampler 0, and required hooks. Real `/s3v` volume info session `5406d717-a91a-4471-bec2-9a1870157296` exited 0 and saved 12,235 calls across CLIENT and OM, with no incomplete reasons. The command reported complete within scope.
- Reproduced the report failure over HTTP. The old collector returned 409 `ZipFile invalid LOC header (bad signature)` for the root UI page, while the same session's `session.json` returned 200. It was still running from a CLI JAR replaced by a subsequent build. Changed the collector to preload its bundled HTML, JS and CSS into memory at startup. `mvn -o -q -DskipTests package` succeeded.
- Stopped only the identified old Kaibo collector process and used `kaibo view` to start a new one. A follow-up `kaibo doctor` saw all three IntelliJ agents reconnect. A spawned collector from the tool shell changed ports between commands, so persistent browser loading of the new page remains unverified. The next local network check was blocked because automatic approval review hit its usage limit. The user's saved session remains intact and should be reopened with `kaibo view 5406d717-a91a-4471-bec2-9a1870157296` from the user's terminal. The old URL with port 63090 is stale.

## Key methods and service chronology

- Added a **Key methods** filter based on visible, deterministic method and boundary heuristics. It keeps full recorded data, and the call graph dims context instead of inventing links over omitted methods. Added a **Service chronology** panel with per-service lanes, individual invocation nodes, observed handoff lines, approximate local clock ordering, paging and selection into the existing details pane. Handoff parents remain visible as context when boundary filters are active.
- On saved IntelliJ metadata session `5406d717`, the actual UI model selected 36 of 12,235 invocations across 26 method identities and included both RPC receive calls and their exact parent invocations. On saved four-participant write session `886785c7`, it selected 326 of 49,588 invocations across all four services and included all 17 RPC/Ratis boundary endpoints with their recorded parents. `mvn -o -q -DskipTests package` passed after the UI changes. Browser visual interaction remains unverified.
- Added `kaibo view --reload [session-id]` to restart only a matching same-user Kaibo collector after a rebuild. It does not touch IntelliJ services. This path compiled but was not executed because local process and loopback verification remained blocked by automatic approval review's usage limit. Do not use reload during a capture.

## Open-source README and license

- Rewrote README.md for a public repository with a verified support boundary, build and existing-IntelliJ setup, command examples, report views, capture health semantics, local data handling, troubleshooting, and two Mermaid diagrams for the runtime architecture and capture lifecycle. Removed machine-specific setup paths from the instructions and kept verification limits explicit.
- Added the MIT LICENSE chosen by the user with `Copyright (c) 2026 Sanjeev Prasanna`. No source or runtime behavior changed. `git diff --check` passed. Checked README fences, its two Mermaid blocks and local links to LICENSE and PROGRESS.md. No Java rebuild was needed for these documentation-only changes. Binary distribution and third-party notices were not audited.
