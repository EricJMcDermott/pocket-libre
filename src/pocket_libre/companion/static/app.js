"use strict";
const $ = (id) => document.getElementById(id);
const main = $("main"), dialog = $("dialog");

// Everything from the phone goes in as text, never as HTML.
function h(tag, props, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k === "class") e.className = v;
    else if (k in e && k !== "list") e[k] = v;
    else e.setAttribute(k, v);
  }
  e.append(...children.flat().filter((c) => c != null && c !== false));
  return e;
}

const fill = (e, ...children) => e.replaceChildren(...children.flat().filter(Boolean));

async function api(path, body) {
  const r = await fetch("/api/" + path, body === undefined ? {} : {
    method: "POST", headers: { "Content-Type": "application/json", "X-Pocket-Libre": "1" }, body: JSON.stringify(body),
  });
  const answer = await r.json().catch(() => ({}));
  if (!r.ok) throw Object.assign(new Error(answer.error || "failed"), { status: r.status });
  return answer;
}

let toastTimer;
function toast(text) {
  $("toast").textContent = text;
  $("toast").classList.add("on");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $("toast").classList.remove("on"), 4000);
}

// The page is in English, so its dates are too.
const LOCALE = (navigator.language || "").startsWith("en") ? navigator.language : "en-GB";
const pad = (n) => String(n).padStart(2, "0");
function clock(ms) {
  const s = Math.floor(ms / 1000), hours = Math.floor(s / 3600);
  return hours ? `${hours}:${pad(Math.floor(s / 60) % 60)}:${pad(s % 60)}` : `${Math.floor(s / 60)}:${pad(s % 60)}`;
}
// "de" is "German" here, as on the phone.
const LANGUAGES = window.Intl && Intl.DisplayNames ? new Intl.DisplayNames(["en"], { type: "language" }) : null;
function language(code) {
  try { return code && LANGUAGES ? LANGUAGES.of(code) : code; } catch { return code; }
}
const time = (ms) => new Date(ms).toLocaleTimeString(LOCALE, { hour: "2-digit", minute: "2-digit" });
function day(ms) {
  const d = new Date(ms), today = new Date(), yesterday = new Date();
  yesterday.setDate(today.getDate() - 1);
  if (d.toDateString() === today.toDateString()) return "Today";
  if (d.toDateString() === yesterday.toDateString()) return "Yesterday";
  return d.toLocaleDateString(LOCALE, { weekday: "long", day: "numeric", month: "long", year: d.getFullYear() === today.getFullYear() ? undefined : "numeric" });
}

let library = [], phones = [], cursor = 0, view = { page: "none" }, shown = null, found = null;

// -- Saving --

async function save(ops) {
  try {
    const { results } = await api("edit", { ops });
    if (results.some((r) => r.status === "deleted")) toast("This was deleted on the phone.");
    if (results.some((r) => r.status === "conflict")) toast("The phone changed this too. Both versions are kept.");
    return results;
  } catch {
    toast("Not saved. Is Pochette still running?");
    return null;
  }
}
const op = (entity, item, field, value) => ({
  entity, entityId: item.id, recordingId: entity === "recording" ? item.id : item.recordingId || (shown && shown.id) || "",
  field, value, baseRev: (item.revs || {})[field] || 0,
});

