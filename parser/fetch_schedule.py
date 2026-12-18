#!/usr/bin/env python3
"""
Авто-парсер графіків відключень ПрАТ «Волиньобленерго».
1. Читає офіційну сторінку energy.volyn.ua та знаходить PNG/JPG графіки.
2. Розпізнає сітку відключень (12 підчерг x 48 півгодинних слотів)
   напряму з офіційної PNG-картинки Волиньобленерго за кольором клітинок.
3. Має резервне підвантаження зі структурованих JSON-дзеркал.
4. Зберігає результат у data/schedule.json.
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

SUBQUEUES = [
    "1.1", "1.2",
    "2.1", "2.2",
    "3.1", "3.2",
    "4.1", "4.2",
    "5.1", "5.2",
    "6.1", "6.2",
]

JSON_MIRRORS = [
    "https://raw.githubusercontent.com/Baskerville42/outage-data-ua/main/data/volynoblenergo.json",
    "https://raw.githubusercontent.com/Baskerville42/outage-data-ua/main/data/Volynoblenergo.json",
]

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
    "Accept-Language": "uk-UA,uk;q=0.9,en;q=0.5",
    "Referer": "https://energy.volyn.ua/",
}

OUTPUT_PATH = Path(__file__).resolve().parent.parent / "data" / "schedule.json"


def empty_slots() -> list[int]:
    return [0] * 48


def empty_queues() -> dict[str, list[int]]:
    return {q: empty_slots() for q in SUBQUEUES}


def normalize_queue_key(raw_key: str) -> str | None:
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
        print(f"[INFO] Знайдено замало табличних блоків у PNG ({len(blocks)})")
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


def scrape_official_images(session: requests.Session) -> list[dict[str, str]]:
    images: list[dict[str, str]] = []
    seen_urls: set[str] = set()
    ignore_tokens = (
        "logo", "icon", "sprite", "viber", "telegram", "facebook",
        "instagram", "youtube", "flag", "avatar", "banner", "favicon",
    )

    try:
        resp = session.get(OFFICIAL_PAGE_URL, headers=HEADERS, timeout=25)
        print(f"[INFO] energy.volyn.ua HTTP {resp.status_code} ({len(resp.text)} байт)")
        resp.raise_for_status()
        html = resp.text
        soup = BeautifulSoup(html, "html.parser")

        candidates: list[tuple[str, str]] = []
        for img in soup.find_all("img"):
            for attr in ("src", "data-src", "data-lazy-src"):
                val = img.get(attr)
                if val:
                    candidates.append((val, (img.get("alt") or img.get("title") or "").strip()))
        for link in soup.find_all("a", href=True):
            href = link["href"]
            if re.search(r"\.(png|jpe?g|webp)(\?.*)?$", href, re.IGNORECASE):
                candidates.append((href, link.get_text(" ", strip=True)))

        unescaped = html.replace("\\/", "/")
        for match in re.findall(
            r"(?:https?://[^\s\"'<>]+|/[^\s\"'<>]+)\.(?:png|jpe?g|webp)(?:\?[^\s\"'<>]*)?",
            unescaped,
            re.IGNORECASE,
        ):
            candidates.append((match, ""))

        api_urls = set(
            re.findall(
                r"https?://[^\s\"'<>]*(?:poweron|inneti|gpv|hrafik|grafik)[^\s\"'<>]*",
                unescaped,
                re.IGNORECASE,
            )
        )
        for api_url in list(api_urls)[:5]:
            if re.search(r"\.(png|jpe?g|webp|css|js)(\?|$)", api_url, re.IGNORECASE):
                continue
            try:
                api_resp = session.get(api_url, headers=HEADERS, timeout=15)
                if api_resp.status_code == 200:
                    api_text = api_resp.text.replace("\\/", "/")
                    for m in re.findall(
                        r"https?://[^\s\"'<>]+\.(?:png|jpe?g|webp)(?:\?[^\s\"'<>]*)?",
                        api_text,
                        re.IGNORECASE,
                    ):
                        candidates.append((m, ""))
            except Exception:
                pass

        priority_keywords = ("gpv", "grafik", "hrafik", "poweron", "inneti", "upload", "media", "storage", "schedule", "files")

        for only_priority in (True, False):
            for raw_url, title in candidates:
                full_url = urljoin(OFFICIAL_PAGE_URL, raw_url.strip())
                low = full_url.lower()
                if full_url in seen_urls:
                    continue
                if any(tok in low for tok in ignore_tokens):
                    continue
                if not re.search(r"\.(png|jpe?g|webp)(\?|$)", low):
                    continue
                if only_priority and not any(k in low for k in priority_keywords):
                    continue
                seen_urls.add(full_url)
                images.append({
                    "title": title or f"Офіційний графік #{len(images) + 1}",
                    "url": full_url,
                })
            if images and only_priority:
                break

        print(f"[INFO] Знайдено {len(images)} зображень-кандидатів на energy.volyn.ua")
        for im in images[:6]:
            print(f"       -> {im['url']}")
    except Exception as exc:
        print(f"[WARN] Помилка читання energy.volyn.ua: {exc}")

    return images[:6]


def parse_images_to_schedules(
    session: requests.Session,
    images: list[dict[str, str]],
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, list[dict[str, str]]]:
    today_q: dict[str, list[int]] | None = None
    tomorrow_q: dict[str, list[int]] | None = None
    valid_images: list[dict[str, str]] = []
    undated_parsed: list[tuple[dict[str, str], dict[str, list[int]]]] = []

    for img_meta in images:
        url = img_meta["url"]
        try:
            r = session.get(url, headers=HEADERS, timeout=25)
            if r.status_code != 200 or len(r.content) < 5000:
                continue
            parsed = parse_volyn_png_bytes(r.content)
            if not parsed:
                continue

            valid_images.append(img_meta)
            img_date = extract_date_from_text(url) or extract_date_from_text(img_meta.get("title", ""))
            print(f"[INFO] Успішно розпізнано таблицю з PNG ({url}), дата={img_date}")

            if img_date == today_date and today_q is None:
                today_q = parsed
            elif img_date == tomorrow_date and tomorrow_q is None:
                tomorrow_q = parsed
            else:
                undated_parsed.append((img_meta, parsed))
        except Exception as exc:
            print(f"[WARN] Не вдалося обробити зображення {url}: {exc}")

    for _, parsed in undated_parsed:
        if today_q is None:
            today_q = parsed
        elif tomorrow_q is None:
            tomorrow_q = parsed

    return today_q, tomorrow_q, (valid_images if valid_images else images[:4])


def map_hour_status_to_half_hours(status: Any) -> tuple[int, int]:
    if isinstance(status, (int, float)):
        val = int(status)
        return (val, val) if val in (0, 1, 2) else (0, 0)
    s = str(status).strip().lower()
    return {
        "yes": (0, 0), "on": (0, 0),
        "no": (1, 1), "off": (1, 1), "definite": (1, 1),
        "first": (1, 0), "second": (0, 1),
        "maybe": (2, 2), "possible": (2, 2),
        "mfirst": (2, 0), "msecond": (0, 2),
    }.get(s, (0, 0))


def parse_baskerville_json(
    payload: dict[str, Any],
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str | None]:
    fact = payload.get("fact")
    if not isinstance(fact, dict):
        return None, None, None
    data_by_ts = fact.get("data")
    if not isinstance(data_by_ts, dict):
        return None, None, None

    update_label = fact.get("update")
    today_q: dict[str, list[int]] | None = None
    tomorrow_q: dict[str, list[int]] | None = None

    for ts_str, queues_obj in data_by_ts.items():
        if not isinstance(queues_obj, dict):
            continue
        try:
            day_str = datetime.fromtimestamp(int(ts_str), tz=KYIV_TZ).strftime("%Y-%m-%d")
        except Exception:
            continue
        if day_str not in (today_date, tomorrow_date):
            continue

        parsed_day = empty_queues()
        has_any = False
        for raw_q, hours_map in queues_obj.items():
            q_code = normalize_queue_key(raw_q)
            if not q_code or not isinstance(hours_map, dict):
                continue
            hour_keys = [int(hk) for hk in hours_map.keys() if str(hk).isdigit()]
            if not hour_keys:
                continue
            one_based = (0 not in hour_keys and min(hour_keys) >= 1)
            slots = empty_slots()
            for hk, status_val in hours_map.items():
                if not str(hk).isdigit():
                    continue
                hour_idx = (int(hk) - 1) if one_based else int(hk)
                if 0 <= hour_idx <= 23:
                    a, b = map_hour_status_to_half_hours(status_val)
                    slots[hour_idx * 2] = a
                    slots[hour_idx * 2 + 1] = b
                    has_any = True
            parsed_day[q_code] = slots

        if has_any:
            if day_str == today_date:
                today_q = parsed_day
            elif day_str == tomorrow_date:
                tomorrow_q = parsed_day

    return today_q, tomorrow_q, str(update_label) if update_label else None


def fetch_structured_mirrors(
    session: requests.Session,
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str | None]:
    for url in JSON_MIRRORS:
        try:
            resp = session.get(url, headers=HEADERS, timeout=20)
            if resp.status_code != 200:
                continue
            tq, tmq, upd = parse_baskerville_json(resp.json(), today_date, tomorrow_date)
            if tq or tmq:
                print(f"[INFO] Отримано дані з дзеркала {url}")
                return tq, tmq, upd
        except Exception as exc:
            print(f"[WARN] Дзеркало {url} недоступне: {exc}")
    return None, None, None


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


def main() -> None:
    now = datetime.now(KYIV_TZ)
    today_date = now.strftime("%Y-%m-%d")
    tomorrow_date = (now + timedelta(days=1)).strftime("%Y-%m-%d")
    print(f"[INFO] Запуск парсера: {now.isoformat(timespec='seconds')} (сьогодні={today_date}, завтра={tomorrow_date})")

    existing = load_existing()
    session = requests.Session()

    raw_images = scrape_official_images(session)
    png_today, png_tomorrow, final_images = parse_images_to_schedules(
        session, raw_images, today_date, tomorrow_date
    )

    mirror_today = mirror_tomorrow = None
    mirror_update = None
    if png_today is None or png_tomorrow is None:
        mirror_today, mirror_tomorrow, mirror_update = fetch_structured_mirrors(
            session, today_date, tomorrow_date
        )

    today_queues = png_today or mirror_today
    tomorrow_queues = png_tomorrow or mirror_tomorrow

    sources: list[str] = []
    if png_today or png_tomorrow:
        sources.append("energy.volyn.ua (PNG-графік)")
    elif final_images:
        sources.append("energy.volyn.ua")
    if (mirror_today and not png_today) or (mirror_tomorrow and not png_tomorrow):
        sources.append("outage-data-ua")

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

    if not final_images and existing:
        final_images = existing.get("official_images", [])

    if today_queues is not None:
        status_msg = "Дані актуальні"
        if mirror_update and not png_today:
            status_msg = f"Оновлено джерелом: {mirror_update}"
    else:
        status_msg = "Очікується публікація графіка Волиньобленерго"

    result: dict[str, Any] = {
        "region": "Волинська область",
        "operator": "ПрАТ «Волиньобленерго»",
        "source_url": OFFICIAL_PAGE_DISPLAY_URL,
        "data_source": " + ".join(dict.fromkeys(sources)) if sources else "energy.volyn.ua",
        "updated_at": now.isoformat(timespec="seconds"),
        "status_message": status_msg,
        "official_images": final_images,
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
    print(f"[INFO] Збережено оновлений графік у {OUTPUT_PATH} (today_available={today_queues is not None}, tomorrow_available={tomorrow_queues is not None})")


if __name__ == "__main__":
    main()
