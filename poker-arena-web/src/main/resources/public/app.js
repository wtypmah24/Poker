const PALETTE = [
    "#38bdf8", "#22c55e", "#f59e0b", "#ec4899", "#a78bfa",
    "#14b8a6", "#f97316", "#eab308", "#fb7185", "#60a5fa"
];

const state = {
    bots: [],
    selectedBotIds: new Set(),
    mode: "CASH",
    currentSim: null,
    history: [],
    hiddenSeries: new Set()
};

const el = (id) => document.getElementById(id);

async function api(url, options = {}) {
    const res = await fetch(url, {
        headers: {"Content-Type": "application/json"},
        ...options
    });
    const data = await res.json();
    if (!res.ok) {
        throw new Error(data.error || `HTTP ${res.status}`);
    }
    return data;
}

function fmtNum(n) {
    return Number(n || 0).toLocaleString("ru-RU");
}

function fmtSigned(n) {
    const v = Number(n || 0);
    return (v > 0 ? "+" : "") + v.toLocaleString("ru-RU");
}

async function init() {
    try {
        const [health, types, bots, sims] = await Promise.all([
            api("/api/health"),
            api("/api/bot-types"),
            api("/api/bots"),
            api("/api/simulations")
        ]);

        const status = el("serverStatus");
        status.classList.add("online");
        status.innerHTML = `<span class="dot"></span> Движок онлайн (${health.botsCount} ботов)`;

        const select = el("botType");
        select.innerHTML = types.map(t => `<option value="${t.type}">${t.label}</option>`).join("");

        state.bots = bots;
        bots.forEach(b => state.selectedBotIds.add(b.id));
        renderBots();

        state.history = sims;
        if (sims.length > 0) {
            showSimulation(sims[0]);
        }
    } catch (err) {
        el("serverStatus").textContent = "Ошибка соединения: " + err.message;
    }

    bindEvents();
}

function bindEvents() {
    el("botType").addEventListener("change", (e) => {
        el("customBotParams").classList.toggle("hidden", e.target.value !== "CUSTOM");
    });

    el("botTightness").addEventListener("input", (e) => el("tightVal").textContent = e.target.value);
    el("botAggression").addEventListener("input", (e) => el("aggroVal").textContent = e.target.value);
    el("botBluff").addEventListener("input", (e) => el("bluffVal").textContent = e.target.value);

    el("createBotForm").addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            const created = await api("/api/bots", {
                method: "POST",
                body: JSON.stringify({
                    name: el("botName").value.trim(),
                    type: el("botType").value,
                    bankroll: Number(el("botBankroll").value),
                    tightness: Number(el("botTightness").value),
                    aggression: Number(el("botAggression").value),
                    bluffFrequency: Number(el("botBluff").value)
                })
            });
            el("botName").value = "";
            state.selectedBotIds.add(created.id);
            await refreshBots();
        } catch (err) {
            alert(err.message);
        }
    });

    el("selectAllBots").addEventListener("click", () => {
        state.bots.slice(0, 10).forEach(b => state.selectedBotIds.add(b.id));
        renderBots();
    });

    el("deselectAllBots").addEventListener("click", () => {
        state.selectedBotIds.clear();
        renderBots();
    });

    document.querySelectorAll(".mode-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            state.mode = btn.dataset.mode;
            document.querySelectorAll(".mode-btn").forEach(b => b.classList.toggle("active", b === btn));
            el("cashFields").classList.toggle("hidden", state.mode !== "CASH");
            el("sngFields").classList.toggle("hidden", state.mode !== "SNG");
        });
    });

    el("simForm").addEventListener("submit", runSimulation);

    window.addEventListener("resize", () => {
        if (state.currentSim) {
            renderCharts(state.currentSim);
        }
    });
}

async function refreshBots() {
    state.bots = await api("/api/bots");
    renderBots();
    el("serverStatus").innerHTML = `<span class="dot"></span> Движок онлайн (${state.bots.length} ботов)`;
}