/** A field that saves itself. It remembers the version being edited, so a change from the phone in between is noticed. */
function editable(el, entity, item, field, { delay = 700, required = false } = {}) {
  let base = null, saved = el.value, timer = null, chain = Promise.resolve();
  const grow = () => { if (el.tagName === "TEXTAREA") { el.style.height = "auto"; el.style.height = el.scrollHeight + 2 + "px"; } };
  const store = () => {
    clearTimeout(timer);
    timer = null;
    chain = chain.then(async () => {
      const value = el.value;
      if (value === saved || (required && !value.trim())) return;
      const results = await save([{ ...op(entity, item, field, value), baseRev: base }]);
      if (!results) return;
      saved = value;
      if (results[0].status === "applied") { base = results[0].rev; (item.revs ||= {})[field] = base; }
    });
    return chain;
  };
  el.dataset.key = `${entity}/${item.id}/${field}`;
  el.addEventListener("focus", () => { base = (item.revs || {})[field] || 0; });
  el.addEventListener("input", () => { grow(); clearTimeout(timer); timer = setTimeout(store, delay); });
  el.addEventListener("blur", async () => {
    if (required && !el.value.trim()) el.value = saved;
    await store();
    refresh();
  });
  el.addEventListener("keydown", (e) => {
    if (e.key === "Escape" || (e.key === "Enter" && el.tagName === "INPUT")) el.blur();
  });
  requestAnimationFrame(grow);
  return el;
}
const editing = () => { const a = document.activeElement; return a && a.dataset && a.dataset.key && main.contains(a); };

// -- The list --

function renderList() {
  const list = $("list"), top = list.scrollTop;
  list.replaceChildren();
  const rows = found || library;
  if (!rows.length) list.append(h("p", { class: "meta", style: "padding:12px" }, found ? "Nothing found." : "Nothing here yet."));
  let last = null;
  for (const r of rows) {
    const d = day(r.startedAt);
    if (d !== last) { list.append(h("h2", {}, d)); last = d; }
    const hit = r.hits && (r.hits.find((x) => x.kind !== "recording") || r.hits[0]);
    list.append(h("button", { class: "row", "aria-current": view.page === "recording" && view.id === r.id ? "page" : null, onclick: () => open(r.id, hit && hit.kind === "segment" ? hit.id : null) },
      h("b", {}, r.title), h("span", { class: "meta" }, [time(r.startedAt), clock(r.durationMs), language(r.lang)].filter(Boolean).join(" · ")), h("span", {}, hit ? hit.text : r.excerpt)));
  }
  list.scrollTop = top;
  const p = $("phone"), here = phones.some((x) => x.here);
  p.textContent = phones.length ? (here ? "Phone connected" : "Phone away") : "Connect a phone";
  p.classList.toggle("on", here);
}

let searchTimer;
$("search").addEventListener("input", () => { clearTimeout(searchTimer); searchTimer = setTimeout(search, 150); });
async function search() {
  const q = $("search").value.trim();
  found = q ? (await api("search?q=" + encodeURIComponent(q))).results : null;
  if ($("search").value.trim() === q) renderList();
}

// -- A recording --

async function open(id, segment) {
  view = { page: "recording", id, segment };
  shown = null;
  await refresh(true);
  main.scrollTop = 0;
  if (segment) {
    const el = main.querySelector(`[data-key="segment/${CSS.escape(segment)}/text"]`);
    if (el) {
      el.scrollIntoView({ block: "center" });
      el.classList.add("flash");
      setTimeout(() => el.classList.remove("flash"), 1600);
    }
  }
}

const speakerName = (s) => s ? s.name || `Speaker ${s.number}` : null;

function clashCard(r, c) {
  const keep = (value) => async () => {
    await save([{ entity: c.entity, entityId: c.entityId, recordingId: r.id, field: c.field, value, baseRev: c.rev }]);
    refresh(true);
  };
  const mine = c.otherDevice === "mac", what = { note: "The note", title: "The title", name: "A speaker's name", label: "A marked moment", text: c.entity === "task" ? "A task" : "A line of text" }[c.field] || "Something";
  return h("section", { class: "clash" },
    h("b", {}, `${what} was changed here and on the phone at the same time.`),
    h("div", { class: "two" }, h("div", {}, h("div", { class: "meta" }, mine ? "Phone" : "This Mac"), c.current || "(empty)"), h("div", {}, h("div", { class: "meta" }, mine ? "This Mac" : "Phone"), c.other || "(empty)")),
    h("div", { class: "buttons" },
      h("button", { onclick: keep(c.current) }, mine ? "Keep the phone's" : "Keep this Mac's"),
      h("button", { onclick: keep(c.other) }, mine ? "Keep this Mac's" : "Keep the phone's"),
      c.field === "note" && h("button", { onclick: keep(`${c.current || ""}\n\n${c.other || ""}`.trim()) }, "Keep both")));
}

