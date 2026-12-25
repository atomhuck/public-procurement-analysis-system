"""Публичные формы ЕИС. Разрешены только целевые страницы реестра."""
from contextlib import contextmanager
from pathlib import Path
import subprocess
import re
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit, urljoin, urlencode, parse_qs

from bs4 import BeautifulSoup
from playwright.sync_api import sync_playwright, Error
from .pacing import reserve, fetch, Blocked

BASE = "https://zakupki.gov.ru/epz/orderplan/"
REGISTRY = BASE + "search/results.html"


def checked(url: str) -> str:
    parsed = urlsplit(url)
    if parsed.scheme != "https" or parsed.netloc != "zakupki.gov.ru" or not parsed.path.startswith("/epz/orderplan/"):
        raise ValueError("Ссылка вне реестра ЕИС")
    return url


@contextmanager
def browser():
    """Импортируем только явно предоставленный администратором открытый CA."""
    root = Path("/imports/eis-root.cer")
    if root.is_file():
        store = Path.home() / ".pki/nssdb"
        store.mkdir(parents=True, exist_ok=True)
        args = ["certutil", "-d", "sql:" + str(store)]
        if not (store / "cert9.db").exists():
            subprocess.run(args + ["-N", "--empty-password"], check=True)
        subprocess.run(args + ["-A", "-t", "C,,", "-n", "EIS", "-i", str(root)], check=True)
    with sync_playwright() as pw:
        client = pw.chromium.launch()
        try:
            yield client.new_page(locale="ru-RU")
        finally:
            client.close()


def page_html(page, db, run: int, url: str, purpose: str) -> str:
    checked(url)

    def visit():
        try:
            response = page.goto(url, wait_until="domcontentloaded", timeout=45000)
            if not response:
                raise ValueError("Нет документа")
            if response.status != 200:
                retry = response.headers.get("retry-after", "")
                delay = int(retry) if retry.isdigit() else 0
                if retry and not delay:
                    try:
                        delay = max(0, int((parsedate_to_datetime(retry) - datetime.now(timezone.utc)).total_seconds()) + 1)
                    except (TypeError, ValueError):
                        pass
                if delay:
                    db.execute("""update source_state set next_allowed=greatest(next_allowed,
                                  clock_timestamp() + %s * interval '1 second') where name='eis'""", (delay,))
                return response.status, "", delay
            if "Проверка браузера" in page.title():
                try:
                    page.wait_for_function("!document.title.includes('Проверка браузера')", timeout=90000)
                    page.wait_for_load_state("domcontentloaded")
                except Error:
                    raise Blocked("Штатная проверка не завершилась") from None
            checked(page.url)
            if page.locator("iframe[src*='captcha'],input[name='captcha']").count():
                raise Blocked("Требуется ручная проверка")
            return 200, page.content(), 0
        except Error as ex:
            if "CERT_" in str(ex):
                raise Blocked("Не подтверждён TLS-сертификат ЕИС") from None
            raise TimeoutError("Не удалось открыть ЕИС") from None

    return fetch(lambda: reserve(db, run, purpose), visit)


def search_url(year=None, page=1, number=""):
    params = dict(fz44="on", structured="true", customerPlace="61000000000",
                  pageNumber=page, recordsPerPage="_50", searchString=number)
    if year:
        params.update(actualPeriodRangeYearFrom=year, actualPeriodRangeYearTo=year)
    return REGISTRY + "?" + urlencode(params)


