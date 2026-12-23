#!/usr/bin/env python3
"""
Авто-парсер графіків відключень ПрАТ «Волиньобленерго» (v6 — мульти-джерельне опитування за свіжістю + push-сповіщення).
Особливості:
1. Опитує УСІ доступні джерела з cache-buster (?t=...) та Cache-Control: no-cache
   (офіційний бекенд api-voe-poweron.inneti.net, JSON-дзеркала на raw.githubusercontent.com
   та публічний Telegram), порівнює реальні мітки часу оновлення й обирає найсвіжіший графік.
2. Жорстко перевіряє геометрію та кольори таблиці в PNG (13 рядків x 26 стовпців,
   темна шапка, палітра клітинок) — випадкові банери з Telegram ніколи не розпізнаються як ГПВ.
3. Логує статус, час оновлення (update) та години відключень (1.1, 3.2, 5.1) для кожного джерела і переможця.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from email.utils import parsedate_to_datetime
import hashlib
import io
import json
import os
import re
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any
from urllib.parse import urljoin
from zoneinfo import ZoneInfo

import requests
from bs4 import BeautifulSoup
from PIL import Image

KYIV_TZ = ZoneInfo("Europe/Kyiv")
OFFICIAL_PAGE_URL = (
    "https://energy.volyn.ua/spozhyvacham/perervy-u-elektropostachanni/"
    "hrafik-vidkliuchen/"
)
OFFICIAL_PAGE_DISPLAY_URL = OFFICIAL_PAGE_URL + "#gsc.tab=0"
OFFICIAL_API_BASE_URL = "https://api-voe-poweron.inneti.net"
OFFICIAL_ARCHIVE_API_URL = f"{OFFICIAL_API_BASE_URL}/api/archive_gpv_graphs"
OFFICIAL_OPTIONS_API_URL = f"{OFFICIAL_API_BASE_URL}/api/options"
TELEGRAM_PUBLIC_URL = "https://t.me/s/energy_volyn_official"

SUBQUEUES = [
    "1.1", "1.2",
    "2.1", "2.2",
    "3.1", "3.2",
    "4.1", "4.2",
    "5.1", "5.2",
    "6.1", "6.2",
]

# Прямі raw-посилання (не мають 60 req/hr ліміту api.github.com): (назва, url, пріоритет при рівному часі)
DIRECT_JSON_SOURCES: list[tuple[str, str, int]] = [
    (
        "oldevnet/eos_ua (data/Volynoblenerho.json)",
        "https://raw.githubusercontent.com/oldevnet/eos_ua/main/data/Volynoblenerho.json",
        30,
    ),
    (
        "yaroslav2901/OE_OUTAGE_DATA (data/Volynoblenerho.json)",
        "https://raw.githubusercontent.com/yaroslav2901/OE_OUTAGE_DATA/main/data/Volynoblenerho.json",
        20,
    ),
    (
        "Baskerville42/outage-data-ua (data/volyn.json)",
        "https://raw.githubusercontent.com/Baskerville42/outage-data-ua/main/data/volyn.json",
        40,
    ),
]

DIRECT_IMAGE_CANDIDATES = [
    ("today", "Офіційний графік (Сьогодні)", "https://raw.githubusercontent.com/oldevnet/eos_ua/main/images/Volynoblenerho/gpv-all-today.png"),
    ("tomorrow", "Офіційний графік (Завтра)", "https://raw.githubusercontent.com/oldevnet/eos_ua/main/images/Volynoblenerho/gpv-all-tomorrow.png"),
]

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "application/json, text/html, */*;q=0.8",
    "Accept-Language": "uk-UA,uk;q=0.9,en;q=0.5",
    "Cache-Control": "no-cache, no-store, must-revalidate",
    "Pragma": "no-cache",
}

OUTPUT_PATH = Path(__file__).resolve().parent.parent / "data" / "schedule.json"


def with_cache_buster(url: str) -> str:
    sep = "&" if "?" in url else "?"
    return f"{url}{sep}t={int(time.time() * 1000)}"


def empty_slots() -> list[int]:
    return [0] * 48


def empty_queues() -> dict[str, list[int]]:
    return {q: empty_slots() for q in SUBQUEUES}


def normalize_queue_key(raw_key: Any) -> str | None:
    match = re.search(r"([1-6])[._-]([1-2])", str(raw_key))
    if match:
        return f"{match.group(1)}.{match.group(2)}"
    return None


def extract_date_from_text(text: str, default_year: int | None = None) -> str | None:
    if not text:
        return None
    m1 = re.search(r"(?<!\d)(20\d{2})[._-](\d{2})[._-](\d{2})(?!\d)", text)
    if m1:
        return f"{m1.group(1)}-{m1.group(2)}-{m1.group(3)}"
    m2 = re.search(r"(?<!\d)(\d{2})[._-](\d{2})[._-](20\d{2})(?!\d)", text)
    if m2:
        return f"{m2.group(3)}-{m2.group(2)}-{m2.group(1)}"
    if default_year:
        months_uk = {
            "січня": 1, "лютого": 2, "березня": 3, "квітня": 4,
            "травня": 5, "червня": 6, "липня": 7, "серпня": 8,
            "вересня": 9, "жовтня": 10, "листопада": 11, "грудня": 12,
        }
        m_uk = re.search(
            r"(?<!\d)(\d{1,2})\s+(" + "|".join(months_uk.keys()) + r")\b",
            text.lower(),
        )
        if m_uk:
            day_n = int(m_uk.group(1))
            mon_n = months_uk[m_uk.group(2)]
            if 1 <= day_n <= 31:
                return f"{default_year:04d}-{mon_n:02d}-{day_n:02d}"
    return None


def apply_time_range(
    slots: list[int],
    start_h: int,
    start_m: int,
    end_h: int,
    end_m: int,
    state: int = 1,
) -> None:
    start_idx = max(0, min(48, start_h * 2 + (1 if start_m >= 30 else 0)))
    end_idx = max(0, min(48, end_h * 2 + (1 if end_m >= 30 else 0)))
    if end_idx == 0 and end_h == 0 and end_m == 0 and start_idx > 0:
        end_idx = 48
    for idx in range(start_idx, end_idx):
        slots[idx] = state


# ==============================================================================
# ЖОРСТКЕ РОЗПІЗНАВАННЯ ОФІЦІЙНОЇ PNG-ТАБЛИЦІ ВОЛИНЬОБЛЕНЕРГО
# ==============================================================================

def _is_table_pixel(r: int, g: int, b: int) -> bool:
    lum = 0.299 * r + 0.587 * g + 0.114 * b
    return lum < 228 and b >= r - 10


def _is_dark_blue_cell(ar: float, ag: float, ab: float) -> bool:
    lum = 0.299 * ar + 0.587 * ag + 0.114 * ab
    return (lum < 155) and (ab - ar > 15)


def _is_light_blue_cell(ar: float, ag: float, ab: float) -> bool:
    lum = 0.299 * ar + 0.587 * ag + 0.114 * ab
    return (160 <= lum <= 232) and (ab >= ar - 6)


def _sample_rect_rgb(px: Any, x0: int, y0: int, x1: int, y1: int) -> tuple[float, float, float] | None:
    cx0 = x0 + max(1, (x1 - x0) // 4)
    cx1 = max(cx0 + 1, x1 - max(1, (x1 - x0) // 4))
    cy0 = y0 + max(1, (y1 - y0) // 4)
    cy1 = max(cy0 + 1, y1 - max(1, (y1 - y0) // 4))
    sr = sg = sb = cnt = 0
    for y in range(cy0, cy1, 2):
        for x in range(cx0, cx1, 2):
            r, g, b = px[x, y]
            sr += r
            sg += g
            sb += b
            cnt += 1
    if cnt == 0:
        return None
    return sr / cnt, sg / cnt, sb / cnt


def _find_runs(flags: list[bool], max_gap: int = 0, min_len: int = 1) -> list[tuple[int, int]]:
    n = len(flags)
    bridged = list(flags)
    if max_gap > 0:
        i = 0
        while i < n:
            if bridged[i]:
                j = i + 1
                while j < n and not bridged[j]:
                    j += 1
                if j < n and (j - i - 1) <= max_gap:
                    for k in range(i + 1, j):
                        bridged[k] = True
                i = j
            else:
                i += 1

    runs: list[tuple[int, int]] = []
    start: int | None = None
    for idx, val in enumerate(bridged):
        if val and start is None:
            start = idx
        elif not val and start is not None:
            if idx - start >= min_len:
                runs.append((start, idx))
            start = None
    if start is not None and n - start >= min_len:
        runs.append((start, n))
    return runs


def parse_volyn_png_bytes(img_bytes: bytes) -> dict[str, list[int]] | None:
    """
    Розпізнає ВИКЛЮЧНО офіційну PNG-таблицю Волиньобленерго (дві однакові сітки 13x26).
    Якщо це звичайне фото/банер із Telegram — гарантовано повертає None.
    """
    try:
        pil_img = Image.open(io.BytesIO(img_bytes)).convert("RGB")
    except Exception:
        return None

    w, h = pil_img.size
    if w < 500 or h < 500:
        return None
    px = pil_img.load()

    step_x = max(1, w // 400)
    row_is_wide: list[bool] = []
    for y in range(h):
        hits = 0
        total = 0
        for x in range(0, w, step_x):
            total += 1
            if _is_table_pixel(*px[x, y]):
                hits += 1
        row_is_wide.append((hits / max(1, total)) > 0.55)

    gap_y = max(6, h // 120)
    min_block_h = max(90, h // 10)
    blocks = _find_runs(row_is_wide, max_gap=gap_y, min_len=min_block_h)
    if len(blocks) < 2:
        return None

    blocks = sorted(sorted(blocks, key=lambda b: b[1] - b[0], reverse=True)[:2], key=lambda b: b[0])
    h0 = blocks[0][1] - blocks[0][0]
    h1 = blocks[1][1] - blocks[1][0]
    # Обидві таблиці (00-12 та 12-24) мають бути майже однакової висоти
    if abs(h0 - h1) / max(h0, h1) > 0.20:
        return None

    result = empty_queues()
    table_widths: list[int] = []

    for half_idx, (by0, by1) in enumerate(blocks):
        step_y = max(1, (by1 - by0) // 100)
        col_fill: list[bool] = []
        for x in range(w):
            hits = 0
            samples = 0
            for y in range(by0, by1, step_y):
                samples += 1
                if _is_table_pixel(*px[x, y]):
                    hits += 1
            col_fill.append((hits / max(1, samples)) > 0.30)

        x_runs = _find_runs(col_fill, max_gap=max(6, w // 120), min_len=int(w * 0.55))
        if not x_runs:
            return None
        tx0, tx1 = x_runs[0]
        table_widths.append(tx1 - tx0)

        # Шукаємо чіткі рядки, розділені білими лініями сітки
        sample_x0 = tx0 + int((tx1 - tx0) * 0.20)
        row_flags: list[bool] = []
        for y in range(by0, by1):
            hits = 0
            samples = 0
            for x in range(sample_x0, tx1, max(1, (tx1 - sample_x0) // 200)):
                samples += 1
                if _is_table_pixel(*px[x, y]):
                    hits += 1
            row_flags.append((hits / max(1, samples)) > 0.55)

        raw_rows = _find_runs(row_flags, max_gap=0, min_len=max(8, (by1 - by0) // 35))
        abs_rows = [(by0 + r0, by0 + r1) for r0, r1 in raw_rows]

        # ЖОРСТКА ПЕРЕВІРКА: має бути рівно 13 рядків (1 шапка + 12 підчерг) або 12 без шапки
        if len(abs_rows) not in (12, 13):
            return None

        header_row = abs_rows[0] if len(abs_rows) == 13 else None
        data_rows = abs_rows[-12:]

        # Шукаємо чіткі вертикальні стовпці, розділені білими лініями сітки
        col_flags: list[bool] = []
        for x in range(tx0, tx1):
            hits = 0
            samples = 0
            for ry0, ry1 in data_rows:
                ymid = (ry0 + ry1) // 2
                samples += 1
                if _is_table_pixel(*px[x, ymid]):
                    hits += 1
            col_flags.append((hits / max(1, samples)) > 0.55)

        raw_cols = _find_runs(col_flags, max_gap=0, min_len=max(6, (tx1 - tx0) // 70))
        abs_cols = [(tx0 + c0, tx0 + c1) for c0, c1 in raw_cols]

        # ЖОРСТКА ПЕРЕВІРКА: має бути 25-26 стовпців (Черга + Підчерга + 24 півгодинні слоти)
        if len(abs_cols) not in (24, 25, 26):
            return None

        data_cols = abs_cols[-24:]

        # Перевіряємо, що шапка таблиці дійсно темно-синя (мінімум 18 з 24 комірок)
        if header_row is not None:
            dark_headers = 0
            for cx0, cx1 in data_cols:
                avg = _sample_rect_rgb(px, cx0, header_row[0], cx1, header_row[1])
                if avg and _is_dark_blue_cell(*avg):
                    dark_headers += 1
            if dark_headers < 18:
                return None

        # Перевіряємо, що клітинки таблиці належать палітрі Волиньобленерго (темно-сині або світло-сірі)
        valid_palette_cells = 0
        for r_idx, (ry0, ry1) in enumerate(data_rows):
            q_code = SUBQUEUES[r_idx]
            for c_idx, (cx0, cx1) in enumerate(data_cols):
                avg = _sample_rect_rgb(px, cx0, ry0, cx1, ry1)
                if not avg:
                    continue
                is_off = _is_dark_blue_cell(*avg)
                is_on = _is_light_blue_cell(*avg)
                if is_off or is_on:
                    valid_palette_cells += 1
                result[q_code][half_idx * 24 + c_idx] = 1 if is_off else 0

        if valid_palette_cells < 240:  # із 288 клітинок мінімум ~83% мають бути точних кольорів
            return None

    if len(table_widths) == 2 and abs(table_widths[0] - table_widths[1]) / max(table_widths) > 0.12:
        return None

    return result


# ==============================================================================
# ДЖЕРЕЛО 1: ПРЯМІ JSON-ДЗЕРКАЛА (raw.githubusercontent.com — без rate limit!)
# ==============================================================================

def map_status_to_half_hours(status: Any) -> tuple[int, int]:
    if isinstance(status, bool):
        return (0, 0) if status else (1, 1)
    if isinstance(status, (int, float)):
        val = int(status)
        return (val, val) if val in (0, 1, 2) else (0, 0)
    s = str(status).strip().lower()
    return {
        "yes": (0, 0), "on": (0, 0), "true": (0, 0), "0": (0, 0), "power_on": (0, 0),
        "no": (1, 1), "off": (1, 1), "false": (1, 1), "1": (1, 1), "definite": (1, 1), "power_off": (1, 1),
        "first": (1, 0), "first_half": (1, 0),
        "second": (0, 1), "second_half": (0, 1),
        "maybe": (2, 2), "possible": (2, 2), "2": (2, 2),
        "mfirst": (2, 0), "msecond": (0, 2),
    }.get(s, (0, 0))


def parse_queue_schedule_value(val: Any) -> list[int] | None:
    if isinstance(val, dict):
        for nested_key in ("hours", "slots", "intervals", "schedule"):
            if nested_key in val:
                res = parse_queue_schedule_value(val[nested_key])
                if res is not None:
                    return res

        numeric_keys = [int(k) for k in val.keys() if str(k).isdigit()]
        if numeric_keys:
            slots = empty_slots()
            if max(numeric_keys) > 24:
                one_based = (0 not in numeric_keys and min(numeric_keys) >= 1)
                for k, st in val.items():
                    if not str(k).isdigit():
                        continue
                    idx = (int(k) - 1) if one_based else int(k)
                    if 0 <= idx < 48:
                        slots[idx] = map_status_to_half_hours(st)[0]
                return slots
            else:
                one_based = (0 not in numeric_keys and min(numeric_keys) >= 1)
                for k, st in val.items():
                    if not str(k).isdigit():
                        continue
                    h_idx = (int(k) - 1) if one_based else int(k)
                    if 0 <= h_idx <= 23:
                        a, b = map_status_to_half_hours(st)
                        slots[h_idx * 2] = a
                        slots[h_idx * 2 + 1] = b
                return slots

        slots = empty_slots()
        matched_time = False
        for k, st in val.items():
            m = re.match(r"^(\d{1,2}):(\d{2})$", str(k).strip())
            if m:
                idx = int(m.group(1)) * 2 + (1 if int(m.group(2)) >= 30 else 0)
                if 0 <= idx < 48:
                    slots[idx] = map_status_to_half_hours(st)[0]
                    matched_time = True
        if matched_time:
            return slots
        return None

    if isinstance(val, list):
        if len(val) == 48 and all(isinstance(x, (int, float, str, bool)) for x in val):
            return [map_status_to_half_hours(x)[0] for x in val]
        if len(val) == 24 and all(isinstance(x, (int, float, str, bool)) for x in val):
            slots = empty_slots()
            for h_idx, item in enumerate(val):
                a, b = map_status_to_half_hours(item)
                slots[h_idx * 2] = a
                slots[h_idx * 2 + 1] = b
            return slots
        slots = empty_slots()
        any_interval = False
        for item in val:
            if isinstance(item, str):
                m = re.search(r"(\d{1,2})[:.](\d{2})\s*[-–—]\s*(\d{1,2})[:.](\d{2})", item)
                if m:
                    apply_time_range(slots, int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)), 1)
                    any_interval = True
            elif isinstance(item, dict):
                s_val = item.get("start") or item.get("from") or item.get("begin")
                e_val = item.get("end") or item.get("to") or item.get("finish")
                st_raw = item.get("type") or item.get("status") or item.get("state") or 1
                state = 2 if str(st_raw).lower() in ("maybe", "possible", "2") else 1
                if isinstance(s_val, (int, float)) and isinstance(e_val, (int, float)):
                    if e_val > 24:
                        apply_time_range(slots, int(s_val) // 60, int(s_val) % 60, int(e_val) // 60, int(e_val) % 60, state)
                    else:
                        apply_time_range(slots, int(s_val), int((s_val % 1) * 60), int(e_val), int((e_val % 1) * 60), state)
                    any_interval = True
                elif isinstance(s_val, str) and isinstance(e_val, str):
                    ms = re.search(r"(\d{1,2})[:.](\d{2})", s_val)
                    me = re.search(r"(\d{1,2})[:.](\d{2})", e_val)
                    if ms and me:
                        apply_time_range(slots, int(ms.group(1)), int(ms.group(2)), int(me.group(1)), int(me.group(2)), state)
                        any_interval = True
        if any_interval or len(val) == 0:
            return slots
    return None


def parse_queues_dict(obj: Any) -> dict[str, list[int]] | None:
    if not isinstance(obj, dict):
        return None
    parsed = empty_queues()
    matched = 0
    for raw_k, raw_v in obj.items():
        q_code = normalize_queue_key(raw_k)
        if not q_code:
            continue
        slots = parse_queue_schedule_value(raw_v)
        if slots is not None:
            parsed[q_code] = slots
            matched += 1
    return parsed if matched >= 3 else None


@dataclass
class SourceCandidate:
    name: str
    priority: int
    status: str
    today_queues: dict[str, list[int]] | None = None
    tomorrow_queues: dict[str, list[int]] | None = None
    update_label: str | None = None
    update_dt: datetime | None = None
    today_update_dt: datetime | None = None
    today_update_label: str | None = None
    tomorrow_update_dt: datetime | None = None
    tomorrow_update_label: str | None = None
    images: list[dict[str, str]] = field(default_factory=list)


def parse_update_timestamp(raw_upd: str | None, now: datetime) -> tuple[datetime | None, str | None]:
    """
    Парсить реальну мітку часу оновлення (fact.update / ISO-8601 / дата поста) у Europe/Kyiv.
    Повертає (datetime з точністю до хвилини для чесного порівняння джерел, відформатований рядок DD.MM.YYYY HH:MM).
    """
    if not raw_upd or not isinstance(raw_upd, str):
        return None, None
    s = raw_upd.strip()
    if not s:
        return None, None

    dt: datetime | None = None

    # 1. Формат DD.MM.YYYY HH:MM[:SS] (стандарт fact.update)
    m_ua = re.search(r"(\d{2})[./](\d{2})[./](20\d{2})\s+(\d{1,2}):(\d{2})(?::(\d{2}))?", s)
    if m_ua:
        try:
            dt = datetime(
                int(m_ua.group(3)),
                int(m_ua.group(2)),
                int(m_ua.group(1)),
                int(m_ua.group(4)),
                int(m_ua.group(5)),
                int(m_ua.group(6) or 0),
                tzinfo=KYIV_TZ,
            )
        except ValueError:
            dt = None

    # 2. Формат YYYY-MM-DD HH:MM[:SS] (без часової зони — вважаємо київським часом)
    if dt is None and "T" not in s:
        m_iso_local = re.search(r"(20\d{2})-(\d{2})-(\d{2})\s+(\d{1,2}):(\d{2})(?::(\d{2}))?", s)
        if m_iso_local:
            try:
                dt = datetime(
                    int(m_iso_local.group(1)),
                    int(m_iso_local.group(2)),
                    int(m_iso_local.group(3)),
                    int(m_iso_local.group(4)),
                    int(m_iso_local.group(5)),
                    int(m_iso_local.group(6) or 0),
                    tzinfo=KYIV_TZ,
                )
            except ValueError:
                dt = None

    # 3. ISO-8601 із часовою зоною (наприклад, 2026-12-22T18:34:56+00:00 або ...Z)
    if dt is None:
        try:
            parsed_iso = datetime.fromisoformat(s.replace("Z", "+00:00"))
            dt = parsed_iso.astimezone(KYIV_TZ) if parsed_iso.tzinfo else parsed_iso.replace(tzinfo=KYIV_TZ)
        except ValueError:
            dt = None

    if dt is None:
        return None, s

    cmp_dt = dt.replace(second=0, microsecond=0)
    # Захист від зламаних годинників із «майбутнім» часом (> +15 хв)
    if cmp_dt > now + timedelta(minutes=15):
        return None, s

    return cmp_dt, cmp_dt.strftime("%d.%m.%Y %H:%M")


def summarize_hours(queues: dict[str, list[int]] | None) -> str:
    if not queues:
        return "немає"
    parts = [f"{q}={sum(1 for x in queues.get(q, []) if x == 1) * 0.5:g}г" for q in ("1.1", "3.2", "5.1")]
    return ", ".join(parts)


def log_source_candidate(c: SourceCandidate) -> None:
    print(
        f"[SOURCE] {c.name} | статус={c.status} | "
        f"update={c.update_label or 'немає'} | "
        f"сьогодні=[{summarize_hours(c.today_queues)}] | "
        f"завтра=[{summarize_hours(c.tomorrow_queues)}]"
    )


# ==============================================================================
# ДЖЕРЕЛО 0: ОФІЦІЙНИЙ БЕКЕНД ВОЛИНЬОБЛЕНЕРГО (api-voe-poweron.inneti.net)
# ==============================================================================

def _find_option_value(obj: Any, target_key: str) -> str | None:
    if isinstance(obj, dict):
        if "value" in obj and (not target_key or obj.get("option_key", target_key) == target_key):
            val = obj.get("value")
            return val.strip() if isinstance(val, str) else None
        for v in obj.values():
            res = _find_option_value(v, target_key)
            if res is not None:
                return res
    elif isinstance(obj, list):
        for item in obj:
            res = _find_option_value(item, target_key)
            if res is not None:
                return res
    return None


def fetch_from_official_api(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
    now: datetime,
) -> SourceCandidate:
    """
    Опитує офіційний бекенд PowerOn ПрАТ «Волиньобленерго» (api-voe-poweron.inneti.net),
    завантажує оригінальні PNG-таблиці ГПВ за сьогодні/завтра та перевіряє їх через parse_volyn_png_bytes.
    """
    source_name = "Волиньобленерго API (api-voe-poweron.inneti.net)"
    cand = SourceCandidate(name=source_name, priority=50, status="не перевірено")
    api_headers = {
        **HEADERS,
        "Accept": "application/ld+json, application/json;q=0.9, */*;q=0.8",
    }

    try:
        rows: list[dict[str, Any]] = []
        total_items: int | None = None
        last_http_code = 0

        for page in (1, 2):
            arch_url = (
                f"{OFFICIAL_ARCHIVE_API_URL}"
                f"?dateGraph[after]={today_date}&dateGraph[before]={tomorrow_date}&page={page}"
            )
            resp = session.get(with_cache_buster(arch_url), headers=api_headers, timeout=20)
            last_http_code = resp.status_code
            if resp.status_code != 200:
                break
            payload = resp.json()
            if isinstance(payload, dict):
                member = payload.get("hydra:member")
                if isinstance(member, list):
                    rows.extend(x for x in member if isinstance(x, dict))
                if isinstance(payload.get("hydra:totalItems"), int):
                    total_items = payload["hydra:totalItems"]
            elif isinstance(payload, list):
                rows.extend(x for x in payload if isinstance(x, dict))
                break

            if not rows or (total_items is not None and len(rows) >= total_items):
                break

        if last_http_code == 200:
            by_date: dict[str, list[tuple[int, datetime | None, str | None, str]]] = {
                today_date: [],
                tomorrow_date: [],
            }
            for row in rows:
                d_str = extract_date_from_text(str(row.get("dateGraph", "")))
                if d_str not in by_date:
                    continue
                row_id = int(row["id"]) if str(row.get("id", "")).isdigit() else 0
                img_obj = row.get("imageUrl") or row.get("imageMobileUrl")
                content_url = (
                    img_obj.get("contentUrl")
                    if isinstance(img_obj, dict)
                    else (img_obj if isinstance(img_obj, str) else None)
                )
                if not content_url or not isinstance(content_url, str):
                    continue

                # imageUrl.uploadTimestamp зберігається в реальному UTC;
                # dateCreate у БД інколи має київський час із міткою +00:00, тому пріоритет у uploadTimestamp
                upload_raw = img_obj.get("uploadTimestamp") if isinstance(img_obj, dict) else None
                u_dt, u_lbl = parse_update_timestamp(upload_raw, now)
                if u_dt is None and isinstance(row.get("dateCreate"), str):
                    local_raw = re.sub(r"(Z|[+-]\d{2}:\d{2})$", "", row["dateCreate"].strip()).replace("T", " ")
                    u_dt, u_lbl = parse_update_timestamp(local_raw, now)

                by_date[d_str].append((row_id, u_dt, u_lbl, content_url))

            parsed_updates: list[tuple[datetime, str]] = []
            for target_day, day_title, is_today in (
                (today_date, "Офіційний графік (Сьогодні)", True),
                (tomorrow_date, "Офіційний графік (Завтра)", False),
            ):
                entries = by_date[target_day]
                if not entries:
                    continue
                entries.sort(
                    key=lambda item: (
                        item[1].timestamp() if item[1] is not None else 0.0,
                        item[0],
                    ),
                    reverse=True,
                )
                _, best_dt, best_lbl, rel_path = entries[0]
                clean_img_url = urljoin(OFFICIAL_API_BASE_URL, rel_path)
                img_resp = session.get(with_cache_buster(clean_img_url), headers=HEADERS, timeout=20)
                if img_resp.status_code != 200 or len(img_resp.content) < 15000:
                    continue
                parsed_q = parse_volyn_png_bytes(img_resp.content)
                if not parsed_q:
                    continue

                if best_dt is None and img_resp.headers.get("Last-Modified"):
                    try:
                        lm_dt = parsedate_to_datetime(img_resp.headers["Last-Modified"]).astimezone(KYIV_TZ)
                        best_dt = lm_dt.replace(second=0, microsecond=0)
                        best_lbl = best_dt.strftime("%d.%m.%Y %H:%M")
                    except Exception:
                        pass

                cand.images.append({"title": day_title, "url": clean_img_url})
                if is_today:
                    cand.today_queues = parsed_q
                    cand.today_update_dt = best_dt
                    cand.today_update_label = best_lbl
                else:
                    cand.tomorrow_queues = parsed_q
                    cand.tomorrow_update_dt = best_dt
                    cand.tomorrow_update_label = best_lbl

                if best_dt and best_lbl:
                    parsed_updates.append((best_dt, best_lbl))

            if parsed_updates:
                parsed_updates.sort(key=lambda x: x[0])
                cand.update_dt, cand.update_label = parsed_updates[-1]

            cand.status = "HTTP 200" if (cand.today_queues or cand.tomorrow_queues) else "HTTP 200 (немає графіків)"
            log_source_candidate(cand)
            return cand

        # Резервний ендпойнт /api/options, якщо /api/archive_gpv_graphs повернув помилку
        opt_updates: list[tuple[datetime, str]] = []
        opt_status = f"HTTP {last_http_code}"
        for opt_key, day_title, is_today in (
            ("pw_gpv_image_today", "Офіційний графік (Сьогодні)", True),
            ("pw_gpv_image_tomorrow", "Офіційний графік (Завтра)", False),
        ):
            opt_url = f"{OFFICIAL_OPTIONS_API_URL}?option_key={opt_key}"
            r_opt = session.get(with_cache_buster(opt_url), headers=api_headers, timeout=15)
            opt_status = f"HTTP {r_opt.status_code}"
            if r_opt.status_code != 200:
                continue
            rel_val = _find_option_value(r_opt.json(), opt_key)
            if not rel_val:
                continue
            clean_img_url = urljoin(OFFICIAL_API_BASE_URL, rel_val)
            img_resp = session.get(with_cache_buster(clean_img_url), headers=HEADERS, timeout=20)
            if img_resp.status_code != 200 or len(img_resp.content) < 15000:
                continue
            parsed_q = parse_volyn_png_bytes(img_resp.content)
            if not parsed_q:
                continue

            u_dt: datetime | None = None
            u_lbl: str | None = None
            if img_resp.headers.get("Last-Modified"):
                try:
                    lm_dt = parsedate_to_datetime(img_resp.headers["Last-Modified"]).astimezone(KYIV_TZ)
                    u_dt = lm_dt.replace(second=0, microsecond=0)
                    u_lbl = u_dt.strftime("%d.%m.%Y %H:%M")
                except Exception:
                    pass

            cand.images.append({"title": day_title, "url": clean_img_url})
            if is_today:
                cand.today_queues = parsed_q
                cand.today_update_dt = u_dt
                cand.today_update_label = u_lbl
            else:
                cand.tomorrow_queues = parsed_q
                cand.tomorrow_update_dt = u_dt
                cand.tomorrow_update_label = u_lbl
            if u_dt and u_lbl:
                opt_updates.append((u_dt, u_lbl))

        if opt_updates:
            opt_updates.sort(key=lambda x: x[0])
            cand.update_dt, cand.update_label = opt_updates[-1]
        cand.status = opt_status
    except Exception as exc:
        cand.status = f"ПОМИЛКА ({type(exc).__name__}: {exc})"

    log_source_candidate(cand)
    return cand


# ==============================================================================
# ДЖЕРЕЛО 1: УСІ JSON-ДЗЕРКАЛА (raw.githubusercontent.com — без зупинки на першому!)
# ==============================================================================

def parse_generic_schedule_json(
    payload: Any,
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str | None]:
    if not isinstance(payload, dict):
        return None, None, None

    today_q: dict[str, list[int]] | None = None
    tomorrow_q: dict[str, list[int]] | None = None
    update_label: str | None = None

    fact = payload.get("fact")
    if isinstance(fact, dict):
        # ВАЖЛИВО: для схеми з fact беремо ТІЛЬКИ fact.update (реальний час публікації обленерго),
        # а НЕ top-level lastUpdated (який деякі дзеркала перезаписують кожні 5 хв під час cron)
        if isinstance(fact.get("update"), str) and fact["update"].strip():
            update_label = fact["update"].strip()
        data_map = fact.get("data")
        if isinstance(data_map, dict):
            for day_key, queues_obj in data_map.items():
                day_str = extract_date_from_text(str(day_key))
                if not day_str and str(day_key).isdigit():
                    try:
                        ts_val = int(day_key)
                        if ts_val > 10_000_000_000:
                            ts_val //= 1000
                        day_str = datetime.fromtimestamp(ts_val, tz=KYIV_TZ).strftime("%Y-%m-%d")
                    except Exception:
                        pass
                if day_str not in (today_date, tomorrow_date):
                    continue
                q_map = parse_queues_dict(queues_obj)
                if q_map:
                    if day_str == today_date:
                        today_q = q_map
                    elif day_str == tomorrow_date:
                        tomorrow_q = q_map
        if today_q or tomorrow_q:
            return today_q, tomorrow_q, update_label

    for k in ("update", "updated_at", "updatedAt", "last_update"):
        if isinstance(payload.get(k), str) and payload[k].strip():
            update_label = payload[k].strip()
            break

    containers = [payload]
    for sub in ("days", "schedules", "schedule", "data", "dates"):
        if isinstance(payload.get(sub), dict):
            containers.append(payload[sub])

    for container in containers:
        for key, val in container.items():
            low_k = str(key).lower()
            day_str = extract_date_from_text(str(key))
            if not day_str and str(key).isdigit() and len(str(key)) >= 9:
                try:
                    ts_val = int(key)
                    if ts_val > 10_000_000_000:
                        ts_val //= 1000
                    day_str = datetime.fromtimestamp(ts_val, tz=KYIV_TZ).strftime("%Y-%m-%d")
                except Exception:
                    pass

            target_obj = val.get("queues") if isinstance(val, dict) and isinstance(val.get("queues"), dict) else (
                val.get("groups") if isinstance(val, dict) and isinstance(val.get("groups"), dict) else val
            )

            if (day_str == today_date or low_k == "today") and today_q is None:
                parsed = parse_queues_dict(target_obj)
                if parsed:
                    today_q = parsed
            elif (day_str == tomorrow_date or low_k == "tomorrow") and tomorrow_q is None:
                parsed = parse_queues_dict(target_obj)
                if parsed:
                    tomorrow_q = parsed

    return today_q, tomorrow_q, update_label


def fetch_all_direct_json(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
    now: datetime,
) -> list[SourceCandidate]:
    """
    Опитує УСІ JSON-дзеркала без раннього виходу на першому HTTP 200.
    """
    results: list[SourceCandidate] = []
    for source_name, raw_url, priority in DIRECT_JSON_SOURCES:
        cand = SourceCandidate(name=source_name, priority=priority, status="не перевірено")
        try:
            resp = session.get(with_cache_buster(raw_url), headers=HEADERS, timeout=20)
            cand.status = f"HTTP {resp.status_code}"
            if resp.status_code == 200:
                payload = resp.json()
                tq, tmq, raw_upd = parse_generic_schedule_json(payload, today_date, tomorrow_date)
                u_dt, u_lbl = parse_update_timestamp(raw_upd, now)
                cand.today_queues = tq
                cand.tomorrow_queues = tmq
                cand.update_dt = u_dt
                cand.update_label = u_lbl or raw_upd
                if tq is not None:
                    cand.today_update_dt = u_dt
                    cand.today_update_label = cand.update_label
                if tmq is not None:
                    cand.tomorrow_update_dt = u_dt
                    cand.tomorrow_update_label = cand.update_label
                if tq is None and tmq is None:
                    cand.status = f"HTTP 200 (немає даних за {today_date}/{tomorrow_date})"
        except Exception as exc:
            cand.status = f"ПОМИЛКА ({type(exc).__name__}: {exc})"

        log_source_candidate(cand)
        results.append(cand)
    return results


def fetch_direct_images(
    session: requests.Session,
    include_today: bool,
    include_tomorrow: bool,
) -> list[dict[str, str]]:
    found: list[dict[str, str]] = []
    for day_kind, title, img_url in DIRECT_IMAGE_CANDIDATES:
        if day_kind == "today" and not include_today:
            continue
        if day_kind == "tomorrow" and not include_tomorrow:
            continue
        try:
            r = session.head(with_cache_buster(img_url), headers=HEADERS, timeout=10, allow_redirects=True)
            if r.status_code == 200:
                found.append({"title": title, "url": img_url})
        except Exception:
            pass
    return found


# ==============================================================================
# ДЖЕРЕЛО 2: ПУБЛІЧНИЙ TELEGRAM-КАНАЛ ВОЛИНЬОБЛЕНЕРГО (PNG + ТЕКСТ)
# ==============================================================================

def parse_telegram_text_schedule(msg_text: str) -> dict[str, list[int]] | None:
    """
    Суворий парсер текстових повідомлень ГПВ із Telegram:
    розпізнає або явне повідомлення про скасування ГПВ на добу,
    або явний перелік щонайменше 6 підчерг (1.1..6.2) із часовими інтервалами.
    """
    if not msg_text:
        return None
    low = msg_text.lower()
    cancel_phrases = (
        "застосовуватись не будуть",
        "застосовуватися не будуть",
        "відключень не планується",
        "графіки погодинного відключення скасовано",
    )
    if any(p in low for p in cancel_phrases):
        return empty_queues()

    parsed = empty_queues()
    matched_queues: set[str] = set()
    for line in msg_text.splitlines():
        q_match = re.match(r"^\s*(?:підчерга|черга|група)?\s*([1-6][._-][1-2])\s*[:\-–—]\s*(.+)$", line, flags=re.IGNORECASE)
        if not q_match:
            continue
        q_code = normalize_queue_key(q_match.group(1))
        if not q_code:
            continue
        rest = q_match.group(2)
        intervals = re.findall(r"(\d{1,2})[:.](\d{2})\s*[-–—]\s*(\d{1,2})[:.](\d{2})", rest)
        if intervals:
            for sh, sm, eh, em in intervals:
                apply_time_range(parsed[q_code], int(sh), int(sm), int(eh), int(em), 1)
            matched_queues.add(q_code)
        elif any(tok in rest.lower() for tok in ("без відключен", "не вимика", "світло буде")):
            matched_queues.add(q_code)

    return parsed if len(matched_queues) >= 6 else None


def fetch_from_telegram_candidate(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
    now: datetime,
) -> SourceCandidate:
    source_name = "Telegram (t.me/s/energy_volyn_official)"
    cand = SourceCandidate(name=source_name, priority=10, status="не перевірено")

    try:
        resp = session.get(with_cache_buster(TELEGRAM_PUBLIC_URL), headers=HEADERS, timeout=20)
        if resp.status_code != 200:
            cand.status = f"HTTP {resp.status_code}"
            log_source_candidate(cand)
            return cand

        soup = BeautifulSoup(resp.text, "html.parser")
        messages = soup.select(".tgme_widget_message_wrap")
        schedule_keywords = ("гпв", "графік", "погодинн", "відключен", "підчерг", "черг")

        latest_post_dt: datetime | None = None
        updates_found: list[tuple[datetime, str]] = []

        for msg in reversed(messages[-20:]):
            post_dt: datetime | None = None
            time_el = msg.select_one("time[datetime]")
            if time_el and time_el.get("datetime"):
                try:
                    post_dt = datetime.fromisoformat(time_el["datetime"].replace("Z", "+00:00")).astimezone(KYIV_TZ)
                    if latest_post_dt is None or post_dt > latest_post_dt:
                        latest_post_dt = post_dt
                except Exception:
                    post_dt = None

            # Ігноруємо архівні пости старше 7 діб (захист від постів попередніх років без року в тексті)
            if post_dt is not None and (now - post_dt) > timedelta(days=7):
                continue

            text_el = msg.select_one(".tgme_widget_message_text")
            msg_text = text_el.get_text("\n", strip=True) if text_el else ""
            low_text = msg_text.lower()

            if msg_text and not any(kw in low_text for kw in schedule_keywords):
                continue

            ref_year = post_dt.year if post_dt else now.year
            msg_date = extract_date_from_text(msg_text, default_year=ref_year)
            if msg_date and post_dt and post_dt.month == 12 and msg_date.endswith("-01-01") and str(ref_year + 1) not in msg_text:
                msg_date = f"{ref_year + 1}-01-01"

            if not msg_date and post_dt:
                if "завтра" in low_text:
                    msg_date = (post_dt + timedelta(days=1)).strftime("%Y-%m-%d")
                elif "сьогодні" in low_text:
                    msg_date = post_dt.strftime("%Y-%m-%d")

            if msg_date not in (today_date, tomorrow_date):
                continue

            post_cmp_dt = post_dt.replace(second=0, microsecond=0) if post_dt else None
            post_lbl = post_cmp_dt.strftime("%d.%m.%Y %H:%M") if post_cmp_dt else None

            day_parsed: dict[str, list[int]] | None = None
            photo_urls = re.findall(r"url\(['\"]?(https?://[^'\"\)]+)['\"]?\)", str(msg))
            for p_url in photo_urls:
                if any(tok in p_url.lower() for tok in ("avatar", "emoji", "sticker")):
                    continue
                try:
                    img_r = session.get(with_cache_buster(p_url), headers=HEADERS, timeout=20)
                    if img_r.status_code != 200 or len(img_r.content) < 15000:
                        continue
                    parsed_png = parse_volyn_png_bytes(img_r.content)
                    if not parsed_png:
                        continue
                    day_parsed = parsed_png
                    cand.images.append({"title": f"Telegram ГПВ ({msg_date})", "url": p_url})
                    break
                except Exception:
                    pass

            if day_parsed is None:
                day_parsed = parse_telegram_text_schedule(msg_text)

            if day_parsed is not None:
                if msg_date == today_date and cand.today_queues is None:
                    cand.today_queues = day_parsed
                    cand.today_update_dt = post_cmp_dt
                    cand.today_update_label = post_lbl
                    if post_cmp_dt and post_lbl:
                        updates_found.append((post_cmp_dt, post_lbl))
                elif msg_date == tomorrow_date and cand.tomorrow_queues is None:
                    cand.tomorrow_queues = day_parsed
                    cand.tomorrow_update_dt = post_cmp_dt
                    cand.tomorrow_update_label = post_lbl
                    if post_cmp_dt and post_lbl:
                        updates_found.append((post_cmp_dt, post_lbl))

            if cand.today_queues is not None and cand.tomorrow_queues is not None:
                break

        if updates_found:
            updates_found.sort(key=lambda x: x[0])
            cand.update_dt, cand.update_label = updates_found[-1]
            cand.status = "HTTP 200"
        else:
            last_seen = f", останній пост {latest_post_dt.strftime('%d.%m.%Y')}" if latest_post_dt else ""
            cand.status = f"HTTP 200 (немає актуальних постів ГПВ{last_seen})"
        cand.images = cand.images[:4]
    except Exception as exc:
        cand.status = f"ПОМИЛКА ({type(exc).__name__}: {exc})"

    log_source_candidate(cand)
    return cand


# ==============================================================================
# ЗБЕРЕЖЕННЯ РЕЗУЛЬТАТУ
# ==============================================================================

def load_existing() -> dict[str, Any] | None:
    if not OUTPUT_PATH.exists():
        return None
    try:
        return json.loads(OUTPUT_PATH.read_text(encoding="utf-8"))
    except Exception:
        return None


def payload_fingerprint(data: dict[str, Any]) -> str:
    core = {
        "official_images": data.get("official_images", []),
        "days": data.get("days", {}),
        "status_message": data.get("status_message", ""),
    }
    raw = json.dumps(core, sort_keys=True, ensure_ascii=False)
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()



# ==============================================================================
# ОПЦІОНАЛЬНІ PUSH-СПОВІЩЕННЯ ДЛЯ iOS (ntfy.sh та/або Telegram-бот)
# Працюють лише якщо в GitHub Variables/Secrets задано NTFY_TOPIC або TELEGRAM_BOT_TOKEN
# ==============================================================================

NOTIFY_STATE_PATH = Path(__file__).resolve().parent.parent / "data" / "notify_state.json"


def _slots_to_intervals_str(slots: list[int]) -> str:
    parts: list[str] = []
    i = 0
    while i < 48:
        st = slots[i] if i < len(slots) else 0
        if st != 0:
            s = i
            while i < 48 and (slots[i] if i < len(slots) else 0) == st:
                i += 1
            sh, sm = divmod(s * 30, 60)
            eh, em = divmod(i * 30, 60)
            tag = " (можл.)" if st == 2 else ""
            parts.append(f"{sh:02d}:{sm:02d}–{eh:02d}:{em:02d}{tag}")
        else:
            i += 1
    return ", ".join(parts) if parts else "без відключень"


def _is_quiet_hour(now: datetime, quiet_spec: str) -> bool:
    s = (quiet_spec or "").strip().lower()
    if not s or s in ("off", "none", "false", "0"):
        return False
    m = re.match(r"^(\d{1,2})\s*[-–]\s*(\d{1,2})$", s)
    if not m:
        return False
    start_h, end_h = int(m.group(1)) % 24, int(m.group(2)) % 24
    if start_h == end_h:
        return False
    h = now.hour
    return (h >= start_h or h < end_h) if start_h > end_h else (start_h <= h < end_h)


def _parse_watched_queues(raw: str) -> list[tuple[str, str]]:
    items: list[tuple[str, str]] = []
    for token in (raw or "").split(","):
        t = token.strip()
        if not t:
            continue
        if ":" in t:
            code, label = t.split(":", 1)
            code = normalize_queue_key(code) or code.strip()
            label = label.strip() or f"Черга {code}"
        else:
            code = normalize_queue_key(t) or t
            label = f"Черга {code}"
        if code in SUBQUEUES:
            items.append((code, label))
    return items or [("3.2", "Дім")]


def _send_push(
    session: requests.Session,
    title: str,
    body: str,
    priority: int = 3,
    tags: list[str] | None = None,
) -> None:
    ntfy_topic = os.environ.get("NTFY_TOPIC", "").strip()
    pwa_url = os.environ.get("PWA_URL", "https://arshylikbogdan-max.github.io/volyn-svytlo/").strip()

    if ntfy_topic:
        try:
            payload = {
                "topic": ntfy_topic,
                "title": title,
                "message": body,
                "priority": priority,
                "tags": tags or ["zap"],
                "click": pwa_url,
            }
            r = session.post("https://ntfy.sh", json=payload, timeout=15)
            print(f"[INFO] Push ntfy -> HTTP {r.status_code} ({title})")
        except Exception as exc:
            print(f"[WARN] Помилка відправки ntfy: {exc}")

    tg_token = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
    tg_chat = os.environ.get("TELEGRAM_CHAT_ID", "").strip()
    if tg_token and tg_chat:
        try:
            r = session.post(
                f"https://api.telegram.org/bot{tg_token}/sendMessage",
                json={"chat_id": tg_chat, "text": f"{title}\n{body}"},
                timeout=15,
            )
            print(f"[INFO] Push Telegram -> HTTP {r.status_code} ({title})")
        except Exception as exc:
            print(f"[WARN] Помилка відправки Telegram: {exc}")


def run_ios_notifications(
    session: requests.Session,
    now: datetime,
    existing: dict[str, Any] | None,
    result: dict[str, Any],
) -> None:
    ntfy_topic = os.environ.get("NTFY_TOPIC", "").strip()
    tg_token = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
    tg_chat = os.environ.get("TELEGRAM_CHAT_ID", "").strip()
    if not ntfy_topic and not (tg_token and tg_chat):
        return

    quiet_spec = os.environ.get("QUIET_HOURS", "23-7")
    if _is_quiet_hour(now, quiet_spec):
        print(f"[INFO] Тихі години ({quiet_spec}) — push-сповіщення пропущено.")
        return

    watched = _parse_watched_queues(os.environ.get("NOTIFY_QUEUES", "3.2:Дім,5.1:Школа"))
    try:
        lead_min = max(15, min(90, int(os.environ.get("NOTIFY_LEAD_MINUTES", "30"))))
    except ValueError:
        lead_min = 30

    state: dict[str, Any] = {"sent": []}
    if NOTIFY_STATE_PATH.exists():
        try:
            state = json.loads(NOTIFY_STATE_PATH.read_text(encoding="utf-8"))
        except Exception:
            state = {"sent": []}
    sent_set: set[str] = set(state.get("sent", []))
    today_date = result["days"]["today"]["date"]
    tomorrow_date = result["days"]["tomorrow"]["date"]
    state_changed = False

    # 1. Сповіщення про зміну графіка (Було / Стало)
    if existing and isinstance(existing.get("days"), dict):
        diff_lines: list[str] = []
        for day_key, day_ua in (("today", "сьогодні"), ("tomorrow", "завтра")):
            new_day = result["days"][day_key]
            old_day = existing["days"].get(day_key, {})
            if not new_day.get("available"):
                continue
            if not old_day.get("available") or old_day.get("date") != new_day.get("date"):
                if day_key == "tomorrow":
                    summary = "\n".join(
                        f"• {lbl} ({code}): {_slots_to_intervals_str(new_day['queues'].get(code, empty_slots()))}"
                        for code, lbl in watched
                    )
                    diff_lines.append(f"З'явився графік на завтра ({new_day['date']}):\n{summary}")
                continue
            for code, lbl in watched:
                old_s = old_day.get("queues", {}).get(code, empty_slots())
                new_s = new_day.get("queues", {}).get(code, empty_slots())
                if old_s != new_s:
                    diff_lines.append(
                        f"{lbl} ({code}) на {day_ua}:\n"
                        f"Було: {_slots_to_intervals_str(old_s)}\n"
                        f"Стало: {_slots_to_intervals_str(new_s)}"
                    )
        if diff_lines:
            diff_body = "\n\n".join(diff_lines)
            diff_key = f"diff:{today_date}:{hashlib.sha256(diff_body.encode()).hexdigest()[:10]}"
            if diff_key not in sent_set:
                _send_push(session, "🔄 Графік відключень оновлено", diff_body, priority=4, tags=["arrows_counterclockwise"])
                sent_set.add(diff_key)
                state_changed = True

    # 2. Попередження за 15..lead_min хв до вимкнення / увімкнення
    today_day = result["days"]["today"]
    tom_day = result["days"]["tomorrow"]
    if today_day.get("available"):
        midnight = now.replace(hour=0, minute=0, second=0, microsecond=0)
        for code, lbl in watched:
            combined = list(today_day["queues"].get(code, empty_slots()))
            if tom_day.get("available"):
                combined.extend(tom_day["queues"].get(code, empty_slots()))
            for slot in range(1, len(combined)):
                prev_st = combined[slot - 1]
                curr_st = combined[slot]
                if prev_st == curr_st:
                    continue
                is_going_off = (prev_st == 0 and curr_st in (1, 2))
                is_going_on = (prev_st in (1, 2) and curr_st == 0)
                if not is_going_off and not is_going_on:
                    continue
                event_dt = midnight + timedelta(minutes=slot * 30)
                mins_until = (event_dt - now).total_seconds() / 60.0
                if 5.0 <= mins_until <= (lead_min + 5.0):
                    ev_time = event_dt.strftime("%H:%M")
                    ev_date = event_dt.strftime("%Y-%m-%d")
                    kind = "off" if is_going_off else "on"
                    alert_key = f"{kind}:{ev_date}:{code}:{ev_time}"
                    if alert_key in sent_set:
                        continue
                    if is_going_off:
                        word = "можливе відключення" if curr_st == 2 else "відключення"
                        title = f"⚡ {lbl} ({code}): {word} о {ev_time}"
                        body = f"Через ~{int(round(mins_until))} хв. Встигніть зарядити пристрої та зберегти справи."
                        _send_push(session, title, body, priority=4, tags=["zap"])
                    else:
                        title = f"💡 {lbl} ({code}): світло о {ev_time}"
                        body = f"Відновлення електропостачання через ~{int(round(mins_until))} хв."
                        _send_push(session, title, body, priority=3, tags=["bulb"])
                    sent_set.add(alert_key)
                    state_changed = True

    if state_changed:
        # Залишаємо ключі тільки за сьогодні/завтра
        pruned = sorted([k for k in sent_set if today_date in k or tomorrow_date in k])
        NOTIFY_STATE_PATH.parent.mkdir(parents=True, exist_ok=True)
        NOTIFY_STATE_PATH.write_text(
            json.dumps({"updated_at": now.isoformat(timespec="seconds"), "sent": pruned}, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )


def _candidate_rank(cand: SourceCandidate, for_tomorrow: bool = False) -> tuple[int, float, int]:
    dt = (cand.tomorrow_update_dt if for_tomorrow else cand.today_update_dt) or cand.update_dt
    return (
        1 if dt is not None else 0,
        dt.timestamp() if dt is not None else 0.0,
        cand.priority,
    )


def main() -> None:
    now = datetime.now(KYIV_TZ)
    today_date = now.strftime("%Y-%m-%d")
    tomorrow_date = (now + timedelta(days=1)).strftime("%Y-%m-%d")
    print(f"[INFO] Запуск парсера v6: {now.isoformat(timespec='seconds')} (сьогодні={today_date}, завтра={tomorrow_date})")

    existing = load_existing()
    session = requests.Session()

    # Опитуємо УСІ доступні джерела без ранньої зупинки
    official_cand = fetch_from_official_api(session, today_date, tomorrow_date, now)
    json_cands = fetch_all_direct_json(session, today_date, tomorrow_date, now)
    tg_cand = fetch_from_telegram_candidate(session, today_date, tomorrow_date, now)

    all_candidates: list[SourceCandidate] = [official_cand, *json_cands, tg_cand]

    today_queues: dict[str, list[int]] | None = None
    tomorrow_queues: dict[str, list[int]] | None = None
    official_images: list[dict[str, str]] = []
    sources: list[str] = []
    winning_updates: list[tuple[float, str]] = []

    valid_today = [c for c in all_candidates if c.today_queues is not None]
    best_today: SourceCandidate | None = None
    if valid_today:
        best_today = max(valid_today, key=lambda c: _candidate_rank(c, for_tomorrow=False))
        today_queues = best_today.today_queues
        sources.append(best_today.name)
        t_dt = best_today.today_update_dt or best_today.update_dt
        t_lbl = best_today.today_update_label or best_today.update_label
        if t_lbl:
            winning_updates.append((t_dt.timestamp() if t_dt else 0.0, t_lbl))
        print(
            f"[WINNER] Сьогодні ({today_date}): перемогло найсвіжіше джерело «{best_today.name}» | "
            f"update={t_lbl or 'невідомо'} | години=[{summarize_hours(today_queues)}]"
        )
    else:
        print(f"[WINNER] Сьогодні ({today_date}): жодне живе джерело не повернуло графік.")

    valid_tomorrow = [c for c in all_candidates if c.tomorrow_queues is not None]
    best_tomorrow: SourceCandidate | None = None
    if valid_tomorrow:
        best_tomorrow = max(valid_tomorrow, key=lambda c: _candidate_rank(c, for_tomorrow=True))
        tomorrow_queues = best_tomorrow.tomorrow_queues
        if best_tomorrow.name not in sources:
            sources.append(best_tomorrow.name)
        tm_dt = best_tomorrow.tomorrow_update_dt or best_tomorrow.update_dt
        tm_lbl = best_tomorrow.tomorrow_update_label or best_tomorrow.update_label
        if tm_lbl:
            winning_updates.append((tm_dt.timestamp() if tm_dt else 0.0, tm_lbl))
        print(
            f"[WINNER] Завтра ({tomorrow_date}): перемогло найсвіжіше джерело «{best_tomorrow.name}» | "
            f"update={tm_lbl or 'невідомо'} | години=[{summarize_hours(tomorrow_queues)}]"
        )
    else:
        print(f"[WINNER] Завтра ({tomorrow_date}): графік ще не опубліковано в жодному джерелі.")

    source_update: str | None = None
    if winning_updates:
        winning_updates.sort(key=lambda x: x[0])
        source_update = winning_updates[-1][1]

    # Кеш за ту саму дату, якщо всі живі джерела тимчасово недоступні
    existing_days = (existing or {}).get("days", {})
    if today_queues is None:
        prev_today = existing_days.get("today", {})
        if prev_today.get("date") == today_date and prev_today.get("available"):
            today_queues = prev_today.get("queues")
            print(f"[INFO] Використано локальний кеш за сьогодні ({today_date}).")
        elif (
            existing_days.get("tomorrow", {}).get("date") == today_date
            and existing_days.get("tomorrow", {}).get("available")
        ):
            today_queues = existing_days["tomorrow"].get("queues")
            print(f"[INFO] Перенесено вчорашній кеш завтрашнього дня на сьогодні ({today_date}).")

    if tomorrow_queues is None:
        prev_tomorrow = existing_days.get("tomorrow", {})
        if prev_tomorrow.get("date") == tomorrow_date and prev_tomorrow.get("available"):
            tomorrow_queues = prev_tomorrow.get("queues")
            print(f"[INFO] Використано локальний кеш за завтра ({tomorrow_date}).")

    if today_queues is not None:
        status_msg = "Дані актуальні"
        if source_update:
            status_msg = f"Оновлено: {source_update}"
        elif existing and isinstance(existing.get("status_message"), str) and existing["status_message"].startswith("Оновлено:"):
            status_msg = existing["status_message"]
    else:
        status_msg = "Очікується публікація графіка Волиньобленерго"

    # Вибір офіційних зображень: пріоритет оригінальним PNG з api-voe-poweron.inneti.net
    if official_cand.images:
        official_images.extend(official_cand.images)
    elif tg_cand.images:
        official_images.extend(tg_cand.images)
    else:
        prev_imgs = (existing or {}).get("official_images", [])
        if (
            existing
            and existing_days.get("today", {}).get("date") == today_date
            and existing.get("status_message") == status_msg
            and any(OFFICIAL_API_BASE_URL in str(im.get("url", "")) for im in prev_imgs if isinstance(im, dict))
        ):
            official_images = list(prev_imgs)
        else:
            direct_imgs = fetch_direct_images(
                session,
                include_today=today_queues is not None,
                include_tomorrow=tomorrow_queues is not None,
            )
            if direct_imgs:
                official_images.extend(direct_imgs)

    if not official_images and existing:
        official_images = existing.get("official_images", [])

    print(
        f"[INFO] Підсумок: сьогодні=[{summarize_hours(today_queues)}], "
        f"завтра=[{summarize_hours(tomorrow_queues)}], картинок={len(official_images)}"
    )

    result: dict[str, Any] = {
        "region": "Волинська область",
        "operator": "ПрАТ «Волиньобленерго»",
        "source_url": OFFICIAL_PAGE_DISPLAY_URL,
        "data_source": " + ".join(dict.fromkeys(sources)) if sources else (
            (existing or {}).get("data_source") or "energy.volyn.ua"
        ),
        "updated_at": now.isoformat(timespec="seconds"),
        "status_message": status_msg,
        "official_images": official_images[:4],
        "subqueues": SUBQUEUES,
        "days": {
            "today": {
                "date": today_date,
                "label": "Сьогодні",
                "available": today_queues is not None,
                "queues": today_queues if today_queues is not None else empty_queues(),
            },
            "tomorrow": {
                "date": tomorrow_date,
                "label": "Завтра",
                "available": tomorrow_queues is not None,
                "queues": tomorrow_queues if tomorrow_queues is not None else empty_queues(),
            },
        },
    }

    run_ios_notifications(session, now, existing, result)

    OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    if existing and payload_fingerprint(existing) == payload_fingerprint(result):
        print("[INFO] Змін у графіку немає — файл data/schedule.json залишено без змін.")
        return

    OUTPUT_PATH.write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    print(f"[INFO] Збережено оновлений графік у {OUTPUT_PATH}")


if __name__ == "__main__":
    main()
