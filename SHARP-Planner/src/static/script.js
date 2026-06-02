const app = document.getElementById('app');
const problemsListView = document.getElementById('problems-list-view');
const problemDetailView = document.getElementById('problem-detail-view');
const problemsContainer = document.getElementById('problems-container');
const backButton = document.getElementById('back-button');
const loadingSpinner = document.getElementById('loading-spinner');
const confirmationModal = document.getElementById('confirmation-modal');
const confirmDeleteBtn = document.getElementById('confirm-delete-btn');
const cancelDeleteBtn = document.getElementById('cancel-delete-btn');
const createProblemForm = document.getElementById('create-problem-form');
const createProblemBtn = document.getElementById('create-problem-btn');
const buildingFileInput = document.getElementById('building-json-file');
const tasksFileInput = document.getElementById('tasks-json-file');
const validationBox = document.getElementById('validation-feedback');
const validationSummary = document.getElementById('validation-summary');
const validationList = document.getElementById('validation-issues');
const plotLoadingView = document.getElementById('plot-loading-view');
const plotErrorView = document.getElementById('plot-error-view');
const plotChartView = document.getElementById('plot-chart-view');
const plotLoadingStatus = document.getElementById('plot-loading-status');
const plotErrorTitle = document.getElementById('plot-error-title');
const plotErrorMessage = document.getElementById('plot-error-message');
const plansApiBase = '/api/plans';

let chartInstance = null;
let problemIdToDelete = null;
let detailViewInterval = null;
let listViewInterval = null;
let currentTab = 'timeline';
let progressChart = null;
let paretoChart = null;
let currentProblemId = null;

function clearValidationFeedback() {
    if (!validationBox || !validationSummary || !validationList) return;
    validationBox.classList.add('hidden');
    validationBox.classList.remove('bg-green-50', 'border-green-500', 'text-green-700', 'bg-red-50', 'border-red-500', 'text-red-700');
    validationSummary.textContent = '';
    validationList.innerHTML = '';
}

function escapeHtml(str) {
    return String(str)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
}

function renderValidationReport(report) {
    if (!validationBox || !validationSummary || !validationList) return;

    const messages = new Set();
    const addAll = (arr) => {
        if (Array.isArray(arr)) arr.forEach(m => { if (m != null && m !== '') messages.add(String(m)); });
    };

    if (report?.error) messages.add(String(report.error));
    if (Array.isArray(report?.issues) && report.issues.length) {
        addAll(report.issues);
    } else {
        addAll(report?.building?.issues);
        addAll(report?.building?.schema_issues);
        addAll(report?.tasks?.issues);
        addAll(report?.tasks?.schema_issues);
    }

    const issues = Array.from(messages);

    validationBox.classList.remove('hidden');
    validationBox.classList.remove('bg-green-50', 'border-green-500', 'text-green-700', 'bg-red-50', 'border-red-500', 'text-red-700');

    if (report?.ok) {
        validationBox.classList.add('bg-green-50', 'border-green-500', 'text-green-700');
        validationSummary.textContent = 'Validation passed. Ready to create.';
        validationList.innerHTML = '<li>No issues found.</li>';
    } else {
        validationBox.classList.add('bg-red-50', 'border-red-500', 'text-red-700');
        validationSummary.textContent = 'Validation failed. Review the issues below.';
        validationList.innerHTML = issues.length
            ? issues.map(issue => `<li>${escapeHtml(issue)}</li>`).join('')
            : '<li>Validation failed due to an unknown error.</li>';
    }
}

async function runPreflightValidation(buildingFile, tasksFile) {
    const formData = new FormData();
    formData.append('building_file', buildingFile, buildingFile?.name || 'building.json');
    formData.append('tasks_file', tasksFile, tasksFile?.name || 'tasks.json');
    const response = await fetch('/api/validate', {
        method: 'POST',
        body: formData
    });

    const text = await response.text();
    let data = {};
    if (text) {
        try {
            data = JSON.parse(text);
        } catch (error) {
            data = { ok: false, error: text };
        }
    }

    if (!response.ok) {
        if (!data || typeof data !== 'object') data = {};
        if (!data.error) {
            const detail = data.detail || data.message || text || `HTTP ${response.status}`;
            data.error = typeof detail === 'string' ? detail : `HTTP ${response.status}`;
        }
        if (!Array.isArray(data.issues)) data.issues = [];
        data.ok = false;
        return data;
    }

    if (!data || typeof data !== 'object') {
        return { ok: false, error: 'Unexpected validation response.', issues: [] };
    }

    if (!Array.isArray(data.issues)) {
        const aggregated = [];
        if (Array.isArray(data.building?.schema_issues)) aggregated.push(...data.building.schema_issues);
        if (Array.isArray(data.building?.issues)) aggregated.push(...data.building.issues);
        if (Array.isArray(data.tasks?.schema_issues)) aggregated.push(...data.tasks.schema_issues);
        if (Array.isArray(data.tasks?.issues)) aggregated.push(...data.tasks.issues);
        data.issues = aggregated;
    }

    return data;
}

