// ============================================================================
// AI Lab: Fully Configurable Neural Network Training Studio
// ============================================================================

const labState = {
    meta: null,
    selectedOppWeights: new Map(), // id -> number
    selectedEvalWeights: new Map(), // id -> number
    selectedDatasetIds: new Set(),
    filterBots: new Set(),
    filterPhases: new Set(["PRE_FLOP", "FLOP", "TURN", "RIVER"]),
    selectedFeatureGroups: new Set(),
    pollTimer: null,
    previewTimer: null
};

const LAB_ACTIONS = ["Fold", "Check / Call", "Bet / Raise S", "Bet / Raise M", "Bet / Raise L", "All-In"];

async function loadAiLabMetadata() {
    try {
        const meta = await api("/api/training/metadata");
        labState.meta = meta;

        if (labState.selectedFeatureGroups.size === 0 && Array.isArray(meta.featureGroups)) {
            meta.featureGroups.forEach(g => labState.selectedFeatureGroups.add(g.id));
        }

        renderFeatureGroups();
        renderBaseModelAndTeacherSelects();
        renderOpponentPicker();
        renderEvalOpponentPicker();
        renderDatasetList();
        renderPresets();
        updateLabBadges();
        refreshSavedModels();
        pollTrainingStatus();
        scheduleDatasetPreview();
    } catch (err) {
        const errBox = el("trainError");
        if (errBox) {
            errBox.textContent = "Failed to load AI Lab metadata: " + err.message;
            errBox.classList.remove("hidden");
        }
    }
}

function bindAiLabEvents() {
    el("trainForm").addEventListener("submit", startTraining);
    el("stopTrainBtn").addEventListener("click", stopTraining);
    el("refreshModelsBtn").addEventListener("click", () => loadAiLabMetadata());
    el("refreshDatasetsBtn").addEventListener("click", refreshDatasets);
    el("generateDatasetBtn").addEventListener("click", generateDatasetFromLab);

    // Accordion toggles
    document.querySelectorAll(".lab-accordion-head").forEach(btn => {
        btn.addEventListener("click", () => {
            const card = btn.closest(".lab-accordion");
            const body = card.querySelector(".lab-accordion-body");
            const isOpen = !body.classList.contains("hidden");
            body.classList.toggle("hidden", isOpen);
            btn.classList.toggle("open", !isOpen);
        });
    });

    // Hidden layer quick presets
    document.querySelectorAll("[data-arch-preset]").forEach(btn => {
        btn.addEventListener("click", () => {
            const [h1, h2] = btn.dataset.archPreset.split(",").map(Number);
            el("nnHidden1").value = h1;
            el("nnHidden2").value = h2;
            updateLabBadges();
        });
    });

    // Base model disables architecture editing (fine-tune preserves checkpoint dims)
    el("nnBaseModel").addEventListener("change", () => {
        const ft = Boolean(el("nnBaseModel").value);
        ["nnHidden1", "nnHidden2", "nnDeepAllIn"].forEach(id => {
            el(id).disabled = ft;
        });
        el("labFeatureGroups").classList.toggle("disabled-group", ft);
        el("nnFineTuneHint").classList.toggle("hidden", !ft);
        updateLabBadges();
    });

    // Opponent mode toggle (preset vs custom individual bots)
    el("nnOppMode").addEventListener("change", () => {
        const isCustom = el("nnOppMode").value === "CUSTOM";
        el("nnPresetOppWrap").classList.toggle("hidden", isCustom);
        el("nnCustomOppWrap").classList.toggle("hidden", !isCustom);
        updateLabBadges();
    });

    // Custom opponent quick helpers
    el("oppSelectGtoArch").addEventListener("click", () => {
        labState.selectedOppWeights.clear();
        (labState.meta?.selectableBots || []).forEach(b => {
            if (b.id === "BUILTIN:GTO_MATH") labState.selectedOppWeights.set(b.id, 4);
            if (b.id === "ARCHETYPE:LIMP_TRAPPER") labState.selectedOppWeights.set(b.id, 2);
            if (b.id === "ARCHETYPE:CALLING_STATION") labState.selectedOppWeights.set(b.id, 1);
            if (b.id === "ARCHETYPE:NIT") labState.selectedOppWeights.set(b.id, 1);
            if (b.id === "ARCHETYPE:MANIAC") labState.selectedOppWeights.set(b.id, 1);
        });
        renderOpponentPicker();
        updateLabBadges();
    });

    el("oppSelectBuiltins").addEventListener("click", () => {
        labState.selectedOppWeights.clear();
        (labState.meta?.selectableBots || []).forEach(b => {
            if (b.source === "BUILTIN") labState.selectedOppWeights.set(b.id, 1);
        });
        renderOpponentPicker();
        updateLabBadges();
    });

    el("oppClearAll").addEventListener("click", () => {
        labState.selectedOppWeights.clear();
        renderOpponentPicker();
        updateLabBadges();
    });

    el("nnUseCustomEval").addEventListener("change", () => {
        el("nnCustomEvalWrap").classList.toggle("hidden", !el("nnUseCustomEval").checked);
    });

    // Training mode toggles offline / online fields
    el("nnTrainingMode").addEventListener("change", syncModeVisibility);
    el("nnImitationWarmup").addEventListener("change", () => {
        el("nnWarmupWrap").classList.toggle("hidden", !el("nnImitationWarmup").checked);
    });
    el("nnUseKlAnchor").addEventListener("change", () => {
        el("nnKlCoef").disabled = !el("nnUseKlAnchor").checked;
    });
    el("nnGateByVpip").addEventListener("change", () => {
        const on = el("nnGateByVpip").checked;
        el("nnVpipMin").disabled = !on;
        el("nnVpipMax").disabled = !on;
    });
    el("nnAutoRegister").addEventListener("change", () => {
        el("nnRegBankroll").disabled = !el("nnAutoRegister").checked;
    });

    // Dataset filter triggers
    ["dsFilterShowdown", "dsFilterWinners", "dsFilterMinPot"].forEach(id => {
        el(id).addEventListener("change", scheduleDatasetPreview);
        el(id).addEventListener("input", scheduleDatasetPreview);
    });
    document.querySelectorAll("[data-phase-filter]").forEach(cb => {
        cb.addEventListener("change", () => {
            const phase = cb.dataset.phaseFilter;
            if (cb.checked) labState.filterPhases.add(phase);
            else labState.filterPhases.delete(phase);
            scheduleDatasetPreview();
        });
    });

    el("nnHidden1").addEventListener("input", updateLabBadges);
    el("nnHidden2").addEventListener("input", updateLabBadges);
    el("nnTableSize").addEventListener("input", updateLabBadges);
    el("nnStage1Hands").addEventListener("input", updateLabBadges);
    el("nnStage2Hands").addEventListener("input", updateLabBadges);
    el("nnDatasetEpochs").addEventListener("input", updateLabBadges);
    el("nnLearningRate").addEventListener("input", updateLabBadges);

    syncModeVisibility();
}

