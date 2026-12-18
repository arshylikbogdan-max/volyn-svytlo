#!/usr/bin/env python3
"""
Авто-парсер графіків відключень ПрАТ «Волиньобленерго».
Працює у кілька рівнів для максимальної стабільності:
1. Завантажує офіційну сторінку energy.volyn.ua та дістає прямі посилання
   на офіційні PNG/JPG картинки графіків (і текстові таблиці, якщо є).
2. Підтягує структуровані погодинні/півгодинні дані (підчерги 1.1–6.2)
   із відкритих JSON-дзеркал Волиньобленерго.
3. Зберігає чистий data/schedule.json лише тоді, коли графік або картинки реально змінилися.
"""

from __future__ import annotations

import hashlib
import json
import re
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any
from urllib.parse import urljoin
from zoneinfo import ZoneInfo

import requests
from bs4 import BeautifulSoup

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
        "Mozilla/5.0 (Linux; Android 15; Pixel 10 Pro XL) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Mobile Safari/537.36"
    ),
    "Accept-Language": "uk-UA,uk;q=0.9,en;q=0.5",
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


def map_hour_status_to_half_hours(status: Any) -> tuple[int, int]:
    """
    Повертає пару значень (перші 30 хв, другі 30 хв):
    0 = світло є, 1 = відключення, 2 = можливе відключення.
    """
    if isinstance(status, (int, float)):
        val = int(status)
        if val in (0, 1, 2):
            return (val, val)
        return (0, 0)

    s = str(status).strip().lower()
    mapping = {
        "yes": (0, 0),
        "on": (0, 0),
        "no": (1, 1),
        "off": (1, 1),
        "definite": (1, 1),
        "first": (1, 0),
        "second": (0, 1),
        "maybe": (2, 2),
        "possible": (2, 2),
        "mfirst": (2, 0),
        "msecond": (0, 2),
    }
    return mapping.get(s, (0, 0))


def apply_time_range(slots: list[int], start_h: int, start_m: int, end_h: int, end_m: int, state: int = 1) -> None:
    start_idx = max(0, min(48, start_h * 2 + (1 if start_m >= 30 else 0)))
    end_idx = max(0, min(48, end_h * 2 + (1 if end_m >= 30 else 0)))
    if end_idx == 0 and end_h == 0 and end_m == 0 and start_idx > 0:
        end_idx = 48
    for idx in range(start_idx, end_idx):
        slots[idx] = state


def parse_text_intervals_from_html(soup: BeautifulSoup) -> dict[str, list[int]] | None:
    """Резервний парсинг текстових інтервалів (якщо сайт публікує їх у тексті/таблиці)."""
    found: dict[str, list[int]] = {}
    time_re = re.compile(r"(\d{1,2})[:.](\d{2})\s*[-–—]\s*(\d{1,2})[:.](\d{2})")

    blocks = soup.find_all(["tr", "p", "li", "div"])
    for block in blocks:
        text = " ".join(block.get_text(" ", strip=True).split())
        if len(text) > 300:
            continue
        q_match = re.search(r"(?:підчерг[аи]|черг[аи])?\s*\b([1-6]\.[1-2])\b", text, re.IGNORECASE)
        if not q_match:
            continue
        ranges = time_re.findall(text)
        if not ranges:
            continue
        q_code = q_match.group(1)
        slots = found.setdefault(q_code, empty_slots())
        for sh, sm, eh, em in ranges:
            apply_time_range(slots, int(sh), int(sm), int(eh), int(em), 1)

    if len(found) >= 4:
        full = empty_queues()
        full.update(found)
        return full
    return None


