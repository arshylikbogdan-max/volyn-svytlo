#!/usr/bin/env python3
"""
Авто-парсер графіків відключень ПрАТ «Волиньобленерго» (v3).
Оминає 403-блокування сайту energy.volyn.ua за допомогою багаторівневих джерел:
1. Офіційний бекенд Волиньобленерго (api-voe-poweron.inneti.net) — JSON + PNG-таблиця.
2. Відкриті GitHub-репозиторії графіків України (oldevnet/eos_ua, yaroslav2901/OE_OUTAGE_DATA).
3. Офіційний Telegram-канал Волиньобленерго (t.me/s/energy_volyn_official) — PNG/текст.
4. Пряма сторінка energy.volyn.ua (як резерв).
"""

from __future__ import annotations

import hashlib
import io
import json
import re
from datetime import datetime, timedelta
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
INNETI_BASE = "https://api-voe-poweron.inneti.net"
TELEGRAM_PUBLIC_URL = "https://t.me/s/energy_volyn_official"

SUBQUEUES = [
    "1.1", "1.2",
    "2.1", "2.2",
    "3.1", "3.2",
    "4.1", "4.2",
    "5.1", "5.2",
    "6.1", "6.2",
]

GITHUB_DATA_REPOS = [
    "oldevnet/eos_ua",
    "yaroslav2901/OE_OUTAGE_DATA",
]

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "application/json, text/html, */*;q=0.8",
    "Accept-Language": "uk-UA,uk;q=0.9,en;q=0.5",
}

OUTPUT_PATH = Path(__file__).resolve().parent.parent / "data" / "schedule.json"


def empty_slots() -> list[int]:
    return [0] * 48


def empty_queues() -> dict[str, list[int]]:
    return {q: empty_slots() for q in SUBQUEUES}


def normalize_queue_key(raw_key: Any) -> str | None:
    match = re.search(r"([1-6])[._-]([1-2])", str(raw_key))
    if match:
        return f"{match.group(1)}.{match.group(2)}"
    return None


def extract_date_from_text(text: str) -> str | None:
    if not text:
        return None
    m1 = re.search(r"(?<!\d)(20\d{2})[._-](\d{2})[._-](\d{2})(?!\d)", text)
    if m1:
        return f"{m1.group(1)}-{m1.group(2)}-{m1.group(3)}"
    m2 = re.search(r"(?<!\d)(\d{2})[._-](\d{2})[._-](20\d{2})(?!\d)", text)
    if m2:
        return f"{m2.group(3)}-{m2.group(2)}-{m2.group(1)}"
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


def parse_text_intervals(text: str) -> dict[str, list[int]] | None:
    """Парсить текстовий опис графіка на кшталт 'Група 3.2: з 08:00 до 10:30, з 17:30 до 20:00'."""
    if not text:
        return None
    found: dict[str, list[int]] = {}
    range_re = re.compile(
        r"(?:з\s*)?(\d{1,2})[:.](\d{2})\s*(?:до|[-–—])\s*(\d{1,2})[:.](\d{2})",
        re.IGNORECASE,
    )
    # Розбиваємо по рядках або згадках груп/підчерг
    lines = re.split(r"[\r\n]+|(?=(?:Група|Черга|Підчерга)\s*[1-6]\.[1-2])", text, flags=re.IGNORECASE)
    for line in lines:
        clean = " ".join(line.split())
        if not clean or len(clean) > 400:
            continue
        q_match = re.search(
            r"(?:груп[аи]|підчерг[аи]|черг[аи])?\s*\b([1-6]\.[1-2])\b",
            clean,
            re.IGNORECASE,
        )
        if not q_match:
            continue
        q_code = q_match.group(1)
        ranges = range_re.findall(clean)
        if ranges:
            slots = found.setdefault(q_code, empty_slots())
            for sh, sm, eh, em in ranges:
                apply_time_range(slots, int(sh), int(sm), int(eh), int(em), 1)
        elif re.search(r"електроенергія\s+є|відключень\s+немає|не\s+відключа", clean, re.IGNORECASE):
            found.setdefault(q_code, empty_slots())

    if len(found) >= 3:
        full = empty_queues()
        full.update(found)
        return full
    return None