function syncModeVisibility() {
    const mode = el("nnTrainingMode").value;
    const usesOffline = mode === "OFFLINE_ONLY" || mode === "OFFLINE_PRETRAIN_THEN_RL";
    const usesOnline = mode !== "OFFLINE_ONLY";
    el("nnOfflineOpts").classList.toggle("hidden", !usesOffline);
    el("nnOnlineStagesWrap").classList.toggle("hidden", !usesOnline);
    updateLabBadges();
}

function renderPresets() {
    const box = el("labPresetsBar");
    const presets = labState.meta?.presets || [];
    box.innerHTML = presets.map(p => `
        <button type="button" class="preset-pill" data-lab-preset="${escapeHtml(p.id)}" title="${escapeHtml(p.description || "")}">
            ${escapeHtml(p.label)}
        </button>
    `).join("");

    box.querySelectorAll("[data-lab-preset]").forEach(btn => {
        btn.addEventListener("click", () => {
            const preset = presets.find(p => p.id === btn.dataset.labPreset);
            if (!preset) return;
            applyPresetConfig(preset.config || {});
            box.querySelectorAll(".preset-pill").forEach(x => x.classList.toggle("active", x === btn));
        });
    });
}

function applyPresetConfig(c) {
    const setVal = (id, val) => {
        if (val !== undefined && val !== null && el(id)) el(id).value = val;
    };
    const setChk = (id, val) => {
        if (val !== undefined && val !== null && el(id)) el(id).checked = Boolean(val);
    };
    setVal("nnTrainingMode", c.trainingMode);
    setVal("nnOfflineAlgo", c.offlineAlgorithm);
    setVal("nnDatasetEpochs", c.datasetEpochs);
    setVal("nnDatasetBatchSize", c.datasetBatchSize);
    setVal("nnDatasetLr", c.datasetLearningRate);
    setVal("nnHidden1", c.hidden1);
    setVal("nnHidden2", c.hidden2);
    setVal("nnStage1Hands", c.stage1Hands);
    setVal("nnStage2Hands", c.stage2Hands);
    setVal("nnEvalInterval", c.evalInterval);
    setVal("nnEvalHands", c.evalHands);
    setVal("nnTrainMcTrials", c.trainMcTrials);
    setVal("nnEvalMcTrials", c.evalMcTrials);
    setVal("nnLearningRate", c.learningRate);
    setVal("nnEntropyCoef", c.entropyCoef);
    setChk("nnImitationWarmup", c.imitationWarmup);
    setVal("nnWarmupRatio", c.warmupRatio);
    setChk("nnUseKlAnchor", c.useKlAnchor);
    setVal("nnKlCoef", c.klCoef);
    setVal("nnSelfPlayProb", c.selfPlaySnapshotProb);
    setVal("nnSelfPlayPool", c.selfPlayPoolSize);
    setVal("nnS1Opp", c.stage1Opponent);
    setChk("nnGateByVpip", c.gateByVpip);
    setVal("nnVpipMin", c.vpipMin);
    setVal("nnVpipMax", c.vpipMax);

    syncModeVisibility();
    el("nnWarmupWrap").classList.toggle("hidden", !el("nnImitationWarmup").checked);
    el("nnKlCoef").disabled = !el("nnUseKlAnchor").checked;
    el("nnVpipMin").disabled = !el("nnGateByVpip").checked;
    el("nnVpipMax").disabled = !el("nnGateByVpip").checked;
    updateLabBadges();
}

function renderFeatureGroups() {
    const groups = labState.meta?.featureGroups || [];
    const box = el("labFeatureGroups");
    box.innerHTML = groups.map(g => {
        const checked = labState.selectedFeatureGroups.has(g.id);
        return `
            <label class="feat-chip ${checked ? "active" : ""}">
                <input type="checkbox" data-feat-group="${escapeHtml(g.id)}" ${checked ? "checked" : ""}/>
                <span>${escapeHtml(g.label)}</span>
                <small>${g.count}</small>
            </label>
        `;
    }).join("");

    box.querySelectorAll("[data-feat-group]").forEach(cb => {
        cb.addEventListener("change", () => {
            const id = cb.dataset.featGroup;
            if (cb.checked) labState.selectedFeatureGroups.add(id);
            else if (labState.selectedFeatureGroups.size > 1) labState.selectedFeatureGroups.delete(id);
            else cb.checked = true;
            renderFeatureGroups();
            updateLabBadges();
        });
    });
}