function renderBots() {
    const container = el("botsList");
    container.innerHTML = "";

    state.bots.forEach(bot => {
        const checked = state.selectedBotIds.has(bot.id);
        const item = document.createElement("div");
        item.className = "bot-item" + (checked ? " selected" : "");

        const netSign = bot.totalNetChips >= 0 ? "pos" : "neg";
        item.innerHTML = `
            <div class="bot-top">
                <label class="bot-check">
                    <input type="checkbox" ${checked ? "checked" : ""} data-bot-check="${bot.id}" />
                    <span>${escapeHtml(bot.name)}</span>
                </label>
                <span class="style-tag">${bot.type}</span>
            </div>
            <div class="bot-meta">
                <span>Банкролл: <span class="bankroll-val">${fmtNum(bot.bankroll)}</span></span>
                <span class="${netSign}">Всего: ${fmtSigned(bot.totalNetChips)}</span>
            </div>
            <div class="bot-meta">
                <span>Раздач: ${bot.handsWon}/${bot.handsPlayed} (${bot.handWinPercent.toFixed(1)}%)</span>
                <span>SNG: ${bot.tournamentsWon}/${bot.tournamentsPlayed}</span>
            </div>
            <div class="bot-actions">
                <button type="button" class="mini-btn" data-topup="${bot.id}" data-amt="1000">+1k</button>
                <button type="button" class="mini-btn" data-topup="${bot.id}" data-amt="5000">+5k</button>
                <button type="button" class="mini-btn" data-topup-custom="${bot.id}">+ Своя сумма</button>
                <button type="button" class="mini-btn del" data-delete="${bot.id}">Удалить</button>
            </div>
        `;
        container.appendChild(item);
    });

    container.querySelectorAll("[data-bot-check]").forEach(cb => {
        cb.addEventListener("change", (e) => {
            const id = e.target.dataset.botCheck;
            if (e.target.checked) {
                state.selectedBotIds.add(id);
            } else {
                state.selectedBotIds.delete(id);
            }
            renderBots();
        });
    });

    container.querySelectorAll("[data-topup]").forEach(btn => {
        btn.addEventListener("click", async () => {
            await addBankroll(btn.dataset.topup, Number(btn.dataset.amt));
        });
    });

    container.querySelectorAll("[data-topup-custom]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const val = prompt("Сколько фишек добавить к банкроллу?", "10000");
            if (val && Number(val) > 0) {
                await addBankroll(btn.dataset.topupCustom, Number(val));
            }
        });
    });

    container.querySelectorAll("[data-delete]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.delete;
            await api(`/api/bots/${id}`, {method: "DELETE"});
            state.selectedBotIds.delete(id);
            await refreshBots();
        });
    });

    el("selectedCount").textContent = state.selectedBotIds.size;
}

async function addBankroll(botId, amount) {
    try {
        await api(`/api/bots/${botId}/bankroll`, {
            method: "POST",
            body: JSON.stringify({amount})
        });
        await refreshBots();
    } catch (err) {
        alert(err.message);
    }
}

