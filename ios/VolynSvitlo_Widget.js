// Variables used by Scriptable.
// These must be at the very top of the file. Do not edit.
// icon-color: yellow; icon-glyph: bolt;

/**
 * Волинь Світло — універсальний віджет для iPhone (Scriptable)
 * Підтримує 4 режими + екран блокування (Lock Screen) + офлайн-кеш.
 *
 * Формат параметра (Редагувати віджет -> Parameter):
 *   Картка з таймером (4x2):  hero,3.2,Дім,dark
 *   Шкала 24 год (4x2):       timeline,3.2,Дім,dark
 *   Компактний квадрат (2x2): compact,3.2,Дім,dark
 *   Мульти-підчерги (4x2):    multi,3.2:Дім|5.1:Школа,dark
 *
 * Стилі фону (останній аргумент): dark | light | glass
 */

const SCHEDULE_URL = "https://raw.githubusercontent.com/arshylikbogdan-max/volyn-svytlo/main/data/schedule.json";
const PWA_URL = "https://arshylikbogdan-max.github.io/volyn-svytlo/";
const DEFAULT_QUEUE = "3.2";
const DEFAULT_LABEL = "Дім";
const DEFAULT_MULTI = "3.2:Дім|5.1:Школа";

const COLOR_ON = new Color("#22c55e");
const COLOR_OFF = new Color("#ef4444");
const COLOR_MAYBE = new Color("#f59e0b");
const COLOR_UNKNOWN = new Color("#64748b");

function parseParams(rawParam, family) {
  const raw = (rawParam || "").trim();
  const defaultMode = (family === "small") ? "compact" : "hero";
  if (!raw) {
    return {
      mode: defaultMode,
      queue: DEFAULT_QUEUE,
      label: DEFAULT_LABEL,
      multiList: parseMultiSpec(DEFAULT_MULTI),
      style: "dark"
    };
  }
  const parts = raw.split(",").map(function (s) { return s.trim(); });
  const mode = (parts[0] || defaultMode).toLowerCase();

  if (mode === "multi") {
    const spec = parts[1] || DEFAULT_MULTI;
    const style = (parts[2] || "dark").toLowerCase();
    return {
      mode: "multi",
      queue: DEFAULT_QUEUE,
      label: DEFAULT_LABEL,
      multiList: parseMultiSpec(spec),
      style: style
    };
  }

  const queue = parts[1] || DEFAULT_QUEUE;
  const label = parts[2] || ("Черга " + queue);
  const style = (parts[3] || "dark").toLowerCase();
  return {
    mode: mode,
    queue: queue,
    label: label,
    multiList: parseMultiSpec(DEFAULT_MULTI),
    style: style
  };
}

function parseMultiSpec(spec) {
  const items = [];
  spec.split("|").forEach(function (entry) {
    const seg = entry.trim().split(":");
    const code = (seg[0] || "").trim();
    const lbl = (seg[1] || ("Черга " + code)).trim();
    if (code) items.push({ code: code, label: lbl });
  });
  return items.length > 0 ? items.slice(0, 3) : [{ code: DEFAULT_QUEUE, label: DEFAULT_LABEL }];
}

function getPalette(style) {
  if (style === "light") {
    return {
      bgTop: new Color("#ffffff"),
      bgBottom: new Color("#f1f5f9"),
      pill: new Color("#e2e8f0", 0.85),
      textPrimary: new Color("#0f172a"),
      textSecondary: new Color("#475569")
    };
  }
  if (style === "glass") {
    return {
      bgTop: new Color("#0f172a", 0.72),
      bgBottom: new Color("#1e293b", 0.78),
      pill: new Color("#000000", 0.36),
      textPrimary: new Color("#ffffff"),
      textSecondary: new Color("#cbd5e1")
    };
  }
  return {
    bgTop: new Color("#18201c"),
    bgBottom: new Color("#111714"),
    pill: new Color("#0c100e", 0.92),
    textPrimary: new Color("#ffffff"),
    textSecondary: new Color("#94a3b8")
  };
}