function renderBaseModelAndTeacherSelects() {
    const models = labState.meta?.savedModels || [];
    const baseSel = el("nnBaseModel");
    const prevBase = baseSel.value;
    baseSel.innerHTML = `<option value="">Train Fresh (Random Init)</option>` +
        models.map(m => {
            const arch = m.hidden1 > 0 ? ` · ${m.inputDim}→${m.hidden1}→${m.hidden2}` : "";
            return `<option value="${escapeHtml(m.fileName)}">${escapeHtml(m.displayName)}${arch}</option>`;
        }).join("");
    if (prevBase && models.some(m => m.fileName === prevBase)) {
        baseSel.value = prevBase;
    }

    const bots = labState.meta?.selectableBots || [];
    const teacherSel = el("nnWarmupTeacher");
    const prevTeacher = teacherSel.value;
    teacherSel.innerHTML = bots.map(b =>
        `<option value="${escapeHtml(b.id)}">[${b.source}] ${escapeHtml(b.name)}</option>`
    ).join("");
    if (prevTeacher && bots.some(b => b.id === prevTeacher)) {
        teacherSel.value = prevTeacher;
    } else if (bots.some(b => b.id === "BUILTIN:GTO_MATH")) {
        teacherSel.value = "BUILTIN:GTO_MATH";
    }
}

function renderBotSelectionList(containerId, weightsMap, onUpdate) {
    const box = el(containerId);
    const bots = labState.meta?.selectableBots || [];
    const groups = [
        ["BUILTIN", "Built-in Strategies"],
        ["ARCHETYPE", "Opponent Archetypes"],
        ["ARENA", "Arena Bot Pool (incl. Custom & NN)"],
        ["MODEL", "Saved Models (./models)"]
    ];

    let totalWeight = 0;
    for (const w of weightsMap.values()) totalWeight += Math.max(0.1, Number(w) || 1);

    let html = "";
    for (const [src, title] of groups) {
        const list = bots.filter(b => b.source === src);
        if (!list.length) continue;
        html += `<div class="opp-group-label">${escapeHtml(title)}</div>`;
        html += list.map(b => {
            const checked = weightsMap.has(b.id);
            const w = checked ? weightsMap.get(b.id) : 1;
            const share = (checked && totalWeight > 0) ? ((w * 100) / totalWeight).toFixed(0) + "%" : "—";
            return `
                <div class="opp-row ${checked ? "selected" : ""}">
                    <label class="opp-check" title="${escapeHtml(b.description || "")}">
                        <input type="checkbox" data-opp-id="${escapeHtml(b.id)}" ${checked ? "checked" : ""}/>
                        <span class="opp-name">${escapeHtml(b.name)}</span>
                        <span class="style-tag">${escapeHtml(b.type)}</span>
                    </label>
                    <div class="opp-weight-wrap">
                        <input type="number" class="opp-weight" min="0.1" max="100" step="0.5"
                               data-opp-weight="${escapeHtml(b.id)}" value="${w}" ${checked ? "" : "disabled"}/>
                        <span class="opp-share">${share}</span>
                    </div>
                </div>
            `;
        }).join("");
    }
    box.innerHTML = html;

    box.querySelectorAll("[data-opp-id]").forEach(cb => {
        cb.addEventListener("change", () => {
            const id = cb.dataset.oppId;
            if (cb.checked) weightsMap.set(id, 1);
            else weightsMap.delete(id);
            onUpdate();
        });
    });

    box.querySelectorAll("[data-opp-weight]").forEach(inp => {
        inp.addEventListener("change", () => {
            const id = inp.dataset.oppWeight;
            const val = Math.max(0.1, Math.min(100, Number(inp.value) || 1));
            if (weightsMap.has(id)) {
                weightsMap.set(id, val);
                onUpdate();
            }
        });
    });
}

function renderOpponentPicker() {
    renderBotSelectionList("nnCustomOppList", labState.selectedOppWeights, () => {
        renderOpponentPicker();
        updateLabBadges();
    });
}

function renderEvalOpponentPicker() {
    renderBotSelectionList("nnCustomEvalList", labState.selectedEvalWeights, () => {
        renderEvalOpponentPicker();
        updateLabBadges();
    });
}

async function refreshDatasets() {
    try {
        const list = await api("/api/training/datasets");
        if (labState.meta) labState.meta.datasets = list;
        renderDatasetList();
        scheduleDatasetPreview();
    } catch (err) {
        console.warn(err);
    }
}

async function generateDatasetFromLab() {
    const btn = el("generateDatasetBtn");
    const orig = btn.textContent;
    btn.disabled = true;
    btn.textContent = "Generating...";
    try {
        const hands = Math.max(20, Math.min(5000, Number(el("dsGenHands").value) || 300));
        const res = await api("/api/training/datasets/generate", {
            method: "POST",
            body: JSON.stringify({
                mode: el("dsGenMode").value,
                handCount: hands,
                tournamentCount: Math.max(1, Math.round(hands / 60)),
                smallBlind: Number(el("nnSmallBlind").value) || 10,
                bigBlind: Number(el("nnBigBlind").value) || 20,
                startingStack: Number(el("nnStartingStack").value) || 2000,
                botIds: (state.bots || []).slice(0, 6).map(b => b.id)
            })
        });
        if (labState.meta) labState.meta.datasets = res.datasets || [];
        labState.selectedDatasetIds.add(res.simulationId);
        renderDatasetList();
        scheduleDatasetPreview();
        updateLabBadges();
        // Also refresh simulation history tab
        state.history = await api("/api/simulations");
    } catch (err) {
        el("trainError").textContent = "Dataset generation failed: " + err.message;
        el("trainError").classList.remove("hidden");
    } finally {
        btn.disabled = false;
        btn.textContent = orig;
    }
}