async function runSimulation(e) {
    e.preventDefault();
    const errBox = el("simError");
    errBox.classList.add("hidden");

    const botIds = Array.from(state.selectedBotIds);
    if (botIds.length < 2 || botIds.length > 10) {
        errBox.textContent = "Выберите от 2 до 10 ботов для запуска арены.";
        errBox.classList.remove("hidden");
        return;
    }

    const btn = el("runSimBtn");
    btn.disabled = true;
    const prevHtml = btn.innerHTML;
    btn.textContent = "Симуляция выполняется...";

    try {
        const payload = {
            mode: state.mode,
            botIds,
            smallBlind: Number(el("cashSb").value),
            bigBlind: Number(el("cashBb").value),
            startingStack: state.mode === "CASH" ? Number(el("cashStack").value) : Number(el("sngStack").value),
            buyIn: Number(el("sngBuyIn").value),
            autoRebuy: el("cashAutoRebuy").checked,
            useBotBankroll: el("cashUseBankroll").checked,
            handCount: Number(el("cashHands").value),
            tournamentCount: Number(el("sngTourneyCount").value),
            blindSpeed: el("sngSpeed").value,
            handsPerLevel: Number(el("sngHandsPerLevel").value),
            seed: Number(el("simSeed").value || 0)
        };

        const summary = await api("/api/simulations/run", {
            method: "POST",
            body: JSON.stringify(payload)
        });

        await refreshBots();
        state.history = await api("/api/simulations");
        showSimulation(summary);
    } catch (err) {
        errBox.textContent = err.message;
        errBox.classList.remove("hidden");
    } finally {
        btn.disabled = false;
        btn.innerHTML = prevHtml;
        el("selectedCount").textContent = state.selectedBotIds.size;
    }
}

function showSimulation(sim) {
    state.currentSim = sim;
    state.hiddenSeries.clear();

    el("emptyState").classList.add("hidden");
    el("resultsPanel").classList.remove("hidden");

    renderKpis(sim);
    renderStandingsTable(sim);
    renderHistory();
    renderCharts(sim);
}

function renderKpis(sim) {
    const topWinner = sim.standings[0];
    const mostHands = [...sim.standings].sort((a, b) => b.handsWon - a.handsWon)[0];
    const isSng = sim.mode === "SNG";

    el("kpiGrid").innerHTML = `
        <div class="kpi-card">
            <div class="kpi-label">Режим арены</div>
            <div class="kpi-value">${isSng ? "Sit & Go" : "Cash Game"}</div>
            <div class="kpi-sub">${isSng ? `${sim.totalTournamentsPlayed} турнир(ов) · ${sim.blindSpeed}` : `Блайнды ${sim.smallBlind}/${sim.bigBlind}`}</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Сыграно раздач</div>
            <div class="kpi-value">${fmtNum(sim.totalHandsPlayed)}</div>
            <div class="kpi-sub">${fmtNum(Math.round(sim.handsPerSecond))} раздач/сек (${sim.elapsedMillis} мс)</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Лучший по фишкам</div>
            <div class="kpi-value pos">${escapeHtml(topWinner.botName)}</div>
            <div class="kpi-sub">${fmtSigned(topWinner.netChips)} фишек (${isSng ? `ROI ${topWinner.roiPercent}%` : `${topWinner.bbPer100} BB/100`})</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Лидер по победам</div>
            <div class="kpi-value" style="color: var(--blue)">${escapeHtml(mostHands.botName)}</div>
            <div class="kpi-sub">${mostHands.handsWon} раздач (${mostHands.handWinPercent}%)</div>
        </div>
    `;

    el("simMetaBadge").textContent = `${sim.simulationId} · seed ${sim.seed}`;
}