async function loadSchedule() {
  const fm = FileManager.local();
  const cachePath = fm.joinPath(fm.documentsDirectory(), "volyn_svitlo_cache.json");
  let data = null;
  let fromCache = false;

  try {
    const req = new Request(SCHEDULE_URL + "?t=" + Date.now());
    req.timeoutInterval = 12;
    data = await req.loadJSON();
    fm.writeString(cachePath, JSON.stringify(data));
  } catch (e) {
    fromCache = true;
    if (fm.fileExists(cachePath)) {
      try {
        data = JSON.parse(fm.readString(cachePath));
      } catch (_) {}
    }
  }
  return { data: data, fromCache: fromCache };
}

function getKyivTimeParts(now) {
  try {
    const fmt = new Intl.DateTimeFormat("en-GB", {
      timeZone: "Europe/Kyiv",
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
      hour12: false
    });
    const out = {};
    fmt.formatToParts(now).forEach(function (p) { out[p.type] = p.value; });
    return {
      hour: Number(out.hour) % 24,
      minute: Number(out.minute),
      second: Number(out.second)
    };
  } catch (_) {
    return {
      hour: now.getHours(),
      minute: now.getMinutes(),
      second: now.getSeconds()
    };
  }
}

function slotToTime(idx) {
  const c = Math.max(0, Math.min(48, idx));
  const h = Math.floor(c / 2);
  const m = (c % 2 === 1) ? 30 : 0;
  return (h < 10 ? "0" : "") + h + ":" + (m < 10 ? "0" : "") + m;
}

function formatHours(h) {
  return (h % 1 === 0) ? (h + " год") : (h.toFixed(1) + " год");
}

function computeStatus(schedule, queueCode) {
  const empty48 = [];
  for (let i = 0; i < 48; i++) empty48.push(0);

  const todayAvail = Boolean(schedule && schedule.days && schedule.days.today && schedule.days.today.available);
  const tomAvail = Boolean(schedule && schedule.days && schedule.days.tomorrow && schedule.days.tomorrow.available);

  const todaySlots = (todayAvail && schedule.days.today.queues && schedule.days.today.queues[queueCode]) || empty48;
  const tomSlots = (tomAvail && schedule.days.tomorrow.queues && schedule.days.tomorrow.queues[queueCode]) || empty48;

  const now = new Date();
  const p = getKyivTimeParts(now);
  const curSlot = Math.min(47, p.hour * 2 + (p.minute >= 30 ? 1 : 0));
  const curState = todaySlots[curSlot] || 0;

  const msSinceMidnight = ((p.hour * 60 + p.minute) * 60 + p.second) * 1000 + now.getMilliseconds();
  const midnightMs = now.getTime() - msSinceMidnight;

  let nextDate = null;
  let nextLabel = null;
  let nextTomorrow = false;
  let nextState = null;

  if (todayAvail) {
    for (let s = curSlot + 1; s < 48; s++) {
      const st = todaySlots[s] || 0;
      if (st !== curState) {
        nextDate = new Date(midnightMs + s * 30 * 60000);
        nextLabel = slotToTime(s);
        nextState = st;
        break;
      }
    }
    if (!nextDate && tomAvail) {
      const tomMidnight = midnightMs + 86400000;
      for (let s = 0; s < 48; s++) {
        const st = tomSlots[s] || 0;
        if (st !== curState) {
          nextDate = new Date(tomMidnight + s * 30 * 60000);
          nextLabel = slotToTime(s);
          nextTomorrow = true;
          nextState = st;
          break;
        }
      }
    }
  }

  let offCount = 0;
  for (let i = 0; i < 48; i++) {
    if (todaySlots[i] === 1) offCount++;
  }

  return {
    available: todayAvail,
    curState: curState,
    curSlot: curSlot,
    nextDate: nextDate,
    nextLabel: nextLabel,
    nextTomorrow: nextTomorrow,
    nextState: nextState,
    offHours: offCount * 0.5,
    todaySlots: todaySlots
  };
}

