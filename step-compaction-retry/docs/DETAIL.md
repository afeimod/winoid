# Scheduled context compaction

This bundle adds a Host plugin that counts durable `step/start` events independently for each live agent session. A step is the logged model-call unit (including its tool executions); proposed or rejected `agent/pre-step` events and goal rounds are not counted. Every 80th step, at the next pre-step boundary, it calls the existing `ctx.compaction.compactIfNeeded(agent, 'context-overflow', signal)` API. This asks the installed compaction backend to use its forced overflow-recovery policy rather than waiting for normal token pressure. Fork-inherited events are excluded from the child agent's count.

## Retry behavior

A thrown compaction error is retried up to two additional times by default, with a 500 ms delay between attempts. These values and the interval are set in `cordis.patch.yml` (`stepInterval`, `maxRetries`, `retryDelayMs`). The active turn's abort signal is passed to each attempt and to the wait; cancellation stops further retries. One due boundary is attempted only once. A `null` result means the backend found no safe range to compact, so it is treated as a completed no-op, not a failure to retry.

## Requirements and limits

The profile must already provide a `ctx.compaction` service and `sessionProjections`; this bundle does not install a second compaction engine. The installed backend decides the actual reduction. It may return no-op when there is no routed request or safe range. As with the backend, a summary cannot shrink system instructions, tool definitions, an oversized request envelope, or a single indivisible history unit. Each agent session has its own step counter. The plugin changes no DSH project root or session history itself; only the existing compaction backend may commit a summary or pruning result.
