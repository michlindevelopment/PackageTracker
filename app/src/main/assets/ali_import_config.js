// Tunables for the AliExpress import flow.
// Loaded by AliImportScreen before ali_import.js so the main script can read
// from window.__AliImportConfig (with safe fallbacks).
window.__AliImportConfig = {
  // Listing source. Prefer DOM (what you actually see on the page after
  // clicking through the "To ship" and "Shipped" tabs); the MTOP API ignores
  // pageIndex and only returns the first batch, so it's used only as a
  // fallback when the DOM extractor returns 0 orders.
  domListingEnabled: true,

  // After clicking a tab, wait this long for AliExpress to render the new
  // list before starting expansion / extraction.
  tabSettleMs: 1500,
  // tabSettleMs and expandClickDelayMs are now upper bounds: the script moves
  // on as soon as the list has visibly changed and then held still for
  // settleStableMs, checking every settlePollIntervalMs.
  settlePollIntervalMs: 100,
  settleStableMs: 300,

  // Listing pagination (legacy API path).
  listPageSize: 20,
  listInterPageDelayMs: 200,

  // Per-order detail fetch (legacy API path — kept as fallback only).
  // forceDetailFetch=true ignores the orderStatus gate so every order is
  // queried for its tracking number — safer when AliExpress changes the enum.
  forceDetailFetch: true,
  detailFetchDelayMs: 200,
  noDetailDelayMs: 50,

  // Tracking-number extraction. The tracking number lives on the
  // /p/tracking/index.html page — we load that URL into a hidden same-origin
  // iframe per order, wait for [class*="mailNoValue"] to render, and read it.
  domTrackingEnabled: true,
  // How many tracking-page iframes to load at once. Each concurrent lookup
  // gets its own hidden iframe. 1 = old sequential behavior; 4 overlaps four
  // ~2-3s page loads so total tracking time drops roughly proportionally.
  trackingConcurrency: 4,
  iframeHardTimeoutMs: 12000,
  // Poll interval for reading the tracking number. We poll from the moment the
  // iframe src is set (not just on `onload`), so the number is picked up as
  // soon as it renders instead of waiting for trackers/analytics to finish.
  iframePollIntervalMs: 250,
  iframePollMaxTries: 40,
  // Once the tracking page has finished loading, keep looking for the number
  // only this much longer before giving up on the order. Pages still loading
  // keep the full poll budget above.
  iframePostLoadGraceMs: 2000,
  // Legacy hover scrape — kept off by default; enable only if iframe path fails.
  domHoverPollIntervalMs: 100,
  domHoverPollMaxTries: 30,
  domHoverPostDelayMs: 150,
  domScrapeTimeoutMs: 4000,

  // Expander loop timing — delay between successive "View more" clicks.
  expandClickDelayMs: 1200,
  // Per-tab "View more" budget. 0 = skip the tab entirely. Defaults match
  // the user-facing setting defaults; overridden at runtime via the bridge
  // (AliImportBridge.getConfigOverrides) from user preferences.
  toShipMaxPasses: 20,
  shippedMaxPasses: 20,
  processedMaxPasses: 1,
  // Legacy combined cap — kept for any callsite that hasn't moved to per-tab.
  maxExpandPasses: 20,

  // mtop library wait — script gives up if lib.mtop isn't ready in time.
  mtopWaitIntervalMs: 200,
  mtopWaitMaxTries: 50
};
