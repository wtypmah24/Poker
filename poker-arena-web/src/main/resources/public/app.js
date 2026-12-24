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
    return Number(n || 0).toLocaleString("en-US");
}

function fmtSigned(n) {
    const v = Number(n || 0);
    return (v > 0 ? "+" : "") + v.toLocaleString("en-US");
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
        status.innerHTML = `<span class="dot"></span> Engine online (${health.botsCount} bots)`;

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
        el("serverStatus").textContent = "Connection error: " + err.message;
    }

    bindEvents();
}

function bindEvents() {

    document.querySelectorAll(".top-tab").forEach(tab => {
        tab.addEventListener("click", () => {
            const page = tab.dataset.page;
            document.querySelectorAll(".top-tab").forEach(t => t.classList.toggle("active", t === tab));
            el("pageArena").classList.toggle("hidden", page !== "arena");
            el("pageAiLab").classList.toggle("hidden", page !== "ailab");
            if (page === "ailab") {
                if (typeof loadAiLabMetadata === "function") loadAiLabMetadata();
                else {
                    pollTrainingStatus();
                    refreshSavedModels();
                }
            }
        });
    });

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
}

async function refreshBots() {
    state.bots = await api("/api/bots");
    renderBots();
    el("serverStatus").innerHTML = `<span class="dot"></span> Engine online (${state.bots.length} bots)`;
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
                <span>Bankroll: <span class="bankroll-val">${fmtNum(bot.bankroll)}</span></span>
                <span class="${netSign}">Total: ${fmtSigned(bot.totalNetChips)}</span>
            </div>
            <div class="bot-meta">
                <span>Hands: ${bot.handsWon}/${bot.handsPlayed} (${bot.handWinPercent.toFixed(1)}%)</span>
                <span>SNG: ${bot.tournamentsWon}/${bot.tournamentsPlayed}</span>
            </div>
            <div class="bot-actions">
                <button type="button" class="mini-btn" data-topup="${bot.id}" data-amt="1000">+1k</button>
                <button type="button" class="mini-btn" data-topup="${bot.id}" data-amt="5000">+5k</button>
                <button type="button" class="mini-btn" data-topup-custom="${bot.id}">+ Custom</button>
                <button type="button" class="mini-btn del" data-delete="${bot.id}">Delete</button>
            </div>
        `;
        container.appendChild(item);
    });

    container.querySelectorAll("[data-bot-check]").forEach(cb => {
        cb.addEventListener("change", (e) => {
            const id = e.target.dataset.botCheck;
            if (e.target.checked) state.selectedBotIds.add(id);
            else state.selectedBotIds.delete(id);
            renderBots();
        });
    });

    container.querySelectorAll("[data-topup]").forEach(btn => {
        btn.addEventListener("click", async () => addBankroll(btn.dataset.topup, Number(btn.dataset.amt)));
    });

    container.querySelectorAll("[data-topup-custom]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const val = prompt("How many chips to add to bankroll?", "10000");
            if (val && Number(val) > 0) await addBankroll(btn.dataset.topupCustom, Number(val));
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
        errBox.textContent = "Select 2 to 10 bots to launch the arena.";
        errBox.classList.remove("hidden");
        return;
    }

    const btn = el("runSimBtn");
    btn.disabled = true;
    const prevHtml = btn.innerHTML;
    btn.textContent = "Running simulation...";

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
    renderPostflopHudTable(sim);
    renderCharts(sim);
    renderCategoriesAndBigPots(sim);
    renderNeuralReads(sim);
    renderHistory();
}

function renderPostflopHudTable(sim) {
    const tbody = el("postflopHudTable").querySelector("tbody");
    tbody.innerHTML = sim.standings.map(s => `
        <tr>
            <td><strong>${escapeHtml(s.botName)}</strong> <span class="style-tag">${s.style}</span></td>
            <td>${s.threeBetPercent ?? 0}%</td>
            <td><strong>${s.wwsfPercent ?? 0}%</strong></td>
            <td>${s.cbetFlopPercent ?? 0}%</td>
            <td>${s.foldToCbetFlopPercent ?? 0}%</td>
            <td><span class="hud-pill">${s.flopAfqPercent ?? 0}%</span></td>
            <td><span class="hud-pill">${s.turnAfqPercent ?? 0}%</span></td>
            <td><span class="hud-pill">${s.riverAfqPercent ?? 0}%</span></td>
            <td>${s.foldToRiverBetPercent ?? 0}%</td>
        </tr>
    `).join("");
}

function renderKpis(sim) {
    const topWinner = sim.standings[0];
    const mostHands = [...sim.standings].sort((a, b) => b.handsWon - a.handsWon)[0];
    const isSng = sim.mode === "SNG";

    el("kpiGrid").innerHTML = `
        <div class="kpi-card">
            <div class="kpi-label">Arena Mode</div>
            <div class="kpi-value">${isSng ? "Sit & Go" : "Cash Game"}</div>
            <div class="kpi-sub">${isSng ? `${sim.totalTournamentsPlayed} tournament(s) · ${sim.blindSpeed}` : `Blinds ${sim.smallBlind}/${sim.bigBlind}`}</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Hands Played</div>
            <div class="kpi-value">${fmtNum(sim.totalHandsPlayed)}</div>
            <div class="kpi-sub">${fmtNum(Math.round(sim.handsPerSecond))} hands/s · Showdowns: ${sim.showdownPercent}%</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Top Chip Winner</div>
            <div class="kpi-value pos">${escapeHtml(topWinner.botName)}</div>
            <div class="kpi-sub">${fmtSigned(topWinner.netChips)} chips (${isSng ? `ROI ${topWinner.roiPercent}%` : `${topWinner.bbPer100} BB/100`})</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Most Hands Won</div>
            <div class="kpi-value" style="color: var(--blue)">${escapeHtml(mostHands.botName)}</div>
            <div class="kpi-sub">${mostHands.handsWon} hands (${mostHands.handWinPercent}%)</div>
        </div>
    `;

    el("simMetaBadge").textContent = `${sim.simulationId} · ${sim.elapsedMillis} ms · seed ${sim.seed}`;
}

function renderStandingsTable(sim) {
    const isSng = sim.mode === "SNG";
    const thead = el("standingsTable").querySelector("thead");
    const tbody = el("standingsTable").querySelector("tbody");

    thead.innerHTML = isSng ? `
        <tr>
            <th>#</th>
            <th>Bot</th>
            <th>SNG Wins</th>
            <th>ITM / Avg Place</th>
            <th>Hands (Win %)</th>
            <th>VPIP / PFR / AF</th>
            <th>WTSD / W$SD</th>
            <th>Net Chips (ROI)</th>
            <th>Bankroll</th>
            <th>Best Hand</th>
        </tr>
    ` : `
        <tr>
            <th>#</th>
            <th>Bot</th>
            <th>Hands Won</th>
            <th>Win %</th>
            <th>Net Chips</th>
            <th>BB/100</th>
            <th>VPIP / PFR / AF</th>
            <th>WTSD / W$SD</th>
            <th>All-In</th>
            <th>Bankroll (before → after)</th>
            <th>Best Hand</th>
        </tr>
    `;

    tbody.innerHTML = sim.standings.map((s, idx) => {
        const netCls = s.netChips >= 0 ? "pos" : "neg";
        const hud = `<span class="hud-pill">${s.vpipPercent}% / ${s.pfrPercent}% / ${s.aggressionFactor}</span>`;
        const sdHud = `${s.wtsdPercent}% / ${s.wsdPercent}%`;

        if (isSng) {
            return `
                <tr>
                    <td>${idx + 1}</td>
                    <td><strong>${escapeHtml(s.botName)}</strong> <span class="style-tag">${s.style}</span></td>
                    <td><strong>${s.tournamentsWon}</strong>/${s.tournamentsPlayed} (${s.tournamentWinPercent}%)</td>
                    <td>${s.itmPercent}% · #${s.avgFinishPlace.toFixed(2)}</td>
                    <td>${s.handsWon}/${s.handsPlayed} (${s.handWinPercent}%)</td>
                    <td>${hud}</td>
                    <td>${sdHud}</td>
                    <td class="${netCls}">${fmtSigned(s.netChips)} (${s.roiPercent}%)</td>
                    <td>${fmtNum(s.startingBankroll)} → <strong>${fmtNum(s.endingBankroll)}</strong></td>
                    <td>${escapeHtml(s.bestHandDescription)}</td>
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
                <td>${hud}</td>
                <td>${sdHud}</td>
                <td>${s.allInCount}</td>
                <td>${fmtNum(s.startingBankroll)} → <strong>${fmtNum(s.endingBankroll)}</strong></td>
                <td>${escapeHtml(s.bestHandDescription)}</td>
            </tr>
        `;
    }).join("");

    el("highlightsList").innerHTML = sim.highlights.map(h => `<li>${escapeHtml(h)}</li>`).join("");
}

function renderCategoriesAndBigPots(sim) {
    const cats = sim.winningCategories || [];
    el("categoriesChart").innerHTML = cats.length === 0
        ? `<p class="hint">No winning pot data available.</p>`
        : cats.map(c => `
            <div class="cat-row">
                <span>${escapeHtml(c.category)}</span>
                <div class="cat-track"><div class="cat-fill" style="width:${Math.min(100, c.percent)}%"></div></div>
                <span style="text-align:right">${c.count} (${c.percent}%)</span>
            </div>
        `).join("");

    const pots = sim.biggestPots || [];
    el("bigPotsList").innerHTML = pots.length === 0
        ? `<p class="hint">No pot data available.</p>`
        : pots.map(p => `
            <div class="bigpot-item">
                <div>
                    <strong>#${p.handNumber} · ${escapeHtml(p.winnerName)}</strong>
                    <div class="hint" style="margin:2px 0 0">${escapeHtml(p.handDescription)}</div>
                </div>
                <span class="bigpot-amt">${fmtNum(p.potAmount)}</span>
            </div>
        `).join("");
}

function renderHistory() {
    const box = el("historyList");
    box.innerHTML = state.history.map(h => {
        const active = state.currentSim && state.currentSim.simulationId === h.simulationId ? " active" : "";
        const leader = h.standings[0];
        return `
            <button type="button" class="history-chip${active}" data-sim-id="${h.simulationId}">
                <strong>${h.simulationId}</strong> · ${h.mode} · ${h.totalHandsPlayed} hands · Leader: ${escapeHtml(leader.botName)} (${fmtSigned(leader.netChips)})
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
// Reliable SVG Charts (viewBox + interactive tooltips)
// ============================================================================

function svgEl(tag, attrs = {}, text = null) {
    const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
    for (const [k, v] of Object.entries(attrs)) {
        node.setAttribute(k, String(v));
    }
    if (text !== null) node.textContent = text;
    return node;
}

function renderCharts(sim) {
    el("lineChartTitle").textContent = sim.chartYAxisLabel || "Chips Trajectory";
    el("winChartTitle").textContent = (sim.mode === "SNG" && sim.totalTournamentsPlayed > 1)
        ? "SNG Wins (%) vs Hands Won (%)"
        : "Win % · VPIP % · PFR %";

    renderLegend(sim);
    drawLineSvg(sim);
    drawNetBarSvg(sim);
    drawWinStyleSvg(sim);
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
            drawLineSvg(sim);
        });
        legend.appendChild(item);
    });
}