async function validateAndMaybeCreate(description, jsonFilePath) {
    clearValidationFeedback();

    const buildingFile = buildingFileInput?.files?.[0];
    const tasksFile = tasksFileInput?.files?.[0];
    if (!buildingFile || !tasksFile) {
        renderValidationReport({ ok: false, issues: ['Select both building and tasks JSON files.'] });
        return;
    }

    createProblemBtn.disabled = true;
    createProblemBtn.textContent = 'Validating...';

    try {
        const report = await runPreflightValidation(buildingFile, tasksFile);
        renderValidationReport(report);
        if (!report.ok) {
            createProblemBtn.disabled = false;
            createProblemBtn.textContent = 'Validate JSON & Create Scenario';
            return;
        }

        if (validationSummary) {
            validationSummary.textContent = 'Validation passed. Creating scenario...';
        }

        await createProblem(description, buildingFile, tasksFile);
    } catch (error) {
        console.error('Validation failed:', error);
        renderValidationReport({ ok: false, error: error.message, issues: [] });
        createProblemBtn.disabled = false;
        createProblemBtn.textContent = 'Validate JSON & Create Scenario';
    }
}

async function createProblem(description, buildingFile, tasksFile) {
    createProblemBtn.disabled = true;
    createProblemBtn.textContent = 'Creating...';
    try {
        const goalParts = (document.getElementById('problem-goal')?.value || 'time_min').split('_');
        const metric = goalParts[0] || 'time';
        const objective = goalParts[1] || 'min';
        const formData = new FormData();
        formData.append('description', description);
        formData.append('metric', metric);
        formData.append('objective', objective);
        formData.append('building_file', buildingFile, buildingFile?.name || 'building.json');
        formData.append('tasks_file', tasksFile, tasksFile?.name || 'tasks.json');
        const response = await fetch(`${plansApiBase}/`, {
            method: 'POST',
            body: formData
        });
        if (!response.ok) throw new Error(`HTTP error! status: ${response.status}`);
        createProblemForm.reset();
        if (validationBox && validationSummary && validationList) {
            validationBox.classList.remove('bg-red-50', 'border-red-500', 'text-red-700');
            validationBox.classList.add('bg-green-50', 'border-green-500', 'text-green-700');
            validationBox.classList.remove('hidden');
            validationSummary.textContent = 'Validation passed. Scenario submitted to SHARP.';
            validationList.innerHTML = '<li>No issues found.</li>';
        }
        fetchAllProblems();
    } catch (error) {
        console.error("Failed to create scenario:", error);
        alert('Failed to create scenario. Check console for details.');
    } finally {
        createProblemBtn.disabled = false;
        createProblemBtn.textContent = 'Validate JSON & Create Scenario';
    }
}

async function fetchAllProblems() {
    if (!problemsContainer.innerHTML.trim() && loadingSpinner) {
        loadingSpinner.classList.remove('hidden');
    }

    try {

        const response = await fetch(`${plansApiBase}/`, {
            cache: 'no-store',
            headers: {
                'Cache-Control': 'no-cache',
                'Pragma': 'no-cache'
            }
        });
        if (!response.ok) throw new Error(`HTTP error! status: ${response.status}`);
        const problems = await response.json();
        renderProblemsList(problems);
    } catch (error) {
        console.error("Failed to fetch scenarios:", error);
        problemsContainer.innerHTML = `<p class="text-red-500 col-span-full">Failed to load scenarios. Make sure the API is running.</p>`;
    } finally {
        if(loadingSpinner) loadingSpinner.classList.add('hidden');
    }
}

async function fetchProblemById(problemId) {
    try {
        const response = await fetch(`${plansApiBase}/${problemId}`);
        if (!response.ok) throw new Error(`HTTP error! status: ${response.status}`);
        const problem = await response.json();
        renderProblemDetail(problem);
    } catch (error) {
        console.error(`Failed to fetch problem ${problemId}:`, error);
        if (detailViewInterval) clearInterval(detailViewInterval);
    }
}