function renderStandingsTable(sim) {
    const isSng = sim.mode === "SNG";
    const thead = el("standingsTable").querySelector("thead");
    const tbody = el("standingsTable").querySelector("tbody");

    if (isSng) {
        thead.innerHTML = `
            <tr>
                <th>#</th>
                <th>Бот</th>
                <th>Победы SNG</th>
                <th>ITM %</th>
                <th>Ср. место</th>
                <th>Победы в раздачах</th>
                <th>Чистый итог</th>
                <th>ROI</th>
                <th>Банкролл</th>
                <th>Макс. банк</th>
            </tr>
        `;
    } else {
        thead.innerHTML = `
            <tr>
                <th>#</th>
                <th>Бот</th>
                <th>Выиграно раздач</th>
                <th>Процент побед</th>
                <th>Чистый итог</th>
                <th>BB / 100</th>
                <th>ROI</th>
                <th>Банкролл (до → после)</th>
                <th>Макс. банк</th>
            </tr>
        `;
    }

    tbody.innerHTML = sim.standings.map((s, idx) => {
        const netCls = s.netChips >= 0 ? "pos" : "neg";
        if (isSng) {
            return `
                <tr>
                    <td>${idx + 1}</td>
                    <td><strong>${escapeHtml(s.botName)}</strong> <span class="style-tag">${s.style}</span></td>
                    <td><strong>${s.tournamentsWon}</strong>/${s.tournamentsPlayed} (${s.tournamentWinPercent}%)</td>
                    <td>${s.itmCount}/${s.tournamentsPlayed} (${s.itmPercent}%)</td>
                    <td>${s.avgFinishPlace.toFixed(2)}</td>
                    <td>${s.handsWon}/${s.handsPlayed} (${s.handWinPercent}%)</td>
                    <td class="${netCls}">${fmtSigned(s.netChips)}</td>
                    <td class="${netCls}">${s.roiPercent}%</td>
                    <td>${fmtNum(s.startingBankroll)} → <strong>${fmtNum(s.endingBankroll)}</strong></td>
                    <td>${fmtNum(s.biggestPotWon)}</td>
                </tr>
            `;
        }
        return `
            <tr>
                <td>${idx + 1}</td>
                <td><strong>${escapeHtml(s.botName)}</strong> <span class="style-tag">${s.style}</span></td>
                <td><strong>${s.handsWon}</strong> / ${s.handsPlayed}</td>
                <td>
                    <div class="bar-inline">
                        <div class="bar-track"><div class="bar-fill" style="width:${Math.min(100, s.handWinPercent)}%"></div></div>
                        <span>${s.handWinPercent}%</span>
                    </div>
                </td>
                <td class="${netCls}">${fmtSigned(s.netChips)}</td>
                <td class="${netCls}">${s.bbPer100}</td>
                <td class="${netCls}">${s.roiPercent}%</td>
                <td>${fmtNum(s.startingBankroll)} → <strong>${fmtNum(s.endingBankroll)}</strong></td>
                <td>${fmtNum(s.biggestPotWon)}</td>
            </tr>
        `;
    }).join("");

    el("highlightsList").innerHTML = sim.highlights.map(h => `<li>${escapeHtml(h)}</li>`).join("");
}

function renderHistory() {
    const box = el("historyList");
    box.innerHTML = state.history.map(h => {
        const active = state.currentSim && state.currentSim.simulationId === h.simulationId ? " active" : "";
        const leader = h.standings[0];
        return `
            <button type="button" class="history-chip${active}" data-sim-id="${h.simulationId}">
                <strong>${h.simulationId}</strong> · ${h.mode} · ${h.totalHandsPlayed} раздач · Лидер: ${escapeHtml(leader.botName)} (${fmtSigned(leader.netChips)})
            </button>
        `;
    }).join("");

    box.querySelectorAll("[data-sim-id]").forEach(btn => {
        btn.addEventListener("click", () => {
            const sim = state.history.find(x => x.simulationId === btn.dataset.simId);
            if (sim) showSimulation(sim);
        });
    });
}

// ============================================================================
// Интерактивные графики на чистом HTML5 Canvas (работают полностью оффлайн)
// ============================================================================

function setupCanvas(canvas) {
    const rect = canvas.parentElement.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    canvas.width = Math.max(300, Math.floor(rect.width * dpr));
    canvas.height = Math.max(200, Math.floor(rect.height * dpr));
    const ctx = canvas.getContext("2d");
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    return {ctx, width: rect.width, height: rect.height};
}

function renderCharts(sim) {
    el("lineChartTitle").textContent = sim.chartYAxisLabel || "Динамика фишек";
    el("winChartTitle").textContent = (sim.mode === "SNG" && sim.totalTournamentsPlayed > 1)
        ? "Победы в SNG (%) и побед в раздачах (%)"
        : "Процент выигранных раздач (%)";

    renderLegend(sim);
    drawLineChart(sim);
    drawNetBarChart(sim);
    drawWinRateChart(sim);
}

