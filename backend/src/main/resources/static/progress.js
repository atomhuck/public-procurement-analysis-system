// Обновляем только счётчики. Несохранённые условия поиска остаются в форме.
const panel = document.getElementById("progress");
const run = panel.dataset.run;
const field = key => document.getElementById("progress-" + key);
const states = {running:"Идёт сбор", ok:"Завершено", partial:"Частично", error:"Ошибка"};
let active = false;

function display(data) {
    if (!data.id || (!run && data.status !== "running" && !active)) {
        panel.hidden = true;
        return;
    }
    const running = data.status === "running";
    const title = field("title");
    title.textContent = "ЕИС · " + (data.years || "Планы") + " · " + states[data.status] + " ↗";
    title.href = "/imports/" + data.id;
    const bar = field("bar");
    if (data.expected == null) {
        field("count").textContent = "Страниц: " + data.pages + " · Найдено планов: " + data.found;
        bar.removeAttribute("value");
        bar.hidden = !running;
    } else {
        const percent = data.expected ? Math.floor(100 * data.processed / data.expected) : 0;
        field("count").textContent = "Обработано " + data.processed + " из " + data.expected + " · " + percent + "%";
        bar.hidden = !data.expected;
        bar.max = data.expected || 1;
        bar.value = data.processed;
    }
    field("stats").textContent = "Добавлено: " + data.added + " · Обновлено: " + data.updated
        + " · Пропущено: " + data.skipped + " · Ошибок: " + data.errors
        + " · Загружено строк: " + data.positions;
    field("info").textContent = running
        ? (data.current_plan ? "План № " + data.current_plan : "Поиск планов в реестре")
        : "Найдено планов: " + data.found + " · Страниц: " + data.pages;
    field("warning").textContent = [data.discovery_warning, data.note].filter(Boolean).join(" · ");
    panel.hidden = false;
    if (run && active && !running) location.reload();
    active = running;
}

async function refresh() {
    try {
        const response = await fetch("/imports/progress" + (run ? "?id=" + run : ""), {cache:"no-store"});
        if (!response.ok) throw new Error();
        display(await response.json());
        if (run && !active) return;
    } catch {
        field("warning").textContent = "Не удалось обновить прогресс. Повтор через 10 секунд.";
        panel.hidden = false;
    }
    setTimeout(refresh, 10000);
}
refresh();