function statusMeta(st) {
  if (!st.available) {
    return { color: COLOR_UNKNOWN, title: "Очікування", symbol: "clock.fill", shortWord: "—" };
  }
  if (st.curState === 0) {
    return { color: COLOR_ON, title: "Світло є", symbol: "bolt.fill", shortWord: "Є" };
  }
  if (st.curState === 1) {
    return { color: COLOR_OFF, title: "Відключення", symbol: "bolt.slash.fill", shortWord: "Немає" };
  }
  return { color: COLOR_MAYBE, title: "Можливе відкл.", symbol: "questionmark.circle.fill", shortWord: "Можливе" };
}

function applyBackground(widget, pal) {
  const grad = new LinearGradient();
  grad.colors = [pal.bgTop, pal.bgBottom];
  grad.locations = [0, 1];
  widget.backgroundGradient = grad;
  widget.url = PWA_URL;
}

function drawStatusCircle(symbolName, accentHex) {
  const size = 96;
  const ctx = new DrawContext();
  ctx.size = new Size(size, size);
  ctx.opaque = false;
  ctx.respectScreenScale = true;

  ctx.setFillColor(new Color(accentHex, 0.22));
  ctx.fillEllipse(new Rect(0, 0, size, size));

  const sym = SFSymbol.named(symbolName);
  sym.applyFont(Font.boldSystemFont(42));
  const img = sym.image;
  const iw = img.size.width;
  const ih = img.size.height;
  const scale = Math.min(48 / iw, 48 / ih);
  const dw = iw * scale;
  const dh = ih * scale;
  ctx.drawImageInRect(img, new Rect((size - dw) / 2, (size - dh) / 2, dw, dh));
  return ctx.getImage();
}

function drawTimelineImage(slots, curSlot, available) {
  const w = 640;
  const h = 44;
  const ctx = new DrawContext();
  ctx.size = new Size(w, h);
  ctx.opaque = false;
  ctx.respectScreenScale = true;

  const gap = 2.5;
  const cellW = (w - gap * 47) / 48;

  for (let i = 0; i < 48; i++) {
    const x = i * (cellW + gap);
    const code = available ? (slots[i] || 0) : -1;
    let col = new Color("#64748b", 0.35);
    if (code === 0) col = COLOR_ON;
    else if (code === 1) col = COLOR_OFF;
    else if (code === 2) col = COLOR_MAYBE;

    const p = new Path();
    p.addRoundedRect(new Rect(x, 4, cellW, h - 8), 3, 3);
    ctx.setFillColor(col);
    ctx.addPath(p);
    ctx.fillPath();

    if (i === curSlot) {
      const bp = new Path();
      bp.addRoundedRect(new Rect(x + 0.5, 2, cellW - 1, h - 4), 3, 3);
      ctx.setStrokeColor(Color.white());
      ctx.setLineWidth(3);
      ctx.addPath(bp);
      ctx.strokePath();
    }
  }
  return ctx.getImage();
}