function renderLegend(sim) {
    const legend = el("chartLegend");
    legend.innerHTML = "";
    sim.chartSeries.forEach((s, idx) => {
        const color = PALETTE[idx % PALETTE.length];
        const muted = state.hiddenSeries.has(s.botId) ? " muted" : "";
        const item = document.createElement("span");
        item.className = "legend-item" + muted;
        item.innerHTML = `<span class="legend-swatch" style="background:${color}"></span>${escapeHtml(s.botName)}`;
        item.addEventListener("click", () => {
            if (state.hiddenSeries.has(s.botId)) state.hiddenSeries.delete(s.botId);
            else state.hiddenSeries.add(s.botId);
            renderLegend(sim);
            drawLineChart(sim);
        });
        legend.appendChild(item);
    });
}

function drawLineChart(sim) {
    const canvas = el("lineChart");
    const tooltip = el("lineTooltip");
    const {ctx, width, height} = setupCanvas(canvas);

    const visibleSeries = sim.chartSeries
        .map((s, idx) => ({...s, color: PALETTE[idx % PALETTE.length]}))
        .filter(s => !state.hiddenSeries.has(s.botId));

    const pad = {top: 20, right: 20, bottom: 32, left: 64};
    const plotW = width - pad.left - pad.right;
    const plotH = height - pad.top - pad.bottom;

    ctx.clearRect(0, 0, width, height);

    const allValues = visibleSeries.flatMap(s => s.values);
    if (allValues.length === 0) return;

    let minY = Math.min(0, ...allValues);
    let maxY = Math.max(0, ...allValues);
    if (minY === maxY) {
        minY -= 100;
        maxY += 100;
    }
    const marginY = (maxY - minY) * 0.08;
    minY -= marginY;
    maxY += marginY;

    const toX = (i, len) => pad.left + (len <= 1 ? 0 : (i / (len - 1)) * plotW);
    const toY = (v) => pad.top + ((maxY - v) / (maxY - minY)) * plotH;

    // Сетка по Y
    ctx.strokeStyle = "#243247";
    ctx.lineWidth = 1;
    ctx.font = "11px sans-serif";
    ctx.fillStyle = "#8fa3bd";
    ctx.textAlign = "right";
    ctx.textBaseline = "middle";

    const ticks = 5;
    for (let t = 0; t <= ticks; t++) {
        const val = minY + ((maxY - minY) * t) / ticks;
        const y = toY(val);
        ctx.beginPath();
        ctx.moveTo(pad.left, y);
        ctx.lineTo(width - pad.right, y);
        ctx.stroke();
        ctx.fillText(Math.round(val).toLocaleString("ru-RU"), pad.left - 8, y);
    }

    // Нулевая линия
    if (minY < 0 && maxY > 0) {
        const zeroY = toY(0);
        ctx.strokeStyle = "rgba(255,255,255,0.28)";
        ctx.setLineDash([4, 4]);
        ctx.beginPath();
        ctx.moveTo(pad.left, zeroY);
        ctx.lineTo(width - pad.right, zeroY);
        ctx.stroke();
        ctx.setLineDash([]);
    }

    // Подписи оси X
    const labels = sim.chartLabels;
    ctx.textAlign = "center";
    ctx.textBaseline = "top";
    const stepX = Math.max(1, Math.floor(labels.length / 8));
    for (let i = 0; i < labels.length; i += stepX) {
        const x = toX(i, labels.length);
        ctx.fillText(labels[i], x, height - pad.bottom + 8);
    }

    // Линии
    visibleSeries.forEach(s => {
        ctx.strokeStyle = s.color;
        ctx.lineWidth = 2.2;
        ctx.beginPath();
        s.values.forEach((v, i) => {
            const x = toX(i, s.values.length);
            const y = toY(v);
            if (i === 0) ctx.moveTo(x, y);
            else ctx.lineTo(x, y);
        });
        ctx.stroke();
    });

    // Tooltip при наведении
    canvas.onmousemove = (evt) => {
        const rect = canvas.getBoundingClientRect();
        const mx = evt.clientX - rect.left;
        if (mx < pad.left || mx > width - pad.right || labels.length === 0) {
            tooltip.classList.add("hidden");
            return;
        }
        const ratio = (mx - pad.left) / plotW;
        const idx = Math.max(0, Math.min(labels.length - 1, Math.round(ratio * (labels.length - 1))));

        let html = `<div style="margin-bottom:4px;color:#94a3b8;">Точка: <strong>${labels[idx]}</strong></div>`;
        visibleSeries.forEach(s => {
            const v = s.values[idx] ?? 0;
            html += `<div style="display:flex;justify-content:space-between;gap:12px;">
                <span style="color:${s.color}">${escapeHtml(s.botName)}</span>
                <strong>${fmtNum(v)}</strong>
            </div>`;
        });
        tooltip.innerHTML = html;
        tooltip.classList.remove("hidden");
        const tipX = mx > width * 0.65 ? mx - 190 : mx + 14;
        tooltip.style.left = `${Math.max(8, tipX)}px`;
        tooltip.style.top = `14px`;
    };
    canvas.onmouseleave = () => tooltip.classList.add("hidden");
}

