# Kickoff prompt

Build Kaibo v0.1 in this repository. Read AGENTS.md, DESIGN.md and PROGRESS.md completely and treat them as the implementation contract. First inspect the workspace and existing Apache Ozone checkout/configuration. Then implement a working Java-agent-to-CLI-to-graph vertical slice with real method events; prioritize verified distributed request correlation and source mapping before UI polish. Finish with the bundled browser UI, exact setup/run instructions and the required smoke verification.

Do not stop at a proposal, scaffold, mock graph, sampled stack trace, or a list of code changes. Make the actual tool work. Execute the build and the smallest useful real checks; do not create Playwright/Selenium/Cypress/browser automation, a broad test suite, CI, benchmarks or unrelated features. Do not silently modify my Ozone project or reinitialize its data. Update PROGRESS.md as each milestone is actually achieved. Do not falsely claim complete distributed coverage when a service or handoff has not been verified. If the actual Ozone environment is unavailable, finish what can be verified and provide the precise remaining commands.

Optimize for a developer running `kaibo run -- ozone ...` after a one-time local setup, then immediately exploring the real execution call trace and graph in a browser.
