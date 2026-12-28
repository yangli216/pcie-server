const retryParam = '_pcie_reload'
const preloadFailures = new WeakSet()

export function isPreloadFailure(error) {
  return preloadFailures.has(error)
}

export function installPageRecovery(router, notify) {
  let reloading = false
  window.addEventListener('vite:preloadError', event => {
    // Let the rejected import reach Vue Router so it cannot commit a missing view.
    if (event.payload instanceof Error) preloadFailures.add(event.payload)
    if (reloading) return
    const route = router.currentRoute
    const entry = new URL(window.location.href)
    if (route.matched.length && route.path !== '/login') {
      notify('页面资源加载失败，请保存当前内容后刷新页面。')
      return
    }
    if (entry.searchParams.has(retryParam)) {
      notify('页面资源仍未加载，请检查网络后刷新页面。')
      return
    }
    // Change the document URL, not just its hash. The router will recheck the saved identity.
    reloading = true
    entry.searchParams.set(retryParam, '1')
    window.location.replace(entry.href)
  })
  router.afterEach(() => {
    const entry = new URL(window.location.href)
    if (reloading || !entry.searchParams.has(retryParam)) return
    entry.searchParams.delete(retryParam)
    window.history.replaceState(window.history.state, '', entry.href)
  })
}