function drawNetBarChart(sim) {
    const canvas = el("netBarChart");
    const {ctx, width, height} = setupCanvas(canvas);
    ctx.clearRect(0, 0, width, height);

    const items = sim.standings;
    if (!items.length) return;

    const pad = {top: 20, right: 20, bottom: 52, left: 60};
    const plotW = width - pad.left - pad.right;
    const plotH = height - pad.top - pad.bottom;

    const vals = items.map(i => i.netChips);
    let minY = Math.min(0, ...vals);
    let maxY = Math.max(0, ...vals);
    if (minY === maxY) {
        minY = -100;
        maxY = 100;
    }
    const padY = (maxY - minY) * 0.12;
    minY -= padY;
    maxY += padY;

    const toY = (v) => pad.top + ((maxY - v) / (maxY - minY)) * plotH;
    const zeroY = toY(0);

    ctx.strokeStyle = "#243247";
    ctx.fillStyle = "#8fa3bd";
    ctx.font = "11px sans-serif";
    ctx.textAlign = "right";
    ctx.textBaseline = "middle";
    for (let t = 0; t <= 4; t++) {
        const val = minY + ((maxY - minY) * t) / 4;
        const y = toY(val);
        ctx.beginPath();
        ctx.moveTo(pad.left, y);
        ctx.lineTo(width - pad.right, y);
        ctx.stroke();
        ctx.fillText(Math.round(val).toLocaleString("ru-RU"), pad.left - 6, y);
    }

    ctx.strokeStyle = "rgba(255,255,255,0.35)";
    ctx.beginPath();
    ctx.moveTo(pad.left, zeroY);
    ctx.lineTo(width - pad.right, zeroY);
    ctx.stroke();

    const slotW = plotW / items.length;
    const barW = Math.min(46, slotW * 0.62);

    items.forEach((item, idx) => {
        const cx = pad.left + slotW * idx + slotW / 2;
        const yVal = toY(item.netChips);
        const top = Math.min(zeroY, yVal);
        const h = Math.max(2, Math.abs(yVal - zeroY));

        ctx.fillStyle = item.netChips >= 0 ? "#22c55e" : "#ef4444";
        ctx.fillRect(cx - barW / 2, top, barW, h);

        ctx.fillStyle = "#e6edf6";
        ctx.font = "10px sans-serif";
        ctx.textAlign = "center";
        ctx.textBaseline = item.netChips >= 0 ? "bottom" : "top";
        ctx.fillText(fmtSigned(item.netChips), cx, item.netChips >= 0 ? top - 3 : top + h + 3);

        ctx.fillStyle = "#8fa3bd";
        ctx.textBaseline = "top";
        const shortName = item.botName.length > 10 ? item.botName.slice(0, 9) + "…" : item.botName;
        ctx.fillText(shortName, cx, height - pad.bottom + 8);
    });
}