function renderDatasetList() {
    const datasets = labState.meta?.datasets || [];
    const box = el("nnDatasetsList");

    if (!datasets.length) {
        box.innerHTML = `<p class="hint" style="margin:6px 0 0;">No recorded logs yet. Run a simulation or click <strong>+ Generate Log</strong> above.</p>`;
        renderDatasetBotFilterChips([]);
        return;
    }

    const botSet = new Set();
    datasets.forEach(d => (d.botNames || []).forEach(n => botSet.add(n)));

    box.innerHTML = datasets.map(d => {
        const checked = labState.selectedDatasetIds.has(d.id);
        return `
            <div class="ds-item ${checked ? "selected" : ""}">
                <label class="ds-check">
                    <input type="checkbox" data-ds-id="${escapeHtml(d.id)}" ${checked ? "checked" : ""}/>
                    <div>
                        <strong>${escapeHtml(d.id)} · ${escapeHtml(d.mode)} · ${d.handsCount}h</strong>
                        <div class="ds-sub">${fmtNum(d.samplesCount)} samples · ${d.smallBlind}/${d.bigBlind} · SD ${d.showdownHandsCount}</div>
                        <div class="ds-sub">${escapeHtml((d.botNames || []).join(", "))}</div>
                    </div>
                </label>
                <button type="button" class="mini-btn del" data-ds-del="${escapeHtml(d.id)}" title="Delete log">×</button>
            </div>
        `;
    }).join("");

    box.querySelectorAll("[data-ds-id]").forEach(cb => {
        cb.addEventListener("change", () => {
            const id = cb.dataset.dsId;
            if (cb.checked) labState.selectedDatasetIds.add(id);
            else labState.selectedDatasetIds.delete(id);
            renderDatasetList();
            scheduleDatasetPreview();
            updateLabBadges();
        });
    });

    box.querySelectorAll("[data-ds-del]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.dsDel;
            await api(`/api/training/datasets/${encodeURIComponent(id)}`, {method: "DELETE"});
            labState.selectedDatasetIds.delete(id);
            await refreshDatasets();
            updateLabBadges();
        });
    });

    renderDatasetBotFilterChips(Array.from(botSet));
}

function renderDatasetBotFilterChips(botNames) {
    const box = el("dsFilterBots");
    if (!botNames.length) {
        box.innerHTML = `<span class="hint" style="margin:0;">All bots</span>`;
        return;
    }
    box.innerHTML = botNames.map(name => {
        const active = labState.filterBots.has(name);
        return `<button type="button" class="filter-chip ${active ? "active" : ""}" data-ds-bot="${escapeHtml(name)}">${escapeHtml(name)}</button>`;
    }).join("");

    box.querySelectorAll("[data-ds-bot]").forEach(btn => {
        btn.addEventListener("click", () => {
            const name = btn.dataset.dsBot;
            if (labState.filterBots.has(name)) labState.filterBots.delete(name);
            else labState.filterBots.add(name);
            renderDatasetBotFilterChips(botNames);
            scheduleDatasetPreview();
        });
    });
}

function currentDatasetFilter() {
    return {
        datasetIds: Array.from(labState.selectedDatasetIds),
        playerNames: Array.from(labState.filterBots),
        phases: Array.from(labState.filterPhases),
        showdownOnly: el("dsFilterShowdown").checked,
        winnersOnly: el("dsFilterWinners").checked,
        minPotBb: Number(el("dsFilterMinPot").value) || 0
    };
}

function scheduleDatasetPreview() {
    if (labState.previewTimer) clearTimeout(labState.previewTimer);
    labState.previewTimer = setTimeout(async () => {
        try {
            const prev = await api("/api/training/datasets/preview", {
                method: "POST",
                body: JSON.stringify(currentDatasetFilter())
            });
            el("dsPreviewBanner").innerHTML =
                `Matched: <strong>${fmtNum(prev.matchingSamples)}</strong> samples across ` +
                `<strong>${fmtNum(prev.matchingHands)}</strong> hands (${prev.selectedDatasets} log(s))` +
                (prev.matchedBots?.length ? ` · Bots: ${escapeHtml(prev.matchedBots.join(", "))}` : "");
            updateLabBadges(prev.matchingSamples);
        } catch (ignored) {
        }
    }, 150);
}