function buildHeroWidget(schedule, opts) {
  const w = new ListWidget();
  const pal = getPalette(opts.style);
  applyBackground(w, pal);
  w.setPadding(14, 16, 14, 16);

  const st = computeStatus(schedule, opts.queue);
  const meta = statusMeta(st);

  // Header
  const top = w.addStack();
  top.centerAlignContent();
  const dot = top.addText("● ");
  dot.font = Font.boldSystemFont(11);
  dot.textColor = meta.color;
  const qTxt = top.addText(opts.label + " • Підчерга " + opts.queue);
  qTxt.font = Font.semiboldSystemFont(13);
  qTxt.textColor = pal.textSecondary;
  qTxt.lineLimit = 1;

  w.addSpacer(8);

  // Middle row
  const mid = w.addStack();
  mid.centerAlignContent();

  const iconBox = mid.addStack();
  iconBox.size = new Size(44, 44);
  iconBox.cornerRadius = 22;
  iconBox.backgroundColor = new Color(meta.color.hex, 0.20);
  iconBox.centerAlignContent();
  iconBox.addSpacer();
  const sym = SFSymbol.named(meta.symbol);
  sym.applyFont(Font.boldSystemFont(22));
  const symImg = iconBox.addImage(sym.image);
  symImg.tintColor = meta.color;
  symImg.imageSize = new Size(22, 22);
  iconBox.addSpacer();

  mid.addSpacer(12);

  const textCol = mid.addStack();
  textCol.layoutVertically();
  const titleTxt = textCol.addText(meta.title);
  titleTxt.font = Font.boldSystemFont(21);
  titleTxt.textColor = pal.textPrimary;
  titleTxt.lineLimit = 1;

  let subStr = "Змін до кінця доби немає";
  if (!st.available) subStr = "Очікування публікації графіка";
  else if (st.nextDate && st.nextLabel) {
    const act = st.nextState === 0 ? "До увімкнення" : (st.nextState === 2 ? "До можливого відкл." : "До вимкнення");
    subStr = act + (st.nextTomorrow ? " (завтра о " : " (о ") + st.nextLabel + ")";
  }
  const subTxt = textCol.addText(subStr);
  subTxt.font = Font.regularSystemFont(12);
  subTxt.textColor = pal.textSecondary;
  subTxt.lineLimit = 1;

  w.addSpacer(10);

  // Bottom countdown pill
  const pill = w.addStack();
  pill.backgroundColor = pal.pill;
  pill.cornerRadius = 14;
  pill.setPadding(9, 14, 9, 14);
  pill.centerAlignContent();

  const leftLbl = pill.addText("Залишилось");
  leftLbl.font = Font.semiboldSystemFont(13);
  leftLbl.textColor = pal.textSecondary;
  pill.addSpacer();

  if (st.available && st.nextDate && st.nextDate.getTime() > Date.now()) {
    const timer = pill.addDate(st.nextDate);
    timer.applyTimerStyle();
    timer.font = Font.boldMonospacedSystemFont(20);
    timer.textColor = meta.color;
  } else {
    const fallback = pill.addText(st.available ? ("Без світла: " + formatHours(st.offHours)) : "—");
    fallback.font = Font.semiboldSystemFont(13);
    fallback.textColor = pal.textSecondary;
  }

  return { widget: w, nextDate: st.nextDate };
}

function buildCompactWidget(schedule, opts) {
  const w = new ListWidget();
  const pal = getPalette(opts.style);
  applyBackground(w, pal);
  w.setPadding(12, 13, 12, 13);

  const st = computeStatus(schedule, opts.queue);
  const meta = statusMeta(st);

  const top = w.addStack();
  top.centerAlignContent();
  const dot = top.addText("● ");
  dot.font = Font.boldSystemFont(10);
  dot.textColor = meta.color;
  const qTxt = top.addText(opts.label + " • " + opts.queue);
  qTxt.font = Font.semiboldSystemFont(12);
  qTxt.textColor = pal.textSecondary;
  qTxt.lineLimit = 1;

  w.addSpacer();

  const titleTxt = w.addText(meta.title);
  titleTxt.font = Font.boldSystemFont(18);
  titleTxt.textColor = pal.textPrimary;
  titleTxt.minimumScaleFactor = 0.8;
  titleTxt.lineLimit = 1;

  let nextStr = "Без змін";
  if (!st.available) nextStr = "Немає даних";
  else if (st.nextLabel) {
    nextStr = (st.nextState === 0 ? "Світло о " : "До ") + st.nextLabel;
  }
  const sub = w.addText(nextStr);
  sub.font = Font.regularSystemFont(12);
  sub.textColor = pal.textSecondary;
  sub.lineLimit = 1;

  w.addSpacer();

  const pill = w.addStack();
  pill.backgroundColor = pal.pill;
  pill.cornerRadius = 11;
  pill.setPadding(6, 10, 6, 10);
  pill.centerAlignContent();
  pill.addSpacer();

  if (st.available && st.nextDate && st.nextDate.getTime() > Date.now()) {
    const timer = pill.addDate(st.nextDate);
    timer.applyTimerStyle();
    timer.font = Font.boldMonospacedSystemFont(15);
    timer.textColor = meta.color;
  } else {
    const f = pill.addText(st.available ? formatHours(st.offHours) : "—");
    f.font = Font.semiboldSystemFont(12);
    f.textColor = pal.textSecondary;
  }
  pill.addSpacer();

  return { widget: w, nextDate: st.nextDate };
}

