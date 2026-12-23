/**
 * Guards one component's async results against slow responses. Each load takes
 * a token; only the most recently started load may apply its result. Switching
 * account/session or closing the component calls invalidate().
 */
export function createAsyncScope() {
  let version = 0
  return {
    next() {
      version += 1
      return version
    },
    isCurrent(token) {
      return token === version
    },
    invalidate() {
      version += 1
    },
  }
}

/** Responses must belong to the same view lifetime and authentication session. */
export function createLifecycleScope(getSessionGeneration) {
  let version = 0
  return {
    capture() { return { version, session: getSessionGeneration() } },
    isCurrent(snapshot) {
      return snapshot.version === version && snapshot.session === getSessionGeneration()
    },
    invalidate() { version += 1 },
  }
}