function updateLabBadges(previewSamples = null) {
    const groups = labState.meta?.featureGroups || [];
    const featCount = groups
        .filter(g => labState.selectedFeatureGroups.has(g.id))
        .reduce((acc, g) => acc + g.count, 0);
    const ft = Boolean(el("nnBaseModel").value);
    el("badgeModel").textContent = ft
        ? `Fine-tune`
        : `${featCount}f · ${el("nnHidden1").value}×${el("nnHidden2").value}`;

    const isCustomOpp = el("nnOppMode").value === "CUSTOM";
    el("badgeOpps").textContent = isCustomOpp
        ? `${labState.selectedOppWeights.size} custom`
        : el("nnS1Opp").value;

    const dsCount = labState.selectedDatasetIds.size;
    el("badgeData").textContent = previewSamples !== null
        ? `${fmtNum(previewSamples)} smp`
        : (dsCount > 0 ? `${dsCount} logs` : el("nnTrainingMode").value);

    const mode = el("nnTrainingMode").value;
    el("badgeSchedule").textContent = mode === "OFFLINE_ONLY"
        ? `${el("nnDatasetEpochs").value} ep`
        : `${fmtNum(Number(el("nnStage1Hands").value) + Number(el("nnStage2Hands").value))}h`;

    el("badgeOptim").textContent = `lr ${el("nnLearningRate").value}`;
}

function mapWeightsToSpecs(weightsMap) {
    const bots = labState.meta?.selectableBots || [];
    const out = [];
    for (const [id, weight] of weightsMap.entries()) {
        const b = bots.find(x => x.id === id);
        if (!b) continue;
        out.push({
            id: b.id,
            name: b.name,
            source: b.source,
            type: b.type,
            weight: Number(weight) || 1.0,
            modelFile: b.modelFile || null
        });
    }
    return out;
}

function findWarmupTeacherSpec() {
    const id = el("nnWarmupTeacher").value;
    const bots = labState.meta?.selectableBots || [];
    const b = bots.find(x => x.id === id);
    if (!b) return null;
    return {id: b.id, name: b.name, source: b.source, type: b.type, weight: 1.0, modelFile: b.modelFile || null};
}

function buildTrainingPayload() {
    const isCustomOpp = el("nnOppMode").value === "CUSTOM";
    const useCustomEval = el("nnUseCustomEval").checked;
    const baseFile = el("nnBaseModel").value || null;

    return {
        modelName: el("nnName").value.trim() || "AlphaHoldem-custom",
        tableSize: Number(el("nnTableSize").value),
        hidden1: Number(el("nnHidden1").value),
        hidden2: Number(el("nnHidden2").value),
        allowDeepAllIn: el("nnDeepAllIn").checked,
        baseModelFile: baseFile,
        featureGroups: baseFile ? [] : Array.from(labState.selectedFeatureGroups),

        trainingMode: el("nnTrainingMode").value,
        offlineAlgorithm: el("nnOfflineAlgo").value,
        datasetEpochs: Number(el("nnDatasetEpochs").value),
        datasetBatchSize: Number(el("nnDatasetBatchSize").value),
        datasetLearningRate: Number(el("nnDatasetLr").value),
        datasetFilter: currentDatasetFilter(),

        stage1Opponent: el("nnS1Opp").value,
        selectedOpponents: isCustomOpp ? mapWeightsToSpecs(labState.selectedOppWeights) : [],
        evalOpponents: useCustomEval ? mapWeightsToSpecs(labState.selectedEvalWeights) : [],
        warmupTeacher: findWarmupTeacherSpec(),

        stage1Hands: Number(el("nnStage1Hands").value),
        stage2Hands: Number(el("nnStage2Hands").value),
        smallBlind: Number(el("nnSmallBlind").value),
        bigBlind: Number(el("nnBigBlind").value),
        startingStack: Number(el("nnStartingStack").value),
        sessionLength: Number(el("nnSessionLength").value),
        trainMcTrials: Number(el("nnTrainMcTrials").value),

        imitationWarmup: el("nnImitationWarmup").checked,
        warmupRatio: Number(el("nnWarmupRatio").value),
        warmupTemp: Number(el("nnWarmupTemp").value),
        warmupBatchHands: Number(el("nnWarmupBatchHands").value),
        warmupLrMultiplier: Number(el("nnWarmupLrMult").value),
        warmupEntropyCoef: Number(el("nnWarmupEntCoef").value),

        tempStart: Number(el("nnTempStart").value),
        tempEnd: Number(el("nnTempEnd").value),

        selfPlaySnapshotProb: Number(el("nnSelfPlayProb").value),
        selfPlayPoolSize: Number(el("nnSelfPlayPool").value),
        selfPlaySnapshotInterval: Number(el("nnSelfPlayInterval").value),
        selfPlayTemp: Number(el("nnSelfPlayTemp").value),

        learningRate: Number(el("nnLearningRate").value),
        lrDecayFactor: Number(el("nnLrDecay").value),
        actorLrScale: Number(el("nnActorLrScale").value),
        criticLrScale: Number(el("nnCriticLrScale").value),
        entropyCoef: Number(el("nnEntropyCoef").value),
        useKlAnchor: el("nnUseKlAnchor").checked,
        klCoef: Number(el("nnKlCoef").value),
        onlineBatchHands: Number(el("nnOnlineBatchHands").value),
        actorGradClip: Number(el("nnActorGradClip").value),
        criticGradClip: Number(el("nnCriticGradClip").value),
        weightDecay: Number(el("nnWeightDecay").value),
        policyWeightDecay: Number(el("nnPolicyWeightDecay").value),
        rewardScaleBb: Number(el("nnRewardScaleBb").value),
        rewardClip: Number(el("nnRewardClip").value),

        evalInterval: Number(el("nnEvalInterval").value),
        evalHands: Number(el("nnEvalHands").value),
        evalBlockLength: Number(el("nnEvalBlockLen").value),
        evalTemp: Number(el("nnEvalTemp").value),
        evalMcTrials: Number(el("nnEvalMcTrials").value),
        gateByVpip: el("nnGateByVpip").checked,
        vpipMin: Number(el("nnVpipMin").value),
        vpipMax: Number(el("nnVpipMax").value),

        autoRegisterBot: el("nnAutoRegister").checked,
        registeredBankroll: Number(el("nnRegBankroll").value),
        seed: Number(el("nnSeed").value || 0)
    };
}

