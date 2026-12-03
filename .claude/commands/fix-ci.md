---
description: Fetch the latest failed GitHub Actions run, read only the failed step, fix minimally, push
---
Use GitHub MCP (or `gh api repos/{owner}/{repo}/actions/runs?status=failure&per_page=1`) to get the latest failed run. Read ONLY the failed step's log; extract the actual Error/Exception line (ignore warnings and download logs). If the failure is transient (network, artifact download), say so and re-run nothing. Otherwise apply the smallest fix as a diff, commit, push, and report the new run's result in one line.