async function fetchPlotData(problemId) {
    try {
        const response = await fetch(`${plansApiBase}/${problemId}/results`);
        if (!response.ok) {
            const errorData = await response.json().catch(() => ({ detail: 'Could not parse error response.' }));
            throw new Error(errorData.detail || `HTTP error! status: ${response.status}`);
        }
        const plotData = await response.json();


        if (plotData.series_type === 'single' && plotData.x_values?.length > 0) {

            const metricLabel = (plotData?.meta?.result?.metric || plotData.x_label || 'R{"time"}min').toLowerCase();
            const isEnergy = metricLabel.includes('energy');
            const titleEl = document.getElementById('metric-title');
            const unitEl = document.getElementById('metric-unit');
            if (titleEl) titleEl.textContent = isEnergy ? 'Minimum Energy' : 'Minimum Expected Time';
            if (unitEl) unitEl.textContent = plotData?.meta?.result?.metric || plotData.x_label || 'R{"time"}min';

            const suffix = isEnergy ? 'units' : 'time units';
            let displayVal = plotData.x_values[0];

            if (plotData.meta) {
                const value = plotData.meta.result?.value;
                if (value !== null && value !== undefined) {
                    displayVal = value;
                }
            }
            updateMetrics({ time: displayVal, unitSuffix: suffix });
        } else if (plotData.x_values && plotData.y_values && plotData.x_label && plotData.y_label) {

            const scatterData = plotData.x_values.map((x, i) => ({ x: x, y: plotData.y_values[i] }));
            renderPlot(scatterData, plotData.x_label, plotData.y_label, plotData.series_label || 'Results');
        }

    } catch (error) {
        console.error("Failed to fetch or render plot data:", error);

    }
}

async function handleConfirmDelete() {
    if (!problemIdToDelete) return;
    try {
        const response = await fetch(`${plansApiBase}/${problemIdToDelete}`, { method: 'DELETE' });
        if (!response.ok) {
            const errorData = await response.json().catch(() => null);
            throw new Error(`HTTP error! status: ${response.status}, detail: ${errorData?.detail}`);
        }
        fetchAllProblems();
    } catch (error) {
        console.error(`Failed to delete scenario ${problemIdToDelete}:`, error);
        alert('Failed to delete scenario. Check the console for details.');
    } finally {
        hideDeleteConfirmation();
    }
}

function renderProblemsList(problems) {
    problemsContainer.innerHTML = '';
    if (problems.length === 0) {
        problemsContainer.innerHTML = `<p class="text-gray-500 col-span-full">No scenarios found. Create one.</p>`;
        return;
    }
    problems.sort((a, b) => new Date(b.date_creation) - new Date(a.date_creation));
    problems.forEach(problem => {
        const card = document.createElement('div');
        card.className = 'relative bg-white p-6 rounded-xl shadow-lg cursor-pointer transition-transform transform hover:-translate-y-1 hover:shadow-xl';
        card.dataset.id = problem.id;
        const statusColor = {
            created: 'bg-blue-100 text-blue-800',
            processing: 'bg-yellow-100 text-yellow-800 animate-pulse',
            completed: 'bg-green-100 text-green-800',
            failed: 'bg-red-100 text-red-800'
        }[problem.status] || 'bg-gray-100 text-gray-800';
        card.innerHTML = `
            <button type="button" aria-label="Delete scenario" class="delete-btn absolute top-3 right-3 flex h-8 w-8 items-center justify-center text-gray-400 hover:text-red-600 hover:bg-red-100 rounded-full transition-colors focus:outline-none">
                <svg xmlns="http://www.w3.org/2000/svg" class="h-5 w-5" fill="none" viewBox="0 0 24 24" stroke="currentColor" stroke-width="2" aria-hidden="true">
                    <path stroke-linecap="round" stroke-linejoin="round" d="M6 18L18 6M6 6l12 12" />
                </svg>
            </button>
            <div class="flex justify-between items-start gap-3 pr-10 mb-2">
                <h3 class="text-xl font-bold text-gray-800 truncate">${problem.description}</h3>
                <span class="text-xs font-semibold px-2.5 py-0.5 rounded-full ${statusColor}">${problem.status}</span>
            </div>
            <p class="text-sm text-gray-500 mb-4 font-mono">${problem.id}</p>
            <p class="text-sm text-gray-600">Created: ${new Date(problem.date_creation).toLocaleString()}</p>
        `;
        card.addEventListener('click', () => showDetailView(problem.id));
        const deleteButton = card.querySelector('.delete-btn');
        deleteButton.addEventListener('click', (event) => {
            event.stopPropagation();
            showDeleteConfirmation(problem.id);
        });
        problemsContainer.appendChild(card);
    });
}