async function startTraining(e) {
    e.preventDefault();
    const errBox = el("trainError");
    errBox.classList.add("hidden");

    const payload = buildTrainingPayload();
    if (el("nnOppMode").value === "CUSTOM" && payload.selectedOpponents.length === 0 && payload.trainingMode !== "OFFLINE_ONLY") {
        errBox.textContent = "Select at least one opponent bot or switch back to Preset League.";
        errBox.classList.remove("hidden");
        return;
    }

    try {
        const p = await api("/api/training/start", {
            method: "POST",
            body: JSON.stringify(payload)
        });
        renderRunConfigSummary(payload);
        renderTrainingProgress(p);
        startTrainPolling();
    } catch (err) {
        errBox.textContent = err.message;
        errBox.classList.remove("hidden");
    }
}

function renderRunConfigSummary(payload) {
    const box = el("activeRunSummary");
    if (!box) return;
    const opps = payload.selectedOpponents?.length
        ? payload.selectedOpponents.map(o => `${o.name} (×${o.weight})`).join(", ")
        : payload.stage1Opponent;
    box.innerHTML = `
        <div class="run-summary-grid">
            <div><span class="hint">Mode</span><strong>${escapeHtml(payload.trainingMode)}</strong></div>
            <div><span class="hint">Model</span><strong>${escapeHtml(payload.baseModelFile ? "Fine-tune " + payload.baseModelFile : `${payload.hidden1}×${payload.hidden2}`)}</strong></div>
            <div><span class="hint">LR / Entropy</span><strong>${payload.learningRate} / ${payload.entropyCoef}</strong></div>
            <div><span class="hint">Table / Stack</span><strong>${payload.tableSize}-max · ${payload.smallBlind}/${payload.bigBlind} (${payload.startingStack})</strong></div>
            <div><span class="hint">Opponents</span><strong>${escapeHtml(opps)}</strong></div>
            <div><span class="hint">KL / Warmup</span><strong>${payload.useKlAnchor ? "KL " + payload.klCoef : "KL off"} · ${payload.imitationWarmup ? "Warmup " + Math.round(payload.warmupRatio * 100) + "%" : "No warmup"}</strong></div>
        </div>
    `;
    el("activeRunCard").classList.remove("hidden");
}

async function stopTraining() {
    await api("/api/training/stop", {method: "POST"});
    await pollTrainingStatus();
}

function startTrainPolling() {
    if (labState.pollTimer) clearInterval(labState.pollTimer);
    labState.pollTimer = setInterval(pollTrainingStatus, 600);
}

async function pollTrainingStatus() {
    try {
        const p = await api("/api/training/status");
        renderTrainingProgress(p);
        if (p.status === "RUNNING") {
            if (!labState.pollTimer) startTrainPolling();
        } else {
            if (labState.pollTimer) {
                clearInterval(labState.pollTimer);
                labState.pollTimer = null;
            }
            if (p.status === "COMPLETED" || p.status === "STOPPED") {
                await refreshBots();
                await refreshSavedModels();
            }
        }
    } catch (ignored) {
    }
}

function renderTrainingProgress(p) {
    const isRunning = p.status === "RUNNING";
    el("startTrainBtn").disabled = isRunning;
    el("stopTrainBtn").disabled = !isRunning;

    const stageMap = {
        IDLE: "Waiting to start training",
        OFFLINE_PRETRAIN: "Offline Dataset Training (Pretrain)",
        STAGE_1_VS_HEURISTIC: "Stage 1: Training vs Selected Opponents",
        STAGE_2_SELF_PLAY: "Stage 2: Self-Play League",
        DONE: p.status === "STOPPED" ? "Training stopped (best weights saved)" : "Training completed — model saved!"
    };
    el("trainStageLabel").textContent = stageMap[p.currentStage] || p.currentStage;
    el("trainSpeedBadge").textContent = isRunning
        ? (p.currentStage === "OFFLINE_PRETRAIN"
            ? `Epoch ${p.datasetEpochsCompleted}/${p.datasetEpochsPlanned}`
            : `${fmtNum(Math.round(p.handsPerSecond))} hands/s`)
        : p.status;
    el("trainProgressBar").style.width = `${Math.min(100, p.progressPercent || 0)}%`;

    if (p.errorMessage) {
        el("trainError").textContent = p.errorMessage;
        el("trainError").classList.remove("hidden");
    }

    const parts = [];
    if (p.datasetEpochsPlanned > 0) parts.push(`Dataset Epochs: ${p.datasetEpochsCompleted}/${p.datasetEpochsPlanned} (${fmtNum(p.datasetSamplesUsed)} samples)`);
    if (p.totalHandsPlanned > 0) parts.push(`RL Hands: ${fmtNum(p.handsCompleted)}/${fmtNum(p.totalHandsPlanned)} (${p.progressPercent}%)`);
    if (p.elapsedMillis > 0) parts.push(`Time: ${(p.elapsedMillis / 1000).toFixed(1)}s`);
    if (p.savedFileName) parts.push(`Saved: models/${p.savedFileName}`);
    if (p.summaryNote) parts.push(p.summaryNote);
    if (parts.length) el("trainProgressText").textContent = parts.join(" · ");

    el("trainKpiGrid").innerHTML = `
        <div class="kpi-card">
            <div class="kpi-label">Base → S1 → Latest (BB/100)</div>
            <div class="kpi-value ${p.latestEvalBb100 >= 0 ? "pos" : "neg"}">${p.baselineBb100} → ${p.stage1Bb100} → ${p.latestEvalBb100}</div>
            <div class="kpi-sub">Best checkpoint: ${p.bestEvalBb100} BB/100</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Win % (Eval Suite)</div>
            <div class="kpi-value" style="color:var(--blue)">${p.latestWinPercent}%</div>
            <div class="kpi-sub">VPIP ${p.vpipPercent}% · PFR ${p.pfrPercent}%</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Policy / Value Loss</div>
            <div class="kpi-value">${p.latestPolicyLoss} / ${p.latestValueLoss}</div>
            <div class="kpi-sub">Entropy: ${p.latestEntropy}</div>
        </div>
        <div class="kpi-card">
            <div class="kpi-label">Dataset Training</div>
            <div class="kpi-value">${fmtNum(p.datasetSamplesUsed || 0)}</div>
            <div class="kpi-sub">Epochs: ${p.datasetEpochsCompleted || 0}/${p.datasetEpochsPlanned || 0}</div>
        </div>
    `;

    drawTrainEvalSvg(p.checkpoints || []);
    drawTrainLossSvg(p.checkpoints || []);
    renderActionDistribution(p.actionDistributionPercent || []);
}