function drawLineSvg(sim) {
    const wrap = el("lineChartWrap");
    const tooltip = el("lineTooltip");
    wrap.querySelectorAll("svg").forEach(n => n.remove());

    const W = 860, H = 310;
    const pad = {top: 20, right: 20, bottom: 32, left: 68};
    const plotW = W - pad.left - pad.right;
    const plotH = H - pad.top - pad.bottom;

    const svg = svgEl("svg", {viewBox: `0 0 ${W} ${H}`});
    const visible = sim.chartSeries
        .map((s, idx) => ({...s, color: PALETTE[idx % PALETTE.length]}))
        .filter(s => !state.hiddenSeries.has(s.botId));

    const vals = visible.flatMap(s => s.values);
    if (vals.length === 0) {
        wrap.prepend(svg);
        return;
    }

    let minY = Math.min(0, ...vals);
    let maxY = Math.max(0, ...vals);
    if (minY === maxY) {
        minY -= 100;
        maxY += 100;
    }
    const m = (maxY - minY) * 0.08;
    minY -= m;
    maxY += m;

    const toX = (i, len) => pad.left + (len <= 1 ? 0 : (i / (len - 1)) * plotW);
    const toY = (v) => pad.top + ((maxY - v) / (maxY - minY)) * plotH;

    for (let t = 0; t <= 5; t++) {
        const val = minY + ((maxY - minY) * t) / 5;
        const y = toY(val);
        svg.appendChild(svgEl("line", {
            x1: pad.left,
            y1: y,
            x2: W - pad.right,
            y2: y,
            stroke: "#243247",
            "stroke-width": 1
        }));
        svg.appendChild(svgEl("text", {
            x: pad.left - 8, y: y + 4, fill: "#8fa3bd", "font-size": 11, "text-anchor": "end"
        }, Math.round(val).toLocaleString("en-US")));
    }

    if (minY < 0 && maxY > 0) {
        const zy = toY(0);
        svg.appendChild(svgEl("line", {
            x1: pad.left, y1: zy, x2: W - pad.right, y2: zy,
            stroke: "rgba(255,255,255,0.3)", "stroke-dasharray": "4 4"
        }));
    }

    const labels = sim.chartLabels || [];
    const stepX = Math.max(1, Math.floor(labels.length / 8));
    for (let i = 0; i < labels.length; i += stepX) {
        svg.appendChild(svgEl("text", {
            x: toX(i, labels.length), y: H - 10, fill: "#8fa3bd", "font-size": 11, "text-anchor": "middle"
        }, labels[i]));
    }

    visible.forEach(s => {
        const pts = s.values.map((v, i) => `${toX(i, s.values.length).toFixed(1)},${toY(v).toFixed(1)}`).join(" ");
        svg.appendChild(svgEl("polyline", {
            fill: "none", stroke: s.color, "stroke-width": 2.4, points: pts, "stroke-linejoin": "round"
        }));
    });

    const crosshair = svgEl("line", {
        x1: 0, y1: pad.top, x2: 0, y2: H - pad.bottom,
        stroke: "rgba(255,255,255,0.35)", "stroke-width": 1, visibility: "hidden"
    });
    svg.appendChild(crosshair);

    const overlay = svgEl("rect", {
        x: pad.left, y: pad.top, width: plotW, height: plotH, fill: "transparent", style: "cursor:crosshair"
    });
    overlay.addEventListener("mousemove", (evt) => {
        if (labels.length === 0) return;
        const rect = svg.getBoundingClientRect();
        const relX = ((evt.clientX - rect.left) / rect.width) * W;
        const ratio = Math.max(0, Math.min(1, (relX - pad.left) / plotW));
        const idx = Math.round(ratio * (labels.length - 1));
        const cx = toX(idx, labels.length);

        crosshair.setAttribute("x1", cx);
        crosshair.setAttribute("x2", cx);
        crosshair.setAttribute("visibility", "visible");

        let html = `<div style="margin-bottom:4px;color:#94a3b8;">Point: <strong>${labels[idx]}</strong></div>`;
        visible.forEach(s => {
            html += `<div style="display:flex;justify-content:space-between;gap:12px;">
                <span style="color:${s.color}">${escapeHtml(s.botName)}</span>
                <strong>${fmtNum(s.values[idx] ?? 0)}</strong>
            </div>`;
        });
        tooltip.innerHTML = html;
        tooltip.classList.remove("hidden");
        const px = evt.clientX - wrap.getBoundingClientRect().left;
        tooltip.style.left = `${px > wrap.clientWidth * 0.65 ? px - 190 : px + 14}px`;
        tooltip.style.top = "12px";
    });
    overlay.addEventListener("mouseleave", () => {
        crosshair.setAttribute("visibility", "hidden");
        tooltip.classList.add("hidden");
    });
    svg.appendChild(overlay);

    wrap.prepend(svg);
}

