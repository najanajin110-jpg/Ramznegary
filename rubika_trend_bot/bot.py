#!/usr/bin/env python3
"""Hourly RSS discovery and publishing bot for a Rubika channel.

The bot shares source links and short descriptions; it does not download or
re-upload third-party media. Only add feeds you are allowed to monitor/share.
"""
from __future__ import annotations

import hashlib
from html.parser import HTMLParser
import json
import os
import re
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path
from zoneinfo import ZoneInfo
from email.utils import parsedate_to_datetime

ROOT = Path(__file__).resolve().parent
STATE_FILE = ROOT / "state.json"
CONFIG_FILE = ROOT / "sources.json"
API_BASE = "https://botapi.rubika.ir/v3"


def clean(value: str) -> str:
    return re.sub(r"\s+", " ", value or "").strip()


def fetch(url: str, timeout: int = 20) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "RubikaTrendBot/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as response:
        return response.read()


def parse_date(value: str) -> float:
    if not value:
        return 0
    try:
        return parsedate_to_datetime(value).timestamp()
    except Exception:
        try:
            return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
        except Exception:
            return 0


def parse_feed(xml_data: bytes, source: dict) -> list[dict]:
    root = ET.fromstring(xml_data)
    entries = []
    for item in root.findall(".//item"):
        title = clean(item.findtext("title", ""))
        link = clean(item.findtext("link", ""))
        desc = clean(item.findtext("description", ""))
        date = parse_date(item.findtext("pubDate", ""))
        if title and link:
            entries.append({"title": title, "link": link, "description": desc,
                            "published": date, "source": source.get("name", "منبع")})
    ns = {"atom": "http://www.w3.org/2005/Atom"}
    for item in root.findall(".//atom:entry", ns):
        title = clean(item.findtext("atom:title", "", ns))
        link_el = item.find("atom:link", ns)
        link = link_el.attrib.get("href", "") if link_el is not None else ""
        desc = clean(item.findtext("atom:summary", "", ns))
        date = parse_date(item.findtext("atom:published", "", ns) or
                          item.findtext("atom:updated", "", ns))
        if title and link:
            entries.append({"title": title, "link": link, "description": desc,
                            "published": date, "source": source.get("name", "منبع")})
    return entries


def parse_api_date(value) -> float:
    if isinstance(value, (int, float)):
        # API timestamps may be seconds or milliseconds.
        return float(value) / 1000 if value > 10_000_000_000 else float(value)
    if value is None:
        return 0
    text = str(value).strip()
    for fa, en in zip("۰۱۲۳۴۵۶۷۸۹", "0123456789"):
        text = text.replace(fa, en)
    for ar, en in zip("٠١٢٣٤٥٦٧٨٩", "0123456789"):
        text = text.replace(ar, en)
    return parse_date(text)


def parse_kashoob_api(payload: bytes, source: dict) -> list[dict]:
    data = json.loads(payload.decode("utf-8-sig"))
    entries = []
    title_keys = ("title", "name", "subject")
    url_keys = ("url", "link", "permalink", "page_url", "web_url")
    date_keys = ("published_at", "published", "created_at", "created", "date",
                 "publish_date", "publishDate", "time", "timestamp")
    desc_keys = ("description", "summary", "caption", "text")

    def walk(node):
        if isinstance(node, dict):
            lowered = {str(k).casefold(): v for k, v in node.items()}
            title = next((node[k] for k in node if str(k).casefold() in title_keys
                          and isinstance(node[k], (str, int))), "")
            link = next((node[k] for k in node if str(k).casefold() in url_keys
                         and isinstance(node[k], str)), "")
            if title and link:
                parsed = urllib.parse.urlparse(link)
                host = (parsed.hostname or "").casefold()
                if host in ("kashoob.com", "www.kashoob.com") and parsed.scheme in ("http", "https"):
                    date_value = next((v for k, v in node.items()
                                       if str(k).casefold() in date_keys), None)
                    desc = next((str(v) for k, v in node.items()
                                 if str(k).casefold() in desc_keys and isinstance(v, str)), "")
                    entries.append({
                        "title": clean(str(title)),
                        "link": link,
                        "description": clean(desc),
                        "published": parse_api_date(date_value),
                        "source": source.get("name", "کآشوب"),
                    })
            for value in node.values():
                if isinstance(value, (dict, list)):
                    walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(data)
    # Avoid duplicates if the API nests the same item more than once.
    unique = {}
    for item in entries:
        unique[item["link"]] = item
    return list(unique.values())

class KashoobHomepageParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.events = []
        self.current_link = None

    def handle_starttag(self, tag, attrs):
        if tag.lower() == "a":
            href = dict(attrs).get("href", "")
            self.current_link = {"href": href, "text": []}
            self.events.append(("link", self.current_link))

    def handle_endtag(self, tag):
        if tag.lower() == "a":
            self.current_link = None

    def handle_data(self, data):
        value = clean(data)
        if not value:
            return
        if self.current_link is not None:
            self.current_link["text"].append(value)
        else:
            self.events.append(("text", value))


def parse_kashoob_homepage(payload: bytes, source: dict) -> list[dict]:
    parser = KashoobHomepageParser()
    parser.feed(payload.decode("utf-8", errors="replace"))
    now = time.time()
    entries = []
    relevant = ("مداحی", "نماهنگ", "نوحه", "مولودی", "مناجات", "روضه", "کلیپ")
    age_pattern = re.compile(r"([0-9۰-۹٠-٩]+)\s*(دقیقه|ساعت|روز|هفته)\s*قبل")

    for index, event in enumerate(parser.events):
        if event[0] != "link":
            continue
        link_data = event[1]
        title = clean(" ".join(link_data["text"]))
        href = urllib.parse.urljoin(source["url"], link_data["href"])
        parsed = urllib.parse.urlparse(href)
        if parsed.hostname not in ("kashoob.com", "www.kashoob.com"):
            continue
        if not title or not any(word in title for word in relevant):
            continue

        following = []
        for next_event in parser.events[index + 1:]:
            if next_event[0] == "link":
                break
            following.append(next_event[1])

        context = " ".join(following)
        age_match = age_pattern.search(context)
        published = 0
        if age_match:
            digits = age_match.group(1)
            for fa, en in zip("۰۱۲۳۴۵۶۷۸۹", "0123456789"):
                digits = digits.replace(fa, en)
            for ar, en in zip("٠١٢٣٤٥٦٧٨٩", "0123456789"):
                digits = digits.replace(ar, en)
            amount = int(digits)
            unit = age_match.group(2)
            hours = amount / 60 if unit == "دقیقه" else amount
            if unit == "ساعت":
                hours = amount
            elif unit == "روز":
                hours = amount * 24
            elif unit == "هفته":
                hours = amount * 168
            published = now - hours * 3600
        else:
            # Try a machine-readable date if the card includes one.
            date_match = re.search(r"\d{4}-\d{2}-\d{2}(?:[T ][^ ]+)?", context)
            if date_match:
                published = parse_api_date(date_match.group(0))

        if published:
            entries.append({
                "title": title,
                "link": href,
                "description": clean(context),
                "published": published,
                "source": source.get("name", "کآشوب"),
            })

    unique = {}
    for entry in entries:
        unique[entry["link"]] = entry
    return list(unique.values())


def load_state() -> set[str]:
    try:
        return set(json.loads(STATE_FILE.read_text(encoding="utf-8")).get("seen", []))
    except (OSError, ValueError, TypeError):
        return set()


def load_daily_promo_date() -> str:
    try:
        return str(json.loads(STATE_FILE.read_text(encoding="utf-8")).get("daily_promo_date", ""))
    except (OSError, ValueError, TypeError):
        return ""


def save_state(seen: set[str], daily_promo_date: str) -> None:
    # Keep a bounded history to avoid an ever-growing Actions artifact.
    payload = {
        "seen": list(seen)[-5000:],
        "daily_promo_date": daily_promo_date,
    }
    STATE_FILE.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")


def rubika_send(token: str, chat_id: str, text: str) -> None:
    url = f"{API_BASE}/{urllib.parse.quote(token, safe='')}/sendMessage"
    body = json.dumps({"chat_id": chat_id, "text": text}).encode("utf-8")
    req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=25) as response:
        result = json.loads(response.read().decode("utf-8"))
    if result.get("status") not in ("OK", "ok", 200, "200", None):
        raise RuntimeError(f"Rubika API returned an error: {result}")



def classify_category(entry: dict) -> str:
    text = (entry.get("title", "") + " " + entry.get("description", "")).casefold()
    groups = [
        ("قرآن و آیات", ("قرآن", "آیه", "سوره", "تلاوت", "حفظ قرآن")),
        ("تفسیر و علوم قرآنی", ("تفسیر", "علوم قرآنی", "شأن نزول", "تدبر")),
        ("حدیث و سیره", ("حدیث", "روایت", "سیره", "اهل بیت", "پیامبر")),
        ("دعا و مناجات", ("دعا", "مناجات", "ذکر", "زیارت")),
        ("اخلاق و معارف اسلامی", ("اخلاق", "معارف", "فقه", "احکام", "عقاید")),
        ("مداحی و محتوای مناسبتی", ("مداحی", "نماهنگ", "نوحه", "مولودی", "روضه", "کلیپ")),
    ]
    for label, terms in groups:
        if any(term in text for term in terms):
            return label
    return "مطالب دینی و آموزشی"