function taskRow(t, withTitle) {
  return h("div", { class: "check" + (t.done ? " done" : "") },
    h("input", { type: "checkbox", checked: t.done, "aria-label": "Done", onchange: async (e) => { await save([op("task", t, "done", String(e.target.checked))]); refresh(true); } }),
    editable(h("input", { class: "text", value: t.text, "aria-label": "Task" }), "task", t, "text", { required: true }),
    withTitle && t.title && h("button", { class: "quiet", onclick: () => open(t.recordingId) }, t.title),
    h("button", { class: "quiet", "aria-label": "Delete task", title: "Delete", onclick: async () => { await save([{ entity: "task", entityId: t.id, recordingId: t.recordingId, kind: "delete" }]); refresh(true); } }, "×"));
}
function addTask(recordingId) {
  return h("input", { class: "add", placeholder: "Add a task", "aria-label": "Add a task", onkeydown: async (e) => {
    const text = e.target.value.trim();
    if (e.key !== "Enter" || !text) return;
    const t = { id: crypto.randomUUID(), recordingId };
    if (!await save([op("task", t, "text", text), op("task", t, "done", "false"), op("task", t, "link", "{}")])) return;
    e.target.value = "";
    await refresh(true);
    const next = main.querySelector(".add");
    if (next) next.focus();
  } });
}

function renderRecording(r) {
  const old = main.querySelector("audio");
  const keepAudio = old && old.dataset.id === r.id ? old : null;
  const player = r.audio ? keepAudio || h("audio", { controls: true, preload: "metadata", src: "/api/audio/" + r.id, "data-id": r.id, ontimeupdate: follow }) : null;
  const jump = (ms) => { if (player) { player.currentTime = ms / 1000; player.play(); } };
  const speakers = new Map(r.speakers.map((s) => [s.id, s]));
  const page = h("div", { class: "page" },
    editable(h("input", { class: "title", value: r.title, "aria-label": "Title" }), "recording", r, "title", { required: true }),
    h("p", { class: "meta" }, `${day(r.startedAt)}, ${time(r.startedAt)} · ${clock(r.durationMs)}`),
    r.conflicts.map((c) => clashCard(r, c)),
    player || h("p", { class: "meta", style: "margin-top:14px" }, "The audio is only on the phone. You can send it along in the phone's settings, under “Your Mac”."),
    h("h2", {}, "Note"), editable(h("textarea", { value: r.note, placeholder: "Write something", "aria-label": "Note" }), "recording", r, "note"));

  const s = r.summary;
  if (s) {
    page.append(h("h2", {}, !s.model || s.model.startsWith("claude") ? "Summary by Claude" : `Summary by ${s.model}`), h("p", {}, s.recap));
    for (const [name, lines] of [["Decided", s.decisions], ["Open", s.questions], ["To do", s.actions]])
      if (lines && lines.length) page.append(h("h2", {}, name), h("ul", {}, lines.map((x) => h("li", {}, x.text))));
  }
  page.append(h("h2", {}, "Tasks"), ...r.tasks.map((t) => taskRow(t)), addTask(r.id));
  if (r.bookmarks.length) page.append(h("h2", {}, "Marked moments"), ...r.bookmarks.map((b) => h("div", { class: "check" },
    h("button", { class: "time", onclick: () => jump(b.time), disabled: !player }, clock(b.time)),
    editable(h("input", { class: "text", value: b.label, placeholder: "Marked", "aria-label": "Label" }), "bookmark", b, "label"))));

  page.append(h("h2", {}, "Transcript"));
  if (!r.segments.length) page.append(h("p", { class: "meta" }, "No text yet. The phone writes it down and it appears here."));
  let turn = null, who;
  for (const seg of r.segments) {
    if (!turn || seg.speaker !== who) {
      who = seg.speaker;
      const sp = speakers.get(who);
      turn = h("section", { class: "turn" }, h("header", {},
        sp && h("button", { class: `who v${(sp.number - 1) % 5}`, title: "Rename", onclick: () => rename(sp) }, speakerName(sp)),
        h("button", { class: "time", onclick: () => jump(seg.s), disabled: !player }, clock(seg.s))));
      page.append(turn);
    }
    const line = editable(h("textarea", { class: "say", rows: 1, value: seg.text, "aria-label": `Text at ${clock(seg.s)}` }), "segment", seg, "text", { required: true });
    line.dataset.from = seg.s;
    line.dataset.to = seg.e;
    turn.append(line);
  }
  page.append(h("div", { class: "buttons", style: "margin-top:56px" }, h("button", { class: "quiet danger", onclick: () => remove(r) }, "Remove from this Mac")));
  const top = main.scrollTop;
  main.replaceChildren(page);
  main.scrollTop = top;
}
function follow(e) {
  const ms = e.target.currentTime * 1000;
  for (const el of main.querySelectorAll(".say")) el.classList.toggle("now", !e.target.paused && ms >= el.dataset.from && ms < el.dataset.to);
}