function drawWinRateChart(sim) {
    const canvas = el("winRateChart");
    const {ctx, width, height} = setupCanvas(canvas);
    ctx.clearRect(0, 0, width, height);

    const items = sim.standings;
    if (!items.length) return;

    const isMultiSng = sim.mode === "SNG" && sim.totalTournamentsPlayed > 1;
    const pad = {top: 20, right: 20, bottom: 52, left: 46};
    const plotW = width - pad.left - pad.right;
    const plotH = height - pad.top - pad.bottom;

    const maxPct = Math.max(
        20,
        ...items.map(i => isMultiSng ? Math.max(i.tournamentWinPercent, i.handWinPercent) : i.handWinPercent)
    ) * 1.15;

    const toY = (pct) => pad.top + ((maxPct - pct) / maxPct) * plotH;

    ctx.strokeStyle = "#243247";
    ctx.fillStyle = "#8fa3bd";
    ctx.font = "11px sans-serif";
    ctx.textAlign = "right";
    ctx.textBaseline = "middle";

    for (let t = 0; t <= 4; t++) {
        const val = (maxPct * t) / 4;
        const y = toY(val);
        ctx.beginPath();
        ctx.moveTo(pad.left, y);
        ctx.lineTo(width - pad.right, y);
        ctx.stroke();
        ctx.fillText(val.toFixed(0) + "%", pad.left - 6, y);
    }

    const slotW = plotW / items.length;
    const barW = isMultiSng ? Math.min(22, slotW * 0.3) : Math.min(44, slotW * 0.6);

    items.forEach((item, idx) => {
        const cx = pad.left + slotW * idx + slotW / 2;

        if (isMultiSng) {
            const y1 = toY(item.tournamentWinPercent);
            ctx.fillStyle = "#f59e0b";
            ctx.fillRect(cx - barW - 2, y1, barW, Math.max(2, pad.top + plotH - y1));

            const y2 = toY(item.handWinPercent);
            ctx.fillStyle = "#38bdf8";
            ctx.fillRect(cx + 2, y2, barW, Math.max(2, pad.top + plotH - y2));

            ctx.fillStyle = "#e6edf6";
            ctx.font = "10px sans-serif";
            ctx.textAlign = "center";
            ctx.textBaseline = "bottom";
            ctx.fillText(item.tournamentWinPercent + "%", cx - barW / 2 - 2, y1 - 3);
            ctx.fillText(item.handWinPercent + "%", cx + barW / 2 + 2, y2 - 3);
        } else {
            const y = toY(item.handWinPercent);
            ctx.fillStyle = PALETTE[idx % PALETTE.length];
            ctx.fillRect(cx - barW / 2, y, barW, Math.max(2, pad.top + plotH - y));

            ctx.fillStyle = "#e6edf6";
            ctx.font = "10px sans-serif";
            ctx.textAlign = "center";
            ctx.textBaseline = "bottom";
            ctx.fillText(item.handWinPercent + "%", cx, y - 3);
        }

        ctx.fillStyle = "#8fa3bd";
        ctx.textBaseline = "top";
        const shortName = item.botName.length > 10 ? item.botName.slice(0, 9) + "…" : item.botName;
        ctx.fillText(shortName, cx, height - pad.bottom + 8);
    });
}

function escapeHtml(s) {
    return String(s)
        .replaceAll("&", "&amp;")
        .replaceAll("<", "&lt;")
        .replaceAll(">", "&gt;")
        .replaceAll('"', "&quot;");
}

init();