function buildTimelineWidget(schedule, opts) {
  const w = new ListWidget();
  const pal = getPalette(opts.style);
  applyBackground(w, pal);
  w.setPadding(13, 15, 12, 15);

  const st = computeStatus(schedule, opts.queue);
  const meta = statusMeta(st);

  // Header with live timer
  const top = w.addStack();
  top.centerAlignContent();
  const dot = top.addText("● ");
  dot.font = Font.boldSystemFont(11);
  dot.textColor = meta.color;
  const qTxt = top.addText(opts.label + " • " + opts.queue);
  qTxt.font = Font.semiboldSystemFont(13);
  qTxt.textColor = pal.textSecondary;
  qTxt.lineLimit = 1;
  top.addSpacer();

  if (st.available && st.nextDate && st.nextDate.getTime() > Date.now()) {
    const timer = top.addDate(st.nextDate);
    timer.applyTimerStyle();
    timer.font = Font.boldMonospacedSystemFont(16);
    timer.textColor = meta.color;
  }

  w.addSpacer(4);

  const row2 = w.addStack();
  row2.centerAlignContent();
  const stTxt = row2.addText(meta.title);
  stTxt.font = Font.boldSystemFont(16);
  stTxt.textColor = pal.textPrimary;
  row2.addSpacer();
  const evTxt = row2.addText(
    !st.available ? "Очікування" : (st.nextLabel ? ((st.nextState === 0 ? "Світло о " : "Вимкн. о ") + st.nextLabel) : "Без змін")
  );
  evTxt.font = Font.regularSystemFont(12);
  evTxt.textColor = pal.textSecondary;

  w.addSpacer(8);

  const barImg = w.addImage(drawTimelineImage(st.todaySlots, st.curSlot, st.available));
  barImg.imageSize = new Size(305, 22);
  barImg.cornerRadius = 5;

  w.addSpacer(4);

  const marks = w.addStack();
  ["00:00", "06:00", "12:00", "18:00", "24:00"].forEach(function (m, idx) {
    if (idx > 0) marks.addSpacer();
    const t = marks.addText(m);
    t.font = Font.regularSystemFont(10);
    t.textColor = pal.textSecondary;
  });

  w.addSpacer(4);
  const foot = w.addText("Без світла сьогодні: " + formatHours(st.offHours));
  foot.font = Font.regularSystemFont(11);
  foot.textColor = pal.textSecondary;

  return { widget: w, nextDate: st.nextDate };
}

function buildMultiWidget(schedule, opts) {
  const w = new ListWidget();
  const pal = getPalette(opts.style);
  applyBackground(w, pal);
  w.setPadding(12, 14, 12, 14);

  const head = w.addStack();
  head.centerAlignContent();
  const title = head.addText("Волинь Світло");
  title.font = Font.boldSystemFont(14);
  title.textColor = pal.textPrimary;
  head.addSpacer();
  const nowP = getKyivTimeParts(new Date());
  const syncT = head.addText((nowP.hour < 10 ? "0" : "") + nowP.hour + ":" + (nowP.minute < 10 ? "0" : "") + nowP.minute);
  syncT.font = Font.regularSystemFont(11);
  syncT.textColor = pal.textSecondary;

  w.addSpacer(6);

  let soonest = null;
  opts.multiList.forEach(function (item, idx) {
    if (idx > 0) w.addSpacer(6);
    const st = computeStatus(schedule, item.code);
    const meta = statusMeta(st);
    if (st.nextDate && (!soonest || st.nextDate.getTime() < soonest.getTime())) {
      soonest = st.nextDate;
    }

    const row = w.addStack();
    row.backgroundColor = pal.pill;
    row.cornerRadius = 12;
    row.setPadding(7, 10, 7, 10);
    row.centerAlignContent();

    const dot = row.addText("● ");
    dot.font = Font.boldSystemFont(10);
    dot.textColor = meta.color;

    const name = row.addText(item.label + " • " + item.code);
    name.font = Font.semiboldSystemFont(13);
    name.textColor = pal.textPrimary;
    name.lineLimit = 1;

    row.addSpacer();

    const infoStr = !st.available
      ? "Очікування"
      : (meta.shortWord + (st.nextLabel ? (" • до " + st.nextLabel) : " • весь день"));
    const info = row.addText(infoStr);
    info.font = Font.boldSystemFont(12);
    info.textColor = meta.color;
    info.lineLimit = 1;
  });

  return { widget: w, nextDate: soonest };
}