function rename(sp) {
  const input = h("input", { value: sp.name || "", placeholder: speakerName({ number: sp.number }), "aria-label": "Name" });
  const done = async () => { dialog.close(); await save([op("speaker", sp, "name", input.value.trim())]); refresh(true); };
  input.addEventListener("keydown", (e) => { if (e.key === "Enter") done(); });
  ask(h("h1", {}, "Who is this?"), h("p", { class: "meta" }, "The name is used throughout this recording."), input,
    h("div", { class: "buttons" }, h("button", { class: "main", onclick: done }, "Save"), h("button", { onclick: () => dialog.close() }, "Cancel")));
  input.focus();
}
function remove(r) {
  ask(h("h1", {}, "Remove from this Mac?"), h("p", {}, "The recording stays on the phone. It won't come back here by itself, and changes on the phone no longer reach this Mac."),
    h("div", { class: "buttons" }, h("button", { onclick: () => dialog.close() }, "Keep it"), h("button", { class: "danger", onclick: async () => {
      dialog.close();
      await save([{ entity: "recording", entityId: r.id, recordingId: r.id, kind: "delete" }]);
      view = { page: "none" };
      refresh(true);
    } }, "Remove")));
}

// -- Tasks and the empty page --

function renderTasks(tasks) {
  const top = main.scrollTop;
  main.replaceChildren(h("div", { class: "page" }, h("h1", {}, "Tasks"), h("div", { style: "height:14px" }), ...tasks.map((t) => taskRow(t, true)), addTask("")));
  main.scrollTop = top;
}
$("tasks").addEventListener("click", () => { view = { page: "tasks" }; refresh(true); });

function renderEmpty() {
  main.replaceChildren(h("div", { class: "empty" }, h("img", { src: "/icon.svg", alt: "" }),
    phones.length || library.length
      ? [h("h1", {}, library.length ? "Choose a recording" : "Waiting for your phone"), h("p", {}, library.length ? "Everything you change here is on your phone moments later." : "Open Pochette on the phone, on the same WiFi. Your notes appear here by themselves.")]
      : [h("h1", {}, "Your notes, on this Mac"), h("p", {}, "Connect your phone and your recordings appear here. They go straight from one to the other, over your own WiFi."), h("button", { class: "main", onclick: connect }, "Connect a phone")]));
}

// -- Phones --