# ==============================================================================
# РОЗПІЗНАВАННЯ ОФІЦІЙНОЇ PNG-ТАБЛИЦІ ВОЛИНЬОБЛЕНЕРГО
# ==============================================================================

def _is_table_pixel(r: int, g: int, b: int) -> bool:
    lum = 0.299 * r + 0.587 * g + 0.114 * b
    return lum < 228 and b >= r - 10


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
    try:
        pil_img = Image.open(io.BytesIO(img_bytes)).convert("RGB")
    except Exception as exc:
        print(f"[WARN] Не вдалося відкрити PNG: {exc}")
        return None

    w, h = pil_img.size
    if w < 300 or h < 300:
        return None
    px = pil_img.load()

    step_x = max(1, w // 400)
    row_is_wide: list[bool] = []
    for y in range(h):
        hits = 0
        total = 0
        for x in range(0, w, step_x):
            total += 1
            r, g, b = px[x, y]
            if _is_table_pixel(r, g, b):
                hits += 1
        row_is_wide.append((hits / max(1, total)) > 0.50)

    gap_y = max(6, h // 120)
    min_block_h = max(70, h // 14)
    blocks = _find_runs(row_is_wide, max_gap=gap_y, min_len=min_block_h)
    if len(blocks) < 2:
        return None

    blocks = sorted(sorted(blocks, key=lambda b: b[1] - b[0], reverse=True)[:2], key=lambda b: b[0])
    result = empty_queues()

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
            col_fill.append((hits / max(1, samples)) > 0.25)

        x_runs = _find_runs(col_fill, max_gap=max(6, w // 120), min_len=int(w * 0.45))
        if not x_runs:
            return None
        tx0, tx1 = x_runs[0]

        sample_x0 = tx0 + int((tx1 - tx0) * 0.20)
        row_flags: list[bool] = []
        for y in range(by0, by1):
            hits = 0
            samples = 0
            for x in range(sample_x0, tx1, max(1, (tx1 - sample_x0) // 200)):
                samples += 1
                if _is_table_pixel(*px[x, y]):
                    hits += 1
            row_flags.append((hits / max(1, samples)) > 0.45)

        raw_rows = _find_runs(row_flags, max_gap=0, min_len=max(6, (by1 - by0) // 45))
        abs_rows = [(by0 + r0, by0 + r1) for r0, r1 in raw_rows]

        if len(abs_rows) >= 13:
            data_rows = abs_rows[-12:]
        elif len(abs_rows) == 12:
            data_rows = abs_rows
        else:
            header_h = (by1 - by0) / 13.0
            row_h = (by1 - by0 - header_h) / 12.0
            data_rows = [
                (int(by0 + header_h + i * row_h), int(by0 + header_h + (i + 1) * row_h))
                for i in range(12)
            ]

        col_flags: list[bool] = []
        for x in range(tx0, tx1):
            hits = 0
            samples = 0
            for ry0, ry1 in data_rows:
                ymid = (ry0 + ry1) // 2
                samples += 1
                if _is_table_pixel(*px[x, ymid]):
                    hits += 1
            col_flags.append((hits / max(1, samples)) > 0.45)

        raw_cols = _find_runs(col_flags, max_gap=0, min_len=max(4, (tx1 - tx0) // 85))
        abs_cols = [(tx0 + c0, tx0 + c1) for c0, c1 in raw_cols]

        if len(abs_cols) >= 24:
            data_cols = abs_cols[-24:]
        else:
            slots_x0 = tx0 + int((tx1 - tx0) * 0.095)
            cw = (tx1 - slots_x0) / 24.0
            data_cols = [(int(slots_x0 + c * cw), int(slots_x0 + (c + 1) * cw)) for c in range(24)]

        for r_idx, (ry0, ry1) in enumerate(data_rows):
            q_code = SUBQUEUES[r_idx]
            cy0 = ry0 + max(1, (ry1 - ry0) // 4)
            cy1 = max(cy0 + 1, ry1 - max(1, (ry1 - ry0) // 4))
            for c_idx, (cx0, cx1) in enumerate(data_cols):
                sx0 = cx0 + max(1, (cx1 - cx0) // 4)
                sx1 = max(sx0 + 1, cx1 - max(1, (cx1 - cx0) // 4))
                sr = sg = sb = cnt = 0
                for y in range(cy0, cy1, 2):
                    for x in range(sx0, sx1, 2):
                        r, g, b = px[x, y]
                        sr += r
                        sg += g
                        sb += b
                        cnt += 1
                if cnt == 0:
                    continue
                ar, ag, ab = sr / cnt, sg / cnt, sb / cnt
                lum = 0.299 * ar + 0.587 * ag + 0.114 * ab
                is_off = (lum < 155) and (ab - ar > 15)
                result[q_code][half_idx * 24 + c_idx] = 1 if is_off else 0

    return result


# ==============================================================================
# ДЖЕРЕЛО 1: ОФІЦІЙНИЙ API ВОЛИНЬОБЛЕНЕРГО (api-voe-poweron.inneti.net)
# ==============================================================================

def fetch_from_inneti_api(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, list[dict[str, str]], str | None]:
    today_q: dict[str, list[int]] | None = None
    tomorrow_q: dict[str, list[int]] | None = None
    images: list[dict[str, str]] = []
    seen_img_urls: set[str] = set()
    update_str: str | None = None

    endpoints = [
        f"{INNETI_BASE}/api/menus?page=1&type=photo-grafic",
        f"{INNETI_BASE}/api/menus?page=1",
        f"{INNETI_BASE}/api/menus",
    ]

    for url in endpoints:
        try:
            resp = session.get(url, headers=HEADERS, timeout=20)
            print(f"[INFO] inneti API {url} -> HTTP {resp.status_code}")
            if resp.status_code != 200:
                continue
            data = resp.json()
        except Exception as exc:
            print(f"[WARN] inneti API помилка ({url}): {exc}")
            continue

        members = data.get("hydra:member") if isinstance(data, dict) else (data if isinstance(data, list) else [])
        if not isinstance(members, list):
            members = [data] if isinstance(data, dict) else []

        menu_items: list[dict[str, Any]] = []
        for m in members:
            if not isinstance(m, dict):
                continue
            if isinstance(m.get("menuItems"), list):
                menu_items.extend([it for it in m["menuItems"] if isinstance(it, dict)])
            else:
                menu_items.append(m)

        for item in menu_items:
            name = str(item.get("name") or item.get("slug") or "")
            raw_html = str(item.get("rawHtml") or item.get("description") or "")
            plain_text = BeautifulSoup(raw_html, "html.parser").get_text("\n", strip=True) if raw_html else ""
            item_date = (
                extract_date_from_text(plain_text)
                or extract_date_from_text(name)
                or extract_date_from_text(str(item.get("date") or ""))
            )

            # Визначаємо день за назвою пункту меню (Today / Tomorrow)
            low_name = name.lower()
            is_today_item = (item_date == today_date) or ("today" in low_name or "сьогодні" in low_name)
            is_tomorrow_item = (item_date == tomorrow_date) or ("tomorrow" in low_name or "завтра" in low_name)

            # 1. Картинка графіка (imageUrl / rawMobileHtml / media URL)
            for key in ("imageUrl", "image", "imageMobileUrl", "photo"):
                val = item.get(key)
                if isinstance(val, str) and val.strip():
                    full_img = urljoin(INNETI_BASE + "/", val.strip())
                    if full_img not in seen_img_urls:
                        seen_img_urls.add(full_img)
                        title = f"ГПВ ({'Завтра' if is_tomorrow_item else 'Сьогодні'})"
                        if item_date:
                            title = f"ГПВ на {item_date}"
                        images.append({"title": title, "url": full_img})

            # 2. Текстові інтервали з rawHtml (якщо є)
            text_parsed = parse_text_intervals(plain_text)
            if text_parsed:
                if is_tomorrow_item and tomorrow_q is None:
                    tomorrow_q = text_parsed
                    print(f"[INFO] inneti rawHtml -> розпізнано графік на ЗАВТРА ({item_date})")
                elif (is_today_item or today_q is None) and today_q is None:
                    today_q = text_parsed
                    print(f"[INFO] inneti rawHtml -> розпізнано графік на СЬОГОДНІ ({item_date})")

            # 3. Якщо тексту немає, пробуємо розпізнати PNG напряму
            if not text_parsed and images:
                last_img = images[-1]["url"]
                try:
                    img_resp = session.get(last_img, headers=HEADERS, timeout=25)
                    if img_resp.status_code == 200 and len(img_resp.content) > 5000:
                        png_parsed = parse_volyn_png_bytes(img_resp.content)
                        if png_parsed:
                            if is_tomorrow_item and tomorrow_q is None:
                                tomorrow_q = png_parsed
                                print(f"[INFO] inneti PNG -> розпізнано графік на ЗАВТРА ({last_img})")
                            elif today_q is None:
                                today_q = png_parsed
                                print(f"[INFO] inneti PNG -> розпізнано графік на СЬОГОДНІ ({last_img})")
                except Exception as exc:
                    print(f"[WARN] Помилка PNG {last_img}: {exc}")

            upd = item.get("updatedAt") or item.get("createdAt")
            if upd and not update_str:
                update_str = str(upd)

        if today_q or tomorrow_q or images:
            break

    return today_q, tomorrow_q, images[:4], update_str


# ==============================================================================
# ДЖЕРЕЛО 2: ВІДКРИТІ GITHUB-РЕПОЗИТОРІЇ (oldevnet/eos_ua, OE_OUTAGE_DATA)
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
    """Перетворює будь-який формат однієї черги (dict 1..24, list 48/24, список інтервалів) у 48 слотів."""
    # Варіант 1: словник { "1": "yes", "2": "no", ... } або { "00:00": 1, ... }
    if isinstance(val, dict):
        # Перевіряємо вкладені обгортки
        for nested_key in ("hours", "slots", "intervals", "schedule"):
            if nested_key in val:
                res = parse_queue_schedule_value(val[nested_key])
                if res is not None:
                    return res

        numeric_keys = [int(k) for k in val.keys() if str(k).isdigit()]
        if numeric_keys:
            slots = empty_slots()
            if max(numeric_keys) > 24:
                # Півгодинні індекси 0..47 або 1..48
                one_based = (0 not in numeric_keys and min(numeric_keys) >= 1)
                for k, st in val.items():
                    if not str(k).isdigit():
                        continue
                    idx = (int(k) - 1) if one_based else int(k)
                    if 0 <= idx < 48:
                        slots[idx] = map_status_to_half_hours(st)[0]
                return slots
            else:
                # Годинні індекси 0..23 або 1..24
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

        # Ключі у форматі "08:00" або "08:00-09:00"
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

    # Варіант 2: масив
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
        # Список інтервалів: ["08:00-10:30", ...] або [{"start": "08:00", "end": "10:30"}]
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
                    # Якщо в хвилинах (0..1440) або годинах (0..24)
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


def parse_generic_schedule_json(
    payload: Any,
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str | None]:
    """Універсальний парсер для форматів Baskerville / OE_OUTAGE_DATA / eos_ua."""
    if not isinstance(payload, dict):
        return None, None, None

    today_q: dict[str, list[int]] | None = None
    tomorrow_q: dict[str, list[int]] | None = None
    update_label: str | None = None

    for k in ("update", "updated_at", "updatedAt", "lastUpdated", "last_update"):
        if isinstance(payload.get(k), str) and payload[k].strip():
            update_label = payload[k].strip()
            break

    # 1. Формат fact.data (Baskerville42 / OE_OUTAGE_DATA / eos_ua)
    fact = payload.get("fact")
    if isinstance(fact, dict):
        if isinstance(fact.get("update"), str):
            update_label = fact["update"]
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

    # 2. Формат із ключами today / tomorrow або датами у верхніх рівнях / schedules / days / data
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


def fetch_from_github_repos(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str, str | None]:
    for repo in GITHUB_DATA_REPOS:
        for branch in ("main", "master"):
            tree_url = f"https://api.github.com/repos/{repo}/git/trees/{branch}?recursive=1"
            try:
                r = session.get(tree_url, headers=HEADERS, timeout=20)
                if r.status_code != 200:
                    continue
                tree = r.json().get("tree", [])
                json_paths = [
                    item["path"]
                    for item in tree
                    if isinstance(item, dict)
                    and str(item.get("path", "")).lower().endswith(".json")
                    and any(tok in str(item.get("path", "")).lower() for tok in ("volyn", "lutsk", "vl_", "/vl."))
                ]
                print(f"[INFO] Репозиторій {repo} ({branch}): знайдено файлів Волині = {json_paths}")

                for rel_path in json_paths:
                    raw_url = f"https://raw.githubusercontent.com/{repo}/{branch}/{rel_path}"
                    try:
                        fr = session.get(raw_url, headers=HEADERS, timeout=20)
                        if fr.status_code != 200:
                            continue
                        payload = fr.json()
                        tq, tmq, upd = parse_generic_schedule_json(payload, today_date, tomorrow_date)
                        if tq or tmq:
                            print(f"[INFO] Успішно отримано графік із {repo}/{rel_path} (today={tq is not None}, tomorrow={tmq is not None})")
                            return tq, tmq, f"{repo} ({rel_path})", upd
                        else:
                            keys_preview = list(payload.keys())[:8] if isinstance(payload, dict) else type(payload).__name__
                            print(f"[INFO] Файл {repo}/{rel_path} прочитано, але дат {today_date}/{tomorrow_date} не знайдено. Ключі: {keys_preview}")
                    except Exception as exc:
                        print(f"[WARN] Помилка читання {raw_url}: {exc}")
                break
            except Exception as exc:
                print(f"[WARN] Помилка GitHub tree {repo}: {exc}")

    return None, None, "", None


# ==============================================================================
# ДЖЕРЕЛО 3: ПУБЛІЧНИЙ TELEGRAM-КАНАЛ ВОЛИНЬОБЛЕНЕРГО
# ==============================================================================

def fetch_from_telegram(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, list[dict[str, str]]]:
    today_q: dict[str, list[int]] | None = None
    tomorrow_q: dict[str, list[int]] | None = None
    images: list[dict[str, str]] = []

    try:
        resp = session.get(TELEGRAM_PUBLIC_URL, headers=HEADERS, timeout=20)
        print(f"[INFO] Telegram {TELEGRAM_PUBLIC_URL} -> HTTP {resp.status_code}")
        if resp.status_code != 200:
            return None, None, []

        soup = BeautifulSoup(resp.text, "html.parser")
        messages = soup.select(".tgme_widget_message_wrap")
        # Проходимо від найновіших повідомлень до старіших
        for msg in reversed(messages[-12:]):
            text_el = msg.select_one(".tgme_widget_message_text")
            msg_text = text_el.get_text("\n", strip=True) if text_el else ""
            msg_date = extract_date_from_text(msg_text)

            # Шукаємо фото в повідомленні (background-image:url('...'))
            photo_urls = re.findall(r"url\(['\"]?(https?://[^'\"\)]+)['\"]?\)", str(msg))
            for p_url in photo_urls:
                if "avatar" in p_url.lower() or "emoji" in p_url.lower():
                    continue
                try:
                    img_r = session.get(p_url, headers=HEADERS, timeout=20)
                    if img_r.status_code != 200 or len(img_r.content) < 8000:
                        continue
                    parsed = parse_volyn_png_bytes(img_r.content)
                    if parsed:
                        title = f"Telegram ГПВ ({msg_date or today_date})"
                        images.append({"title": title, "url": p_url})
                        if msg_date == tomorrow_date and tomorrow_q is None:
                            tomorrow_q = parsed
                            print(f"[INFO] Telegram PNG -> розпізнано ЗАВТРА ({msg_date})")
                        elif today_q is None:
                            today_q = parsed
                            print(f"[INFO] Telegram PNG -> розпізнано СЬОГОДНІ ({msg_date})")
                except Exception:
                    pass

            if today_q and tomorrow_q:
                break
    except Exception as exc:
        print(f"[WARN] Помилка Telegram: {exc}")

    return today_q, tomorrow_q, images[:4]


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


def summarize_hours(queues: dict[str, list[int]] | None) -> str:
    if not queues:
        return "немає"
    parts = [f"{q}={sum(1 for x in queues.get(q, []) if x == 1) * 0.5:g}г" for q in ("1.1", "3.2", "5.1")]
    return ", ".join(parts)


def main() -> None:
    now = datetime.now(KYIV_TZ)
    today_date = now.strftime("%Y-%m-%d")
    tomorrow_date = (now + timedelta(days=1)).strftime("%Y-%m-%d")
    print(f"[INFO] Запуск парсера v3: {now.isoformat(timespec='seconds')} (сьогодні={today_date}, завтра={tomorrow_date})")

    existing = load_existing()
    session = requests.Session()

    today_queues: dict[str, list[int]] | None = None
    tomorrow_queues: dict[str, list[int]] | None = None
    official_images: list[dict[str, str]] = []
    sources: list[str] = []
    source_update: str | None = None

    # 1. Офіційний API Волиньобленерго (inneti.net)
    in_today, in_tomorrow, in_images, in_upd = fetch_from_inneti_api(session, today_date, tomorrow_date)
    if in_images:
        official_images.extend(in_images)
    if in_today:
        today_queues = in_today
        sources.append("Волиньобленерго API")
    if in_tomorrow:
        tomorrow_queues = in_tomorrow
        if "Волиньобленерго API" not in sources:
            sources.append("Волиньобленерго API")
    if in_upd:
        source_update = in_upd

    # 2. Відкриті GitHub-дзеркала (oldevnet/eos_ua, OE_OUTAGE_DATA)
    if today_queues is None or tomorrow_queues is None:
        gh_today, gh_tomorrow, gh_src, gh_upd = fetch_from_github_repos(session, today_date, tomorrow_date)
        if gh_today and today_queues is None:
            today_queues = gh_today
            sources.append(gh_src)
        if gh_tomorrow and tomorrow_queues is None:
            tomorrow_queues = gh_tomorrow
            if gh_src not in sources:
                sources.append(gh_src)
        if gh_upd and not source_update:
            source_update = gh_upd

    # 3. Офіційний Telegram-канал Волиньобленерго (якщо даних ще бракує)
    if today_queues is None or not official_images:
        tg_today, tg_tomorrow, tg_images = fetch_from_telegram(session, today_date, tomorrow_date)
        if tg_images and not official_images:
            official_images.extend(tg_images)
        if tg_today and today_queues is None:
            today_queues = tg_today
            sources.append("Telegram Волиньобленерго")
        if tg_tomorrow and tomorrow_queues is None:
            tomorrow_queues = tg_tomorrow
            if "Telegram Волиньобленерго" not in sources:
                sources.append("Telegram Волиньобленерго")

    # Кеш за ту саму дату, якщо всі джерела тимчасово недоступні
    existing_days = (existing or {}).get("days", {})
    if today_queues is None:
        prev_today = existing_days.get("today", {})
        if prev_today.get("date") == today_date and prev_today.get("available"):
            today_queues = prev_today.get("queues")
        elif (
            existing_days.get("tomorrow", {}).get("date") == today_date
            and existing_days.get("tomorrow", {}).get("available")
        ):
            today_queues = existing_days["tomorrow"].get("queues")

    if tomorrow_queues is None:
        prev_tomorrow = existing_days.get("tomorrow", {})
        if prev_tomorrow.get("date") == tomorrow_date and prev_tomorrow.get("available"):
            tomorrow_queues = prev_tomorrow.get("queues")

    if not official_images and existing:
        official_images = existing.get("official_images", [])

    print(f"[INFO] Підсумок: сьогодні=[{summarize_hours(today_queues)}], завтра=[{summarize_hours(tomorrow_queues)}], картинок={len(official_images)}")

    if today_queues is not None:
        status_msg = "Дані актуальні"
        if source_update:
            status_msg = f"Оновлено: {source_update}"
    else:
        status_msg = "Очікується публікація графіка Волиньобленерго"

    result: dict[str, Any] = {
        "region": "Волинська область",
        "operator": "ПрАТ «Волиньобленерго»",
        "source_url": OFFICIAL_PAGE_DISPLAY_URL,
        "data_source": " + ".join(dict.fromkeys(sources)) if sources else "energy.volyn.ua",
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