function renderProblemDetail(problem) {
    if (detailViewInterval) clearInterval(detailViewInterval);
    currentProblemId = problem.id;
    document.getElementById('detail-title').textContent = problem.description;
    document.getElementById('detail-id').textContent = `ID: ${problem.id}`;
    document.getElementById('detail-log').innerHTML = `<pre>${JSON.stringify(problem, null, 2)}</pre>`;


    document.getElementById('metric-time').textContent = '-';
    document.getElementById('metric-tasks').textContent = '-';
    document.getElementById('metric-human').textContent = '-';
    document.getElementById('metric-robot').textContent = '-';

    plotLoadingView.classList.add('hidden');
    plotErrorView.classList.add('hidden');
    plotChartView.classList.add('hidden');
    document.getElementById('metrics-dashboard').classList.add('hidden');


    fetchDependencies(problem.id);

    if (problem.status === 'created' || problem.status === 'processing') {
        plotLoadingStatus.textContent = `Status: ${problem.status}`;
        plotLoadingView.classList.remove('hidden');
        detailViewInterval = setInterval(() => fetchProblemById(problem.id), 3000);
    } else if (problem.status === 'failed') {
        plotErrorView.classList.remove('hidden');
        plotErrorTitle.textContent = "Processing Failed";
        plotErrorMessage.textContent = "Error. " + (problem.error_message || "An unknown error occurred.");
    } else if (problem.status === 'completed') {
        plotChartView.classList.remove('hidden');
        document.getElementById('metrics-dashboard').classList.remove('hidden');

        fetchPlotData(problem.id);
        fetchAllocationSummary(problem.id);
        fetchTracePreview(problem.id);
        fetchTimelineData(problem.id);

        const ps = document.getElementById('pareto-status');
        if (ps) ps.textContent = '';
    } else {
        plotErrorView.classList.remove('hidden');
        plotErrorTitle.textContent = 'Unknown Status';
        plotErrorMessage.textContent = `The scenario has an unrecognized status: ${problem.status}`;
    }
}

function renderPlot(data, xLabel, yLabel, seriesLabel = 'Pareto Front Results') {
    const ctx = document.getElementById('performance-chart').getContext('2d');
    if (chartInstance) chartInstance.destroy();
    chartInstance = new Chart(ctx, {
        type: 'scatter',
        data: {
            datasets: [{
                label: seriesLabel,
                data: data,
                backgroundColor: 'rgba(54, 162, 235, 0.6)',
                borderColor: 'rgba(54, 162, 235, 1)',
            }]
        },
        options: {
            scales: {
                x: {
                    type: 'linear',
                    position: 'bottom',
                    title: {
                        display: true,
                        text: xLabel || 'Objective 1'
                    }
                },
                y: {
                    title: {
                        display: true,
                        text: yLabel || 'Objective 2'
                    }
                }
            },
            responsive: true,
            maintainAspectRatio: false
        }
    });
}

function showPerformanceMetric(value, label) {
    const metric = document.getElementById('performance-metric');
    if (!metric) return;
    metric.classList.remove('hidden');
    metric.textContent = `${label || 'Value'} = ${Number(value).toFixed(3)}`;
}

async function fetchAllocationSummary(problemId) {
    try {
        const resp = await fetch(`${plansApiBase}/${problemId}/timeline`, { cache: 'no-store' });
        if (!resp.ok) return;
        const tl = await resp.json();
        const humanLane = (tl.series || []).find(s => (s.agent || '').toLowerCase() === 'human') || { tasks: [] };
        const robotLane = (tl.series || []).find(s => (s.agent || '').toLowerCase() === 'robot') || { tasks: [] };

        const humanTasks = (humanLane.tasks || []).map(t => ({ id: t.id, start: Number(t.start || 0), duration: Number(t.duration ?? ((Number(t.end||0)) - (Number(t.start||0)))) }));
        const robotTasks = (robotLane.tasks || []).map(t => ({ id: t.id, start: Number(t.start || 0), duration: Number(t.duration ?? ((Number(t.end||0)) - (Number(t.start||0)))) }));
        humanTasks.sort((a,b)=>a.start-b.start);
        robotTasks.sort((a,b)=>a.start-b.start);


        updateMetrics({ humanTasks: humanTasks.length, robotTasks: robotTasks.length });


        const hList = document.getElementById('allocation-human-list');
        const rList = document.getElementById('allocation-robot-list');
        if (hList) {
            hList.innerHTML = humanTasks
              .map(t => `<li>${t.id} (start ${t.start.toFixed(0)}, duration ${Math.max(0,t.duration).toFixed(0)} time units)</li>`)
              .join('') || '<li>None</li>';
        }
        if (rList) {
            rList.innerHTML = robotTasks
              .map(t => `<li>${t.id} (start ${t.start.toFixed(0)}, duration ${Math.max(0,t.duration).toFixed(0)} time units)</li>`)
              .join('') || '<li>None</li>';
        }
    } catch (e) {

    }
}