def extract_cards(html: str) -> list[dict]:
    """Связываем номер и версию с печатной ссылкой из той же строки реестра."""
    soup = BeautifulSoup(html, "lxml")
    cards = []
    for row in soup.select(".search-registry-entry-block"):
        text = " ".join(row.text.split())
        if "44-ФЗ" not in text or "Размещено" not in text:
            continue
        sign = row.select_one('a[href*="signview/listModal"]')
        form = row.select_one('a[href*="printForm/view.html"]')
        card = row.select_one('a[href*="pg2020/general-info.html"]')
        org = row.select_one('a[href*="organizationCode="]')
        year = re.search(r"Финансовый год планирования (\d{4})", text)
        if not all((sign, form, card, org, year)):
            continue
        meta = parse_qs(urlsplit(sign["href"]).query)
        number = meta.get("planNumber", [""])[0]
        if not re.fullmatch(r"\d{18}", number) or number not in card["href"]:
            continue
        date = re.search(r"(?:Обновлено|Размещено) (\d\d\.\d\d\.\d{4}) Вложения", text)
        version = int(meta["version"][0])
        cards.append(dict(number=number, version=version, region="61",
                          customer=" ".join(org.text.split()), year=int(year[1]),
                          org=parse_qs(urlsplit(org["href"]).query)["organizationCode"][0],
                          published=datetime.strptime(date[1], "%d.%m.%Y").date().isoformat() if date else None,
                          card=checked(urljoin(BASE, card["href"])) + f"&version={version}",
                          url=checked(urljoin(BASE, form["href"]))))
    if not cards and "По вашему запросу ничего не найдено" not in soup.text:
        raise ValueError("Вместо ожидаемой выдачи ЕИС получена неизвестная страница")
    return cards


def discover(page, db, run, args):
    if args.mode == "plan":
        rows = extract_cards(page_html(page, db, run, search_url(number=args.number), "План"))
        return [r for r in rows if r["number"] == args.number]
    # У каждого года своя пагинация. Обрабатываем годы по очереди, чтобы
    # ограниченный запуск по-прежнему мог охватить несколько лет.
    pending = [(y, 1) for y in dict.fromkeys(args.years)]
    found, seen, totals = {}, set(), {}
    warnings = set()
    # Отдельные свидетельства для каждого года. Общий предел не доказывает полноту.
    args.coverage = {y: dict(pages=0, exhausted=False, confirmedEmpty=False) for y in args.years}
    pages = 0
    while pending and (args.max_pages is None or pages < args.max_pages):
        year, index = pending.pop(0)
        html = page_html(page, db, run, search_url(year, index), f"Реестр {year} · {index}")
        rows = extract_cards(html)
        soup = BeautifulSoup(html, "lxml")
        total = soup.select_one(".search-results__total")
        if total and "более" not in total.text.lower():
            match = re.search(r"\d+", "".join(total.text.split()))
            if match:
                totals[year] = int(match[0])
        stats = args.coverage[year]
        stats["pages"] += 1
        stats["confirmedEmpty"] = not rows and index == 1 and "По вашему запросу ничего не найдено" in soup.text
        stats["exhausted"] = not soup.select_one(f'a[data-pagenumber="{index + 1}"]')
        if not rows and index > 1:
            stats["warning"] = "Неожиданно пустая страница"
        signature = (year, tuple(sorted(r["number"] for r in rows)))
        pages += 1
        if signature in seen:
            stats["warning"] = "Повтор страницы"
            warnings.add(f"Повтор страницы за {year} год")
        else:
            seen.add(signature)
            if len(rows) < len(soup.select(".search-registry-entry-block")):
                stats["warning"] = "Не все карточки распознаны"
                warnings.add(f"Не все карточки распознаны за {year} год")
            for row in rows:
                if row["year"] != year:
                    stats["warning"] = "Год не совпал"
                    warnings.add("Год карточки не совпал с фильтром")
                    continue
                prev = found.get(row["number"])
                if not prev or prev["version"] < row["version"]:
                    found[row["number"]] = row
            if rows and soup.select_one(f'a[data-pagenumber="{index + 1}"]'):
                pending.append((year, index + 1))
            elif year in totals and sum(r["year"] == year for r in found.values()) != totals[year]:
                warnings.add(f"Число планов за {year} отличается от счётчика ЕИС")
        if db is not None:
            db.execute("update import_run set pages=%s,found=%s where id=%s", (pages,len(found),run))
        print(f"Год {year}, страница {index}, найдено уникальных планов: {len(found)}", flush=True)

    for year, stats in args.coverage.items():
        stats.update(found=sum(r["year"] == year for r in found.values()), expected=totals.get(year),
                     limited=bool(args.max_pages or args.max_plans or getattr(args, "max_new", None)))
    priority = re.compile("администрац|строительств|архитектур|коммунальн|жкх|благоустрой", re.I)
    cards = sorted(found.values(), key=lambda c: not priority.search(c["customer"]))[:args.max_plans]
    if db is not None:
        db.execute("update import_run set expected=%s,discovery_warning=%s where id=%s",
                   (len(cards), "; ".join(sorted(warnings)) or None, run))
    return cards
