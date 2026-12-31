(function () {
  'use strict';

  var BRIDGE = window.AliBridge;
  if (!BRIDGE) return;

  // Diagnostic logger — surfaces under the Android `DTAG` tag via the bridge.
  // Falls back to console.log (captured under BgAliImport) if an older build
  // doesn't expose BRIDGE.dlog, so the lines never silently disappear.
  function dlog(msg) {
    try {
      if (BRIDGE.dlog) BRIDGE.dlog(String(msg));
      else console.log('DTAG ' + msg);
    } catch (_) {
      try { console.log('DTAG ' + msg); } catch (__) {}
    }
  }

  // Seed: orderIds we've already imported AND already have a tracking number
  // for. Populated on the Kotlin side before this script runs. We skip the
  // per-order iframe tracking-number lookup for these — re-fetching it would
  // produce the same value the Kotlin SKIPPED branch is going to throw away.
  var KNOWN_ORDER_IDS = (function () {
    try {
      var raw = (BRIDGE.getKnownOrderIds && BRIDGE.getKnownOrderIds()) || '[]';
      var arr = JSON.parse(raw);
      if (!Array.isArray(arr)) return Object.create(null);
      var set = Object.create(null);
      for (var i = 0; i < arr.length; i++) set[String(arr[i])] = true;
      return set;
    } catch (e) {
      console.log('[Ali] failed to load known order ids: ' + (e && e.message));
      return Object.create(null);
    }
  })();
  console.log('[Ali] seeded known order ids count=' + Object.keys(KNOWN_ORDER_IDS).length);

  // Network spy — capture any XHR / fetch URL whose path looks tracking-related,
  // so if the popover loads its data via a separate API we can call it directly.
  (function () {
    if (window.__aliNetSpyInstalled) return;
    window.__aliNetSpyInstalled = true;
    var TRACKING_HINT = /track|logistic|mailno|waybill|delivery|order\.detail/i;
    try {
      var origOpen = XMLHttpRequest.prototype.open;
      XMLHttpRequest.prototype.open = function (method, url) {
        try { this.__aliUrl = url; } catch (_) {}
        return origOpen.apply(this, arguments);
      };
      var origSend = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.send = function () {
        var u = this.__aliUrl || '';
        if (u && TRACKING_HINT.test(u)) {
          console.log('[Ali] XHR ' + (u + '').slice(0, 300));
          var self = this;
          this.addEventListener('load', function () {
            try {
              var rt = (self.responseText || '').slice(0, 1500);
              console.log('[Ali] XHR resp(1.5k) ' + rt);
            } catch (_) {}
          });
        }
        return origSend.apply(this, arguments);
      };
    } catch (_) {}
    try {
      if (window.fetch) {
        var origFetch = window.fetch;
        window.fetch = function (input, init) {
          var url = (typeof input === 'string') ? input : (input && input.url) || '';
          if (url && TRACKING_HINT.test(url)) {
            console.log('[Ali] fetch ' + (url + '').slice(0, 300));
          }
          return origFetch.apply(this, arguments);
        };
      }
    } catch (_) {}
  })();

  // Load configuration with fallbacks so the script still runs if
  // ali_import_config.js wasn't loaded for some reason.
  var DEFAULTS = {
    listPageSize: 20,
    listInterPageDelayMs: 200,
    forceDetailFetch: true,
    detailFetchDelayMs: 200,
    noDetailDelayMs: 50,
    expandClickDelayMs: 1200,
    maxExpandPasses: 20,
    toShipMaxPasses: 20,
    shippedMaxPasses: 20,
    processedMaxPasses: 1,
    mtopWaitIntervalMs: 200,
    mtopWaitMaxTries: 50,
    domTrackingEnabled: true,
    trackingConcurrency: 4,
    iframeHardTimeoutMs: 12000,
    iframePollIntervalMs: 250,
    iframePollMaxTries: 40,
    domHoverPollIntervalMs: 100,
    domHoverPollMaxTries: 30,
    domHoverPostDelayMs: 150,
    domScrapeTimeoutMs: 4000,
    domListingEnabled: true,
    tabSettleMs: 1500,
    settlePollIntervalMs: 100,
    settleStableMs: 300,
    iframePostLoadGraceMs: 2000,
    // Orders whose buyer protection date the app knows already.
    protectionKnownIds: []
  };
  var CFG = (function () {
    var src = window.__AliImportConfig || {};
    // Bridge overrides win over the static config (settings UI → bridge → here).
    try {
      var raw = (BRIDGE.getConfigOverrides && BRIDGE.getConfigOverrides()) || '{}';
      var overrides = JSON.parse(raw);
      if (overrides && typeof overrides === 'object') {
        for (var ok in overrides) src[ok] = overrides[ok];
      }
    } catch (e) {
      console.log('[Ali] failed to merge config overrides: ' + (e && e.message));
    }
    var out = {};
    for (var k in DEFAULTS) out[k] = (k in src) ? src[k] : DEFAULTS[k];
    return out;
  })();
  console.log('[Ali] config: ' + JSON.stringify(CFG));

  function mtop(api, data) {
    return new Promise(function (resolve, reject) {
      if (!window.lib || !window.lib.mtop) {
        reject(new Error('mtop library not loaded'));
        return;
      }
      window.lib.mtop.request(
        {
          api: api,
          v: '1.0',
          needLogin: true,
          timeout: 15000,
          dataType: 'originaljsonp',
          data: data
        },
        resolve,
        function (err) { reject(err); }
      );
    });
  }

  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

  // Cheap fingerprint of the order list currently on screen: how many cards,
  // plus the start of the first and last card's text (which carries the order
  // id and date). Used to notice "the list changed" without a full extract.
  function orderCardCount() {
    return document.querySelectorAll('.order-item').length;
  }
  function orderListSignature() {
    var cards = document.querySelectorAll('.order-item');
    if (cards.length === 0) return '0';
    function head(el) { return (el.textContent || '').replace(/\s+/g, ' ').slice(0, 200); }
    return cards.length + '|' + head(cards[0]) + '|' + head(cards[cards.length - 1]);
  }

  // Resolves as soon as isReady() has held for stableMs in a row, or at capMs
  // whichever comes first. capMs is the old fixed wait, so the worst case is
  // exactly as slow as before and the common case returns early.
  function waitUntil(isReady, stableMs, capMs) {
    return new Promise(function (resolve) {
      var startedAt = now();
      var readySince = 0;
      function tick() {
        var t = now();
        if (t - startedAt >= capMs) { resolve(false); return; }
        var ok = false;
        try { ok = !!isReady(); } catch (_) {}
        if (!ok) readySince = 0;
        else if (!readySince) readySince = t;
        else if (t - readySince >= stableMs) { resolve(true); return; }
        setTimeout(tick, CFG.settlePollIntervalMs);
      }
      setTimeout(tick, CFG.settlePollIntervalMs);
    });
  }

  // High-resolution monotonic clock for timing spans. performance.now() is
  // immune to wall-clock adjustments; falls back to Date.now() on the off
  // chance the WebView doesn't expose it. Returns whole milliseconds.
  function now() {
    try {
      if (window.performance && window.performance.now) {
        return Math.round(window.performance.now());
      }
    } catch (_) {}
    return Date.now();
  }
  function fmtMs(ms) {
    if (ms < 1000) return ms + 'ms';
    return (ms / 1000).toFixed(1) + 's';
  }

  // Import-wide timing accumulators, dumped in the final IMPORT SUMMARY line.
  // Answers "where did the wall-clock go?" without needing a profiler attached.
  var TIMING = {
    startedAt: now(),
    listingMs: 0,
    processingMs: 0,
    // Per-order tracking-lookup outcomes + the time each category cost.
    orders: 0,
    skipped: 0,          // pre-shipment / delivered / already-known
    iframeHit: 0,        // tracking number read from the hidden iframe
    iframeMiss: 0,       // iframe returned null (timeout or empty)
    fallbackHit: 0,      // detail API found it after iframe miss
    fallbackMiss: 0,     // neither path found a tracking number
    trackingLookupMs: 0, // total ms spent inside tracking lookups
    slowestOrderMs: 0,
    slowestOrderId: ''
  };

  // Click any visible "view orders" / "view more" / "load more" button until stable.
  // AliExpress collapses long order lists behind these — without expanding them
  // the listing API still misses them in the first page span.
  var EXPAND_PATTERNS = [
    /view\s+(\d+\s+)?more\s*(orders)?/i,
    /view\s+all\s+orders?/i,
    /load\s+more/i,
    /show\s+more/i,
    /see\s+more/i,
    /more\s+orders/i
  ];

  function isVisible(el) {
    if (!el || !el.getBoundingClientRect) return false;
    var r = el.getBoundingClientRect();
    if (r.width === 0 || r.height === 0) return false;
    if (el.offsetParent === null) return false;
    var s = window.getComputedStyle(el);
    if (s.visibility === 'hidden' || s.display === 'none') return false;
    return true;
  }

  // Hard-coded structural selectors for the AliExpress orders page —
  // [data-pl="order_more"] wraps the "View more" button at the bottom of the list.
  var STRUCTURAL_SELECTORS = [
    '[data-pl="order_more"] button',
    '.order-more button'
  ];

  function findExpanders() {
    var hits = [];
    var seen = new Set();

    // Layer 1: structural selector — most reliable, language-independent.
    for (var s = 0; s < STRUCTURAL_SELECTORS.length; s++) {
      var nodes = document.querySelectorAll(STRUCTURAL_SELECTORS[s]);
      for (var n = 0; n < nodes.length; n++) {
        var el = nodes[n];
        if (seen.has(el) || !isVisible(el) || el.disabled) continue;
        seen.add(el);
        var label = (el.innerText || el.textContent || '').trim() || '<unlabeled>';
        hits.push({ el: el, text: label, source: STRUCTURAL_SELECTORS[s] });
      }
    }

    // Layer 2: text-pattern fallback for anything the selector missed
    // (e.g. older AliExpress layouts).
    var candidates = document.querySelectorAll(
      'button, a, [role="button"], .btn, [class*="more"], [class*="View"]'
    );
    for (var i = 0; i < candidates.length; i++) {
      var c = candidates[i];
      if (seen.has(c) || !isVisible(c)) continue;
      var text = (c.innerText || c.textContent || '').trim();
      if (!text || text.length > 60) continue;
      for (var j = 0; j < EXPAND_PATTERNS.length; j++) {
        if (EXPAND_PATTERNS[j].test(text)) {
          seen.add(c);
          hits.push({ el: c, text: text, source: 'text' });
          break;
        }
      }
    }
    return hits;
  }

  // React/Vue components sometimes ignore plain .click() — dispatch a real
  // MouseEvent that bubbles + uses the element's center so the framework's
  // synthetic event handlers wire up.
  function realClick(el) {
    var rect = el.getBoundingClientRect();
    var x = rect.left + rect.width / 2;
    var y = rect.top + rect.height / 2;
    var opts = { bubbles: true, cancelable: true, clientX: x, clientY: y, view: window };
    el.dispatchEvent(new MouseEvent('mousedown', opts));
    el.dispatchEvent(new MouseEvent('mouseup', opts));
    el.dispatchEvent(new MouseEvent('click', opts));
  }

  // The orders page has a `comet-tabs-nav-item` row at the top. AliExpress's
  // current tab set is: "To pay", "Processing", "Processed", "Completed"
  // (plus a "View all"). We import from "Processing" (not yet shipped) and
  // "Processed" (in transit), and take one page of "Completed" to mark recent
  // deliveries received. The match function gets the trimmed lowercased label
  // so it can absorb trailing count badges (e.g. "Processed (10)").
  //
  // Resolves to TRUE if a matching tab was found and clicked, FALSE otherwise.
  // The caller MUST NOT scrape when this returns false: a miss means the page
  // is still on its default "View all" view (the entire order history), and
  // expanding that pulls in hundreds of unwanted orders.
  //
  // `fastSettle` lets the wait end as soon as the new tab's list has rendered
  // instead of always sleeping tabSettleMs. Only pass it when the list on
  // screen before the click is known to be finished (i.e. a previous tab was
  // already scraped): on the very first click the default view may still be
  // rendering, and its own changes would be mistaken for the new tab's list.
  function clickTab(matchFn, debugName, fastSettle) {
    return new Promise(function (resolve) {
      var tabs = document.querySelectorAll('.comet-tabs-nav-item, [role="tab"]');
      if (tabs.length === 0) {
        console.log('[Ali] no tab elements found — skipping ' + debugName + ' click');
        dlog('tab="' + debugName + '" NO_TAB_ELEMENTS');
        resolve(false);
        return;
      }
      var labels = [];
      for (var i = 0; i < tabs.length; i++) {
        var t = tabs[i];
        var raw = (t.innerText || t.textContent || '').trim();
        labels.push(raw);
        var norm = raw.toLowerCase().replace(/\s+/g, ' ').trim();
        if (matchFn(norm)) {
          var sigBefore = orderListSignature();
          console.log('[Ali] clicking "' + raw + '" tab (matched ' + debugName + ')');
          dlog('tab="' + debugName + '" MATCHED label="' + raw + '"');
          try { t.scrollIntoView({ block: 'center' }); } catch (_) {}
          try { realClick(t); } catch (e) {
            console.log('[Ali] tab click (synthetic) failed: ' + (e && e.message));
          }
          // Fallback to native click in case React's handler is bound on click only.
          try { t.click(); } catch (_) {}
          if (!fastSettle) {
            setTimeout(function () { resolve(true); }, CFG.tabSettleMs);
            return;
          }
          // Settled = a non-empty list that differs from the previous tab's
          // and has stopped changing. An empty list never counts: it may be
          // the gap between the old list clearing and the new one arriving,
          // so a genuinely empty tab waits the full tabSettleMs as before.
          var clickedAt = now();
          var lastSig = sigBefore;
          waitUntil(function () {
            var sig = orderListSignature();
            if (sig === '0' || sig === sigBefore) return false;
            if (sig !== lastSig) { lastSig = sig; return false; }
            return true;
          }, CFG.settleStableMs, CFG.tabSettleMs).then(function (early) {
            dlog('tab="' + debugName + '" settled ' + (early ? 'early' : 'at-cap') +
              ' after ' + fmtMs(now() - clickedAt));
            resolve(true);
          });
          return;
        }
      }
      console.log('[Ali] no tab matched ' + debugName + '; tabs=' + JSON.stringify(labels));
      dlog('tab="' + debugName + '" NO_MATCH tabs=' + JSON.stringify(labels));
      resolve(false);
    });
  }

  // Tab matchers for AliExpress's current taxonomy. Each must match its own
  // tab without bleeding into a sibling — note "processing" vs "processed"
  // share the "process" prefix, so both use full-word anchors. Trailing count
  // badges (" (10)") satisfy the [^a-z] boundary.
  //
  //   isProcessingLabel -> "Processing"  (paid, awaiting shipment)
  //   isProcessedLabel  -> "Processed"   (shipped / in transit)
  //   isCompletedLabel  -> "Completed"   (delivered / received)
  function isProcessingLabel(s) {
    return /(^|[^a-z])processing([^a-z]|$)/.test(s);
  }
  function isProcessedLabel(s) {
    return /(^|[^a-z])processed([^a-z]|$)/.test(s);
  }
  function isCompletedLabel(s) {
    return /(^|[^a-z])completed([^a-z]|$)/.test(s);
  }

  function getCookie(name, key) {
    var cookies = document.cookie.split(';');
    for (var i = 0; i < cookies.length; i++) {
      var c = cookies[i].trim();
      if (c.indexOf(name + '=') === 0) {
        var v = c.substring(name.length + 1);
        if (key) {
          var m = v.match(new RegExp('(?:^|&)' + key + '=([^&]+)'));
          return m ? m[1] : '';
        }
        return v;
      }
    }
    return '';
  }

  function timeZoneTag() {
    var m = new Date().toString().match(/([A-Z]+[+-][0-9]+)/);
    return m ? m[1] : '';
  }

  function baseCtx() {
    var country = getCookie('aep_usuc_f', 'region') || 'US';
    return {
      shipToCountry: country === 'CN' ? 'US' : country,
      lang: getCookie('aep_usuc_f', 'b_locale') || 'en_US'
    };
  }

  function fetchList(pageIndex, pageSize) {
    var ctx = baseCtx();
    return mtop('mtop.aliexpress.trade.buyer.order.list', {
      statusTab: 'all',
      renderType: 'init',
      clientPlatform: 'pc',
      shipToCountry: ctx.shipToCountry,
      _lang: ctx.lang,
      timeZone: timeZoneTag(),
      pageIndex: pageIndex,
      pageSize: pageSize
    });
  }

  function fetchDetail(orderId) {
    var ctx = baseCtx();
    return mtop('mtop.aliexpress.trade.buyer.order.detail', {
      orderId: String(orderId),
      clientPlatform: 'pc',
      shipToCountry: ctx.shipToCountry,
      _lang: ctx.lang
    });
  }

  function componentsOf(res) {
    return (res && res.data && res.data.data) || {};
  }

  function extractOrders(res) {
    var bag = componentsOf(res);
    var orders = [];
    var tagCounts = {};
    Object.keys(bag).forEach(function (k) {
      var item = bag[k];
      if (!item || !item.tag) return;
      tagCounts[item.tag] = (tagCounts[item.tag] || 0) + 1;
      if (item.tag === 'pc_om_list_order' && item.fields) {
        var f = item.fields;
        var lines = f.orderLines || [];
        var line = lines[0] || {};
        var lineImages = lines
          .map(function (l) { return l && l.itemImgUrl ? String(l.itemImgUrl) : ''; })
          .filter(function (u) { return u; })
          .slice(0, MAX_ITEM_IMAGES);
        orders.push({
          orderId: String(f.orderId),
          name: line.itemTitle || '',
          imageUrl: line.itemImgUrl || '',
          imageUrls: lineImages,
          itemCount: Math.max(lines.length, 1),
          orderStatus: (f.utParams && f.utParams.args && f.utParams.args.orderStatus) || 0,
          orderDateText: f.orderDateText || ''
        });
      }
    });
    console.log('[Ali] list page tags=' + JSON.stringify(tagCounts) + ' orders=' + orders.length);
    return orders;
  }

  function extractHasMore(res) {
    var bag = componentsOf(res);
    var keys = Object.keys(bag);
    for (var i = 0; i < keys.length; i++) {
      var item = bag[keys[i]];
      if (item && item.tag === 'pc_om_list_body' && item.fields) {
        return !!item.fields.hasMore;
      }
    }
    return false;
  }

  // Recursively walk an object collecting any string value whose key looks like a
  // tracking-number field. Used as a fallback when the legacy
  // `detail_logistic_package_block` tag is missing or restructured.
  function deepFindTrackingNumber(obj, depth) {
    if (!obj || depth > 8) return null;
    if (typeof obj !== 'object') return null;
    var keys = Object.keys(obj);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = obj[k];
      if (typeof v === 'string' && v.length > 4 && v.length < 80) {
        var lk = k.toLowerCase();
        if (lk === 'trackingnumber' || lk === 'tracking_no' || lk === 'mailno' ||
            lk === 'logisticsno' || lk === 'logistics_number' || lk === 'waybillno') {
          return v;
        }
      } else if (v && typeof v === 'object') {
        var found = deepFindTrackingNumber(v, depth + 1);
        if (found) return found;
      }
    }
    return null;
  }

  function extractTrackingNumber(res, orderId) {
    var bag = componentsOf(res);
    var keys = Object.keys(bag);
    var tagsSeen = [];
    var found = null;
    for (var i = 0; i < keys.length; i++) {
      var item = bag[keys[i]];
      if (!item || !item.tag) continue;
      tagsSeen.push(item.tag);
      if (item.tag === 'detail_logistic_package_block' && item.fields) {
        var pkgs = item.fields.packageInfoList || [];
        if (pkgs.length && pkgs[0].trackingNumber) found = String(pkgs[0].trackingNumber);
      }
    }
    // Fallback: walk the full response looking for any tracking-shaped field.
    if (!found) found = deepFindTrackingNumber(res, 0);

    // First time we see a detail response with no tracking, dump the FULL top-level
    // structure once so we can see where AliExpress moved the data.
    if (!found && !window.__aliDetailDumped) {
      window.__aliDetailDumped = true;
      try {
        console.log('[Ali] FIRST FAILED DETAIL — order=' + orderId +
          ' topKeys=' + JSON.stringify(Object.keys(res || {})) +
          ' dataKeys=' + JSON.stringify(Object.keys((res && res.data) || {})) +
          ' bagKeys=' + JSON.stringify(Object.keys(bag || {})) +
          ' tagsSeen=' + JSON.stringify(tagsSeen));
        // Truncated raw dump (first 3kb) to capture nested structure.
        var raw = JSON.stringify(res);
        if (raw && raw.length > 3000) raw = raw.slice(0, 3000) + '…[truncated]';
        console.log('[Ali] raw detail (first 3kb): ' + raw);
      } catch (e) {
        console.log('[Ali] dump failed: ' + (e && e.message));
      }
    }

    console.log('[Ali] detail order=' + orderId +
      ' tn=' + (found || '<null>') +
      ' tagsSeen=' + JSON.stringify(tagsSeen));
    return found;
  }

  // Returns 0 (sentinel) when the date text doesn't parse — DO NOT use
  // Date.now() here. parseOrderDate is called sequentially during the scrape,
  // so Date.now() returns successively larger values for orders scraped later
  // (= older on AliExpress's page). sortedByDescending then puts those larger
  // values on top and inverts the entire list. With 0, unparseable dates tie
  // and the DAO's `id DESC` tiebreaker (= newest insertion first) takes over.
  function parseOrderDate(text) {
    var t = new Date(text).getTime();
    return isNaN(t) ? 0 : t;
  }

  // Date-shaped tokens we trust. AliExpress prints "Nov 6, 2026"; the other
  // two cover the same date in other locales.
  var DATE_SHAPES = [
    /\b([A-Z][a-z]{2,8}\.?\s+\d{1,2},?\s+\d{4})\b/,   // Nov 6, 2026
    /\b(\d{1,2}\s+[A-Z][a-z]{2,8}\.?,?\s+\d{4})\b/,    // 6 Nov 2026
    /\b(\d{4}-\d{2}-\d{2})\b/                          // 2026-11-06
  ];

  function matchDateShape(s) {
    for (var i = 0; i < DATE_SHAPES.length; i++) {
      var m = s.match(DATE_SHAPES[i]);
      if (m && !isNaN(new Date(m[1]).getTime())) return m[1];
    }
    return '';
  }

  // The card header used to read "Order date: <date>" and now reads
  // "Date: <date>" (next to "Ref. Number: <id>"). Matching only the old label
  // left every order with no date, which dropped every package out of the
  // delivery-time statistics and broke date sorting. Accept either label, and
  // for the small header block fall back to any date-shaped text in it.
  // [labelOnly] stops a whole-card search from latching onto an unrelated
  // date such as an estimated delivery day.
  function findOrderDateText(text, labelOnly) {
    text = text || '';
    var lab = text.match(/\b(?:order\s+)?date\b[:\s]+([^\n]+)/i);
    if (lab) {
      var viaLabel = matchDateShape(lab[1]);
      if (viaLabel) return viaLabel;
    }
    // The narrow layout (what the phone's hidden WebView gets) prints the date
    // with no label, alone on its line. A delivery day never stands alone.
    var lines = text.split('\n');
    for (var i = 0; i < lines.length; i++) {
      var alone = matchDateShape(lines[i]);
      if (alone && alone === lines[i].trim()) return alone;
    }
    return labelOnly ? '' : matchDateShape(text);
  }

  // Classify the AliExpress card status. The three statuses we care about:
  //   "Ready to ship"     -> not yet sent (no tracking number to look up)
  //   "Awaiting delivery" -> in transit (default; falls through both checks)
  //   "Completed"         -> received
  function isNotYetShipped(statusText) {
    var s = (statusText || '').toLowerCase();
    return /ready\s*to\s*ship/.test(s);
  }
  function isReceivedStatus(statusText) {
    var s = (statusText || '').toLowerCase();
    return s.indexOf('complet') !== -1;
  }
  // "Cancelled" / "Order closed" -> the order no longer exists as a shipment.
  // Such cards normally live outside the tabs we scrape, but guard anyway so
  // we never spend an iframe lookup on one.
  function isCancelledStatus(statusText) {
    var s = (statusText || '').toLowerCase();
    return /cancel/.test(s) || /(^|[^a-z])closed([^a-z]|$)/.test(s);
  }

  // After expansion finishes, dump enough state to figure out where the order
  // cards live in the DOM (or whether they live in the DOM at all).
  function dumpPostExpandDomState() {
    var bodyText = (document.body && document.body.innerText) || '';
    console.log('[Ali] DOM dump: body.innerText length=' + bodyText.length);

    // Count occurrences of likely identifiers / phrases.
    var idMatches = bodyText.match(/\b\d{15,19}\b/g) || [];
    var orderIdLabel = (bodyText.match(/Order ID/gi) || []).length;
    console.log('[Ali] DOM dump: orderId-shaped numbers in text=' + idMatches.length +
      ' (first 5: ' + JSON.stringify(idMatches.slice(0, 5)) + ')' +
      ' "Order ID" labels=' + orderIdLabel);

    // Likely structural containers.
    var selectors = [
      '.order-wrap', '.order-main', '.order-content', '.order-list',
      '[class*="order-item"]', '[class*="orderItem"]', '[class*="order_item"]',
      '[data-spm="order_list_main"]', '[data-pl="order_more"]',
      '[class*="order"]'
    ];
    var counts = {};
    for (var i = 0; i < selectors.length; i++) {
      try { counts[selectors[i]] = document.querySelectorAll(selectors[i]).length; }
      catch (_) { counts[selectors[i]] = 'err'; }
    }
    console.log('[Ali] DOM dump: structural counts=' + JSON.stringify(counts));

    // Any element carrying an order-id-shaped data attribute?
    var dataAttrHits = [];
    var allEls = document.querySelectorAll('*');
    for (var j = 0; j < allEls.length && dataAttrHits.length < 8; j++) {
      var el = allEls[j];
      if (!el.attributes) continue;
      for (var a = 0; a < el.attributes.length; a++) {
        var attr = el.attributes[a];
        if (attr.name.indexOf('data-') !== 0) continue;
        if (/^\d{15,19}$/.test(attr.value)) {
          dataAttrHits.push({ tag: el.tagName, attr: attr.name, val: attr.value });
          break;
        }
      }
    }
    console.log('[Ali] DOM dump: data-attr orderId hits=' + JSON.stringify(dataAttrHits));

    // Sample of body text — first 2 KB of innerText.
    console.log('[Ali] DOM dump: body.innerText (first 2kb)=' +
      bodyText.slice(0, 2000).replace(/\s+/g, ' '));

    // First .order-content element (if any) — dump its outerHTML up to 4 KB.
    var oc = document.querySelector('.order-content') ||
             document.querySelector('[data-spm="order_list_main"]') ||
             document.querySelector('.order-main');
    if (oc) {
      var html = (oc.outerHTML || '').slice(0, 4000);
      console.log('[Ali] DOM dump: order-container outerHTML (first 4kb)=' + html);
    } else {
      console.log('[Ali] DOM dump: no order-content/order-main element found');
    }
  }

  var MAX_ITEM_IMAGES = 12;
  var loggedMultiItemCard = false;

  function normalizeImgUrl(u) {
    u = String(u || '').trim();
    if (u.indexOf('//') === 0) u = 'https:' + u;
    return u;
  }

  // Image URL of one item thumbnail: inline background-image first, then the
  // computed background-image, then an <img> (the element itself or a child).
  function itemImageUrl(el) {
    var bg = (el.style && el.style.backgroundImage) || '';
    if (!bg || bg === 'none') {
      try { bg = window.getComputedStyle(el).backgroundImage || ''; } catch (_) { bg = ''; }
    }
    var m = bg.match(/url\(["']?([^"')]+)["']?\)/);
    if (m) return normalizeImgUrl(m[1]);
    var img = el.tagName === 'IMG' ? el : el.querySelector('img');
    if (img) {
      return normalizeImgUrl(img.getAttribute('src') || img.src ||
                             img.getAttribute('data-src') || '');
    }
    return '';
  }

  // Keep only the outermost elements, so a wrapper and its own child
  // thumbnail are not counted as two items.
  function outermost(els) {
    var out = [];
    for (var i = 0; i < els.length; i++) {
      var nested = false;
      for (var j = 0; j < els.length; j++) {
        if (i !== j && els[j].contains(els[i])) { nested = true; break; }
      }
      if (!nested) out.push(els[i]);
    }
    return out;
  }

  // Keep only the innermost elements: one that contains another match is a
  // container around the item thumbnails, not an item itself.
  function innermost(els) {
    return els.filter(function (el) {
      for (var i = 0; i < els.length; i++) {
        if (els[i] !== el && el.contains(els[i])) return false;
      }
      return true;
    });
  }

  // A multi-item order card renders one thumbnail per product (often with no
  // product title at all). Returns every thumbnail URL in display order plus
  // the number of items, so the app can show them all instead of only the first.
  function collectItemImages(card) {
    var els = Array.prototype.slice.call(card.querySelectorAll('.order-item-content-img'));
    var usedFallback = false;
    if (els.length < 2) {
      // Layout fallback: thumbnails under a different class name. Only trust
      // large, distinct images outside the header/store/button areas so small
      // icons (store badge, arrows) never turn a single item into several.
      var scope = card.querySelector('.order-item-content') || card;
      var cand = Array.prototype.slice
        .call(scope.querySelectorAll('img, [style*="background-image"]'))
        .filter(function (e) {
          if (e.closest && e.closest('[class*="order-item-header"], [class*="order-item-store"], [class*="order-item-btn"]')) return false;
          try {
            var r = e.getBoundingClientRect();
            return r.width >= 40 && r.height >= 40;
          } catch (_) { return false; }
        });
      cand = outermost(cand);
      var distinct = Object.create(null);
      cand.forEach(function (e) { var u = itemImageUrl(e); if (u) distinct[u] = true; });
      if (cand.length >= 2 && Object.keys(distinct).length >= 2 && cand.length > els.length) {
        els = cand;
        usedFallback = true;
      }
    }
    els = usedFallback ? els : innermost(els);
    var urls = [];
    for (var k = 0; k < els.length && urls.length < MAX_ITEM_IMAGES; k++) {
      var u = itemImageUrl(els[k]);
      if (u) urls.push(u);
    }
    if (!urls.length) {
      // Legacy fallback: the first <img> anywhere in the card.
      var imgEl = card.querySelector('img');
      var iu = imgEl ? normalizeImgUrl(imgEl.getAttribute('src') || imgEl.src || '') : '';
      if (iu) urls.push(iu);
    }
    if (els.length > 1 && !loggedMultiItemCard) {
      loggedMultiItemCard = true;
      console.log('[Ali] multi-item card: items=' + els.length + ' images=' + urls.length +
        ' viaFallback=' + usedFallback + ' outerHTML(1.5k)=' +
        (card.outerHTML || '').slice(0, 1500));
    }
    return { urls: urls, count: Math.max(els.length, urls.length, 1) };
  }

  // "108.40" / "1,234.56" / "1.234,56" / "12,34" -> number, or null.
  // Whichever of dot or comma comes last is the decimal mark; a lone comma
  // or dot followed by exactly three digits is a thousands separator.
  function normalizeAmount(tok) {
    var lastDot = tok.lastIndexOf('.');
    var lastComma = tok.lastIndexOf(',');
    var dec = -1;
    if (lastDot >= 0 && lastComma >= 0) dec = Math.max(lastDot, lastComma);
    else if (lastComma >= 0) dec = (tok.length - lastComma - 1 === 3) ? -1 : lastComma;
    else if (lastDot >= 0) {
      var multiDots = tok.indexOf('.') !== lastDot;
      dec = (tok.length - lastDot - 1 === 3 && multiDots) ? -1 : lastDot;
    }
    var digits = dec < 0
      ? tok.replace(/[^\d]/g, '')
      : tok.slice(0, dec).replace(/[^\d]/g, '') + '.' + tok.slice(dec + 1).replace(/[^\d]/g, '');
    var n = parseFloat(digits);
    return isNaN(n) ? null : n;
  }

  // Order total from card text such as "Total:₪ 108.40", "Total: US $12.34"
  // or "Total: 12,34 EUR". Returns {amount, currency} or null. The currency
  // is whatever short token sits next to the number, exactly as printed.
  function parsePriceText(text) {
    var m = (text || '').match(/\bTotal\b\s*:?\s*([^\n]{1,40})/i);
    if (!m) return null;
    var seg = m[1];
    var nm = seg.match(/\d[\d.,\u00a0\u202f ]*\d|\d/);
    if (!nm) return null;
    var amount = normalizeAmount(nm[0].replace(/[\u00a0\u202f ]/g, ''));
    if (amount === null || amount <= 0) return null;
    var before = seg.slice(0, nm.index).replace(/^[:\s\u00a0]+|[:\s\u00a0]+$/g, '');
    var currency = '';
    if (before.length > 0 && before.length <= 6) {
      currency = before;
    } else {
      var after = seg.slice(nm.index + nm[0].length).trim().split(/\s+/)[0] || '';
      if (after.length > 0 && after.length <= 4) currency = after;
    }
    return { amount: amount, currency: currency };
  }

  // Each AliExpress order card is `<div class="order-item">` (or
  // `<a class="order-item order-item-mobile">` in the mobile variant). Inside:
  //   * `.order-item-header-right-info` carries "Order ID: <digits>" + "Order date: ..."
  //   * the Track button is an `<a class="...order-item-btn">` whose href has
  //     `tradeOrderId=<digits>` — that's the most reliable id source.
  //   * for mobile cards, the card itself is the link with orderId in its href.
  //   * product title lives in `.order-item-content-info-name span[title]`
  //   * product image is a CSS `background-image` on `.order-item-content-img`.
  function extractOrdersFromDOM() {
    var cards = document.querySelectorAll('.order-item');
    var orders = [];
    var seen = Object.create(null);
    var skipped = [];

    for (var i = 0; i < cards.length; i++) {
      var card = cards[i];

      var statusElDbg = card.querySelector('.order-item-header-status-text');
      var statusDbg = statusElDbg ? (statusElDbg.innerText || statusElDbg.textContent || '').trim() : '<no-status-el>';

      // 1) Order ID — prefer the track link's tradeOrderId param.
      var orderId = null;
      var trackLink = card.querySelector('a[href*="tradeOrderId="]');
      if (trackLink) {
        var hm = (trackLink.getAttribute('href') || '').match(/tradeOrderId=(\d{10,20})/);
        if (hm) orderId = hm[1];
      }
      var fallbackUsed = '';
      if (!orderId) {
        var headerInfo = card.querySelector('.order-item-header-right-info') ||
                         card.querySelector('[data-pl="order_item_header_info"]');
        var headerText = headerInfo ? (headerInfo.innerText || headerInfo.textContent || '') : '';
        var im = headerText.match(/(\d{15,19})/);
        if (im) {
          orderId = im[1];
          fallbackUsed = 'header';
        }
      }
      // Robust fallback: scan the entire card's text content. The
      // `.order-item-header-right-info` element occasionally fails the
      // querySelector even when the order ID renders elsewhere in the card.
      if (!orderId) {
        var allCardText = card.innerText || card.textContent || '';
        var imAll = allCardText.match(/(\d{15,19})/);
        if (imAll) {
          orderId = imAll[1];
          fallbackUsed = 'card-text';
        }
      }
      // The mobile variant of the card is `<a class="order-item order-item-mobile" href="...orderId=...">`
      // — the card itself IS the link, so `card.querySelector('a[...]')` won't
      // see its own href. Check the card's own href first.
      if (!orderId && card.tagName === 'A') {
        var ownHrefMatch = (card.getAttribute('href') || '')
          .match(/(?:tradeO|o)rderId=(\d{10,20})/);
        if (ownHrefMatch) {
          orderId = ownHrefMatch[1];
          fallbackUsed = 'self-href';
        }
      }
      // Last-ditch: pull the orderId from any descendant link's href.
      if (!orderId) {
        var anyLink = card.querySelector('a[href*="orderId="], a[href*="tradeOrderId="]');
        if (anyLink) {
          var hrefMatch = (anyLink.getAttribute('href') || '')
            .match(/(?:tradeO|o)rderId=(\d{10,20})/);
          if (hrefMatch) {
            orderId = hrefMatch[1];
            fallbackUsed = 'href';
          }
        }
      }
      if (!orderId) {
        var rectDbg = {};
        try {
          var r = card.getBoundingClientRect();
          rectDbg = { w: Math.round(r.width), h: Math.round(r.height), top: Math.round(r.top) };
        } catch (_) {}
        skipped.push({
          idx: i,
          status: statusDbg,
          reason: 'no-orderId-anywhere',
          cardTextLen: (card.innerText || '').length,
          cardTextContentLen: (card.textContent || '').length,
          childCount: card.children ? card.children.length : 0,
          rect: rectDbg,
          parentClass: (card.parentElement && card.parentElement.className || '').slice(0, 80)
        });
        // For the FIRST few skipped cards, dump outerHTML so we can see what's
        // actually inside them (truncated to 1.5kb each).
        if (skipped.length <= 2) {
          var html = (card.outerHTML || '').slice(0, 1500);
          console.log('[Ali] skipped card[' + i + '] outerHTML(1.5k): ' + html);
        }
        continue;
      }
      if (seen[orderId]) {
        skipped.push({ idx: i, status: statusDbg, orderId: orderId, reason: 'duplicate', via: fallbackUsed ? 'header' : 'tradeOrderId' });
        continue;
      }
      seen[orderId] = true;

      // 2) Product title — `<span title="...">` is the canonical full title.
      var name = '';
      var titleSpan = card.querySelector('.order-item-content-info-name span[title]');
      if (titleSpan) {
        name = titleSpan.getAttribute('title') ||
               titleSpan.innerText || titleSpan.textContent || '';
      }
      if (!name) {
        var anyTitle = card.querySelector('.order-item-content-info-name');
        if (anyTitle) name = (anyTitle.innerText || anyTitle.textContent || '').trim();
      }
      // Multi-item orders sometimes omit `.order-item-content-info-name`
      // entirely and only show product images. Fall back to the store name
      // so the card has *some* identifying label.
      if (!name) {
        var storeName = card.querySelector('.order-item-store-name');
        if (storeName) {
          var sn = (storeName.innerText || storeName.textContent || '').trim();
          if (sn) name = sn;
        }
      }

      // 3) Images — one thumbnail per item in the order.
      var itemImages = collectItemImages(card);
      var imageUrls = itemImages.urls;
      var imageUrl = imageUrls.length ? imageUrls[0] : '';

      // 4) Order date — "Date: <date>" (formerly "Order date: <date>") in the header.
      var headerInfoEl = card.querySelector('.order-item-header-right-info');
      var headerInfoTxt = headerInfoEl
        ? (headerInfoEl.innerText || headerInfoEl.textContent || '')
        : '';
      //    The narrow layout has its own element for it, without a label.
      var narrowDateEl = card.querySelector('.order-item-header-date, [data-pl="order_item_header_date"]');
      var dateText = findOrderDateText(headerInfoTxt, false) ||
        findOrderDateText(narrowDateEl ? narrowDateEl.textContent : '', false) ||
        findOrderDateText(card.innerText || card.textContent || '', true);

      // 4b) Order total ("Total:₪ 108.40") and the seller's store name.
      var priceInfo = parsePriceText(card.innerText || card.textContent || '');
      var storeEl = card.querySelector('.order-item-store-name');
      var storeName = storeEl ? (storeEl.innerText || storeEl.textContent || '').trim() : '';

      // 4c) The product page. Product images and titles link to
      // /item/<id>.html. When the card links to exactly one product that is the
      // item page; several products (or none found) leave it empty and the app
      // links the order page instead.
      var itemIds = {};
      var itemLinks = card.querySelectorAll('a[href*="/item/"]');
      for (var ii = 0; ii < itemLinks.length; ii++) {
        var itemMatch = (itemLinks[ii].getAttribute('href') || '').match(/\/item\/(\d{6,})\.html/);
        if (itemMatch) itemIds[itemMatch[1]] = true;
      }
      var itemIdList = Object.keys(itemIds);
      var itemUrl = itemIdList.length === 1
        ? 'https://www.aliexpress.com/item/' + itemIdList[0] + '.html'
        : '';

      // 5) Status text — visible on each card (e.g. "Awaiting delivery",
      //    "Awaiting shipment", "Awaiting feedback", "Order completed").
      var statusText = '';
      var statusEl = card.querySelector('.order-item-header-status-text');
      if (statusEl) {
        statusText = (statusEl.innerText || statusEl.textContent || '').trim();
      }

      orders.push({
        orderId: orderId,
        name: (name || '').trim(),
        imageUrl: imageUrl,
        imageUrls: imageUrls,
        itemCount: itemImages.count,
        orderStatus: 0,
        orderDateText: dateText,
        statusText: statusText,
        priceAmount: priceInfo ? priceInfo.amount : null,
        priceCurrency: priceInfo ? priceInfo.currency : '',
        storeName: storeName,
        itemUrl: itemUrl
      });
    }
    var statusBreakdown = {};
    for (var s = 0; s < orders.length; s++) {
      var st = (orders[s].statusText || '<empty>').trim();
      statusBreakdown[st] = (statusBreakdown[st] || 0) + 1;
    }
    console.log('[Ali] DOM listing extracted ' + orders.length + ' orders ' +
      '(.order-item nodes=' + cards.length + ') ' +
      'statuses=' + JSON.stringify(statusBreakdown) +
      ' skipped=' + skipped.length +
      ' currentUrl=' + (location.href || '').slice(0, 120));
    if (skipped.length > 0) {
      console.log('[Ali] DOM listing skipped detail (first 8): ' +
        JSON.stringify(skipped.slice(0, 8)));
    }
    return orders;
  }

  // Hover-fire so AliExpress's popover library opens the tracking-info tooltip.
  // Comet UI listens for PointerEvent (modern path) and falls back to MouseEvent.
  // We send the full sequence so React's synthetic-event handlers definitely catch it.
  function dispatchHover(el) {
    var rect = el.getBoundingClientRect();
    var x = rect.left + rect.width / 2;
    var y = rect.top + rect.height / 2;
    var pointerOpts = {
      bubbles: true, cancelable: true, composed: true,
      clientX: x, clientY: y, view: window,
      pointerType: 'mouse', isPrimary: true
    };
    var mouseOpts = {
      bubbles: true, cancelable: true, composed: true,
      clientX: x, clientY: y, view: window
    };
    try { el.dispatchEvent(new PointerEvent('pointerover', pointerOpts)); } catch (_) {}
    try { el.dispatchEvent(new PointerEvent('pointerenter', pointerOpts)); } catch (_) {}
    el.dispatchEvent(new MouseEvent('mouseover', mouseOpts));
    el.dispatchEvent(new MouseEvent('mouseenter', mouseOpts));
    el.dispatchEvent(new MouseEvent('mousemove', mouseOpts));
    try { el.dispatchEvent(new PointerEvent('pointermove', pointerOpts)); } catch (_) {}
  }

  function dispatchUnhover(el) {
    var rect = el.getBoundingClientRect();
    var x = rect.left + rect.width / 2;
    var y = rect.top + rect.height / 2;
    var pointerOpts = {
      bubbles: true, cancelable: true, composed: true,
      clientX: x, clientY: y, view: window,
      pointerType: 'mouse', isPrimary: true
    };
    var mouseOpts = {
      bubbles: true, cancelable: true, composed: true,
      clientX: x, clientY: y, view: window
    };
    try { el.dispatchEvent(new PointerEvent('pointerout', pointerOpts)); } catch (_) {}
    try { el.dispatchEvent(new PointerEvent('pointerleave', pointerOpts)); } catch (_) {}
    el.dispatchEvent(new MouseEvent('mouseout', mouseOpts));
    el.dispatchEvent(new MouseEvent('mouseleave', mouseOpts));
  }

  // One-shot diagnostic: snapshot popover-related elements before & after the
  // first hover so we can see whether the synthetic events triggered anything.
  function dumpPopoverState(label, orderId) {
    if (window.__aliPopoverDumped && label === 'after') return;
    var counts = {
      '.tracking-number-title': document.querySelectorAll('.tracking-number-title').length,
      '.comet-popover': document.querySelectorAll('.comet-popover').length,
      '.comet-popover-body': document.querySelectorAll('.comet-popover-body').length,
      '.comet-popover-wrap': document.querySelectorAll('.comet-popover-wrap').length,
      '.order-track-popover': document.querySelectorAll('.order-track-popover').length,
      '.order-track-popup': document.querySelectorAll('.order-track-popup').length
    };
    console.log('[Ali] popover ' + label + ' order=' + orderId + ' counts=' + JSON.stringify(counts));
    if (label === 'after') {
      var pop = document.querySelector('.comet-popover-body, .comet-popover, .order-track-popover');
      if (pop) {
        var html = (pop.outerHTML || '').slice(0, 3000);
        console.log('[Ali] popover after HTML(3k): ' + html);
      }
      window.__aliPopoverDumped = true;
    }
  }

  // The Track button gets identified by structural cues (class containing
  // "track", any data-pl with "track", parent with "order-track" class) AND
  // by text matching common languages — AliExpress localizes the label.
  var TRACK_TEXT_PATTERNS = [
    /track\s*order/i,        // English
    /track/i,                // English short
    /מעקב/,                 // Hebrew
    /отследить/i,            // Russian
    /rastrear/i,             // Portuguese / Spanish
    /seguir/i,               // Spanish
    /suivre/i,               // French
    /verfolgen/i,            // German
    /traccia/i,              // Italian
    /追踪/                   // Chinese
  ];

  function looksLikeTrackButton(btn) {
    var t = (btn.innerText || btn.textContent || '').trim();
    if (t && t.length <= 40) {
      for (var i = 0; i < TRACK_TEXT_PATTERNS.length; i++) {
        if (TRACK_TEXT_PATTERNS[i].test(t)) return true;
      }
    }
    var cls = (btn.className || '') + '';
    if (/track/i.test(cls)) return true;
    var dpl = btn.getAttribute && btn.getAttribute('data-pl');
    if (dpl && /track/i.test(dpl)) return true;
    // Check immediate parent — sometimes the button itself is unlabeled and
    // the wrapper carries the data-pl/class.
    var p = btn.parentElement;
    if (p) {
      if (/order[-_]?track/i.test((p.className || '') + '')) return true;
      var pdpl = p.getAttribute && p.getAttribute('data-pl');
      if (pdpl && /track/i.test(pdpl)) return true;
    }
    return false;
  }

  // The Track button is `<a class="...order-item-btn" href="...tradeOrderId=ID...">`.
  // Find by href, then walk up to the `.order-item` ancestor (the whole card).
  function findOrderCardAndTrackButton(orderId) {
    var sel = 'a[href*="tradeOrderId=' + orderId + '"]';
    var link = document.querySelector(sel);
    if (!link) return null;
    var card = link;
    var hops = 0;
    while (card && hops < 12) {
      if (card.classList && card.classList.contains('order-item')) break;
      card = card.parentElement;
      hops++;
    }
    return { card: card || link, button: link };
  }

  // One-shot diagnostic dump — when the very first order's DOM scrape fails to
  // find a track button, log the HTML around its order ID so we can see the
  // actual structure.
  function dumpFirstFailedCard(orderId) {
    if (window.__aliCardDumped) return;
    window.__aliCardDumped = true;
    try {
      // Search for any element whose text contains the orderId.
      var nodes = document.querySelectorAll('div, p, span, td');
      var hit = null;
      for (var i = 0; i < nodes.length; i++) {
        var t = nodes[i].innerText || nodes[i].textContent || '';
        if (t.length > 0 && t.length < 4000 && t.indexOf(orderId) !== -1) {
          hit = nodes[i];
          break;
        }
      }
      if (!hit) {
        console.log('[Ali] DUMP: order ' + orderId +
          ' text NOT found anywhere in the DOM');
        return;
      }
      var anc = hit;
      for (var j = 0; j < 6 && anc.parentElement; j++) anc = anc.parentElement;
      var html = (anc.outerHTML || '').slice(0, 4000);
      var btnSummary = [];
      var btns = anc.querySelectorAll('button, [role="button"], a');
      for (var k = 0; k < btns.length && k < 12; k++) {
        var bt = btns[k];
        btnSummary.push({
          text: ((bt.innerText || bt.textContent || '').trim() || '').slice(0, 40),
          cls: ((bt.className || '') + '').slice(0, 80),
          dpl: bt.getAttribute && bt.getAttribute('data-pl'),
          parentCls: (bt.parentElement && bt.parentElement.className || '').slice(0, 80)
        });
      }
      console.log('[Ali] DUMP card HTML (first 4kb): ' + html);
      console.log('[Ali] DUMP buttons in card: ' + JSON.stringify(btnSummary));
    } catch (e) {
      console.log('[Ali] DUMP failed: ' + (e && e.message));
    }
  }

  // Read tracking number from the popover that appears after hovering "Track order".
  // The popover renders a `.tracking-number-title` <p> whose <span> child is
  // the tracking number. There can be at most one open popover at a time, so
  // we just look for the first matching node in the document.
  function readTrackingFromPopover() {
    var titles = document.querySelectorAll('.tracking-number-title');
    for (var i = 0; i < titles.length; i++) {
      var spans = titles[i].querySelectorAll('span');
      for (var j = 0; j < spans.length; j++) {
        var s = (spans[j].innerText || spans[j].textContent || '').trim();
        if (s && s.length >= 6 && s.length <= 50) return s;
      }
    }
    return null;
  }

  // Load /p/tracking/index.html?tradeOrderId=ID into a hidden same-origin
  // iframe and wait for the tracking number element to render. The element's
  // class has a build hash (e.g. logistic-info-v2--mailNoValue--X0fPzen) so we
  // match by substring `[class*="mailNoValue"]`.
  // `slot` selects which hidden iframe to reuse. Each concurrent worker owns a
  // distinct iframe so parallel lookups don't clobber each other's document.
  function getTrackingViaIframe(orderId, slot) {
    return new Promise(function (resolve) {
      var IFRAME_ID = '__aliTrackerFrame' + (slot != null ? '_' + slot : '');
      var iframe = document.getElementById(IFRAME_ID);
      if (!iframe) {
        iframe = document.createElement('iframe');
        iframe.id = IFRAME_ID;
        iframe.setAttribute('aria-hidden', 'true');
        iframe.style.cssText = 'position:absolute;width:1px;height:1px;border:0;left:-99999px;top:-99999px;';
        document.body.appendChild(iframe);
      }

      var resolved = false;
      var pollTimer = null;
      var startedAt = now();
      var onloadAt = 0;

      var hardTimer = setTimeout(function () {
        if (resolved) return;
        resolved = true;
        if (pollTimer) clearTimeout(pollTimer);
        console.log('[Ali] iframe TIMEOUT order=' + orderId);
        resolve(null);
      }, CFG.iframeHardTimeoutMs);

      function tryRead(label) {
        if (resolved) return false;
        try {
          var win = iframe.contentWindow;
          var doc = iframe.contentDocument || (win && win.document);
          if (!doc) return false;
          // Stale-read guard: because we poll from the moment src is set (and
          // reuse this iframe across orders), the OLD order's page may linger
          // for a few hundred ms mid-navigation. Reject ONLY when we can see a
          // different order's tracking id still in the URL. Blank/unreadable
          // hrefs fall through and are allowed, so we never regress to a
          // timeout just because location wasn't legible yet.
          try {
            var href = (win && win.location && win.location.href) || '';
            if (href && /tradeOrderId=\d+/.test(href) && href.indexOf(orderId) === -1) {
              return false;
            }
          } catch (_) { /* cross-origin transient — allow the read attempt */ }
          var el = doc.querySelector('[class*="mailNoValue"]');
          if (el) {
            var tn = (el.innerText || el.textContent || '').trim();
            if (tn && tn.length >= 4 && tn.length <= 60) {
              resolved = true;
              clearTimeout(hardTimer);
              if (pollTimer) clearTimeout(pollTimer);
              console.log('[Ali] iframe order=' + orderId + ' tn=' + tn +
                ' via=' + label + ' t=' + (now() - startedAt) + 'ms' +
                (onloadAt ? ' onload@' + (onloadAt - startedAt) + 'ms' : ' pre-onload'));
              resolve(tn);
              return true;
            }
          }
        } catch (e) {
          // Cross-origin/transient during navigation is expected — stay quiet.
        }
        return false;
      }

      // onload is now just one more read trigger, not the gate. The tracking
      // number typically renders well before onload fires (onload blocks on
      // analytics/tracker scripts we don't need), so polling from src-set below
      // catches it early.
      iframe.onload = function () {
        // This iframe is reused, so ignore a load event that belongs to the
        // previous order's page (same check as the stale-read guard above).
        try {
          var h = (iframe.contentWindow && iframe.contentWindow.location.href) || '';
          if (h && /tradeOrderId=\d+/.test(h) && h.indexOf(orderId) === -1) return;
        } catch (_) {}
        onloadAt = now();
        tryRead('onload');
      };

      var tries = 0;
      function poll() {
        if (resolved) return;
        tries++;
        if (tryRead('poll-' + tries)) return;
        // The page finished loading a while ago and still shows no tracking
        // number: this order has none to show (yet). Stop here instead of
        // polling out the full budget, which cost ~10s per such order on
        // every sync. A page that is merely slow has not fired onload, so it
        // keeps the full budget.
        var loadedNoNumber = onloadAt && (now() - onloadAt) >= CFG.iframePostLoadGraceMs;
        if (loadedNoNumber || tries >= CFG.iframePollMaxTries) {
          if (!resolved) {
            resolved = true;
            clearTimeout(hardTimer);
            console.log('[Ali] iframe order=' + orderId + ' tn=<null> tries=' + tries +
              (loadedNoNumber ? ' (loaded, no number)' : ' (poll budget)') +
              ' t=' + (now() - startedAt) + 'ms');
            resolve(null);
          }
          return;
        }
        pollTimer = setTimeout(poll, CFG.iframePollIntervalMs);
      }

      var url = '/p/tracking/index.html?tradeOrderId=' + encodeURIComponent(orderId) +
        '&_addShare=no&_login=yes';
      try {
        iframe.src = url;
        // Start polling immediately — do NOT wait for onload.
        pollTimer = setTimeout(poll, CFG.iframePollIntervalMs);
      }
      catch (e) {
        if (!resolved) {
          resolved = true;
          clearTimeout(hardTimer);
          console.log('[Ali] iframe src failed order=' + orderId + ': ' + (e && e.message));
          resolve(null);
        }
      }
    });
  }

  // "Refund if no delivery before Jan 31, 2027", on the order's own page. The
  // detail API answers with a stub, so the page is loaded in the hidden iframe
  // like the tracking page. Resolves to 0 when the page doesn't say it.
  function protectionDateIn(text) {
    var m = (text || '').match(/refund if no delivery before\s+([A-Z][a-z]{2,8}\.?\s+\d{1,2},?\s+\d{4})/i);
    return m ? parseOrderDate(m[1]) : 0;
  }

  function getProtectionViaIframe(orderId, slot) {
    return new Promise(function (resolve) {
      var iframe = document.createElement('iframe');
      iframe.setAttribute('aria-hidden', 'true');
      iframe.style.cssText = 'position:absolute;width:1px;height:1px;border:0;left:-99999px;top:-99999px;';
      var startedAt = now();
      var loadedAt = 0;
      iframe.onload = function () { loadedAt = now(); };
      function finish(at) {
        console.log('[Ali] protection order=' + orderId + ' found=' + (at > 0) + ' t=' + (now() - startedAt) + 'ms slot=' + slot);
        try { iframe.parentNode.removeChild(iframe); } catch (_) {}
        resolve(at);
      }
      function poll() {
        var at = 0;
        try { at = protectionDateIn(iframe.contentDocument.body.textContent); } catch (_) {}
        var gaveUp = now() - startedAt >= CFG.iframeHardTimeoutMs ||
          (loadedAt && now() - loadedAt >= CFG.iframePostLoadGraceMs * 2);
        if (at > 0 || gaveUp) { finish(at); return; }
        setTimeout(poll, CFG.iframePollIntervalMs);
      }
      iframe.src = '/p/order/detail.html?orderId=' + encodeURIComponent(orderId);
      document.body.appendChild(iframe);
      setTimeout(poll, CFG.iframePollIntervalMs);
    });
  }

  function getTrackingFromDOM(orderId) {
    var inner = new Promise(function (resolve) {
      var found;
      try { found = findOrderCardAndTrackButton(orderId); } catch (e) {
        console.log('[Ali] DOM scrape findCard threw: ' + (e && e.message));
        resolve(null);
        return;
      }
      if (!found) {
        console.log('[Ali] DOM scrape: no card/track-button found for order=' + orderId);
        dumpFirstFailedCard(orderId);
        resolve(null);
        return;
      }
      try { found.button.scrollIntoView({ block: 'center' }); } catch (_) {}
      setTimeout(function () {
        try { dumpPopoverState('before', orderId); } catch (_) {}
        try { dispatchHover(found.button); } catch (_) {}
        var tries = 0;
        function poll() {
          tries++;
          var tn = null;
          try { tn = readTrackingFromPopover(); } catch (_) {}
          if (tn || tries >= CFG.domHoverPollMaxTries) {
            try { dumpPopoverState('after', orderId); } catch (_) {}
            try { dispatchUnhover(found.button); } catch (_) {}
            try {
              document.body.dispatchEvent(new MouseEvent('mousedown',
                { bubbles: true, clientX: 1, clientY: 1, view: window }));
            } catch (_) {}
            console.log('[Ali] DOM scrape order=' + orderId + ' tn=' +
              (tn || '<null>') + ' tries=' + tries);
            resolve(tn);
            return;
          }
          setTimeout(poll, CFG.domHoverPollIntervalMs);
        }
        setTimeout(poll, CFG.domHoverPollIntervalMs);
      }, CFG.domHoverPostDelayMs);
    });

    // Hard timeout — guarantees the chain advances even if the popover never
    // renders or `poll` somehow stalls.
    var timeout = new Promise(function (resolve) {
      setTimeout(function () {
        console.log('[Ali] DOM scrape TIMEOUT order=' + orderId);
        resolve(null);
      }, CFG.domScrapeTimeoutMs);
    });

    return Promise.race([inner, timeout]);
  }

  function importAll() {
    var page = 1;
    var all = [];
    var listingStart = now();
    var processingStart = 0;

    var seenIds = Object.create(null);

    // True once the "Processing" (awaiting shipment) tab was expanded all the
    // way to its last page. Only then is "a To-Ship order we know is missing
    // from this listing" proof that it left the tab (cancelled, or shipped —
    // and a shipped one shows up in "Processed" instead). A budget-capped or
    // skipped tab leaves this false and the Kotlin side removes nothing.
    var processingFullyListed = false;

    function fetchNextPage() {
      try { BRIDGE.onProgress('Fetching page ' + page + '…'); } catch (_) {}
      return fetchList(page, CFG.listPageSize).then(function (res) {
        var orders = extractOrders(res);
        var added = 0;
        for (var i = 0; i < orders.length; i++) {
          var id = orders[i].orderId;
          if (seenIds[id]) continue;
          seenIds[id] = true;
          all.push(orders[i]);
          added++;
        }
        var hasMore = extractHasMore(res);
        console.log('[Ali] page ' + page + ': fetched=' + orders.length +
          ' new=' + added + ' total=' + all.length + ' hasMore=' + hasMore);
        page++;
        // Stop if the API claims no more, OR we got a page with no new orders
        // (server is cycling).
        if (!hasMore || added === 0) return finishListing();
        return sleep(CFG.listInterPageDelayMs).then(fetchNextPage);
      });
    }

    // Interleave extract → click → wait → extract. Keeps clicking the
    // "View more" button until none is left or until maxPasses passes.
    // maxPasses is per-tab so the user can pull deep history from one tab
    // without paying for it on the others (Processed defaults to 1).
    // `quietUntil` is the earliest time at which "no View more button on
    // screen" may be trusted as "this was the last page". The waits below end
    // early once new cards show up, but the button for the next page can
    // render a moment after the cards do — and wrongly calling a tab complete
    // truncates the listing (and, for Processing, makes the app treat the
    // unlisted orders as cancelled). So that one decision always waits out
    // the original fixed delay since the last click.
    function expandAndExtract(maxPasses, debugName, quietUntil) {
      return new Promise(function (resolve) {
        // resolve(true) = every page of the tab was ingested; resolve(false)
        // = stopped at the pass budget with a "View more" still on screen.
        var clickPasses = 0;   // = number of "View more" pages opened on this tab
        var tabAdded = 0;      // new orders attributed to this tab
        var snapshotNo = 0;
        function ingestSnapshot() {
          var snap = extractOrdersFromDOM();
          var added = 0;
          for (var i = 0; i < snap.length; i++) {
            var id = snap[i].orderId;
            if (seenIds[id]) continue;
            seenIds[id] = true;
            all.push(snap[i]);
            added++;
          }
          tabAdded += added;
          console.log('[Ali] snapshot: +' + added + ' new (total=' + all.length + ')');
          // After the initial snapshot (snapshotNo 0) the DOM holds the first
          // page; each later snapshot follows the Nth "View more" click. So
          // pagesOpened == clickPasses and newThisPage == added.
          dlog('tab="' + debugName + '" pagesOpened=' + clickPasses +
            ' domCards=' + snap.length +
            ' newThisPage=' + added +
            ' tabTotal=' + tabAdded +
            ' grandTotal=' + all.length);
          snapshotNo++;
          return added;
        }
        function step() {
          ingestSnapshot();
          if (clickPasses >= maxPasses) {
            console.log('[Ali] expand cap reached at pass=' + clickPasses +
              ' (maxPasses=' + maxPasses + ')');
            dlog('tab="' + debugName + '" DONE reason=budget-cap pagesOpened=' +
              clickPasses + ' tabTotal=' + tabAdded);
            resolve(false);
            return;
          }
          // Scroll to bottom — also triggers the "view orders" loader to fire.
          try { window.scrollTo(0, document.body.scrollHeight); } catch (_) {}
          var hits = findExpanders();
          if (hits.length === 0) {
            var quietLeft = quietUntil - now();
            if (quietLeft > 0) { setTimeout(step, quietLeft); return; }
            console.log('[Ali] no expander button — listing complete pass=' + clickPasses);
            dlog('tab="' + debugName + '" DONE reason=no-more-button pagesOpened=' +
              clickPasses + ' tabTotal=' + tabAdded);
            resolve(true);
            return;
          }
          clickPasses++;
          console.log('[Ali] expand pass ' + clickPasses + '/' + maxPasses +
            ': clicking ' + hits.length + ' [' +
            hits.map(function (h) { return '"' + h.text + '" (' + h.source + ')'; }).join(', ') + ']');
          dlog('tab="' + debugName + '" opening page ' + clickPasses + '/' + maxPasses +
            ' (clicking ' + hits.length + ' expander(s))');
          for (var k = 0; k < hits.length; k++) {
            try {
              hits[k].el.scrollIntoView({ block: 'center' });
              realClick(hits[k].el);
            } catch (e) {
              console.log('[Ali] click failed: ' + (e && e.message));
            }
          }
          // Move on as soon as the new page's cards are in (count grew and
          // stopped growing) instead of always sleeping expandClickDelayMs.
          var cardsBefore = orderCardCount();
          var lastCount = cardsBefore;
          quietUntil = now() + CFG.expandClickDelayMs;
          waitUntil(function () {
            var c = orderCardCount();
            if (c <= cardsBefore) return false;
            if (c !== lastCount) { lastCount = c; return false; }
            return true;
          }, CFG.settleStableMs, CFG.expandClickDelayMs).then(step);
        }
        step();
      });
    }

    function startListing() {
      if (!CFG.domListingEnabled) return fetchNextPage();
      // Each tab has its own page-budget from settings. 0 = skip the tab.
      // seenIds dedupes if an order appears in multiple tabs.
      var tabsAttempted = 0;   // tabs with a non-zero budget
      var tabsMatched = 0;     // of those, how many were actually found on the page
      function scrapeTab(matcher, debugName, maxPasses) {
        if (maxPasses <= 0) {
          console.log('[Ali] skipping "' + debugName + '" tab (budget=0)');
          dlog('tab="' + debugName + '" SKIP budget=0');
          return Promise.resolve();
        }
        tabsAttempted++;
        var before = all.length;
        var tabStart = now();
        dlog('tab="' + debugName + '" START budget=' + maxPasses +
          ' grandTotalBefore=' + before);
        try { BRIDGE.onProgress('Loading "' + debugName + '" orders…'); } catch (_) {}
        // Fast settle only once an earlier tab has been scraped, so the list
        // on screen before this click is known to be finished rendering.
        var clickedAt = now();
        return clickTab(matcher, debugName, tabsMatched > 0).then(function (matched) {
          // No fallback: if the tab wasn't found we are still on the default
          // "View all" view (the full order history). Scraping it here was the
          // bug that imported 300+ orders — so skip the tab entirely instead.
          if (!matched) {
            console.log('[Ali] "' + debugName + '" tab not found — skipping (no fallback)');
            dlog('tab="' + debugName + '" SKIP reason=not-found (no view-all fallback) elapsed=' +
              fmtMs(now() - tabStart));
            return;
          }
          tabsMatched++;
          return expandAndExtract(maxPasses, debugName, clickedAt + CFG.tabSettleMs)
            .then(function (complete) {
            if (matcher === isProcessingLabel) processingFullyListed = !!complete;
            var tabMs = now() - tabStart;
            console.log('[Ali] "' + debugName + '" done, total=' + all.length +
              ' in ' + fmtMs(tabMs));
            dlog('tab="' + debugName + '" END tabContributed=' + (all.length - before) +
              ' grandTotal=' + all.length + ' elapsed=' + fmtMs(tabMs));
          });
        });
      }
      return scrapeTab(isProcessingLabel, 'Processing', CFG.toShipMaxPasses)
        .then(function () { return scrapeTab(isProcessedLabel, 'Processed', CFG.shippedMaxPasses); })
        .then(function () { return scrapeTab(isCompletedLabel, 'Completed', CFG.processedMaxPasses); })
        .then(function () {
          if (all.length === 0) {
            console.log('[Ali] DOM listing empty — running diagnostic dump');
            try { dumpPostExpandDomState(); } catch (e) {
              console.log('[Ali] dumpPostExpandDomState threw: ' + (e && e.message));
            }
          }
          // None of the order tabs exist on this page. That is not "you have
          // no orders" — it means we are not looking at the orders list at
          // all (signed out without a redirect, an interstitial, or AliExpress
          // changed its layout). Reporting a clean completion here made the
          // app record "connected" after reading nothing.
          if (tabsAttempted > 0 && tabsMatched === 0) {
            throw new Error('Order tabs not found (not signed in, or AliExpress changed its layout)');
          }
          // No "all"-tab fallback: tabs are explicitly per-budget; falling
          // back to statusTab:'all' would pull in unwanted older orders.
          return finishListing();
        });
    }

    function finishListing() {
      TIMING.listingMs = now() - listingStart;
      processingStart = now();
      dlog('LISTING COMPLETE grandTotal=' + all.length + ' listingElapsed=' +
        fmtMs(TIMING.listingMs) + ' — handing off to per-order processing');
      try { BRIDGE.onTotal(all.length); } catch (_) {}
      // Everything the tabs showed, so the app can spot To-Ship orders that
      // disappeared from AliExpress (cancelled before shipping) and drop them.
      try {
        BRIDGE.onListing(JSON.stringify({
          orderIds: all.map(function (o) { return String(o.orderId); }),
          processingFullyListed: processingFullyListed
        }));
      } catch (_) {}
      return processAll();
    }

    function finalizeProcessing() {
      TIMING.processingMs = processingStart ? (now() - processingStart) : 0;
      logImportSummary();
      try { BRIDGE.onComplete(); } catch (_) {}
    }

    // Process all orders through a fixed pool of `trackingConcurrency` workers.
    // Each worker owns one hidden iframe (its `slot`) and pulls the next order
    // off the shared cursor as soon as it finishes the previous one, so N
    // tracking-page loads are in flight at once instead of strictly one.
    function processAll() {
      if (all.length === 0) { finalizeProcessing(); return; }
      var workers = Math.max(1, CFG.trackingConcurrency | 0);
      workers = Math.min(workers, all.length);
      var nextIndex = 0;
      var completed = 0;
      console.log('[Ali] processing ' + all.length + ' orders with concurrency=' + workers);
      dlog('PROCESSING START orders=' + all.length + ' concurrency=' + workers);

      function pump(slot) {
        if (nextIndex >= all.length) return;
        var i = nextIndex++;   // synchronous claim — no two workers get the same i
        processOne(i, slot).then(function () {
          completed++;
          if (completed >= all.length) { finalizeProcessing(); return; }
          pump(slot);
        });
      }
      for (var s = 0; s < workers; s++) pump(s);
    }

    function processOne(i, slot) {
      var o = all[i];
      var alreadyKnown = !!KNOWN_ORDER_IDS[o.orderId];
      var skipTracking = isNotYetShipped(o.statusText) || isReceivedStatus(o.statusText) ||
        isCancelledStatus(o.statusText) || alreadyKnown;
      TIMING.orders++;
      console.log('[Ali] order ' + (i + 1) + '/' + all.length +
        ' id=' + o.orderId + ' name="' + (o.name || '').slice(0, 40) +
        '" cardStatus="' + (o.statusText || '') +
        '" skipTracking=' + skipTracking +
        ' alreadyKnown=' + alreadyKnown + ' slot=' + slot);

      // Primary path: load /p/tracking/index.html in a hidden iframe and read
      // the tracking number from `[class*="mailNoValue"]`. Skip the lookup for
      // pre-shipment & post-delivery orders — they don't carry a useful tn.
      //
      // `outcome` records which branch resolved the tracking number so the
      // final summary can attribute where time went across the concurrent pool.
      var lookupStart = now();
      var trackingPromise;
      var outcome = 'skipped';
      if (skipTracking || !CFG.domTrackingEnabled) {
        TIMING.skipped++;
        trackingPromise = Promise.resolve(null);
      } else {
        trackingPromise = getTrackingViaIframe(o.orderId, slot).then(function (tn) {
          if (tn) { outcome = 'iframeHit'; return tn; }
          outcome = 'iframeMiss';
          return fetchDetail(o.orderId)
            .then(function (res) { return extractTrackingNumber(res, o.orderId); })
            .catch(function () { return null; });
        });
      }

      return trackingPromise.catch(function (err) {
        console.log('[Ali] tracking lookup error order=' + o.orderId + ' err=' +
          (err && (err.msg || err.message) || err));
        return null;
      }).then(function (tn) {
        // Tally the outcome + timing. Only non-skipped orders cost real time.
        // NOTE: with concurrency>1 these per-lookup durations overlap in wall
        // time, so trackingLookupTotal is cumulative work, not elapsed.
        if (outcome !== 'skipped') {
          var lookupMs = now() - lookupStart;
          TIMING.trackingLookupMs += lookupMs;
          if (lookupMs > TIMING.slowestOrderMs) {
            TIMING.slowestOrderMs = lookupMs;
            TIMING.slowestOrderId = o.orderId;
          }
          if (outcome === 'iframeHit') {
            TIMING.iframeHit++;
          } else {
            TIMING.iframeMiss++;
            if (tn) TIMING.fallbackHit++; else TIMING.fallbackMiss++;
          }
          dlog('order ' + (i + 1) + '/' + all.length + ' id=' + o.orderId +
            ' outcome=' + (tn ? outcome : outcome + '+fallbackMiss') +
            ' tn=' + (tn ? 'yes' : 'no') + ' lookup=' + fmtMs(lookupMs));
        }
        // Only for orders on their way, and only until the date is known.
        var wantsProtection = !isReceivedStatus(o.statusText) && !isCancelledStatus(o.statusText) &&
          !isNotYetShipped(o.statusText) && CFG.protectionKnownIds.indexOf(o.orderId) === -1;
        return (wantsProtection ? getProtectionViaIframe(o.orderId, slot) : Promise.resolve(0))
          .catch(function () { return 0; })
          .then(function (protectedUntil) { report(tn, protectedUntil); });
      });

      function report(tn, protectedUntil) {
        var payload = {
          orderId: o.orderId,
          name: o.name,
          imageUrl: o.imageUrl || null,
          imageUrls: o.imageUrls || (o.imageUrl ? [o.imageUrl] : []),
          itemCount: o.itemCount || 1,
          trackingNumber: tn,
          orderCreatedAt: parseOrderDate(o.orderDateText),
          statusText: o.statusText || '',
          priceAmount: (typeof o.priceAmount === 'number') ? o.priceAmount : null,
          priceCurrency: o.priceCurrency || null,
          storeName: o.storeName || null,
          itemUrl: o.itemUrl || null,
          protectedUntil: protectedUntil
        };
        try { BRIDGE.onOrder(JSON.stringify(payload), i + 1, all.length); } catch (_) {}
      }
    }

    // Single greppable line (adb logcat -s DTAG) that explains where the
    // import's wall-clock went. Per-lookup durations overlap when
    // trackingConcurrency>1, so compare `processing` (elapsed) against
    // `trackingLookupTotal` (cumulative) to see how much the pool saved.
    function logImportSummary() {
      var totalMs = now() - TIMING.startedAt;
      var lookups = TIMING.iframeHit + TIMING.iframeMiss;
      var avgLookup = lookups ? Math.round(TIMING.trackingLookupMs / lookups) : 0;
      dlog('IMPORT SUMMARY total=' + fmtMs(totalMs) +
        ' listing=' + fmtMs(TIMING.listingMs) +
        ' processing=' + fmtMs(TIMING.processingMs) +
        ' concurrency=' + (CFG.trackingConcurrency | 0) +
        ' | orders=' + TIMING.orders +
        ' skipped=' + TIMING.skipped +
        ' lookups=' + lookups +
        ' (iframeHit=' + TIMING.iframeHit +
        ' iframeMiss=' + TIMING.iframeMiss +
        ' → fallbackHit=' + TIMING.fallbackHit +
        ' fallbackMiss=' + TIMING.fallbackMiss + ')' +
        ' | trackingLookupTotal=' + fmtMs(TIMING.trackingLookupMs) +
        ' avgLookup=' + fmtMs(avgLookup) +
        ' slowest=' + fmtMs(TIMING.slowestOrderMs) +
        ' (order ' + (TIMING.slowestOrderId || 'n/a') + ')');
      console.log('[Ali] IMPORT SUMMARY total=' + fmtMs(totalMs) +
        ' listing=' + fmtMs(TIMING.listingMs) +
        ' processing=' + fmtMs(TIMING.processingMs) +
        ' orders=' + TIMING.orders + ' skipped=' + TIMING.skipped +
        ' iframeMiss=' + TIMING.iframeMiss + ' avgLookup=' + fmtMs(avgLookup));
    }

    startListing().catch(function (err) {
      var msg = (err && (err.msg || err.message)) || 'Unknown error';
      try { BRIDGE.onError(String(msg)); } catch (_) {}
    });
  }

  var tries = 0;
  var waiter = setInterval(function () {
    tries++;
    if (window.lib && window.lib.mtop) {
      clearInterval(waiter);
      importAll();
    } else if (tries > 50) {
      clearInterval(waiter);
      try { BRIDGE.onError('mtop library not ready after 10s'); } catch (_) {}
    }
  }, 200);
})();