async function fetchTracePreview(problemId) {
    try {
        const jsonLink = document.getElementById('btn-trace-json');
        const csvLink = document.getElementById('btn-trace-csv');
        if (jsonLink) jsonLink.href = `${plansApiBase}/${problemId}/trace`;
        if (csvLink) csvLink.href = `${plansApiBase}/${problemId}/trace_csv`;
        if (jsonLink) jsonLink.download = `trace_${problemId}.json`;
        if (csvLink) csvLink.download = `trace_${problemId}.csv`;

        const resp = await fetch(`${plansApiBase}/${problemId}/trace`, { cache: 'no-store' });
        if (!resp.ok) return;
        const trace = await resp.json();
        const allSteps = Array.isArray(trace.steps) ? trace.steps : [];
        const steps = allSteps.slice(0, 50);
        const tbody = document.getElementById('trace-preview-table');
        if (!tbody) return;


        let durMap = { a1: {}, a2: {} };
        try {
            const depResp = await fetch(`${plansApiBase}/${problemId}/deps`, { cache: 'no-store' });
            if (depResp.ok) {
                const depData = await depResp.json();
                (depData.tasks || []).forEach(t => {
                    const id = t.id;
                    const d = t.duration || {};
                    if (id) {
                        if (d.a1 != null) durMap.a1[id] = Number(d.a1);
                        if (d.a2 != null) durMap.a2[id] = Number(d.a2);
                    }
                });
            }
        } catch (e) {  }

        let elapsedTU = 0;
        const tuRows = steps.map((s, i) => {
            const act = s.action || '';
            if (act.startsWith('move_')) {
                elapsedTU += 1;
            } else if (act.startsWith('start_task_')) {
                const parts = act.split('_');
                if (parts.length >= 4) {
                    const ag = parts[2];
                    const tid = parts[3];
                    const d = (ag === 'a2' ? durMap.a2[tid] : durMap.a1[tid]) || 0;
                    elapsedTU += Number(d);
                }
            }
            const t = s.t ?? '';
            const a1 = s.a1 ? `(${s.a1.x ?? ''},${s.a1.y ?? ''})` : '';
            const a2 = s.a2 ? `(${s.a2.x ?? ''},${s.a2.y ?? ''})` : '';
            let action = s.action || '';
            const isFinal = (i === steps.length - 1) && (steps.length === allSteps.length);
            if (isFinal) {
                action = action ? `${action} - All tasks completed` : 'All tasks completed';
            }
            return `<tr><td class="pr-4 py-0.5">${t}</td><td class="pr-4 py-0.5">${Number(elapsedTU).toFixed(0)}</td><td class="pr-4 py-0.5">${a1}</td><td class="pr-4 py-0.5">${a2}</td><td class="py-0.5">${action}</td></tr>`;
        });
        tbody.innerHTML = tuRows.join('');
    } catch (e) {

    }
}

function showListView() {
    if (detailViewInterval) clearInterval(detailViewInterval);
    if (listViewInterval) clearInterval(listViewInterval);

    problemDetailView.classList.add('hidden');
    problemsListView.classList.remove('hidden');
    if (window.location.hash.startsWith('#scenario=')) {
        history.replaceState(null, '', window.location.pathname + window.location.search);
    }

    fetchAllProblems();

    listViewInterval = setInterval(fetchAllProblems, 5000);
}

function showDetailView(problemId) {
    if (listViewInterval) clearInterval(listViewInterval);

    problemsListView.classList.add('hidden');
    problemDetailView.classList.remove('hidden');
    const targetHash = `#scenario=${encodeURIComponent(problemId)}`;
    if (window.location.hash !== targetHash) {
        history.replaceState(null, '', targetHash);
    }
    fetchProblemById(problemId);
    requestAnimationFrame(() => {
        problemDetailView.scrollIntoView({ block: 'start' });
    });
}

function initialScenarioIdFromLocation() {
    if (!window.location.hash.startsWith('#scenario=')) return '';
    return decodeURIComponent(window.location.hash.slice('#scenario='.length)).trim();
}

function showDeleteConfirmation(problemId) {
    problemIdToDelete = problemId;
    confirmationModal.classList.remove('hidden');
}

function hideDeleteConfirmation() {
    problemIdToDelete = null;
    confirmationModal.classList.add('hidden');
}

backButton.addEventListener('click', showListView);
confirmDeleteBtn.addEventListener('click', handleConfirmDelete);
cancelDeleteBtn.addEventListener('click', hideDeleteConfirmation);
createProblemForm.addEventListener('submit', (event) => {
    event.preventDefault();
    const description = document.getElementById('problem-description').value;
    validateAndMaybeCreate(description);
});

function switchTab(tabName) {
    currentTab = tabName;

    document.querySelectorAll('.tab-btn').forEach(btn => {
        btn.classList.remove('border-blue-500', 'text-blue-600');
        btn.classList.add('border-transparent', 'text-gray-500');
    });
    document.getElementById(`tab-${tabName}`).classList.remove('border-transparent', 'text-gray-500');
    document.getElementById(`tab-${tabName}`).classList.add('border-blue-500', 'text-blue-600');


    document.querySelectorAll('.tab-content').forEach(content => {
        content.classList.add('hidden');
    });
    document.getElementById(`view-${tabName}`).classList.remove('hidden');
}

async function fetchProgressData(problemId) {
    try {
        const response = await fetch(`${plansApiBase}/${problemId}/timeline`, { cache: 'no-store' });
        if (!response.ok) return;
        const tl = await response.json();
        renderProgress(tl.series || []);
    } catch (e) {
        console.error('Failed to fetch progress:', e);
    }
}

