import { z } from 'zod';
import { createStepGate } from './cadence.js';

export { createStepGate } from './cadence.js';
export const inject = ['compaction', 'sessionProjections'];

const DEFAULTS = Object.freeze({
  stepInterval: 80,
  maxRetries: 2,
  retryDelayMs: 500,
});

const LIMITS = Object.freeze({
  stepInterval: 1_000_000,
  maxRetries: 10,
  retryDelayMs: 60_000,
});

const STEP_COUNT_PROJECTION = Object.freeze({
  key: '@local/compaction-step-retry/step-count',
  stateVersion: 1,
  stateSchema: z.object({
    steps: z.number().step(1).min(0),
    inheritedEventCount: z.number().step(1).min(0),
  }),
  init: (_header, inheritedEventCount) => ({ steps: 0, inheritedEventCount }),
  apply: (state, event) => {
    if (event.type !== 'step/start' || event.seq < state.inheritedEventCount) return state;
    return { ...state, steps: state.steps + 1 };
  },
});

function integerOption(config, key) {
  const value = config[key] ?? DEFAULTS[key];
  if (!Number.isInteger(value) || value < 0 || value > LIMITS[key]
    || (key === 'stepInterval' && value === 0)) {
    throw new TypeError(
      `compaction-step-retry: ${key} must be an integer from `
      + `${key === 'stepInterval' ? 1 : 0} to ${LIMITS[key]}`,
    );
  }
  return value;
}

function waitForRetry(ms, signal) {
  if (ms === 0) return Promise.resolve();
  return new Promise((resolve, reject) => {
    if (signal.aborted) {
      reject(signal.reason ?? new Error('compaction retry aborted'));
      return;
    }

    const cleanup = () => signal.removeEventListener('abort', onAbort);
    const timer = setTimeout(() => {
      cleanup();
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      cleanup();
      reject(signal.reason ?? new Error('compaction retry aborted'));
    };
    signal.addEventListener('abort', onAbort, { once: true });
  });
}

function errorMessage(error) {
  return error instanceof Error ? error.message : String(error);
}

/**
 * Force a context-overflow-policy compaction every N durable step starts per
 * agent. Failed attempts are retried with a bounded delay; cancellation is not.
 */
export async function apply(ctx, config = {}) {
  if (config === null || typeof config !== 'object' || Array.isArray(config)) {
    throw new TypeError('compaction-step-retry: config must be an object');
  }
  const allowedKeys = new Set(Object.keys(DEFAULTS));
  for (const key of Object.keys(config)) {
    if (!allowedKeys.has(key)) {
      throw new TypeError(`compaction-step-retry: unknown config key "${key}"`);
    }
  }

  const stepInterval = integerOption(config, 'stepInterval');
  const maxRetries = integerOption(config, 'maxRetries');
  const retryDelayMs = integerOption(config, 'retryDelayMs');
  const stepCounts = await ctx.sessionProjections.register(STEP_COUNT_PROJECTION);
  const dueStepForAgent = createStepGate(stepInterval);

  return ctx.on('agent/pre-step', async ({ agent, signal }, next) => {
    if (!signal.aborted) {
      const { steps } = stepCounts.stateOf(agent.session);
      const dueStep = dueStepForAgent(agent, steps);
      if (dueStep !== null) {
        let finished = false;

        for (let attempt = 0; attempt <= maxRetries && !finished; attempt += 1) {
          if (signal.aborted) break;
          try {
            const result = await ctx.compaction.compactIfNeeded(
              agent,
              'context-overflow',
              signal,
            );
            if (result !== null) {
              ctx.logger.info(
                `scheduled compaction: condensed ${result.shadowedSeqs.length} history nodes `
                + `after ${dueStep} durable agent step(s)`,
              );
            } else {
              ctx.logger.info(
                `scheduled compaction: no safe range after ${dueStep} durable agent step(s)`,
              );
            }
            finished = true;
          } catch (error) {
            if (signal.aborted) {
              ctx.logger.debug('scheduled compaction stopped by cancellation');
              break;
            }

            if (attempt >= maxRetries) {
              ctx.logger.warn(
                `scheduled compaction failed after ${attempt + 1} attempt(s): ${errorMessage(error)}`,
              );
              break;
            }

            ctx.logger.warn(
              `scheduled compaction attempt ${attempt + 1} failed: ${errorMessage(error)}; `
              + `retrying (${maxRetries - attempt} retry/retries left)`,
            );
            try {
              await waitForRetry(retryDelayMs, signal);
            } catch {
              if (signal.aborted) {
                ctx.logger.debug('scheduled compaction retry delay stopped by cancellation');
                break;
              }
              throw new Error('scheduled compaction retry delay failed');
            }
          }
        }
      }
    }

    return next();
  });
}
