/**
 * Create an agent-local cadence gate over durable `step/start` counts.
 * A boundary already passed before the plugin's first observation is skipped.
 */
export function createStepGate(stepInterval) {
  if (!Number.isSafeInteger(stepInterval) || stepInterval < 1) {
    throw new TypeError('stepInterval must be a positive safe integer');
  }
  const nextDueByAgent = new WeakMap();
  return (agent, stepCount) => {
    if (!agent || (typeof agent !== 'object' && typeof agent !== 'function')) {
      throw new TypeError('agent must be an object');
    }
    if (!Number.isSafeInteger(stepCount) || stepCount < 0) {
      throw new TypeError('stepCount must be a non-negative safe integer');
    }

    let nextDue = nextDueByAgent.get(agent);
    if (nextDue === undefined) {
      nextDue = Math.max(0, Math.floor((stepCount - 1) / stepInterval)) * stepInterval
        + stepInterval;
    }
    if (stepCount < nextDue) {
      nextDueByAgent.set(agent, nextDue);
      return null;
    }

    // Advance before asynchronous work so each due boundary is attempted once.
    nextDueByAgent.set(agent, nextDue + stepInterval);
    return nextDue;
  };
}