async function fetchDependencies(problemId) {
    try {
        const resp = await fetch(`${plansApiBase}/${problemId}/deps`, { cache: 'no-store' });
        if (!resp.ok) return;
        const data = await resp.json();
        const list = document.getElementById('deps-list');
        if (!list) return;
        const items = (data.tasks || []).map(t => {
            const deps = (t.deps || []).length ? t.deps.join(', ') : 'None';
            let dur = '-';
            if (t.duration) {
                if (t.duration.a1 != null) dur = t.duration.a1;
                else if (t.duration.a2 != null) dur = t.duration.a2;
            }
            return `<li><span class="font-mono">${t.id}</span> depends on: ${deps} <span class="text-gray-500">(duration: ${dur} time units)</span></li>`;
        });
        list.innerHTML = items.join('') || '<li class="text-gray-500">No tasks</li>';
    } catch (e) {

    }
}

function renderProgress(series) {
    const ctx = document.getElementById('progress-chart').getContext('2d');


    const events = { human: new Map(), robot: new Map() };
    let maxTime = 0;
    series.forEach(lane => {
        const key = (lane.agent || '').toLowerCase().includes('robot') ? 'robot' : 'human';
        (lane.tasks || []).forEach(t => {
            const s = Number(t.start || 0);
            const e = Number(t.end || 0);
            events[key].set(s, (events[key].get(s) || 0) + 1);
            events[key].set(e, (events[key].get(e) || 0) - 1);
            if (e > maxTime) maxTime = e;
        });
    });

    function sweep(map) {
        const times = Array.from(map.keys()).sort((a,b)=>a-b);
        const pts = [{ x: 0, y: 0 }];
        let cur = 0;
        let lastT = 0;
        times.forEach(t => {

            if (t !== lastT) pts.push({ x: t, y: cur });
            cur += map.get(t) || 0;
            pts.push({ x: t, y: cur });
            lastT = t;
        });
        if (lastT < maxTime) pts.push({ x: maxTime, y: cur });
        return pts;
    }

    const humanWork = sweep(events.human);
    const robotWork = sweep(events.robot);

    const datasets = [
        {
            label: 'Human Workload',
            data: humanWork,
            borderColor: 'rgba(147, 51, 234, 1)',
            backgroundColor: 'rgba(147, 51, 234, 0.2)',
            fill: true,
            stepped: true,
            stack: 'work'
        },
        {
            label: 'Robot Workload',
            data: robotWork,
            borderColor: 'rgba(34, 197, 94, 1)',
            backgroundColor: 'rgba(34, 197, 94, 0.2)',
            fill: true,
            stepped: true,
            stack: 'work'
        }
    ];

    const options = {
        scales: {
            x: { type: 'linear', title: { display: true, text: 'Time (time units)' }, beginAtZero: true },
            y: { type: 'linear', title: { display: true, text: 'Concurrent tasks' }, beginAtZero: true, stacked: true, ticks: { stepSize: 1 } }
        },
        plugins: { legend: { display: true } },
        responsive: true,
        maintainAspectRatio: false
    };

    if (!window.progressChart) {
        window.progressChart = new Chart(ctx, { type: 'line', data: { datasets }, options });
    } else {
        window.progressChart.data = { datasets };
        window.progressChart.options = options;
        window.progressChart.update();
    }
}

function updateMetrics(data) {

    if (data.time !== undefined) {
        const suffix = data.unitSuffix || 'steps';
        document.getElementById('metric-time').textContent = data.time.toFixed(2) + ' ' + suffix;
    }
    if (data.humanTasks !== undefined) {
        document.getElementById('metric-human').textContent = data.humanTasks;
    }
    if (data.robotTasks !== undefined) {
        document.getElementById('metric-robot').textContent = data.robotTasks;
    }
    if (data.humanTasks !== undefined && data.robotTasks !== undefined) {
        const total = data.humanTasks + data.robotTasks;
        document.getElementById('metric-tasks').textContent = total;
    }
}

async function startPareto(points) {
    if (!currentProblemId) return;
    const ps = document.getElementById('pareto-status');
    try {
        ps.textContent = `Starting Pareto sweep (${points} points)...`;
        const resp = await fetch(`${plansApiBase}/${currentProblemId}/pareto?points=${encodeURIComponent(points)}`, { method: 'POST' });
        if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
        ps.textContent = 'Pareto computation started. Polling results...';
        pollParetoFrontier(0);
    } catch (e) {
        ps.textContent = `Failed to start Pareto: ${e.message}`;
    }
}