function drawTrainEvalSvg(checkpoints) {
    const wrap = el("trainEvalChartWrap");
    wrap.innerHTML = "";
    const W = 860, H = 300;
    const pad = {top: 24, right: 20, bottom: 34, left: 64};
    const plotW = W - pad.left - pad.right;
    const plotH = H - pad.top - pad.bottom;

    const svg = svgEl("svg", {viewBox: `0 0 ${W} ${H}`});
    if (!checkpoints.length) {
        svg.appendChild(svgEl("text", {
            x: W / 2, y: H / 2, fill: "#8fa3bd", "text-anchor": "middle", "font-size": 13
        }, "No training data yet"));
        wrap.appendChild(svg);
        return;
    }

    const vals = checkpoints.map(c => c.bbPer100);
    let minY = Math.min(-10, ...vals);
    let maxY = Math.max(10, ...vals);
    const m = (maxY - minY) * 0.12;
    minY -= m;
    maxY += m;

    const toX = (i) => pad.left + (checkpoints.length <= 1 ? 0 : (i / (checkpoints.length - 1)) * plotW);
    const toY = (v) => pad.top + ((maxY - v) / (maxY - minY)) * plotH;

    for (let t = 0; t <= 5; t++) {
        const val = minY + ((maxY - minY) * t) / 5;
        const y = toY(val);
        svg.appendChild(svgEl("line", {x1: pad.left, y1: y, x2: W - pad.right, y2: y, stroke: "#243247"}));
        svg.appendChild(svgEl("text", {
            x: pad.left - 8, y: y + 4, fill: "#8fa3bd", "font-size": 11, "text-anchor": "end"
        }, val.toFixed(1)));
    }

    svg.appendChild(svgEl("line", {
        x1: pad.left, y1: toY(0), x2: W - pad.right, y2: toY(0),
        stroke: "rgba(255,255,255,0.35)", "stroke-dasharray": "4 4"
    }));

    const s1Idx = checkpoints.findIndex(c => c.stage === "STAGE_1_VS_HEURISTIC");
    if (s1Idx > 1 && checkpoints.some(c => c.stage === "OFFLINE_PRETRAIN")) {
        const sx = toX(s1Idx);
        svg.appendChild(svgEl("line", {x1: sx, y1: pad.top, x2: sx, y2: H - pad.bottom, stroke: "#a78bfa", "stroke-dasharray": "5 4"}));
        svg.appendChild(svgEl("text", {x: sx + 6, y: pad.top + 14, fill: "#a78bfa", "font-size": 11}, "Online RL"));
    }

    const s2Idx = checkpoints.findIndex(c => c.stage === "STAGE_2_SELF_PLAY");
    if (s2Idx > 0) {
        const sx = toX(s2Idx);
        svg.appendChild(svgEl("line", {x1: sx, y1: pad.top, x2: sx, y2: H - pad.bottom, stroke: "#f59e0b", "stroke-dasharray": "5 4"}));
        svg.appendChild(svgEl("text", {x: sx + 6, y: pad.top + 14, fill: "#f59e0b", "font-size": 11}, "Self-Play"));
    }

    const pts = checkpoints.map((c, i) => `${toX(i).toFixed(1)},${toY(c.bbPer100).toFixed(1)}`).join(" ");
    svg.appendChild(svgEl("polyline", {fill: "none", stroke: "#22c55e", "stroke-width": 2.6, points: pts}));

    checkpoints.forEach((c, i) => {
        const color = c.stage === "OFFLINE_PRETRAIN" ? "#a78bfa"
            : (c.stage === "STAGE_2_SELF_PLAY" ? "#f59e0b" : "#38bdf8");
        svg.appendChild(svgEl("circle", {cx: toX(i), cy: toY(c.bbPer100), r: 3.5, fill: color}));
        if (i === 0 || i === checkpoints.length - 1 || i % Math.max(1, Math.floor(checkpoints.length / 7)) === 0) {
            const label = c.stage === "OFFLINE_PRETRAIN" ? `Ep${Math.abs(c.hand)}` : `#${c.hand}`;
            svg.appendChild(svgEl("text", {
                x: toX(i), y: H - 10, fill: "#8fa3bd", "font-size": 10, "text-anchor": "middle"
            }, label));
        }
    });

    wrap.appendChild(svg);
}

