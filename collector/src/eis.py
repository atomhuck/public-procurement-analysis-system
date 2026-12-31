"""Публичные формы ЕИС. Разрешены только целевые страницы реестра."""
from contextlib import contextmanager
from pathlib import Path
import subprocess
import re
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit, urljoin, urlencode, parse_qs

from bs4 import BeautifulSoup
from playwright.sync_api import sync_playwright, Error, TimeoutError as BrowserTimeout
from .pacing import reserve, fetch, Blocked, ServicePage, feedback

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
            checked(page.url)
            captcha = page.locator("iframe[src*='captcha'],input[name='captcha']")
            if captcha.count():
                raise Blocked("Требуется ручная проверка")
            if "Проверка браузера" in page.title():
                try:
                    page.wait_for_function("!document.title.includes('Проверка браузера')", timeout=90000)
                    page.wait_for_load_state("domcontentloaded")
                except BrowserTimeout:
                    # Для восстановления подходит только зависший штатный экран.
                    if captcha.count() or "Проверка браузера" not in page.title():
                        raise Blocked("Требуется ручная проверка") from None
                    raise Blocked("Штатная проверка не завершилась") from None
                except Error:
                    raise Blocked("Ошибка браузера при проверке ЕИС") from None
            checked(page.url)
            if captcha.count():
                raise Blocked("Требуется ручная проверка")
            # ЕИС иногда возвращает служебную HTML-страницу с HTTP 200.
            if timeout_page(page.title()):
                raise TimeoutError("ЕИС вернула страницу тайм-аута")
            html = page.content()
            issue = service_issue(html)
            if issue:
                raise ServicePage(issue)
            return 200, html, 0
        except Error as ex:
            if "CERT_" in str(ex):
                raise Blocked("Не подтверждён TLS-сертификат ЕИС") from None
            raise TimeoutError("Не удалось открыть ЕИС") from None

    def observe(status, elapsed):
        gap = feedback.observe(status, elapsed)
        if db is not None and gap > 60:
            # Retry-After и уже зарезервированный интервал имеют приоритет.
            db.execute("""
                update source_state set next_allowed=greatest(next_allowed,
                    (select max(started) from request_log) + %s * interval '1 second')
                where name='eis'
                """, (gap,))

    return fetch(lambda: reserve(db, run, purpose), visit, observe=observe)


EMPTY = "Пустая страница ЕИС"
MAINTENANCE = "Регламентные работы ЕИС"
SERVER_ERROR = "Внутренняя ошибка сервера ЕИС"
SERVICE_ERRORS = (EMPTY, MAINTENANCE, SERVER_ERROR)


def service_issue(html):
    """Только известные служебные страницы с HTTP 200. Не ищем ошибки в предмете закупки."""
    if not html.strip() or re.fullmatch(
            r"\s*(?:<!doctype html>\s*)?<html>\s*<head>\s*</head>\s*<body>\s*</body>\s*</html>\s*",
            html, re.I):
        return EMPTY
    # Для обычной формы не строим DOM второй раз.
    if not re.search(r"внутренняя\s+ошибка|регламентных\s+работ", html, re.I):
        return None
    soup = BeautifulSoup(html, "lxml")
    text = " ".join(soup.get_text(" ").split()).casefold()
    title = " ".join(soup.title.get_text().split()).casefold().rstrip(".") if soup.title else ""
    if title == "внутренняя ошибка сервера" and "сервер временно недоступен" in text:
        return SERVER_ERROR
    if text.startswith("служба технической поддержки гис еис закупки сообщает "
                       "о проведении регламентных работ в период с ") and not soup.find("table"):
        return MAINTENANCE
    return None


def timeout_page(title):
    """Точный заголовок важен, фраза в описании закупки не считается ошибкой."""
    return " ".join(title.split()).casefold().rstrip(".") == "превышен лимит времени ожидания"


def search_url(year=None, page=1, number=""):
    params = dict(fz44="on", structured="true", customerPlace="61000000000",
                  pageNumber=page, recordsPerPage="_50", searchString=number)
    if year:
        params.update(actualPeriodRangeYearFrom=year, actualPeriodRangeYearTo=year)
    return REGISTRY + "?" + urlencode(params)


def empty_result(soup):
    """Только явный ответ реестра, а не произвольная пустая страница."""
    return any(soup.find(string=lambda t: t and t.strip() == msg)
               for msg in ("Поиск не дал результатов", "По вашему запросу ничего не найдено"))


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
        placed = re.search(r"Размещено (\d\d\.\d\d\.\d{4})", text)
        version = int(meta["version"][0])
        cards.append(dict(placed=datetime.strptime(placed[1], "%d.%m.%Y").date().isoformat() if placed else None,
                          number=number, version=version, region="61",
                          customer=" ".join(org.text.split()), year=int(year[1]),
                          org=parse_qs(urlsplit(org["href"]).query)["organizationCode"][0],
                          published=datetime.strptime(date[1], "%d.%m.%Y").date().isoformat() if date else None,
                          card=checked(urljoin(BASE, card["href"])) + f"&version={version}",
                          url=checked(urljoin(BASE, form["href"]))))
    if not cards and not empty_result(soup):
        raise ValueError("Вместо ожидаемой выдачи ЕИС получена неизвестная страница")
    return cards


def discover(page, db, run, args):
    if args.mode == "plan":
        rows = extract_cards(page_html(page, db, run, search_url(number=args.number), "План"))
        return [r for r in rows if r["number"] == args.number]
    from .registry import scan
    args.coverage = {}
    args.used_pages = 0
    cards = []
    for year in args.years:
        stats = args.coverage.setdefault(year, {})
        cards.extend(scan(page, db, run, args, year, stats).values())
    priority = re.compile("администрац|строительств|архитектур|коммунальн|жкх|благоустрой", re.I)
    return sorted(cards, key=lambda c: not priority.search(c["customer"]))[:args.max_plans]