async function pollParetoFrontier(attempt) {
    if (!currentProblemId) return;
    const ps = document.getElementById('pareto-status');
    try {
        const resp = await fetch(`${plansApiBase}/${currentProblemId}/pareto`, { cache: 'no-store' });
        if (!resp.ok) {
            if (resp.status === 404 && attempt < 40) {
                ps.textContent = `Waiting for frontier... (${attempt+1})`;
                setTimeout(() => pollParetoFrontier(attempt + 1), 2000);
                return;
            }
            const err = await resp.json().catch(()=>({detail:'error'}));
            throw new Error(err.detail || `HTTP ${resp.status}`);
        }
        const frontier = await resp.json();
        renderParetoFrontier(frontier);
        ps.textContent = 'Pareto frontier ready.';
    } catch (e) {
        ps.textContent = `Failed to fetch frontier: ${e.message}`;
    }
}

function renderParetoFrontier(frontier) {
    const points = Array.isArray(frontier.points) ? frontier.points.filter(p => p && p.time != null && p.energy != null) : [];
    const data = points.map(p => ({ x: Number(p.time), y: Number(p.energy), alpha: p.alpha }));
    const ctx = document.getElementById('pareto-chart').getContext('2d');
    if (paretoChart) { try { paretoChart.destroy(); } catch (e) {} }
    paretoChart = new Chart(ctx, {
        type: 'scatter',
        data: { datasets: [{ label: 'Time vs Energy', data, backgroundColor: 'rgba(79, 70, 229, 0.6)', borderColor: 'rgba(79, 70, 229, 1)' }] },
        options: {
            plugins: { tooltip: { callbacks: { label: (ctx) => `time ${ctx.parsed.x.toFixed(1)}, energy ${ctx.parsed.y.toFixed(1)}, alpha ${ctx.raw.alpha}` } } },
            scales: { x: { title: { display: true, text: 'Time (time units)' } }, y: { title: { display: true, text: 'Energy (units)' } } },
            responsive: true,
            maintainAspectRatio: false
        }
    });
    const list = document.getElementById('pareto-list');
    if (list) {
        list.innerHTML = points.map(p => `
            <div class="py-1">alpha ${p.alpha.toFixed(2)} -> time <span class="font-mono">${p.time.toFixed(2)}</span>, energy <span class="font-mono">${p.energy.toFixed(2)}</span></div>
        `).join('') || '<div class="text-gray-500">No points</div>';
    }
}

document.addEventListener('DOMContentLoaded', () => {
    const btnStart = document.getElementById('btn-pareto-start');
    const btnRefresh = document.getElementById('btn-pareto-refresh');
    if (btnStart) btnStart.addEventListener('click', () => {
        const pts = Math.max(3, Math.min(21, Number(document.getElementById('pareto-points')?.value || 7)));
        startPareto(pts);
    });
    if (btnRefresh) btnRefresh.addEventListener('click', () => pollParetoFrontier(0));
});

document.addEventListener('DOMContentLoaded', () => {
    const initialScenarioId = initialScenarioIdFromLocation();
    if (initialScenarioId) {
        showDetailView(initialScenarioId);
    } else {
        showListView();
    }
});

async function fetchTimelineData(problemId) {
    try {
        const response = await fetch(`${plansApiBase}/${problemId}/timeline`, { cache: 'no-store' });
        if (!response.ok) return;
        const tl = await response.json();
        renderTimeline(tl.series || [], tl.units || 'time units');
    } catch (e) {

    }
}

function drawTimeline(humanTasks, robotTasks, units) {
    const container = document.getElementById('timeline-chart');


    container.innerHTML = '';


    const dataTable = new google.visualization.DataTable();
    dataTable.addColumn({ type: 'string', id: 'Agent' });
    dataTable.addColumn({ type: 'string', id: 'Task' });
    dataTable.addColumn({ type: 'string', role: 'tooltip' });
    dataTable.addColumn({ type: 'number', id: 'Start' });
    dataTable.addColumn({ type: 'number', id: 'End' });


    humanTasks.forEach(task => {
        const tooltip = `Task: ${task.id}\nStart: ${task.start}\nEnd: ${task.end}\nDuration: ${task.duration} ${units}\nDependencies: ${(task.dependencies || []).join(', ') || 'None'}`;
        dataTable.addRow([
            'Human',
            task.id,
            tooltip,
            task.start,
            task.end
        ]);
    });


    robotTasks.forEach(task => {
        const tooltip = `Task: ${task.id}\nStart: ${task.start}\nEnd: ${task.end}\nDuration: ${task.duration} ${units}\nDependencies: ${(task.dependencies || []).join(', ') || 'None'}`;
        dataTable.addRow([
            'Robot',
            task.id,
            tooltip,
            task.start,
            task.end
        ]);
    });


    const options = {
        height: 260,
        timeline: {
            showRowLabels: true,
            groupByRowLabel: true,
            colorByRowLabel: true,
            showBarLabels: true
        },
        colors: ['#6366F1', '#10B981'],
        hAxis: {
            title: `Time (${units})`,
            format: '#',
            minValue: 0
        },
        tooltip: {
            isHtml: false
        },
        avoidOverlappingGridLines: true
    };


    const chart = new google.visualization.Timeline(container);


    google.visualization.events.addListener(chart, 'select', function() {
        const selection = chart.getSelection();
        if (selection.length > 0) {

            const row = selection[0].row;
        }
    });

    chart.draw(dataTable, options);
}

