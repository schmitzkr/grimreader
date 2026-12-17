/*
 * Glue between the app and epub.js. The app calls window.reader.*; the page
 * reports back through window.Android (a JavascriptInterface).
 *
 * Progress is a CFI plus a 0–100 percentage. epub.js only knows a real
 * percentage once book.locations.generate() has finished, which a short
 * session never reaches, so until then the percentage is the spine item's
 * position plus the page within it: coarse, but monotonic and never zero
 * past the first page, which is what the server's READING threshold needs.
 */
(function () {
  var book = null, rendition = null, locationsReady = false, spineCount = 1, toc = [], lastLoc = null, pendingResize = null, currentWidth = 0;

  /*
   * Each theme's CSS is registered under a selector scoped to that theme's
   * own class (rendition.themes.select() toggles this class on <body>, and
   * already did before this change) rather than the bare 'body'/'a' tags.
   * epub.js's Themes manager creates one <style> node per theme the first
   * time it is selected and never removes or reorders it -- with unscoped
   * selectors every theme's rules stay "in effect" for the whole document
   * simultaneously, and which one visually wins is decided by <style> tag
   * order in <head>, not by which theme is actually selected. Cycling
   * through every theme once left the page frozen on whichever was
   * selected last, no matter what was tapped afterward (confirmed on
   * device, no JS error either side: nothing here throws, it's a silent
   * cascade-order bug, not a runtime one). Scoping each rule to its own
   * theme class makes a stale, out-of-order <style> node harmless: its
   * selectors simply stop matching once class is removed from <body>.
   */
  var themes = {
    light: { 'body.light': { background: '#ffffff', color: '#1b1b1f' }, '.light a': { color: '#5b4bcf' } },
    sepia: { 'body.sepia': { background: '#f4ecd8', color: '#3b2f22' }, '.sepia a': { color: '#7a5230' } },
    dark: { 'body.dark': { background: '#121212', color: '#d6d6d6' }, '.dark a': { color: '#b0a4ff' } },
    black: { 'body.black': { background: '#000000', color: '#cfcfcf' }, '.black a': { color: '#a89bff' } },
    forest: { 'body.forest': { background: '#1b2a1e', color: '#dbe8db' }, '.forest a': { color: '#8fd19e' } }
  };

  function report(name) {
    try {
      var a = window.Android;
      if (a && typeof a[name] === 'function') a[name].apply(a, Array.prototype.slice.call(arguments, 1));
    } catch (e) { /* the bridge is gone; nothing to do */ }
  }

  function flatten(items, depth, out) {
    (items || []).forEach(function (i) {
      out.push({ label: String(i.label || '').trim(), href: String(i.href || ''), depth: depth });
      flatten(i.subitems, depth + 1, out);
    });
    return out;
  }

  /*
   * Live step geometry for horizontal paginated sections. epub.js's own
   * DefaultViewManager.next() advances inside a section only while
   *   scrollLeft + offsetWidth + delta <= scrollWidth
   * which leaves zero slack on the second-to-last page (16*W + W + W <= 18*W).
   * On fractional-DPR Android WebViews (e.g. 2.625, 2.75), scrollLeft is a
   * physical-pixel-snapped float while offsetWidth/scrollWidth are integers,
   * and scrollBy() accumulates that sub-pixel error via `scrollLeft += delta`
   * on every turn. Any positive drift (+0.05px) fails the `<=` test on the
   * second-to-last page and skips straight to the next chapter; negative drift
   * makes paginatedLocation()'s Math.floor() under-report the page number.
   * Rounding against delta gives half a page of tolerance and lets goNext()/
   * goPrev() snap directly to step * delta via scrollTo().
   */
  function horizontalMetrics(m) {
    if (!m || !m.isPaginated || !m.container || !m.layout || !m.layout.delta) return null;
    if (!m.views || !m.views.length) return null;
    if (m.layout.name === 'pre-paginated') return null;
    if (m.settings && m.settings.axis !== 'horizontal') return null;
    var delta = m.layout.delta;
    var scrollWidth = m.container.scrollWidth;
    if (!(scrollWidth > 0) || !(delta > 0)) return null;
    var totalSteps = Math.max(1, Math.round(scrollWidth / delta));
    var rtl = !!(m.settings && m.settings.direction === 'rtl');
    var rtlDefault = rtl && !!(m.settings && m.settings.rtlScrollType === 'default');
    var rawLeft = m.container.scrollLeft;
    var curStep;
    if (!rtl) curStep = Math.round(rawLeft / delta);
    else if (rtlDefault) curStep = Math.round((scrollWidth - delta - rawLeft) / delta);
    else curStep = Math.round(-rawLeft / delta);
    curStep = Math.max(0, Math.min(totalSteps - 1, curStep));
    return {
      delta: delta,
      scrollWidth: scrollWidth,
      totalSteps: totalSteps,
      curStep: curStep,
      rtl: rtl,
      rtlDefault: rtlDefault
    };
  }

  function scrollToStep(m, hm, step) {
    var clamped = Math.max(0, Math.min(hm.totalSteps - 1, step));
    var offset = Math.min(clamped * hm.delta, Math.max(0, hm.scrollWidth - hm.delta));
    if (!hm.rtl) m.scrollTo(offset, 0, true);
    else if (hm.rtlDefault) m.scrollTo(Math.max(0, hm.scrollWidth - hm.delta - offset), 0, true);
    else m.scrollTo(-offset, 0, true);
    m.scrollLeft = m.container.scrollLeft;
  }

  function displayedPagesFor(loc) {
    var m = rendition && rendition.manager;
    var hm = horizontalMetrics(m);
    if (hm) {
      var divisor = (m.layout && m.layout.divisor) || 1;
      var total = hm.totalSteps * divisor;
      var start = Math.min(total, hm.curStep * divisor + 1);
      var end = Math.min(total, start + divisor - 1);
      return { start: start, end: end, total: total };
    }
    var ds = loc && loc.start && loc.start.displayed;
    var de = loc && loc.end && loc.end.displayed;
    if (ds && ds.total) {
      var s = ds.page || 1;
      var e = (de && de.page && de.page >= s) ? de.page : s;
      return { start: s, end: Math.min(ds.total, e), total: ds.total };
    }
    return null;
  }

  function percentageFor(loc) {
    var cfi = loc.start.cfi;
    if (locationsReady) {
      var p = book.locations.percentageFromCfi(cfi);
      if (typeof p === 'number' && !isNaN(p)) return Math.round(p * 1000) / 10;
    }
    var idx = loc.start.index || 0;
    var d = displayedPagesFor(loc);
    var within = (d && d.total) ? Math.max(0, d.start - 1) / d.total : 0;
    return Math.round(((idx + within) / spineCount) * 1000) / 10;
  }

  /*
   * Always the screen page within the current section. It used to switch to a
   * book-wide "Page n of N" once epub.js finished generating locations, but a
   * location is ~1024 characters, not a screen: the number then moved by 0-3
   * per tap and no longer matched the pages being turned.
   */
  function pageLabelFor(loc) {
    try {
      var d = displayedPagesFor(loc);
      if (d && d.total) {
        var span = d.end > d.start ? ('Pages ' + d.start + '–' + d.end) : ('Page ' + d.start);
        return span + ' of ' + d.total + ' in section';
      }
    } catch (e) { /* label is cosmetic */ }
    return '';
  }

  function chapterForHref(href) {
    var base = (href || '').split('#')[0];
    var found = '';
    toc.forEach(function (t) {
      var th = t.href.split('#')[0];
      if (th && base && (th === base || base.slice(-th.length - 1) === '/' + th || th.slice(-base.length - 1) === '/' + base)) found = found || t.label;
    });
    return found;
  }

  function chapterFor(loc) { return chapterForHref(loc.start.href); }

  /* True while a multi-step back-turn is in flight: the intermediate
   * locations (the previous section's first page) are not real reading
   * positions and must not reach the footer, slider or progress saver. */
  var quiet = false;

  /*
   * The position to return to after a size change: the one last asked for, or
   * else the first page shown since the reader last moved. epub.js returns to
   * the start of the page on screen instead, but at another size that page can
   * start earlier than the position it was opened at, so every resize could
   * lose a page.
   */
  var anchor = null;

  /*
   * The first visible character of the page, as a CFI. epub.js measures in
   * text with its leading whitespace trimmed but counts from the untrimmed
   * start, so its own answer can be a space, or several characters, too
   * early. Those sit at the end of the previous page, and going back to them
   * showed that page instead of this one.
   */
  function pageStartCfi(loc) {
    var cfi = loc.start.cfi;
    try {
      var m = rendition.manager;
      var contents = rendition.getContents().filter(function (c) { return c.sectionIndex === loc.start.index; })[0];
      var range = contents && contents.range(cfi);
      var node = range && range.startContainer;
      if (!horizontalMetrics(m) || !node || node.nodeType !== 3) return cfi;
      var rtl = m.settings.direction === 'rtl';
      var box = m.container.getBoundingClientRect(), frame = contents.window.frameElement.getBoundingClientRect();
      var left = box.left - frame.left, right = left + box.width;
      for (var i = range.startOffset; i < node.length; i++) {
        if (/\s/.test(node.data.charAt(i))) continue;
        range.setStart(node, i);
        range.setEnd(node, i + 1);
        var r = range.getClientRects()[0];
        if (!r || (rtl ? r.right > right + 1 : r.left < left - 1)) continue;
        if (i === 0) return cfi;
        range.collapse(true);
        return contents.cfiFromRange(range);
      }
    } catch (e) { console.log('page start not adjusted: ' + ((e && e.message) || e)); }
    return cfi;
  }

  /*
   * A position on a space, saved by an older version or another reader, opens
   * at the word after it: the space itself is laid out on the page before.
   */
  function skipSpaces(contents) {
    var locationOf = contents.locationOf;
    contents.locationOf = function (target, ignoreClass) {
      try {
        var range = String(target).indexOf('epubcfi(') === 0 ? contents.range(target) : null;
        var node = range && range.startContainer;
        if (node && node.nodeType === 3) {
          var i = range.startOffset;
          while (i < node.length && /\s/.test(node.data.charAt(i))) i++;
          if (i > range.startOffset && i < node.length) {
            range.setStart(node, i);
            range.collapse(true);
            target = contents.cfiFromRange(range);
          }
        }
      } catch (e) { /* leave the position as it was given */ }
      return locationOf.call(contents, target, ignoreClass);
    };
  }

  function relocated(loc) {
    if (loc !== lastLoc) loc.start.cfi = pageStartCfi(loc);
    lastLoc = loc;
    if (quiet) return;
    if (!anchor) anchor = loc.start.cfi;
    report('onRelocated', loc.start.cfi, percentageFor(loc), chapterFor(loc), !!loc.atEnd, pageLabelFor(loc));
  }

  /*
   * A place from a device that has no CFI to give, such as a Kobo: the
   * chapter's file and how far into it, or only how far into the book. It
   * is turned into the CFI nearest to that and opened like a saved one.
   */
  function decoded(path) {
    path = String(path || '').split('#')[0];
    try { path = decodeURIComponent(path); } catch (e) { /* a literal % in the name */ }
    return path.replace(/^\/+/, '');
  }

  /* The server names files from the top of the archive, the book from its own folder. */
  function sectionFor(href) {
    var want = decoded(href), best = null, length = 0;
    if (!want) return null;
    book.spine.spineItems.forEach(function (s) {
      var name = decoded(s.href);
      if ((want === name || want.slice(-name.length - 1) === '/' + name) && name.length > length) { best = s; length = name.length; }
    });
    return best;
  }

  /* The CFI of the character that far (0-1) through a section's text. */
  function cfiWithin(section, fraction) {
    return section.load(book.load.bind(book)).then(function () {
      var doc = section.document, body = doc.body || doc.getElementsByTagName('body')[0];
      var walker = doc.createTreeWalker(body, NodeFilter.SHOW_TEXT), nodes = [], total = 0, n;
      while ((n = walker.nextNode())) if (/\S/.test(n.data)) { nodes.push(n); total += n.length; }
      var left = Math.floor(total * Math.max(0, Math.min(1, fraction)));
      for (var i = 0; i < nodes.length; i++) {
        if (left < nodes[i].length || i === nodes.length - 1) {
          var range = doc.createRange();
          range.setStart(nodes[i], Math.min(left, nodes[i].length - 1));
          range.collapse(true);
          return section.cfiFromRange(range);
        }
        left -= nodes[i].length;
      }
      return section.href; // a chapter of pictures has no text to count
    });
  }

  /* The place still to be corrected once the book's length is known; dropped when the reader moves. */
  var roughPlace = null;

  /* The section at this index, or the nearest one meant for reading: epub.js can't turn the page from the others. */
  function readableSection(index) {
    var items = book.spine.spineItems;
    index = Math.max(0, Math.min(items.length - 1, index));
    for (var d = 0; d < items.length; d++) {
      if (items[index + d] && items[index + d].linear) return items[index + d];
      if (items[index - d] && items[index - d].linear) return items[index - d];
    }
    return items[index];
  }

  function showPlace(place) {
    return book.ready.then(function () {
      var items = book.spine.spineItems, section = sectionFor(place.href), fraction = (place.chapterPct || 0) / 100;
      var rough = !section || place.chapterPct == null;
      if (!section) {
        var at = Math.max(0, Math.min(1, place.pct / 100)) * items.length;
        section = readableSection(Math.floor(at));
        fraction = Math.max(0, Math.min(1, at - section.index));
      }
      return cfiWithin(section, fraction).then(function (target) {
        anchor = target.indexOf('epubcfi(') === 0 ? target : null;
        roughPlace = rough ? { pct: place.pct, section: sectionFor(place.href), anchor: anchor } : null;
        return rendition.display(target);
      });
    }).then(correctPlace);
  }

  /* With the book's length known, a percentage of the book says where; a known chapter is never left for it. */
  function correctPlace() {
    var place = roughPlace;
    if (!place || !locationsReady) return;
    roughPlace = null;
    if (!anchor || anchor !== place.anchor) return; // the reader has moved since
    var cfi = book.locations.cfiFromPercentage(Math.max(0, Math.min(1, place.pct / 100)));
    if (!cfi || (place.section && book.spine.get(cfi) !== place.section)) return;
    anchor = cfi;
    return rendition.display(cfi);
  }

  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

  /*
   * Page turns run strictly one at a time. A turn is finished only once the
   * resulting location has been reported, so a quick second tap (or an arrow
   * press right after a swipe) never decides its direction or its "am I on
   * the first page" answer from a location that is one turn out of date.
   */
  var navChain = Promise.resolve();
  function enqueue(fn) {
    navChain = navChain.then(function () {
      return Promise.race([Promise.resolve().then(fn), sleep(4000)]);
    }).catch(fail);
    return navChain;
  }

  /* Runs start(), then resolves after the next 'relocated' event (or a short timeout if none comes, e.g. at the book's end). */
  function afterRelocated(start) {
    return new Promise(function (resolve) {
      var done = false;
      function finish() { if (done) return; done = true; rendition.off('relocated', finish); resolve(); }
      rendition.on('relocated', finish);
      setTimeout(finish, 700);
      start();
    });
  }

  function goNext() {
    report('onUserMoved');
    anchor = null;
    return enqueue(function () {
      if (!rendition) return;
      var m = rendition.manager;
      var hm = horizontalMetrics(m);
      if (!hm || typeof m.scrollTo !== 'function') {
        return afterRelocated(function () { rendition.next(); });
      }
      if (hm.curStep + 1 < hm.totalSteps) {
        scrollToStep(m, hm, hm.curStep + 1);
        return afterRelocated(function () { rendition.reportLocation(); });
      }
      var curView = m.views && m.views.last && m.views.last();
      var cur = (curView && curView.section) || (lastLoc && lastLoc.start && book.spine.get(lastLoc.start.cfi));
      var nextSec = cur && cur.next && cur.next();
      if (!nextSec) return;
      return afterRelocated(function () { rendition.display(nextSec.href).catch(fail); });
    });
  }

  /* Waits until the current section's laid-out size stops changing (images and fonts finished). */
  function settled() {
    var tries = 0, last = null;
    return new Promise(function (resolve) {
      (function poll() {
        var m = rendition && rendition.manager;
        var v = m && m.views && m.views.last && m.views.last();
        var key = null;
        try {
          if (v && v.contents) {
            var imgs = v.contents.document.images, pending = 0;
            for (var i = 0; i < imgs.length; i++) if (!imgs[i].complete) pending++;
            key = pending ? 'pending' : (v.contents.textWidth() + ':' + m.container.scrollWidth);
          }
        } catch (e) { key = null; }
        tries++;
        if ((key && key !== 'pending' && key === last) || tries > 20) { resolve(); return; }
        last = key;
        setTimeout(poll, 100);
      })();
    });
  }

  /*
   * Going back. Inside a horizontal paginated section, snap directly to
   * (curStep - 1) * delta so sub-pixel drift never accumulates across turns.
   * From the first page of a section epub.js's prev() loads the previous
   * section and scrolls to the end in the same tick using a stale width, so do
   * it in steps: show the previous section (silently), wait for its layout to
   * settle, scroll to its true last page, then report once. Whether we are on
   * the first page comes from the live scroll position, not the last reported
   * location, which can lag a turn behind or claim page 1 spuriously.
   */
  function goPrev() {
    report('onUserMoved');
    anchor = null;
    return enqueue(function () {
      if (!rendition) return;
      var m = rendition.manager;
      var hm = horizontalMetrics(m);
      if (hm && hm.curStep > 0 && typeof m.scrollTo === 'function') {
        scrollToStep(m, hm, hm.curStep - 1);
        return afterRelocated(function () { rendition.reportLocation(); });
      }
      var rtl = !!(m && m.settings && m.settings.direction === 'rtl');
      var atSectionStart;
      if (hm) {
        atSectionStart = true;
      } else if (m && m.container && !rtl) {
        atSectionStart = m.container.scrollLeft <= 1;
      } else {
        var d = lastLoc && lastLoc.start && lastLoc.start.displayed;
        atSectionStart = !d || d.page <= 1;
      }
      var curView = m && m.views && m.views.first && m.views.first();
      var cur = (curView && curView.section) || (lastLoc && lastLoc.start && book.spine.get(lastLoc.start.cfi));
      var prevSec = atSectionStart && cur && cur.prev && cur.prev();
      if (hm && !prevSec) return;
      if (!atSectionStart || !prevSec) {
        return afterRelocated(function () { rendition.prev(); });
      }
      quiet = true;
      // Hide the page while the previous section is shown at its first page and
      // scrolled to its last: otherwise the first page flashes on screen.
      var viewer = document.getElementById('viewer');
      var reveal = function () { if (viewer) viewer.style.opacity = ''; };
      if (viewer) viewer.style.opacity = '0';
      return rendition.display(prevSec.href).then(settled).then(function () {
        var mm = rendition.manager;
        var h = horizontalMetrics(mm);
        if (h && typeof mm.scrollTo === 'function') {
          scrollToStep(mm, h, h.totalSteps - 1);
        } else if (mm && mm.container && typeof mm.scrollTo === 'function' && mm.layout) {
          if (!rtl) mm.scrollTo(mm.container.scrollWidth - mm.layout.delta, 0, true);
          else if (mm.settings.rtlScrollType === 'default') mm.scrollTo(0, 0, true);
          else mm.scrollTo(-1 * mm.container.scrollWidth + mm.layout.delta, 0, true);
        }
        quiet = false;
        return afterRelocated(function () { rendition.reportLocation(); }).then(reveal);
      }).catch(fail).then(function () { quiet = false; reveal(); });
    });
  }

  /*
   * Highlights. The app owns the list ({id, cfi, color}); the page draws the
   * ones in the section on screen. epub.js's own annotations manager is not
   * used because it draws inside its render hook, where one CFI that does not
   * resolve throws and leaves the whole section unrendered. Its tap events are
   * not used either: they fire on touchstart, so a swipe that began on a
   * highlight would open it.
   */
  var highlights = [], selecting = false, clearTimer = null;

  function highlightRange(contents, h) {
    try {
      if (new ePub.CFI(h.cfi).spinePos !== contents.sectionIndex) return null;
      var range = contents.range(h.cfi);
      return range && !range.collapsed ? range : null;
    } catch (e) { return null; }
  }

  function drawHighlights(view) {
    if (!view || !view.contents) return;
    (view.readerMarks || []).forEach(function (cfi) {
      try { view.unhighlight(cfi); } catch (e) { /* already gone */ }
    });
    view.readerMarks = [];
    highlights.forEach(function (h) {
      if (view.readerMarks.indexOf(h.cfi) >= 0 || !highlightRange(view.contents, h)) return;
      try {
        // Normal blending: epub.js's default, multiply, is invisible on the dark themes.
        view.highlight(h.cfi, {}, null, 'reader-hl', { fill: h.color, 'fill-opacity': '0.35', 'mix-blend-mode': 'normal' });
        view.readerMarks.push(h.cfi);
      } catch (e) { console.log('highlight ' + h.id + ' not drawn: ' + ((e && e.message) || e)); }
    });
  }

  /*
   * Moves drawn highlights back onto their words. epub.js only does it when
   * the section's overall size changes, which a new text size, font or late
   * image can leave alone while the lines inside it move.
   */
  function alignHighlights() {
    if (rendition) rendition.views().forEach(function (v) { if (v.pane) v.pane.render(); });
  }

  /* After a style change: once for the reflow, once more for a slow one. */
  function alignSoon() {
    setTimeout(alignHighlights, 50);
    setTimeout(alignHighlights, 500);
  }

  /* x and y are in the section's own coordinates, like a touch inside it. */
  function highlightAt(contents, x, y) {
    for (var i = 0; i < highlights.length; i++) {
      var range = highlightRange(contents, highlights[i]);
      var rects = range ? range.getClientRects() : [];
      for (var j = 0; j < rects.length; j++) {
        var r = rects[j];
        if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return highlights[i];
      }
    }
    return null;
  }

  function hasSelection(contents) {
    var s = contents.window.getSelection();
    return !!s && s.rangeCount > 0 && !s.isCollapsed;
  }

  function selectionCleared() {
    clearTimeout(clearTimer);
    if (!selecting) return;
    selecting = false;
    report('onSelectionCleared');
  }

  function attachGestures(contents) {
    var doc = contents.document;
    doc.addEventListener('selectionchange', function () {
      clearTimeout(clearTimer);
      // Late on purpose: pressing a button outside the page can drop the
      // selection first, and the button must not vanish under the finger.
      if (selecting && !hasSelection(contents)) clearTimer = setTimeout(selectionCleared, 400);
    }, { passive: true });
    var startX = null, startY = null, startT = 0;
    doc.addEventListener('click', function (e) {
      if (e.target && e.target.closest && e.target.closest('a[href]')) { report('onUserMoved'); anchor = null; }
    }, true);
    doc.addEventListener('touchstart', function (e) {
      var t = e.changedTouches[0];
      startX = t.clientX; startY = t.clientY; startT = Date.now();
    }, { passive: true });
    doc.addEventListener('touchend', function (e) {
      if (startX == null) return;
      // Dragging out a selection, or tapping to drop one, is not a page turn.
      if (hasSelection(contents)) { startX = null; return; }
      var t = e.changedTouches[0];
      var dx = t.clientX - startX, dy = t.clientY - startY;
      var quick = Date.now() - startT < 500;
      if (Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy) * 1.5) {
        if (dx < 0) goNext(); else goPrev();
      } else if (quick && Math.abs(dx) < 12 && Math.abs(dy) < 12) {
        var hit = highlightAt(contents, t.clientX, t.clientY);
        if (hit) { report('onHighlightTap', hit.id); startX = null; return; }
        // The click that follows opens the link; near an edge the tap would turn a page as well.
        if (e.target && e.target.closest && e.target.closest('a[href]')) { startX = null; return; }
        // currentWidth is the CSS width Kotlin actually measured and sized the
        // rendition to (see open()/resize()) -- contents.window.innerWidth and
        // doc.documentElement.clientWidth are the same kind of page-self-reported
        // size already confirmed unreliable in this WebView (see open()'s own
        // width/height comment), and used stale or wrong here could put a tap
        // zone at the wrong fraction of the actual screen, turning a "next page"
        // tap into a "next chapter" jump or the wrong direction entirely.
        var w = currentWidth || contents.window.innerWidth || doc.documentElement.clientWidth || 1;
        // The iframe holds the whole section as one wide strip that the container
        // scrolls, so t.clientX grows with the page number: on page 3 a left-edge
        // tap reads as far right and turned forward. Add the iframe's own offset
        // in the viewport to get the position on screen.
        var fe = contents.window.frameElement;
        var x = ((fe ? fe.getBoundingClientRect().left : 0) + t.clientX) / w;
        if (x < 0.3) goPrev();
        else if (x > 0.7) goNext();
        else report('onTap');
      }
      startX = null;
    }, { passive: true });
  }

  /*
   * EPUB chapters are XHTML whatever the file is called, but epub.js reads
   * one named .html with the plain HTML parser. There an empty tag such as
   * <a id="chap03"/> never closes and swallows the rest of the chapter, so
   * every position in it differs from what other readers save for the same
   * text. A file that is not well-formed XHTML is still read epub.js's way.
   */
  function readHtmlAsXhtml(b) {
    var load = b.load;
    b.load = function (path) {
      if (!b.archived || !/\.html?$/i.test(path)) return load.call(b, path);
      return b.archive.request(b.resolve(path), 'xhtml').then(function (doc) {
        var root = doc && doc.documentElement;
        var sound = root && root.namespaceURI === 'http://www.w3.org/1999/xhtml' && !doc.querySelector('parsererror');
        return sound ? doc : load.call(b, path);
      });
    };
    // Percentages and the slider read chapters through their own copy of load.
    b.locations.request = b.load;
  }

  function fail(e) { report('onError', String((e && e.message) || e)); }

  /*
   * Diagnostic only, logged via console.log -> onConsoleMessage -> Logcat:
   * relocated() firing proves epub.js believes navigation succeeded, but
   * that says nothing about whether its rendered iframe actually landed in
   * the DOM at a nonzero size with real content inside it. This answers
   * that directly instead of guessing from the outside.
   */
  function logViewerState(label) {
    try {
      var viewer = document.getElementById('viewer');
      var rect = viewer.getBoundingClientRect();
      var info = label + ': viewer children=' + viewer.children.length + ' rect=' + rect.width + 'x' + rect.height;
      var iframe = viewer.querySelector('iframe');
      if (!iframe) {
        info += ' no-iframe-found';
      } else {
        var irect = iframe.getBoundingClientRect();
        info += ' iframe rect=' + irect.width + 'x' + irect.height + ' attrs(w,h)=' + iframe.width + ',' + iframe.height;
        try {
          var idoc = iframe.contentDocument;
          info += idoc
            ? (' bodyChildren=' + (idoc.body ? idoc.body.children.length : 'no-body') + ' bodyTextLen=' + (idoc.body ? idoc.body.textContent.length : 0))
            : ' contentDocument=null';
        } catch (e) {
          info += ' contentDocument access threw: ' + ((e && e.message) || e);
        }
      }
      console.log(info);
    } catch (e) {
      console.log('logViewerState threw: ' + ((e && e.message) || e));
    }
  }

  /* Two columns once the page is tablet-wide (a landscape tablet, a desktop window); one on phones. */
  function spreadFor(widthPx) { return widthPx >= 840 ? 'auto' : 'none'; }

  window.reader = {
    /*
     * width/height (CSS px) are passed in explicitly by Kotlin, measured from
     * Compose's own layout rather than read from window.innerWidth/innerHeight
     * here: on-device testing found #viewer/the rendered iframe getting a
     * real width but an exact zero height on first layout in this WebView,
     * and confirmed the DOM 'resize' event never fires in it even when the
     * hosting Android View's on-screen size genuinely changes (rotation) --
     * so neither percentage/vh-based CSS sizing nor a JS resize listener can
     * be trusted here. '100%' is kept as a fallback only for a caller that
     * doesn't have a measured size yet.
     */
    open: function (url, cfi, theme, fontPct, font, linePct, width, height, place) {
      /* Everything up to the two promise chains below runs synchronously; an
       * exception anywhere in here used to abort open() with nothing ever
       * reported to Android (onReady/onError are both wired up inside this
       * same call), leaving a permanently blank #viewer and no diagnostic. */
      try {
        currentWidth = width || 0;
        anchor = cfi || null;
        book = ePub(url);
        readHtmlAsXhtml(book);
        rendition = book.renderTo('viewer', {
          width: width || '100%', height: height || '100%', flow: 'paginated',
          spread: spreadFor(width || window.innerWidth), allowScriptedContent: false
        });
        /* Defensive fallback only -- confirmed dead in the WebView this was
         * tested in (no log line ever appears here even on a real device
         * rotation that genuinely changed the on-screen size). resize() is
         * called explicitly from Kotlin instead; see window.reader.resize(). */
        window.addEventListener('resize', function () {
          if (!rendition) return;
          rendition.resize();
          rendition.spread(spreadFor(window.innerWidth));
          logViewerState('after-resize-event');
        });
        Object.keys(themes).forEach(function (k) { rendition.themes.register(k, themes[k]); });
        this.setTheme(theme || 'light');
        this.setFontSize(fontPct || 100);
        this.setFont(font || 'book');
        this.setLineHeight(linePct || 100);
        rendition.on('relocated', relocated);
        rendition.on('relocated', alignHighlights);
        rendition.hooks.content.register(attachGestures);
        rendition.hooks.content.register(skipSpaces);
        rendition.on('rendered', function (section, view) {
          selectionCleared(); // the section that held it is gone
          drawHighlights(view);
        });
        rendition.on('selected', function (cfi, contents) {
          var text = hasSelection(contents) ? contents.window.getSelection().toString().trim() : '';
          if (!text) return;
          selecting = true;
          report('onSelected', cfi, text);
        });
        book.ready.then(function () {
          spineCount = (book.spine && book.spine.spineItems && book.spine.spineItems.length) || 1;
          toc = flatten(book.navigation && book.navigation.toc, 0, []);
          report('onReady', JSON.stringify(toc));
          return book.locations.generate(1024);
        }).then(function () {
          locationsReady = true;
          /* One-time: lets Kotlin turn a percentage into a "page" (epub.js's own
           * ~1024-character locations, the same stand-in for print pages Kindle-
           * style readers use for reflowable text) without a page round trip on
           * every drag frame of the position slider. */
          report('onLocationsReady', book.locations.total + 1);
          if (lastLoc) relocated(lastLoc);
          return correctPlace();
        }).catch(fail);
        var fromStart = function () { anchor = null; return rendition.display(); };
        var first = cfi ? rendition.display(cfi).catch(fromStart) : place ? showPlace(place).catch(fromStart) : rendition.display();
        first.then(function () {
          logViewerState('after-display');
        }).catch(fail);
      } catch (e) {
        fail(e);
      }
    },
    /* Called from Kotlin whenever Compose reports a new measured size for
     * the WebView (e.g. a rotation) -- the primary resize mechanism now,
     * since the DOM 'resize' event doesn't fire in this host. width/height
     * are CSS px, same units open() takes. */
    resize: function (width, height) {
      if (!rendition) return;
      /* rendition.manager is set up asynchronously (queued in the Rendition
       * constructor, not ready the instant renderTo() returns) -- calling
       * resize() before it exists threw "Cannot read properties of
       * undefined (reading 'resize')" from inside epub.js itself. rendition
       * .started resolves once that setup has actually run. Several resize
       * calls can pile up before that (the WebView's initial layout settles
       * in more than one pass); pendingResize keeps only the last requested
       * size so they don't all fire back-to-back once ready, each doing its
       * own clear-and-relayout pass and visibly flashing the page. */
      var run = function () {
        currentWidth = width;
        rendition.resize(width, height);
        rendition.spread(spreadFor(width));
        if (anchor) rendition.display(anchor).catch(fail);
        logViewerState('after-explicit-resize');
      };
      if (rendition.manager) { run(); return; }
      pendingResize = { width: width, height: height };
      rendition.started.then(function () {
        if (pendingResize && pendingResize.width === width && pendingResize.height === height) {
          pendingResize = null;
          run();
        }
      }).catch(fail);
    },
    next: function () { goNext(); },
    prev: function () { goPrev(); },
    display: function (target) {
      if (!rendition) return;
      anchor = String(target).indexOf('epubcfi(') === 0 ? target : null;
      rendition.display(target).catch(fail);
    },
    displayPlace: function (place) {
      if (rendition) showPlace(place).catch(fail);
    },
    setHighlights: function (list) {
      highlights = list || [];
      if (rendition) rendition.views().forEach(drawHighlights);
    },
    clearSelection: function () {
      if (rendition) rendition.getContents().forEach(function (c) { c.window.getSelection().removeAllRanges(); });
      selectionCleared();
    },
    goToPercentage: function (p) {
      if (!book || !rendition) return;
      anchor = null;
      var f = Math.max(0, Math.min(1, p / 100));
      if (locationsReady) {
        var cfi = book.locations.cfiFromPercentage(f);
        if (cfi) { rendition.display(cfi).catch(fail); return; }
      }
      var item = readableSection(Math.floor(f * spineCount));
      if (item) rendition.display(item.href).catch(fail);
    },
    setTheme: function (name) {
      if (!themes[name]) name = 'light';
      if (rendition) rendition.themes.select(name);
      // The outer WebView document's own background, fully covered by
      // #viewer per index.html -- functionally inert, kept only so it
      // never shows through during a resize/layout flash.
      document.body.style.background = themes[name]['body.' + name].background;
    },
    setFontSize: function (pct) {
      if (!rendition) return;
      rendition.themes.fontSize(pct === 100 ? '' : pct + '%');
      alignSoon();
    },
    /* 'book' keeps the publisher's fonts; the others override every element.
       A falsy value makes epub.js's Contents.css() remove the property, so the
       book's own stylesheet applies (the literal 'inherit' would override it). */
    setFont: function (name) {
      if (!rendition) return;
      var families = {
        book: '',
        serif: 'Georgia, "Times New Roman", "Noto Serif", serif',
        sans: 'system-ui, Roboto, "Noto Sans", sans-serif'
      };
      rendition.themes.override('font-family', families[name] || '', name !== 'book');
      alignSoon();
    },
    /* 100 keeps the book's own spacing; otherwise a multiplier on the font size. */
    setLineHeight: function (pct) {
      if (!rendition) return;
      rendition.themes.override('line-height', pct === 100 ? '' : (pct / 100).toFixed(2), pct !== 100);
      alignSoon();
    }
  };
})();