let asking = null, watching = null;
function ask(...content) {
  clearInterval(asking);
  clearInterval(watching);
  fill(dialog, ...content);
  if (!dialog.open) dialog.showModal();
}
dialog.addEventListener("close", () => { clearInterval(watching); if (asking) { clearInterval(asking); asking = null; api("pair", { action: "close" }).catch(() => {}); } });

async function connect() {
  let view;
  try { view = await api("pair", { action: "open" }); } catch (e) { return toast(e.message); }
  let state = null;
  const show = (v) => {
    if (v.state === state) return;
    state = v.state;
    if (v.state === "open") {
      fill(dialog, h("h1", {}, "Connect a phone"),
        v.address ? [
          h("p", {}, "On the phone, open Pochette, then Settings, “Your Mac” and “Scan the code”."),
          h("img", { class: "qr", alt: "Code to scan with the phone", src: "/api/qr?" + Date.now() }),
          h("p", { class: "meta" }, "Can't scan? Choose “Type it in instead” on the phone:"),
          h("div", { class: "typed" }, h("span", { class: "meta" }, "Address"), h("code", {}, v.address), h("span", { class: "meta" }, "Code"), h("code", {}, v.code)),
        ] : h("p", {}, "This Mac isn't on a network. Join the same WiFi as the phone, then try again."),
        h("div", { class: "buttons" }, h("button", { onclick: () => dialog.close() }, "Cancel")));
    } else if (v.state === "asking") {
      const answer = (action) => async () => show(await api("pair", { action, id: v.id }));
      fill(dialog, h("h1", {}, `Allow “${v.name}”?`), h("p", {}, "It will be able to read and change the notes on this Mac. Only allow it if this is your phone."),
        h("div", { class: "buttons" }, h("button", { class: "main", onclick: answer("allow") }, "Allow"), h("button", { onclick: answer("decline") }, "Don't allow")));
    } else if (v.state === "approved") {
      dialog.close();
      toast("Connected. Your notes are on their way.");
      refresh(true);
    } else if (v.state === "declined") {
      dialog.close();
    } else {
      fill(dialog, h("h1", {}, "The code has expired"), h("p", {}, "A code works for five minutes and only once."),
        h("div", { class: "buttons" }, h("button", { class: "main", onclick: connect }, "New code"), h("button", { onclick: () => dialog.close() }, "Close")));
    }
  };
  ask();
  asking = setInterval(async () => show(await api("pair").catch(() => ({ state }))), 1000);
  show(view);
}

$("phone").addEventListener("click", () => {
  if (!phones.length) return connect();
  ask(h("h1", {}, "Phones"), ...phones.map((p) => h("div", { class: "device" },
    h("div", {}, h("b", {}, p.name), h("div", { class: "meta" }, !p.listening ? "This Mac isn't listening. Quit and start again." : p.here ? "Connected now" : p.seen ? `Last here ${day(p.seen * 1000)}, ${time(p.seen * 1000)}` : "Not here yet")),
    h("button", { class: "quiet danger", onclick: async () => { await api("forget", { id: p.id }); dialog.close(); refresh(true); toast("Disconnected. The notes stay on both."); } }, "Disconnect"))),
    h("div", { class: "buttons" }, h("button", { class: "main", onclick: () => dialog.close() }, "Done"), h("button", { onclick: connect }, "Connect another")));
});

// -- The offline model --