def main() -> int:
    token = os.environ.get("RUBIKA_BOT_TOKEN", "").strip()
    chat_id = os.environ.get("RUBIKA_CHANNEL_ID", "").strip()
    if not token or not chat_id:
        print("Missing RUBIKA_BOT_TOKEN or RUBIKA_CHANNEL_ID.", file=sys.stderr)
        return 2

    config = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
    keywords = [k.casefold() for k in config.get("keywords", [])]
    exclude = [k.casefold() for k in config.get("exclude_keywords", [])]
    max_posts = int(os.environ.get("MAX_POSTS_PER_RUN", config.get("max_posts_per_run", 5)))
    max_age_hours = int(config.get("max_age_hours", 72))
    seen = load_state()
    daily_promo_date = load_daily_promo_date()
    now = time.time()
    candidates = []

    for source in config.get("feeds", []):
        try:
            candidates.extend(parse_feed(fetch(source["url"]), source))
        except Exception as exc:
            print(f"Feed error ({source.get('name', source.get('url'))}): {exc}", file=sys.stderr)

    for source in config.get("website_sources", []):
        try:
            candidates.extend(parse_kashoob_homepage(fetch(source["url"]), source))
        except Exception as exc:
            print(f"Website source error ({source.get('name', source.get('url'))}): {exc}", file=sys.stderr)

    filtered = []
    skipped_seen = 0
    skipped_excluded = 0
    skipped_keyword = 0
    skipped_old = 0
    skipped_undated = 0
    for entry in candidates:
        key = hashlib.sha256(entry["link"].encode("utf-8")).hexdigest()
        text = (entry["title"] + " " + entry["description"]).casefold()
        if key in seen:
            skipped_seen += 1
            continue
        if any(word in text for word in exclude):
            skipped_excluded += 1
            continue
        if keywords and not any(word in text for word in keywords):
            skipped_keyword += 1
            continue
        if not entry["published"]:
            skipped_undated += 1
            continue
        if now - entry["published"] > max_age_hours * 3600:
            skipped_old += 1
            continue
        entry["key"] = key
        filtered.append(entry)

    # Newest first; feeds without dates are considered last.
    filtered.sort(key=lambda x: x["published"], reverse=True)
    sent = 0
    for entry in filtered[:max_posts]:
        message = (
            f"🎬 {entry['title']}\n\n"
            f"📌 دسته: {classify_category(entry)}\n"
            f"📰 منبع: {entry['source']}\n"
            f"🔗 مشاهده محتوا: {entry['link']}\n\n"
            "اگر صاحب اثر هستید و تمایلی به انتشار پیوند ندارید، لطفاً اطلاع دهید."
        )
        rubika_send(token, chat_id, message)
        seen.add(entry["key"])
        sent += 1
        time.sleep(1)

    # Promote both channels once per calendar day in the configured timezone.
    try:
        promo_tz = ZoneInfo(config.get("promo_timezone", "Asia/Tehran"))
        today = datetime.now(promo_tz).date().isoformat()
        if today != daily_promo_date:
            promo_message = (
                "📣 دعوت به کانال‌های مذهبی\n\n"
                "📖 برای دریافت مطالب قرآنی، تفسیر، مداحی و محتوای مذهبی، "
                "به کانال ما بپیوندید:\n"
                "https://rubika.ir/mazhabi111\n\n"
                "🤲 برای دعا و مطالب مرتبط با گشایش مشکلات نیز همراه شوید:\n"
                "https://rubika.ir/moshgel_gosha110\n\n"
                "عضویت در کانال‌ها کاملاً اختیاری است."
            )
            rubika_send(token, chat_id, promo_message)
            daily_promo_date = today
            print(f"Daily channel invitation published for {today}.")
    except Exception as exc:
        print(f"Daily invitation error: {exc}", file=sys.stderr)

    save_state(seen, daily_promo_date)
    print(
        f"Published {sent} item(s); scanned {len(candidates)} feed item(s); "
        f"skipped: already_seen={skipped_seen}, excluded={skipped_excluded}, "
        f"keyword_mismatch={skipped_keyword}, older_than_{max_age_hours}h={skipped_old}, "
        f"missing_date={skipped_undated}; "
        f"eligible={len(filtered)}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