function buildLockScreenWidget(schedule, opts, family) {
  const w = new ListWidget();
  w.url = PWA_URL;
  const st = computeStatus(schedule, opts.queue);
  const meta = statusMeta(st);

  if (family === "accessoryInline") {
    const str = "⚡ " + opts.queue + " " + meta.shortWord + (st.nextLabel ? (" до " + st.nextLabel) : "");
    w.addText(str);
    return { widget: w, nextDate: st.nextDate };
  }

  // accessoryRectangular
  const l1 = w.addText("⚡ " + opts.label + " • " + opts.queue);
  l1.font = Font.boldSystemFont(13);
  const l2 = w.addText(meta.title + (st.nextLabel ? (" • до " + st.nextLabel) : ""));
  l2.font = Font.regularSystemFont(12);
  if (st.available && st.nextDate && st.nextDate.getTime() > Date.now()) {
    const t = w.addDate(st.nextDate);
    t.applyTimerStyle();
    t.font = Font.boldMonospacedSystemFont(14);
  }
  return { widget: w, nextDate: st.nextDate };
}

async function run() {
  const family = config.widgetFamily || "medium";
  const opts = parseParams(args.widgetParameter, family);
  const loaded = await loadSchedule();
  const schedule = loaded.data;

  let built;
  if (family === "accessoryRectangular" || family === "accessoryInline") {
    built = buildLockScreenWidget(schedule, opts, family);
  } else if (!config.runsInWidget) {
    const alert = new Alert();
    alert.title = "Волинь Світло — Прев'ю віджета";
    alert.message = "Оберіть стиль для перегляду (підчерга " + opts.queue + "):";
    alert.addAction("Картка з таймером (4×2)");
    alert.addAction("Шкала 24 год (4×2)");
    alert.addAction("Компактний квадрат (2×2)");
    alert.addAction("Мульти-підчерги (4×2)");
    alert.addCancelAction("Закрити");
    const idx = await alert.presentSheet();
    if (idx === 0) {
      built = buildHeroWidget(schedule, opts);
      await built.widget.presentMedium();
    } else if (idx === 1) {
      built = buildTimelineWidget(schedule, opts);
      await built.widget.presentMedium();
    } else if (idx === 2) {
      built = buildCompactWidget(schedule, opts);
      await built.widget.presentSmall();
    } else if (idx === 3) {
      built = buildMultiWidget(schedule, opts);
      await built.widget.presentMedium();
    }
    Script.complete();
    return;
  } else if (family === "small" || opts.mode === "compact") {
    built = buildCompactWidget(schedule, opts);
  } else if (opts.mode === "timeline") {
    built = buildTimelineWidget(schedule, opts);
  } else if (opts.mode === "multi") {
    built = buildMultiWidget(schedule, opts);
  } else {
    built = buildHeroWidget(schedule, opts);
  }

  const fifteenMin = Date.now() + 15 * 60000;
  if (built.nextDate && built.nextDate.getTime() > Date.now() && built.nextDate.getTime() < fifteenMin) {
    built.widget.refreshAfterDate = new Date(built.nextDate.getTime() + 15000);
  } else {
    built.widget.refreshAfterDate = new Date(fifteenMin);
  }

  Script.setWidget(built.widget);
  Script.complete();
}

await run();
