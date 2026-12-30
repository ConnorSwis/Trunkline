// Search over window.WIKI_INDEX (assets/search-index.js). Nothing is fetched.
(function () {
  "use strict";
  var input = document.getElementById("q");
  var list = document.getElementById("results");
  var count = document.getElementById("count");
  var index = window.WIKI_INDEX || [];
  var root = document.body.getAttribute("data-root") || "";
  var order = { Item: 0, Guide: 1, API: 2, Reference: 3 };

  // Words of a plain question which say nothing about the page wanted.
  var stop = " a an and are can craft do does how i is it make my of the to use what with ";

  function find(query) {
    var all = query.toLowerCase().split(/\s+/).map(function (word) { return word.replace(/[?!.,]+$/, ""); })
      .filter(Boolean);
    var words = all.filter(function (word) { return stop.indexOf(" " + word + " ") < 0; });
    if (!words.length) words = all;
    if (!words.length) return [];
    var found = [];
    index.forEach(function (entry) {
      var title = entry.t.toLowerCase();
      var score = 0;
      var matched = words.filter(function (word) {
        if (title.indexOf(word) >= 0) { score += 10; return true; }
        if (entry.s.toLowerCase().indexOf(word) >= 0) { score += 3; return true; }
        if (entry.x.indexOf(word) >= 0) { score += 1; return true; }
        return false;
      }).length;
      if (matched) found.push({ entry: entry, score: score, matched: matched });
    });
    // Pages with every word come first; without one, those with the most.
    var most = found.reduce(function (n, hit) { return Math.max(n, hit.matched); }, 0);
    found = found.filter(function (hit) { return hit.matched === most; });
    found.sort(function (a, b) {
      return b.score - a.score || order[a.entry.k] - order[b.entry.k] || a.entry.t.localeCompare(b.entry.t);
    });
    return found.slice(0, 12).map(function (hit) { return hit.entry; });
  }

  function show() {
    var query = input.value.trim();
    var hits = find(query);
    list.textContent = "";
    list.hidden = !query;
    count.textContent = query ? hits.length + " results" : "";
    hits.forEach(function (entry) {
      var item = document.createElement("li");
      var link = document.createElement("a");
      link.href = root + entry.u;
      link.textContent = entry.t;
      var small = document.createElement("small");
      small.textContent = entry.k + ": " + entry.s;
      link.appendChild(small);
      item.appendChild(link);
      list.appendChild(item);
    });
    if (query && !hits.length) {
      var none = document.createElement("li");
      none.className = "none";
      none.textContent = "Nothing found. Try one shorter word.";
      list.appendChild(none);
    }
  }

  function move(step) {
    var links = Array.prototype.slice.call(list.querySelectorAll("a"));
    if (!links.length) return;
    var at = links.indexOf(document.activeElement) + step;
    if (at < 0) input.focus();
    else links[Math.min(at, links.length - 1)].focus();
  }

  input.addEventListener("input", show);
  input.addEventListener("focus", function () { if (input.value.trim()) list.hidden = false; });
  input.form.addEventListener("keydown", function (event) {
    if (event.key === "ArrowDown") { event.preventDefault(); move(1); }
    else if (event.key === "ArrowUp") { event.preventDefault(); move(-1); }
    else if (event.key === "Escape") { list.hidden = true; input.focus(); }
    else if (event.key === "Enter" && document.activeElement === input) {
      var first = list.querySelector("a");
      if (first) window.location.href = first.href;
    }
  });
  document.addEventListener("click", function (event) {
    if (!input.form.contains(event.target)) list.hidden = true;
  });
  document.addEventListener("keydown", function (event) {
    var tag = document.activeElement && document.activeElement.tagName;
    if (event.key === "/" && tag !== "INPUT" && tag !== "TEXTAREA") { event.preventDefault(); input.focus(); }
  });
})();