function drawNetBarSvg(sim) {
    const wrap = el("netBarChartWrap");
    wrap.innerHTML = "";

    const items = sim.standings || [];
    const W = 520, H = 260;
    const pad = {top: 24, right: 16, bottom: 48, left: 62};
    const plotW = W - pad.left - pad.right;
    const plotH = H - pad.top - pad.bottom;

    const svg = svgEl("svg", {viewBox: `0 0 ${W} ${H}`});
    if (!items.length) {
        wrap.appendChild(svg);
        return;
    }

    const vals = items.map(i => i.netChips);
    let minY = Math.min(0, ...vals);
    let maxY = Math.max(0, ...vals);
    if (minY === maxY) {
        minY = -100;
        maxY = 100;
    }
    const padY = (maxY - minY) * 0.14;
    minY -= padY;
    maxY += padY;

    const toY = (v) => pad.top + ((maxY - v) / (maxY - minY)) * plotH;
    const zeroY = toY(0);

    for (let t = 0; t <= 4; t++) {
        const val = minY + ((maxY - minY) * t) / 4;
        const y = toY(val);
        svg.appendChild(svgEl("line", {x1: pad.left, y1: y, x2: W - pad.right, y2: y, stroke: "#243247"}));
        svg.appendChild(svgEl("text", {
            x: pad.left - 6, y: y + 4, fill: "#8fa3bd", "font-size": 10, "text-anchor": "end"
        }, Math.round(val).toLocaleString("en-US")));
    }

    svg.appendChild(svgEl("line", {
        x1: pad.left, y1: zeroY, x2: W - pad.right, y2: zeroY, stroke: "rgba(255,255,255,0.35)"
    }));

    const slotW = plotW / items.length;
    const barW = Math.min(44, slotW * 0.62);

    items.forEach((item, idx) => {
        const cx = pad.left + slotW * idx + slotW / 2;
        const yVal = toY(item.netChips);
        const top = Math.min(zeroY, yVal);
        const h = Math.max(3, Math.abs(yVal - zeroY));
        const fill = item.netChips >= 0 ? "#22c55e" : "#ef4444";

        svg.appendChild(svgEl("rect", {
            x: cx - barW / 2, y: top, width: barW, height: h, rx: 4, fill
        }));
        svg.appendChild(svgEl("text", {
            x: cx,
            y: item.netChips >= 0 ? top - 5 : top + h + 12,
            fill: "#e6edf6", "font-size": 10, "text-anchor": "middle"
        }, fmtSigned(item.netChips)));

        const shortName = item.botName.length > 10 ? item.botName.slice(0, 9) + "…" : item.botName;
        svg.appendChild(svgEl("text", {
            x: cx, y: H - 14, fill: "#8fa3bd", "font-size": 10, "text-anchor": "middle"
        }, shortName));
    });

    wrap.appendChild(svg);
}