def scrape_official_page() -> tuple[list[dict[str, str]], dict[str, list[int]] | None]:
    """Забирає офіційні зображення графіків і, за наявності, текстові інтервали з energy.volyn.ua."""
    images: list[dict[str, str]] = []
    seen_urls: set[str] = set()
    parsed_queues: dict[str, list[int]] | None = None

    try:
        resp = requests.get(OFFICIAL_PAGE_URL, headers=HEADERS, timeout=20)
        resp.raise_for_status()
        soup = BeautifulSoup(resp.text, "html.parser")

        ignore_tokens = ("logo", "icon", "sprite", "viber", "telegram", "facebook", "instagram", "youtube", "flag", "avatar")

        candidates: list[tuple[str, str]] = []
        for img in soup.find_all("img"):
            src = img.get("src") or img.get("data-src") or ""
            alt = (img.get("alt") or "").strip()
            if src:
                candidates.append((src, alt))
        for link in soup.find_all("a", href=True):
            href = link["href"]
            if re.search(r"\.(png|jpe?g|webp)(\?.*)?$", href, re.IGNORECASE):
                candidates.append((href, link.get_text(" ", strip=True)))

        for match in re.findall(r"https?://[^\s\"'<>]+\.(?:png|jpe?g|webp)(?:\?[^\s\"'<>]*)?", resp.text, re.IGNORECASE):
            candidates.append((match, ""))

        for raw_url, title in candidates:
            full_url = urljoin(OFFICIAL_PAGE_URL, raw_url.strip())
            low = full_url.lower()
            if full_url in seen_urls:
                continue
            if any(tok in low for tok in ignore_tokens):
                continue
            if not re.search(r"\.(png|jpe?g|webp)(\?|$)", low):
                continue
            if any(k in low for k in ("grafik", "hrafik", "gpv", "poweron", "inneti", "upload", "media", "storage", "schedule")):
                seen_urls.add(full_url)
                clean_title = title if title else f"Офіційний графік #{len(images) + 1}"
                images.append({"title": clean_title, "url": full_url})

        if not images:
            for raw_url, title in candidates:
                full_url = urljoin(OFFICIAL_PAGE_URL, raw_url.strip())
                low = full_url.lower()
                if full_url in seen_urls or any(tok in low for tok in ignore_tokens):
                    continue
                if re.search(r"\.(png|jpe?g|webp)(\?|$)", low):
                    seen_urls.add(full_url)
                    images.append({"title": title or f"Графік #{len(images) + 1}", "url": full_url})
                    if len(images) >= 3:
                        break

        parsed_queues = parse_text_intervals_from_html(soup)
    except Exception as exc:
        print(f"[WARN] Не вдалося прочитати офіційну сторінку energy.volyn.ua: {exc}")

    return images[:4], parsed_queues


def parse_baskerville_json(
    payload: dict[str, Any],
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str | None]:
    """
    Парсить стандартну структуру Baskerville42/outage-data-ua:
    fact.data -> { "<unix_midnight_ts>": { "GPV1.1": { "1": "yes", "2": "no", ... } } }
    """
    fact = payload.get("fact")
    if not isinstance(fact, dict):
        return None, None, None

    data_by_ts = fact.get("data")
    if not isinstance(data_by_ts, dict):
        return None, None, None

    update_label = fact.get("update")
    today_queues: dict[str, list[int]] | None = None
    tomorrow_queues: dict[str, list[int]] | None = None

    for ts_str, queues_obj in data_by_ts.items():
        if not isinstance(queues_obj, dict):
            continue
        try:
            dt = datetime.fromtimestamp(int(ts_str), tz=KYIV_TZ)
            day_str = dt.strftime("%Y-%m-%d")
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

            hour_keys = []
            for hk in hours_map.keys():
                try:
                    hour_keys.append(int(hk))
                except ValueError:
                    pass
            if not hour_keys:
                continue
            one_based = (0 not in hour_keys and min(hour_keys) >= 1)

            slots = empty_slots()
            for hk, status_val in hours_map.items():
                try:
                    h_num = int(hk)
                except ValueError:
                    continue
                hour_idx = (h_num - 1) if one_based else h_num
                if 0 <= hour_idx <= 23:
                    first_half, second_half = map_hour_status_to_half_hours(status_val)
                    slots[hour_idx * 2] = first_half
                    slots[hour_idx * 2 + 1] = second_half
                    has_any = True

            parsed_day[q_code] = slots

        if has_any:
            if day_str == today_date:
                today_queues = parsed_day
            elif day_str == tomorrow_date:
                tomorrow_queues = parsed_day

    return today_queues, tomorrow_queues, str(update_label) if update_label else None


def fetch_structured_mirrors(
    today_date: str,
    tomorrow_date: str,
) -> tuple[dict[str, list[int]] | None, dict[str, list[int]] | None, str, str | None]:
    for url in JSON_MIRRORS:
        try:
            resp = requests.get(url, headers=HEADERS, timeout=20)
            if resp.status_code != 200:
                continue
            payload = resp.json()
            today_q, tomorrow_q, update_str = parse_baskerville_json(payload, today_date, tomorrow_date)
            if today_q or tomorrow_q:
                print(f"[INFO] Успішно отримано структурований графік із {url}")
                return today_q, tomorrow_q, "outage-data-ua (Волиньобленерго)", update_str
        except Exception as exc:
            print(f"[WARN] Помилка дзеркала {url}: {exc}")
    return None, None, "", None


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

    existing = load_existing()
    images, html_queues = scrape_official_page()
    mirror_today, mirror_tomorrow, mirror_source, mirror_update = fetch_structured_mirrors(
        today_date, tomorrow_date
    )

    today_queues = mirror_today or html_queues
    tomorrow_queues = mirror_tomorrow
    sources: list[str] = []

    if images:
        sources.append("energy.volyn.ua")
    if mirror_today or mirror_tomorrow:
        sources.append(mirror_source)
    elif html_queues:
        sources.append("energy.volyn.ua (HTML)")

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

    if not images and existing:
        images = existing.get("official_images", [])

    if today_queues is not None:
        status_msg = "Дані актуальні"
        if mirror_update:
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
        "official_images": images,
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