function offline() {
  let last = "";
  const show = (m) => {
    if (JSON.stringify(m) === last) return;
    last = JSON.stringify(m);
    const act = (action) => async () => { try { show(await api("llm", { action })); } catch (e) { toast(e.message); } };
    const waiting = m.waiting ? ` ${m.waiting} more waiting.` : "";
    const [now, action, label] = {
      missing: ["Not set up on this Mac yet. The installation guide has the one line to paste into Terminal."],
      stopped: ["Not loaded, so it takes no memory. It loads by itself when a phone asks for a summary.", "start", "Load it now"],
      starting: ["Loading. This can take a minute." + waiting, "stop", "Stop"],
      idle: ["Loaded and waiting. It takes about 12 GB of memory and is unloaded after a few minutes without work.", "stop", "Unload"],
      busy: ["Writing." + waiting, "stop", "Stop"],
    }[m.state] || [m.state];
    fill(dialog, h("h1", {}, "Offline summaries"),
      h("p", {}, `${m.model || "A model on this Mac"} writes summaries and to-dos for your phone. Nothing leaves your WiFi.`),
      h("p", { id: "llm" }, now), m.problem && h("p", { class: "danger" }, m.problem),
      h("div", { class: "buttons" }, h("button", { class: "main", onclick: () => dialog.close() }, "Done"), action && h("button", { onclick: act(action) }, label)));
  };
  const look = () => api("llm").then((m) => { if (dialog.open) show(m); }).catch(() => {});
  ask();
  look();
  watching = setInterval(look, 1000);
}
$("offline").addEventListener("click", offline);

$("quit").addEventListener("click", () => ask(h("h1", {}, "Quit Pochette?"), h("p", {}, "Your notes stay on this Mac. The phone catches up when you start it again."),
  h("div", { class: "buttons" }, h("button", { class: "main", onclick: async () => {
    stopped = true;
    await api("quit", {}).catch(() => {});
    dialog.close();
    document.body.replaceChildren(h("main", { style: "grid-column:1/-1" }, h("div", { class: "empty" }, h("h1", {}, "Pochette has quit"), h("p", {}, "You can close this window."))));
  } }, "Quit"), h("button", { onclick: () => dialog.close() }, "Cancel"))));

// -- Staying current --

let stopped = false, stale = false;
async function refresh(force) {
  // Never redraw under someone's cursor; it is caught up on when they leave the field.
  if (!force && editing()) { stale = true; return; }
  stale = false;
  const lib = await api("library");
  library = lib.recordings;
  phones = lib.phones;
  cursor = Math.max(cursor, lib.cursor);
  const current = view;
  if (current.page === "recording") {
    const r = await api("recording/" + encodeURIComponent(current.id)).catch((e) => e.status === 404 ? null : Promise.reject(e));
    if (view !== current || (!force && editing())) return;
    if (r) { shown = r; renderRecording(r); } else { view = { page: "none" }; renderEmpty(); }
  } else if (current.page === "tasks") {
    const { tasks } = await api("tasks");
    if (view === current && (force || !editing())) renderTasks(tasks);
  } else renderEmpty();
  renderList();
}

async function live() {
  let failed = 0;
  while (!stopped) {
    try {
      const c = await api(`changes?since=${cursor}&wait=20`);
      if (failed) { failed = 0; $("toast").classList.remove("on"); }
      const moved = c.cursor > cursor, people = JSON.stringify(c.phones.map((p) => [p.id, p.here])) !== JSON.stringify(phones.map((p) => [p.id, p.here]));
      cursor = Math.max(cursor, c.cursor);
      phones = c.phones;
      if (moved) await refresh(); else if (people) { if (view.page === "none") renderEmpty(); renderList(); }
      if (moved && found) search();
    } catch (e) {
      if (e.status === 401) return locked();
      if (++failed === 2) toast("Pochette isn't running. Start it again to go on.");
      await new Promise((r) => setTimeout(r, 2000));
    }
  }
}
function locked() {
  document.body.replaceChildren(h("main", { style: "grid-column:1/-1" }, h("div", { class: "empty" }, h("img", { src: "/icon.svg", alt: "" }), h("h1", {}, "Open Pochette from your Mac"), h("p", {}, "To protect your notes, this page only opens from the Pochette icon."))));
}

(async () => {
  const enter = location.hash.match(/^#enter=([\w-]+)$/);
  if (enter) {
    history.replaceState(null, "", "/");
    await api("enter", { token: enter[1] }).catch(() => {});
  }
  try { await refresh(true); } catch (e) { if (e.status === 401) return locked(); toast("Pochette isn't running."); }
  live();
})();