function renderTimeline(series, units) {
    const humanLane = series.find(s => (s.agent || '').toLowerCase() === 'human') || { tasks: [] };
    const robotLane = series.find(s => (s.agent || '').toLowerCase() === 'robot') || { tasks: [] };


    if (typeof google !== 'undefined' && google.charts) {
        google.charts.load('current', {'packages':['timeline']});
        google.charts.setOnLoadCallback(() => {
            drawGoogleTimeline(humanLane.tasks, robotLane.tasks, units);
        });
    } else {
        console.error('Google Charts not loaded - timeline cannot be rendered');
    }
}

function drawGoogleTimeline(humanTasks, robotTasks, units) {
    const container = document.getElementById('timeline-chart');
    if (!container) {
        console.error('Timeline container not found');
        return;
    }


    if (container.tagName === 'CANVAS') {
        const div = document.createElement('div');
        div.id = 'timeline-chart';
        div.style.width = '100%';
        div.style.height = '300px';
        container.parentNode.replaceChild(div, container);
    }


    const dataTable = new google.visualization.DataTable();
    dataTable.addColumn({ type: 'string', id: 'Agent' });
    dataTable.addColumn({ type: 'string', id: 'Task' });
    dataTable.addColumn({ type: 'string', role: 'tooltip' });
    dataTable.addColumn({ type: 'number', id: 'Start' });
    dataTable.addColumn({ type: 'number', id: 'End' });


    const rows = [];


    humanTasks.forEach(task => {
        const start = Number(task.start || 0);
        const end = Number(task.end || start);
        const duration = Number(task.duration || (end - start));
        const deps = (task.dependencies || []).join(', ') || 'None';


        const taskNum = task.id.replace(/^TASK0*/, 'T');

        rows.push([
            'Human',
            taskNum,
            `Task: ${task.id}\nStart: ${start.toFixed(0)}\nEnd: ${end.toFixed(0)}\nDuration: ${duration.toFixed(0)} ${units}\nDeps: ${deps}`,
            start,
            end
        ]);
    });


    robotTasks.forEach(task => {
        const start = Number(task.start || 0);
        const end = Number(task.end || start);
        const duration = Number(task.duration || (end - start));
        const deps = (task.dependencies || []).join(', ') || 'None';


        const taskNum = task.id.replace(/^TASK0*/, 'T');

        rows.push([
            'Robot',
            taskNum,
            `Task: ${task.id}\nStart: ${start.toFixed(0)}\nEnd: ${end.toFixed(0)}\nDuration: ${duration.toFixed(0)} ${units}\nDeps: ${deps}`,
            start,
            end
        ]);
    });


    dataTable.addRows(rows);


    let minTime = Infinity;
    let maxTime = -Infinity;

    rows.forEach(row => {
        const start = row[3];
        const end = row[4];
        if (!isNaN(start) && start < minTime) minTime = start;
        if (!isNaN(end) && end > maxTime) maxTime = end;
    });


    if (minTime === Infinity) minTime = 0;
    if (maxTime === -Infinity) maxTime = 100;


    minTime = 0;
    maxTime = Math.ceil(maxTime * 1.05);


    const options = {
        height: 300,
        timeline: {
            showRowLabels: true,
            groupByRowLabel: true,
            colorByRowLabel: true,
            showBarLabels: true,
            barLabelStyle: { fontSize: 9 },
            avoidOverlappingBarLabels: false
        },
        colors: ['#6366F1', '#10B981'],
        hAxis: {
            title: `Time (${units})`,
            minValue: 0,
            maxValue: Math.ceil(maxTime),
            viewWindow: { min: 0, max: Math.ceil(maxTime) },
            textPosition: 'none',
            ticks: [],
            baselineColor: 'transparent',
            gridlines: { color: 'transparent' },
            minorGridlines: { color: 'transparent' }
        },
        tooltip: {
            isHtml: false
        },
        avoidOverlappingGridLines: false,
        width: '100%'
    };

    try {

        const containerEl = document.getElementById('timeline-chart');
        const chart = new google.visualization.Timeline(containerEl);
        chart.draw(dataTable, options);

        requestAnimationFrame(() => {
            try {
                const texts = containerEl.querySelectorAll('text');
                texts.forEach(node => {
                    if ((node.textContent || '').trim() === '0') {
                        node.remove();
                    }
                });
            } catch (_) {  }
        });

    } catch (error) {
        console.error('Error drawing Google Timeline:', error);
    }
}