function drawWinStyleSvg(sim) {
    const wrap = el("winRateChartWrap");
    wrap.innerHTML = "";

    const items = sim.standings || [];
    const W = 520, H = 260;
    const pad = {top: 28, right: 16, bottom: 48, left: 44};
    const plotW = W - pad.left - pad.right;
    const plotH = H - pad.top - pad.bottom;

    const svg = svgEl("svg", {viewBox: `0 0 ${W} ${H}`});
    if (!items.length) {
        wrap.appendChild(svg);
        return;
    }

    const isMultiSng = sim.mode === "SNG" && sim.totalTournamentsPlayed > 1;
    const maxPct = Math.min(100, Math.max(
        25,
        ...items.map(i => Math.max(i.handWinPercent, i.vpipPercent, i.pfrPercent, i.tournamentWinPercent))
    ) * 1.15);

    const toY = (pct) => pad.top + ((maxPct - pct) / maxPct) * plotH;
    const baseY = pad.top + plotH;

    // Top mini-legend
    const legendItems = isMultiSng
        ? [["SNG Win %", "#f59e0b"], ["Hand Win %", "#38bdf8"]]
        : [["Hand Win %", "#22c55e"], ["VPIP %", "#38bdf8"], ["PFR %", "#a78bfa"]];

    legendItems.forEach(([label, color], i) => {
        const lx = pad.left + i * 115;
        svg.appendChild(svgEl("rect", {x: lx, y: 6, width: 10, height: 10, rx: 2, fill: color}));
        svg.appendChild(svgEl("text", {x: lx + 14, y: 15, fill: "#8fa3bd", "font-size": 10}, label));
    });

    for (let t = 0; t <= 4; t++) {
        const val = (maxPct * t) / 4;
        const y = toY(val);
        svg.appendChild(svgEl("line", {x1: pad.left, y1: y, x2: W - pad.right, y2: y, stroke: "#243247"}));
        svg.appendChild(svgEl("text", {
            x: pad.left - 6, y: y + 4, fill: "#8fa3bd", "font-size": 10, "text-anchor": "end"
        }, val.toFixed(0) + "%"));
    }

    const slotW = plotW / items.length;
    const barCount = isMultiSng ? 2 : 3;
    const barW = Math.min(16, (slotW * 0.72) / barCount);

    items.forEach((item, idx) => {
        const cx = pad.left + slotW * idx + slotW / 2;
        const metrics = isMultiSng
            ? [[item.tournamentWinPercent, "#f59e0b"], [item.handWinPercent, "#38bdf8"]]
            : [[item.handWinPercent, "#22c55e"], [item.vpipPercent, "#38bdf8"], [item.pfrPercent, "#a78bfa"]];

        const totalGroupW = metrics.length * barW + (metrics.length - 1) * 2;
        const startX = cx - totalGroupW / 2;

        metrics.forEach(([val, color], mIdx) => {
            const x = startX + mIdx * (barW + 2);
            const y = toY(val);
            svg.appendChild(svgEl("rect", {
                x, y, width: barW, height: Math.max(2, baseY - y), rx: 2, fill: color
            }));
        });

        const shortName = item.botName.length > 10 ? item.botName.slice(0, 9) + "…" : item.botName;
        svg.appendChild(svgEl("text", {
            x: cx, y: H - 14, fill: "#8fa3bd", "font-size": 10, "text-anchor": "middle"
        }, shortName));
    });

    wrap.appendChild(svg);
}

function escapeHtml(s) {
    return String(s)
        .replaceAll("&", "&amp;")
        .replaceAll("<", "&lt;")
        .replaceAll(">", "&gt;")
        .replaceAll('"', "&quot;");
}

function renderNeuralReads(sim) {
    const card = el("neuralReadsCard");
    const reads = sim.neuralReads || [];
    if (!reads.length) {
        card.classList.add("hidden");
        return;
    }
    card.classList.remove("hidden");
    el("neuralReadsTable").querySelector("tbody").innerHTML = reads.map(r => `
        <tr>
            <td><strong>${escapeHtml(r.observerBotName)}</strong></td>
            <td>${escapeHtml(r.opponentName)}</td>
            <td><span class="style-tag">${escapeHtml(r.archetype)}</span></td>
            <td>${r.handsObserved}</td>
            <td>${r.vpipPercent}% / ${r.pfrPercent}%</td>
            <td>${r.flopFoldPercent}%</td>
            <td>${r.trAggroPercent}%</td>
            <td>${r.wtsdPercent}%</td>
        </tr>
    `).join("");
}

init();