function drawTrainLossSvg(checkpoints) {
    const wrap = el("trainLossChartWrap");
    wrap.innerHTML = "";
    const W = 520, H = 250;
    const pad = {top: 28, right: 16, bottom: 32, left: 50};
    const plotW = W - pad.left - pad.right;
    const plotH = H - pad.top - pad.bottom;

    const svg = svgEl("svg", {viewBox: `0 0 ${W} ${H}`});
    const data = checkpoints.filter(c => c.stage !== "BASELINE");
    if (!data.length) {
        wrap.appendChild(svg);
        return;
    }

    svg.appendChild(svgEl("rect", {x: pad.left, y: 6, width: 10, height: 10, rx: 2, fill: "#38bdf8"}));
    svg.appendChild(svgEl("text", {x: pad.left + 14, y: 15, fill: "#8fa3bd", "font-size": 10}, "Policy Loss"));
    svg.appendChild(svgEl("rect", {x: pad.left + 100, y: 6, width: 10, height: 10, rx: 2, fill: "#ec4899"}));
    svg.appendChild(svgEl("text", {x: pad.left + 114, y: 15, fill: "#8fa3bd", "font-size": 10}, "Value Loss"));

    const all = data.flatMap(c => [c.policyLoss, c.valueLoss]);
    const minY = Math.min(0, ...all);
    const maxY = Math.max(1, ...all) * 1.1;

    const toX = (i) => pad.left + (data.length <= 1 ? 0 : (i / (data.length - 1)) * plotW);
    const toY = (v) => pad.top + ((maxY - v) / (maxY - minY)) * plotH;

    for (let t = 0; t <= 4; t++) {
        const val = minY + ((maxY - minY) * t) / 4;
        const y = toY(val);
        svg.appendChild(svgEl("line", {x1: pad.left, y1: y, x2: W - pad.right, y2: y, stroke: "#243247"}));
        svg.appendChild(svgEl("text", {
            x: pad.left - 6, y: y + 4, fill: "#8fa3bd", "font-size": 10, "text-anchor": "end"
        }, val.toFixed(1)));
    }

    svg.appendChild(svgEl("polyline", {
        fill: "none", stroke: "#38bdf8", "stroke-width": 2,
        points: data.map((c, i) => `${toX(i).toFixed(1)},${toY(c.policyLoss).toFixed(1)}`).join(" ")
    }));
    svg.appendChild(svgEl("polyline", {
        fill: "none", stroke: "#ec4899", "stroke-width": 2,
        points: data.map((c, i) => `${toX(i).toFixed(1)},${toY(c.valueLoss).toFixed(1)}`).join(" ")
    }));

    wrap.appendChild(svg);
}

function renderActionDistribution(dist) {
    el("trainActionsDist").innerHTML = LAB_ACTIONS.map((name, i) => {
        const pct = dist[i] ?? 0;
        return `
            <div class="cat-row">
                <span>${name}</span>
                <div class="cat-track"><div class="cat-fill" style="width:${Math.min(100, pct)}%"></div></div>
                <span style="text-align:right">${pct}%</span>
            </div>
        `;
    }).join("");
}

async function refreshSavedModels() {
    try {
        const models = await api("/api/training/models");
        if (labState.meta) labState.meta.savedModels = models;
        renderBaseModelAndTeacherSelects();

        const box = el("savedModelsList");
        if (!models.length) {
            box.innerHTML = `<p class="hint">No saved models yet. Start training to save weights into <code>./models</code>.</p>`;
            return;
        }
        box.innerHTML = models.map(m => `
            <div class="bot-item">
                <div class="bot-top">
                    <strong>${escapeHtml(m.displayName)}</strong>
                    <span class="style-tag">${Math.round(m.sizeBytes / 1024)} KB</span>
                </div>
                <div class="bot-meta">
                    <span>${m.hidden1 > 0 ? `${m.inputDim}→${m.hidden1}→${m.hidden2}` : "Legacy"}</span>
                    <span>${m.allowDeepAllIn ? "Deep All-In" : "Standard Mask"}</span>
                </div>
                <div class="bot-actions">
                    <button type="button" class="mini-btn" data-load-model="${escapeHtml(m.fileName)}">+ Load to Arena</button>
                    <button type="button" class="mini-btn" data-finetune-model="${escapeHtml(m.fileName)}">Fine-Tune</button>
                </div>
            </div>
        `).join("");

        box.querySelectorAll("[data-load-model]").forEach(btn => {
            btn.addEventListener("click", async () => {
                const fileName = btn.dataset.loadModel;
                const bot = await api("/api/training/load", {
                    method: "POST",
                    body: JSON.stringify({fileName, bankroll: 15000})
                });
                state.selectedBotIds.add(bot.id);
                await refreshBots();
                await loadAiLabMetadata();
                alert(`Model "${bot.name}" added to Arena pool with 15,000 bankroll!`);
            });
        });

        box.querySelectorAll("[data-finetune-model]").forEach(btn => {
            btn.addEventListener("click", () => {
                const fileName = btn.dataset.finetuneModel;
                el("nnBaseModel").value = fileName;
                el("nnBaseModel").dispatchEvent(new Event("change"));
                el("nnName").value = fileName.replace(/\.nn$/, "") + "-ft";
                window.scrollTo({top: 0, behavior: "smooth"});
            });
        });
    } catch (ignored) {
    }
}

bindAiLabEvents();
