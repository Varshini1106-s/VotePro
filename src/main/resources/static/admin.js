const state = {
  me: null,
  csrfToken: '',
  elections: [],
  selectedElectionId: null,
  currentTab: 'overview',
  countdownTimer: null,
  reauthResolver: null,
  voterPage: 0,
  electorPage: 0,
  candidatePage: 0,
  auditPage: 0,
  selectedVoterIds: new Set(),
  selectedVoterMap: new Map(),
  visibleVoters: [],
  chartType: 'horizontal_bar',
  chartSort: 'votes_desc',
  candidatesById: new Map(),
  symbolsCache: []
};

const TAB_TITLES = {
  overview: 'Overview',
  elections: 'Election Management',
  candidates: 'Candidate Management',
  symbols: 'Symbol Library & Allocation',
  voters: 'Voter Management',
  'electoral-roll': 'Electoral Roll Management',
  results: 'Results & Analytics',
  declaration: 'Result Declaration',
  reports: 'Reports & Exports',
  audit: 'Administrative Audit Logs',
  archived: 'Archived Elections',
  security: 'Access & Security',
  settings: 'System Settings'
};

function esc(v) {
  return String(v ?? '').replace(/[&<>"']/g, c => ({ '&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;' }[c]));
}

function formatDateTime(val, fallback = '—') {
  if (!val) return fallback;
  const s = String(val).trim();
  if (!s) return fallback;
  // LocalDateTime strings from backend without zone are authoritative Asia/Kolkata (IST)
  const hasZone = /[Zz]|[+-]\d{2}:?\d{2}$/.test(s);
  const iso = hasZone ? s : (s.length === 16 ? s + ':00+05:30' : s + '+05:30');
  const d = new Date(iso);
  if (isNaN(d.getTime())) return s;
  return new Intl.DateTimeFormat('en-IN', {
    timeZone: 'Asia/Kolkata',
    day: '2-digit', month: 'short', year: 'numeric',
    hour: '2-digit', minute: '2-digit', hour12: true
  }).format(d) + ' IST';
}

function toast(msg, type = 'success') {
  const el = document.getElementById('toast');
  el.textContent = msg;
  el.className = 'toast show ' + type;
  clearTimeout(el._t);
  el._t = setTimeout(() => el.classList.remove('show'), 4200);
}

function toggleSidebar() {
  document.getElementById('sidebar').classList.toggle('collapsed');
}
function toggleMobileSidebar() {
  document.getElementById('sidebar').classList.toggle('mobile-open');
}

async function api(url, opts = {}) {
  const headers = Object.assign({}, opts.headers || {});
  if (opts.method && opts.method !== 'GET' && state.csrfToken) {
    headers['X-CSRF-TOKEN'] = state.csrfToken;
  }
  const res = await fetch(url, Object.assign({}, opts, { headers }));
  if (res.status === 401) {
    location.replace('admin-login.html');
    throw new Error('Unauthorized');
  }
  if (res.status === 428) {
    const ok = await promptReauth();
    if (!ok) throw new Error('Re-authentication cancelled');
    return api(url, opts);
  }
  if (res.status === 204) return null;
  const ct = res.headers.get('content-type') || '';
  const data = ct.includes('application/json') ? await res.json() : await res.text();
  if (!res.ok) {
    throw new Error(data?.message || data || 'Request failed');
  }
  return data;
}

function promptReauth() {
  return new Promise(resolve => {
    state.reauthResolver = resolve;
    document.getElementById('reauthPassword').value = '';
    document.getElementById('reauthTotp').value = '';
    document.getElementById('reauthTotpWrap').classList.toggle('hidden', !state.me?.totpEnabled);
    document.getElementById('reauthBackdrop').classList.add('show');
    document.getElementById('reauthPassword').focus();
  });
}

function cancelReauth() {
  document.getElementById('reauthBackdrop').classList.remove('show');
  if (state.reauthResolver) { state.reauthResolver(false); state.reauthResolver = null; }
}

async function submitReauth() {
  try {
    await fetch('/api/admin/auth/reauth', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': state.csrfToken },
      body: JSON.stringify({
        password: document.getElementById('reauthPassword').value,
        totpCode: document.getElementById('reauthTotp').value.trim()
      })
    }).then(async r => {
      if (!r.ok) { const d = await r.json().catch(() => ({})); throw new Error(d.message || 'Re-auth failed'); }
    });
    document.getElementById('reauthBackdrop').classList.remove('show');
    if (state.reauthResolver) { state.reauthResolver(true); state.reauthResolver = null; }
  } catch (e) {
    toast(e.message, 'error');
  }
}

function openModal(title, html) {
  document.getElementById('modalTitle').textContent = title;
  document.getElementById('modalBody').innerHTML = html;
  document.getElementById('modalBackdrop').classList.add('show');
}
function closeModal() {
  document.getElementById('modalBackdrop').classList.remove('show');
}

function isWriteAdmin() {
  return state.me?.role === 'ADMIN';
}

function selectedElection() {
  return state.elections.find(e => e.electionId === Number(state.selectedElectionId)) || state.elections[0] || null;
}

function statusChipClass(status) {
  if (status === 'OPEN') return 'chip-green';
  if (status === 'CLOSED' || status === 'ARCHIVED' || status === 'CANCELLED') return 'chip-red';
  if (status === 'RESULTS_DECLARED') return 'chip-gold';
  if (status === 'SCHEDULED') return 'chip-blue';
  return 'chip-muted';
}

async function bootstrap() {
  try {
    const me = await fetch('/api/admin/auth/me', { cache: 'no-store' }).then(r => r.json());
    if (!me.authenticated) { location.replace('admin-login.html'); return; }
    state.me = me;
    state.csrfToken = me.csrfToken;
    document.getElementById('adminIdentity').innerHTML =
      `<strong>${esc(me.displayName || me.username)}</strong><span>${esc(me.role)} · ${me.totpEnabled ? '2FA On' : '2FA Off'}</span>`;
    await loadElections();
    bindNav();
    switchTab('overview');
    setInterval(async () => {
      if (!['overview', 'elections', 'results', 'declaration'].includes(state.currentTab)) return;
      const before = state.elections.map(e => `${e.electionId}:${e.status}`).join(',');
      try {
        await loadElections();
        const after = state.elections.map(e => `${e.electionId}:${e.status}`).join(',');
        if (before !== after) switchTab(state.currentTab);
      } catch {}
    }, 15000);
  } catch {
    location.replace('admin-login.html');
  }
}

async function loadElections() {
  state.elections = await api('/api/admin/elections');
  const sel = document.getElementById('globalElectionSelect');
  if (!state.elections.length) {
    sel.innerHTML = '<option value="">No elections</option>';
    state.selectedElectionId = null;
    document.getElementById('globalStatusChip').textContent = 'NONE';
    return;
  }
  if (!state.selectedElectionId || !state.elections.some(e => e.electionId === Number(state.selectedElectionId))) {
    const open = state.elections.find(e => e.status === 'OPEN');
    state.selectedElectionId = (open || state.elections[0]).electionId;
  }
  sel.innerHTML = state.elections.map(e =>
    `<option value="${e.electionId}" ${e.electionId === Number(state.selectedElectionId) ? 'selected' : ''}>#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`
  ).join('');
  const cur = selectedElection();
  const chip = document.getElementById('globalStatusChip');
  chip.textContent = cur ? cur.status : '—';
  chip.className = 'chip ' + statusChipClass(cur?.status);
}

function onElectionChange() {
  state.selectedElectionId = Number(document.getElementById('globalElectionSelect').value);
  const cur = selectedElection();
  const chip = document.getElementById('globalStatusChip');
  chip.textContent = cur ? cur.status : '—';
  chip.className = 'chip ' + statusChipClass(cur?.status);
  switchTab(state.currentTab);
}

function bindNav() {
  document.querySelectorAll('#sbNav .nav-item').forEach(btn => {
    btn.addEventListener('click', () => {
      document.getElementById('sidebar').classList.remove('mobile-open');
      switchTab(btn.dataset.tab);
    });
  });
}

function showSkeleton(el) {
  el.innerHTML = `
    <div class="kpi-grid">${'<div class="skeleton" style="height:106px;"></div>'.repeat(4)}</div>
    <div class="panel">${'<div class="skeleton skeleton-row"></div>'.repeat(4)}</div>`;
}

function animateCount(el, target) {
  if (!el || isNaN(target)) return;
  const reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (reduced || target <= 0) { el.textContent = String(target); return; }
  const start = performance.now();
  const duration = 420;
  function step(now) {
    const p = Math.min(1, (now - start) / duration);
    el.textContent = String(Math.round(target * (1 - Math.pow(1 - p, 3))));
    if (p < 1) requestAnimationFrame(step);
  }
  requestAnimationFrame(step);
}

async function runAction(btn, busyText, fn) {
  const orig = btn ? btn.innerHTML : '';
  if (btn) { btn.disabled = true; if (busyText) btn.textContent = busyText; }
  try {
    return await fn();
  } catch (e) {
    toast(e.message || 'Action failed.', 'error');
  } finally {
    if (btn) { btn.disabled = false; btn.innerHTML = orig; }
  }
}

async function downloadFileWithFeedback(url, fallbackName, btn) {
  const orig = btn ? btn.innerHTML : '';
  if (btn) { btn.disabled = true; btn.textContent = 'Preparing...'; }
  try {
    const res = await fetch(url);
    if (res.status === 401) { location.replace('admin-login.html'); return; }
    if (!res.ok) {
      const ct = res.headers.get('content-type') || '';
      const err = ct.includes('application/json') ? await res.json() : { message: await res.text() };
      throw new Error(err?.message || 'Download failed.');
    }
    const blob = await res.blob();
    const disp = res.headers.get('content-disposition') || '';
    const match = disp.match(/filename="([^"]+)"/i);
    const filename = match ? match[1] : fallbackName;
    const objUrl = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = objUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(objUrl), 1500);
    toast('Downloaded ' + filename);
  } catch (e) {
    toast(e.message || 'Unable to download report.', 'error');
  } finally {
    if (btn) { btn.disabled = false; btn.innerHTML = orig; }
  }
}

function switchTab(tab) {
  state.currentTab = tab;
  document.querySelectorAll('#sbNav .nav-item').forEach(b => b.classList.toggle('active', b.dataset.tab === tab));
  document.querySelectorAll('.tab-section').forEach(s => s.classList.toggle('hidden', s.id !== 'tab-' + tab));
  document.getElementById('pageHeading').textContent = TAB_TITLES[tab] || tab;
  const target = document.getElementById('tab-' + tab);
  if (target && !target.innerHTML.trim()) showSkeleton(target);
  const loaders = {
    overview: renderOverview,
    elections: renderElections,
    candidates: renderCandidates,
    symbols: renderSymbols,
    voters: renderVoters,
    'electoral-roll': renderElectoralRoll,
    results: renderResults,
    declaration: renderDeclaration,
    reports: renderReports,
    audit: renderAudit,
    archived: renderArchived,
    security: renderSecurity,
    settings: renderSettings
  };
  if (loaders[tab]) loaders[tab]().catch(e => toast(e.message, 'error'));
}

// ── 1. OVERVIEW ──
async function renderOverview() {
  const el = document.getElementById('tab-overview');
  const q = state.selectedElectionId ? `?electionId=${state.selectedElectionId}` : '';
  const d = await api('/api/admin/dashboard' + q);
  if (state.countdownTimer) clearInterval(state.countdownTimer);

  if (!d.hasElection) {
    el.innerHTML = `<div class="panel"><div class="panel-title">No Election Configured</div><p class="muted">Create an election in the Elections tab to begin.</p></div>`;
    return;
  }
  const e = d.election;
  const steps = ['DRAFT', 'SCHEDULED', 'OPEN', 'CLOSED', 'RESULTS_DECLARED', 'ARCHIVED'];
  const curIdx = steps.indexOf(e.status);
  const stepperHtml = `
    <div class="panel">
      <div class="panel-head" style="margin-bottom:10px;">
        <div><div class="panel-title">${esc(e.title)} — Election Lifecycle</div><div class="panel-sub">Mode: ${e.votingMode==='OPEN_BALLOT_DEMO'?'Open Ballot Demo':'Secret Ballot'} · Opens: ${esc(formatDateTime(e.opensAt, 'Immediate'))} · Closes: ${esc(formatDateTime(e.closesAt, 'Manual'))}</div></div>
        <span class="chip ${statusChipClass(e.status)}">${esc(e.status)}</span>
      </div>
      ${e.status === 'CANCELLED' ? `
        <div style="padding:10px 14px;border-radius:8px;border:1px solid rgba(239,68,68,.4);background:rgba(239,68,68,.08);color:#fca5a5;font-size:.84rem;">
          <strong>CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED.</strong> Cancelled from ${esc(e.previousStatus || '—')}${e.cancellationReason ? ' · Reason: ' + esc(e.cancellationReason) : ''}.
        </div>
      ` : `
        <div class="lifecycle-stepper">
          ${steps.map((st, idx) => {
            const cls = idx < curIdx ? 'done' : (idx === curIdx ? 'current' : '');
            return `<div class="lc-step ${cls}"><div class="lc-dot"></div><div>${st.replace('_', ' ')}</div></div>`;
          }).join('')}
        </div>
      `}
    </div>`;

  let postHtml = '';
  if (d.resultsAvailable && d.postClosureSummary) {
    const r = d.postClosureSummary;
    const winnerText = r.tie ? 'Tie Detected' : (r.winner ? `${esc(r.winner.name)} (${r.winner.votes} votes)` : 'No votes cast');
    postHtml = `
      <div class="panel">
        <div class="panel-head">
          <div><div class="panel-title">Post-Closure Result Summary</div><div class="panel-sub">Declaration status: ${esc(d.resultDeclarationStatus)}</div></div>
          <button class="btn btn-gold btn-sm" onclick="switchTab('results')">Open Full Analytics →</button>
        </div>
        <div class="kpi-grid" style="margin-bottom:14px;">
          <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Leading / Winner</span></div><div class="kpi-val" style="font-size:1.3rem;">${winnerText}</div></div>
          <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Winning Margin</span></div><div class="kpi-val">${r.winningMargin}</div></div>
          <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">NOTA Ballots</span></div><div class="kpi-val">${r.notaVotes}</div><div class="kpi-sub">${r.notaPercentage}% of ballots</div></div>
        </div>
        ${renderHorizontalBars(r.candidates)}
      </div>`;
  } else {
    postHtml = `<div class="panel"><div class="panel-title">Live Polling Safeguard</div><p class="muted" style="margin-top:6px;">Candidate-wise vote counts, rankings, and leading candidates remain hidden while election status is <strong>${esc(e.status)}</strong>.</p></div>`;
  }

  const pct = Math.min(100, Math.max(0, d.voterTurnoutPercentage || 0));
  const ringCirc = 2 * Math.PI * 50;
  const ringOffset = ringCirc * (1 - pct / 100);

  el.innerHTML = `
    <div class="kpi-grid">
      <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Registered Voters</span><span class="kpi-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/></svg></span></div><div class="kpi-val" data-count="${d.totalRegisteredVoters}">0</div><div class="kpi-sub">Total accounts</div></div>
      <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Eligible Voters</span><span class="kpi-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="20 6 9 17 4 12"/></svg></span></div><div class="kpi-val" data-count="${d.eligibleVoters}">0</div><div class="kpi-sub">Active &amp; eligible</div></div>
      <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Ballots Submitted</span><span class="kpi-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="m9 12 2 2 4-4"/></svg></span></div><div class="kpi-val" data-count="${d.totalBallotsSubmitted}">0</div><div class="kpi-sub">${pct}% turnout</div></div>
      <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Remaining Eligible</span><span class="kpi-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="9"/><polyline points="12 7 12 12 15 14"/></svg></span></div><div class="kpi-val" data-count="${d.remainingEligibleVoters}">0</div><div class="kpi-sub">Pending participation</div></div>
      <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Active Candidates</span><span class="kpi-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polygon points="12 2 15 9 22 9 17 14 19 21 12 17 5 21 7 14 2 9 9 9"/></svg></span></div><div class="kpi-val" data-count="${d.totalActiveCandidates}">0</div><div class="kpi-sub">On ballot</div></div>
      <div class="kpi-card"><div class="kpi-top"><span class="kpi-label">Election Countdown</span><span class="kpi-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="13" r="8"/><path d="M12 9v4l2 2"/><path d="M5 3 2 6"/><path d="m22 6-3-3"/></svg></span></div><div class="kpi-val mono" id="countdownVal" style="font-size:1.35rem;">—</div><div class="kpi-sub">${esc(e.status)}</div></div>
    </div>

    ${stepperHtml}

    <div class="grid-2">
      <div class="panel">
        <div class="panel-head">
          <div><div class="panel-title">Voter Turnout &amp; Participation</div><div class="panel-sub">Real-time aggregate participation from database</div></div>
        </div>
        <div class="ring-layout">
          <div class="ring-wrap">
            <svg width="124" height="124" viewBox="0 0 124 124">
              <circle cx="62" cy="62" r="50" fill="none" stroke="rgba(245,240,232,0.08)" stroke-width="10"/>
              <circle cx="62" cy="62" r="50" fill="none" stroke="url(#goldGrad)" stroke-width="10" stroke-linecap="round"
                stroke-dasharray="${ringCirc.toFixed(1)}" stroke-dashoffset="${ringOffset.toFixed(1)}" transform="rotate(-90 62 62)"/>
              <defs><linearGradient id="goldGrad" x1="0%" y1="0%" x2="100%" y2="0%"><stop offset="0%" stop-color="#C9A84C"/><stop offset="100%" stop-color="#F0D080"/></linearGradient></defs>
            </svg>
            <div class="ring-center"><span class="ring-pct">${pct}%</span><span class="ring-lbl">Turnout</span></div>
          </div>
          <div style="flex:1;min-width:210px;">
            <div class="bar-row"><span class="muted">Participated</span><div class="bar-track"><div class="bar-fill" style="width:${pct}%"></div></div><span class="mono">${d.participatedVoters ?? d.totalBallotsSubmitted}</span></div>
            <div class="bar-row"><span class="muted">Remaining</span><div class="bar-track"><div class="bar-fill" style="width:${Math.max(0, 100 - pct)}%;background:rgba(74,144,226,.6)"></div></div><span class="mono">${d.remainingEligibleVoters}</span></div>
            ${d.integrityMismatch ? `<div class="muted" style="color:var(--orange);margin-top:8px;">⚠ Ballot count (${d.totalBallotsSubmitted}) differs from recorded participations (${d.participatedVoters}).</div>` : ''}
          </div>
        </div>
      </div>

      <div class="panel">
        <div class="panel-head"><div class="panel-title">Recent Administrative Activity</div><button class="btn btn-ghost btn-sm" onclick="switchTab('audit')">View All</button></div>
        <div class="timeline">
          ${(d.recentActivities || []).map(a => `<div class="timeline-item"><div><strong style="color:var(--gold2);">${esc(a.action)}</strong> — ${esc(a.summary)}</div><div class="timeline-meta">${esc(a.actorUsername || a.actorType)} · ${esc(formatDateTime(a.createdAt, ''))}</div></div>`).join('') || '<p class="muted">No recent activity.</p>'}
        </div>
      </div>
    </div>
    ${postHtml}
  `;

  el.querySelectorAll('[data-count]').forEach(node => animateCount(node, Number(node.dataset.count)));

  let secs = d.countdownSeconds;
  const cdEl = document.getElementById('countdownVal');
  const formatCd = s => {
    if (s == null || s <= 0) return e.status === 'OPEN' ? 'Live' : e.status;
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
    return `${String(h).padStart(2,'0')}:${String(m).padStart(2,'0')}:${String(sec).padStart(2,'0')}`;
  };
  cdEl.textContent = formatCd(secs);
  if (secs != null && secs > 0) {
    state.countdownTimer = setInterval(async () => {
      secs = Math.max(0, secs - 1);
      cdEl.textContent = formatCd(secs);
      if (secs === 0) {
        clearInterval(state.countdownTimer);
        await loadElections();
        renderOverview();
      }
    }, 1000);
  }
}

// ── 2. ELECTIONS ──
async function renderElections() {
  await loadElections();
  const el = document.getElementById('tab-elections');
  const canWrite = isWriteAdmin();
  el.innerHTML = `
    <div class="panel">
      <div class="panel-head">
        <div><div class="panel-title">Elections Registry</div><div class="panel-sub">Lifecycle: DRAFT → SCHEDULED → OPEN → CLOSED → RESULTS_DECLARED → ARCHIVED</div></div>
        ${canWrite ? '<button class="btn btn-gold" onclick="openElectionModal()">+ New Election</button>' : ''}
      </div>
      <div class="table-wrap">
        <table>
          <thead><tr><th>ID</th><th>Title</th><th>Status</th><th>Opens</th><th>Closes</th><th>Rules</th><th>Actions</th></tr></thead>
          <tbody>
            ${state.elections.map(e => `
              <tr>
                <td class="mono">#${e.electionId}</td>
                <td><strong>${esc(e.title)}</strong> <span class="chip ${e.votingMode==='OPEN_BALLOT_DEMO'?'chip-blue':'chip-muted'}" style="font-size:.66rem;margin-left:6px;">${e.votingMode==='OPEN_BALLOT_DEMO'?'Open Ballot Demo':'Secret Ballot'}</span><div class="muted">${esc(e.description || '')}</div></td>
                <td><span class="chip ${statusChipClass(e.status)}">${esc(e.status)}</span></td>
                <td style="font-size:.78rem;">${esc(formatDateTime(e.opensAt))}</td>
                <td style="font-size:.78rem;">${esc(formatDateTime(e.closesAt))}</td>
                <td class="muted">Age ${e.minAge}+ · NOTA ${e.allowNota ? 'On' : 'Off'}</td>
                <td style="display:flex;gap:6px;flex-wrap:wrap;">
                  <button class="btn btn-ghost btn-sm" onclick="previewBallot(${e.electionId},this)">Preview Ballot</button>
                  ${canWrite && (e.status === 'DRAFT' || e.status === 'SCHEDULED') ? `<button class="btn btn-ghost btn-sm" onclick="openElectionModal(${e.electionId})">Edit</button>` : ''}
                  ${canWrite && e.status === 'DRAFT' ? `<button class="btn btn-ghost btn-sm" onclick="transitionElection(${e.electionId},'SCHEDULED',this)">Schedule</button>` : ''}
                  ${canWrite && (e.status === 'DRAFT' || e.status === 'SCHEDULED') ? `<button class="btn btn-green btn-sm" onclick="transitionElection(${e.electionId},'OPEN',this)">Open Polling</button>` : ''}
                  ${canWrite && e.status === 'OPEN' ? `<button class="btn btn-ghost btn-sm" style="border-color:rgba(201,168,76,.55);color:var(--gold2);" onclick="openExtendPollingModal(${e.electionId},this)">Extend Polling Time</button>` : ''}
                  ${canWrite && e.status === 'OPEN' ? `<button class="btn btn-ghost btn-sm" style="border-color:rgba(245,158,11,.45);color:#fbbf24;" onclick="transitionElection(${e.electionId},'CLOSED',this)">Close Polling</button>` : ''}
                  ${canWrite && (e.status === 'SCHEDULED' || e.status === 'OPEN') ? `<button class="btn btn-danger btn-sm" onclick="openCancelElectionModal(${e.electionId},this)">Cancel Election</button>` : ''}
                  ${canWrite && e.status === 'DRAFT' ? `<button class="btn btn-danger btn-sm" onclick="openDeleteDraftModal(${e.electionId},this)">Delete Draft</button>` : ''}
                  ${canWrite && (e.status === 'CLOSED' || e.status === 'RESULTS_DECLARED') ? `<button class="btn btn-ghost btn-sm" onclick="transitionElection(${e.electionId},'ARCHIVED',this)">Archive</button>` : ''}
                </td>
              </tr>`).join('')}
          </tbody>
        </table>
      </div>
    </div>`;
}

function openElectionModal(id = null) {
  const e = id ? state.elections.find(x => x.electionId === id) : {};
  openModal(id ? 'Edit Election #' + id : 'Create Election', `
    <div class="form-field"><label>Election Title</label><input type="text" id="elTitle" value="${esc(e.title || '')}"/></div>
    <div class="form-field"><label>Description</label><textarea id="elDesc">${esc(e.description || '')}</textarea></div>
    <div class="form-grid">
      <div class="form-field"><label>Opens At</label><input type="datetime-local" id="elOpens" value="${esc((e.opensAt || '').slice(0,16))}"/></div>
      <div class="form-field"><label>Closes At</label><input type="datetime-local" id="elCloses" value="${esc((e.closesAt || '').slice(0,16))}"/></div>
    </div>
    <div class="form-grid">
      <div class="form-field"><label>Minimum Age</label><input type="number" id="elAge" min="18" value="${e.minAge || 18}"/></div>
      <div class="form-field"><label>Allow NOTA</label><select id="elNota"><option value="true" ${e.allowNota !== false ? 'selected' : ''}>Yes</option><option value="false" ${e.allowNota === false ? 'selected' : ''}>No</option></select></div>
    </div>
    <div class="form-grid">
      <div class="form-field">
        <label>Voting Mode (locked once polling opens)</label>
        <select id="elMode">
          <option value="SECRET_BALLOT" ${e.votingMode !== 'OPEN_BALLOT_DEMO' ? 'selected' : ''}>Secret Ballot (Default — Anonymous Tally)</option>
          <option value="OPEN_BALLOT_DEMO" ${e.votingMode === 'OPEN_BALLOT_DEMO' ? 'selected' : ''}>Open Ballot Demo (Educational Synthetic Data Only)</option>
        </select>
      </div>
      <div class="form-field">
        <label>Public Results Visibility</label>
        <select id="elPublicResults">
          <option value="true" ${e.publicResultsEnabled !== false ? 'selected' : ''}>Enabled (when declared)</option>
          <option value="false" ${e.publicResultsEnabled === false ? 'selected' : ''}>Admin-Only (Hidden from public)</option>
        </select>
      </div>
    </div>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" onclick="saveElection(${id || 'null'},this)">Save Election</button>
    </div>
  `);
}

async function saveElection(id, btn) {
  await runAction(btn, 'Saving...', async () => {
    const body = {
      title: document.getElementById('elTitle').value.trim(),
      description: document.getElementById('elDesc').value.trim(),
      opensAt: document.getElementById('elOpens').value || null,
      closesAt: document.getElementById('elCloses').value || null,
      minAge: Number(document.getElementById('elAge').value),
      allowNota: document.getElementById('elNota').value === 'true',
      votingMode: document.getElementById('elMode').value,
      publicResultsEnabled: document.getElementById('elPublicResults').value === 'true'
    };
    await api(id ? `/api/admin/elections/${id}` : '/api/admin/elections', {
      method: id ? 'PUT' : 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    closeModal();
    toast(id ? 'Election updated.' : 'Election created.');
    await renderElections();
  });
}

async function transitionElection(id, status, btn) {
  await runAction(btn, 'Updating...', async () => {
    await api(`/api/admin/elections/${id}/transition`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ status })
    });
    toast(`Election transitioned to ${status}.`);
    await renderElections();
  });
}

async function openDeleteDraftModal(id, btn) {
  await runAction(btn, 'Checking...', async () => {
    const s = await api(`/api/admin/elections/${id}/delete-summary`);
    openModal('Delete Draft Election #' + s.electionId, `
      <div style="display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-bottom:14px;padding:12px;border-radius:10px;background:rgba(255,255,255,.02);border:1px solid rgba(255,255,255,.08);">
        <div><span class="muted">Election</span><div><strong>#${s.electionId} · ${esc(s.title)}</strong></div></div>
        <div><span class="muted">Current Status</span><div><span class="chip ${statusChipClass(s.status)}">${esc(s.status)}</span></div></div>
        <div><span class="muted">Configured Candidates</span><div class="mono">${s.candidateCount}</div></div>
        <div><span class="muted">Assigned Electors</span><div class="mono">${s.electorCount}</div></div>
      </div>
      ${s.eligibleForDeletion ? `
        <div style="padding:12px 14px;border-radius:10px;border:1px solid rgba(239,68,68,.4);background:rgba(239,68,68,.08);color:#fca5a5;font-size:.86rem;margin-bottom:14px;">
          <strong>Permanent Deletion Warning:</strong> This will permanently remove unused DRAFT election #${s.electionId}, its election-specific candidates, symbol allocations, and electoral roll entries. Globally registered voter accounts, shared symbols, and other elections are never deleted.
        </div>
        <div class="form-field">
          <label>Type <strong>DELETE</strong> to confirm permanent deletion</label>
          <input type="text" id="delDraftConfirmInput" placeholder="DELETE" autocomplete="off"/>
        </div>
        <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
          <button class="btn btn-ghost" onclick="closeModal()">Return</button>
          <button class="btn btn-danger" onclick="confirmDeleteDraft(${s.electionId},this)">Delete Draft Permanently</button>
        </div>
      ` : `
        <div style="padding:12px 14px;border-radius:10px;border:1px solid rgba(239,68,68,.4);background:rgba(239,68,68,.08);color:#fca5a5;font-size:.86rem;margin-bottom:14px;">
          ${esc(s.blockingReason || 'This election is not eligible for permanent deletion.')}
        </div>
        <div style="display:flex;justify-content:flex-end;">
          <button class="btn btn-ghost" onclick="closeModal()">Close</button>
        </div>
      `}
    `);
  });
}

async function confirmDeleteDraft(id, btn) {
  const confirmationText = (document.getElementById('delDraftConfirmInput')?.value || '').trim();
  if (confirmationText !== 'DELETE') {
    toast('Type DELETE exactly to confirm permanent deletion.', 'err');
    return;
  }
  const ok = await promptReauth();
  if (!ok) return;
  await runAction(btn, 'Deleting...', async () => {
    await api(`/api/admin/elections/${id}`, {
      method: 'DELETE',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ confirmationText })
    });
    closeModal();
    toast(`Draft election #${id} permanently deleted.`);
    await renderElections();
  });
}

async function openCancelElectionModal(id, btn) {
  await runAction(btn, 'Loading...', async () => {
    const s = await api(`/api/admin/elections/${id}/cancel-summary`);
    openModal('Cancel Election #' + s.electionId, `
      <div style="display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-bottom:14px;padding:12px;border-radius:10px;background:rgba(255,255,255,.02);border:1px solid rgba(255,255,255,.08);">
        <div><span class="muted">Election</span><div><strong>#${s.electionId} · ${esc(s.title)}</strong></div></div>
        <div><span class="muted">Current Status</span><div><span class="chip ${statusChipClass(s.status)}">${esc(s.status)}</span></div></div>
        <div><span class="muted">Eligible Electors</span><div class="mono">${s.eligibleElectors}</div></div>
        <div><span class="muted">Ballots Recorded</span><div class="mono">${s.ballotsRecorded}</div></div>
      </div>
      <div style="padding:12px 14px;border-radius:10px;border:1px solid rgba(239,68,68,.4);background:rgba(239,68,68,.08);color:#fca5a5;font-size:.86rem;margin-bottom:14px;">
        <strong>Irreversible Action:</strong> Cancelling this election immediately stops voting, disables ballot submissions, stops countdowns, and locks the election permanently in <strong>CANCELLED</strong> status. Existing ballots, participation records, candidates, and audit history are preserved with no official result declared.
      </div>
      <div class="form-field">
        <label>Mandatory Cancellation Reason (min 3 characters)</label>
        <textarea id="cancelElectionReason" rows="3" maxlength="500" placeholder="Enter administrative reason for cancelling this election..."></textarea>
      </div>
      <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
        <button class="btn btn-ghost" onclick="closeModal()">Return</button>
        <button class="btn btn-danger" onclick="confirmCancelElection(${s.electionId},this)">Confirm Cancellation</button>
      </div>
    `);
  });
}

async function confirmCancelElection(id, btn) {
  const reason = (document.getElementById('cancelElectionReason')?.value || '').trim();
  if (reason.length < 3) {
    toast('Please enter a cancellation reason (at least 3 characters).', 'err');
    return;
  }
  const ok = await promptReauth();
  if (!ok) return;
  await runAction(btn, 'Cancelling...', async () => {
    await api(`/api/admin/elections/${id}/cancel`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ reason })
    });
    closeModal();
    toast(`Election #${id} has been cancelled.`);
    await renderElections();
  });
}

let extendModalBaseIso = null;
function fmtRemainHms(secs) {
  if (secs == null) return 'Manual (no fixed closing time)';
  const s = Math.max(0, Number(secs));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  return `${String(h).padStart(2,'0')}h ${String(m).padStart(2,'0')}m ${String(sec).padStart(2,'0')}s`;
}
function toLocalInputStr(dt) {
  const pad = n => String(n).padStart(2, '0');
  return `${dt.getFullYear()}-${pad(dt.getMonth()+1)}-${pad(dt.getDate())}T${pad(dt.getHours())}:${pad(dt.getMinutes())}`;
}
function applyQuickExtend(minutes) {
  const base = extendModalBaseIso ? new Date(extendModalBaseIso) : new Date();
  const next = new Date(base.getTime() + minutes * 60000);
  const inp = document.getElementById('extendNewClosesAt');
  if (inp) {
    inp.value = toLocalInputStr(next);
    updateProposedExtendDisplay();
  }
}
function updateProposedExtendDisplay() {
  const val = document.getElementById('extendNewClosesAt')?.value;
  const out = document.getElementById('extendProposedPreview');
  if (!out) return;
  out.textContent = val ? formatDateTime(val) : 'Select a quick option or custom date/time';
}

async function openExtendPollingModal(id, btn) {
  await runAction(btn, 'Loading...', async () => {
    const s = await api(`/api/admin/elections/${id}/extend-summary`);
    extendModalBaseIso = s.closesAt || s.nowIst || null;
    const exts = s.extensions || [];
    openModal('Extend Polling Time — #' + s.electionId, `
      <div style="display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-bottom:14px;padding:12px;border-radius:10px;background:rgba(255,255,255,.02);border:1px solid rgba(255,255,255,.08);">
        <div><span class="muted">Election</span><div><strong>#${s.electionId} · ${esc(s.title)}</strong></div></div>
        <div><span class="muted">Status</span><div><span class="chip ${statusChipClass(s.status)}">${esc(s.status)}</span></div></div>
        <div><span class="muted">Current Closing Time (IST)</span><div class="mono" style="font-size:.8rem;">${esc(formatDateTime(s.closesAt, 'Manual (No fixed deadline)'))}</div></div>
        <div><span class="muted">Remaining Polling Time</span><div class="mono" style="color:var(--gold2);">${esc(fmtRemainHms(s.remainingSeconds))}</div></div>
      </div>
      ${!s.canExtend ? `
        <div style="padding:12px 14px;border-radius:10px;border:1px solid rgba(239,68,68,.4);background:rgba(239,68,68,.08);color:#fca5a5;font-size:.86rem;margin-bottom:14px;">
          ${esc(s.blockingReason || 'This election cannot be extended.')}
        </div>
        <div style="display:flex;justify-content:flex-end;"><button class="btn btn-ghost" onclick="closeModal()">Close</button></div>
      ` : `
        <div class="form-field">
          <label>Quick Extension Options</label>
          <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:4px;">
            <button type="button" class="btn btn-ghost btn-sm" onclick="applyQuickExtend(15)">+15 minutes</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick="applyQuickExtend(30)">+30 minutes</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick="applyQuickExtend(60)">+1 hour</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick="applyQuickExtend(120)">+2 hours</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick="applyQuickExtend(1440)">+24 hours</button>
          </div>
        </div>
        <div class="form-grid">
          <div class="form-field">
            <label>Custom Closing Date &amp; Time (IST)</label>
            <input type="datetime-local" id="extendNewClosesAt" oninput="updateProposedExtendDisplay()"/>
          </div>
          <div class="form-field">
            <label>New Proposed Closing Time (IST)</label>
            <div id="extendProposedPreview" class="mono" style="padding:10px 12px;border-radius:8px;border:1px solid rgba(201,168,76,.35);background:rgba(201,168,76,.06);color:var(--gold2);font-size:.82rem;">Select a quick option or custom date/time</div>
          </div>
        </div>
        <div class="form-field">
          <label>Mandatory Reason for Extension (min 3 characters)</label>
          <textarea id="extendReason" rows="2" maxlength="500" placeholder="Enter administrative reason for extending polling..."></textarea>
        </div>
        ${exts.length ? `<div style="margin-bottom:12px;font-size:.78rem;color:var(--muted);">Prior Extensions (${exts.length}): ${esc(exts[0].summary || '')}</div>` : ''}
        <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
          <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
          <button class="btn btn-gold" onclick="confirmExtendPolling(${s.electionId},this)">Confirm Extension</button>
        </div>
      `}
    `);
  });
}

async function confirmExtendPolling(id, btn) {
  const newClosesAt = document.getElementById('extendNewClosesAt')?.value || '';
  const reason = (document.getElementById('extendReason')?.value || '').trim();
  if (!newClosesAt) {
    toast('Select a quick extension or enter a new closing date/time.', 'err');
    return;
  }
  if (reason.length < 3) {
    toast('Please enter a mandatory extension reason (at least 3 characters).', 'err');
    return;
  }
  const ok = await promptReauth();
  if (!ok) return;
  await runAction(btn, 'Extending...', async () => {
    await api(`/api/admin/elections/${id}/extend`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ newClosesAt, reason })
    });
    closeModal();
    toast(`Polling time extended for election #${id}.`);
    await renderElections();
  });
}

async function previewBallot(electionId, btn) {
  await runAction(btn, 'Loading...', async () => {
    const data = await api(`/api/admin/elections/${electionId}/candidates?size=50`);
    const list = (data.items || []).filter(c => c.active);
    openModal('Voter Ballot Preview', `
      <p class="muted" style="margin-bottom:14px;">Live preview using VotePro's existing voter ballot card layout:</p>
      ${list.map((c, idx) => `
        <div class="candidate-card">
          <div class="c-number">${String(idx + 1).padStart(2,'0')}</div>
          <div class="c-symbol-wrap">${renderSymbolVisual(c.symbolSvg, c.symbolImage)}</div>
          <div><div class="c-name">${esc(c.name)}</div><div class="c-party">${esc(c.party)}</div></div>
        </div>`).join('') || '<p class="muted">No active candidates.</p>'}
    `);
  });
}

function renderSymbolVisual(svg, imgUrl) {
  if (imgUrl) return `<img src="${esc(imgUrl)}" alt="Symbol"/>`;
  if (svg) return svg;
  return '<span>✦</span>';
}

// ── 3. CANDIDATES ──
async function renderCandidates() {
  const el = document.getElementById('tab-candidates');
  const eid = state.selectedElectionId;
  if (!eid) { el.innerHTML = '<div class="panel">Select or create an election first.</div>'; return; }
  const q = document.getElementById('candSearch')?.value || '';
  const active = document.getElementById('candActiveFilter')?.value || '';
  const params = new URLSearchParams({ page: state.candidatePage, size: 15 });
  if (q) params.set('q', q);
  if (active) params.set('active', active);

  const data = await api(`/api/admin/elections/${eid}/candidates?` + params.toString());
  state.candidatesById.clear();
  (data.items || []).forEach(c => state.candidatesById.set(c.candidateId, c));
  const locked = !['DRAFT', 'SCHEDULED'].includes(selectedElection()?.status);
  const canWrite = isWriteAdmin() && !locked;

  el.innerHTML = `
    <div class="panel">
      <div class="panel-head">
        <div><div class="panel-title">Candidates (${data.totalElements})</div><div class="panel-sub">${locked ? 'Polling started/closed — candidate configuration locked.' : 'Add, edit, upload photos, or import via CSV.'}</div></div>
        <div style="display:flex;gap:8px;flex-wrap:wrap;">
          ${canWrite ? `<button class="btn btn-gold" onclick="openCandidateModal()">+ Add Candidate</button><button class="btn btn-ghost" onclick="openCsvImportModal()">CSV Import</button>` : ''}
          <button class="btn btn-ghost" onclick="downloadFileWithFeedback('/api/admin/reports/candidates.csv?electionId=${eid}','candidates-${eid}.csv',this)">Export CSV</button>
        </div>
      </div>
      <div class="toolbar">
        <input type="text" id="candSearch" autocomplete="off" value="${esc(q)}" placeholder="Search name or party..." onkeydown="if(event.key==='Enter'){state.candidatePage=0;renderCandidates();}"/>
        <select id="candActiveFilter" onchange="state.candidatePage=0;renderCandidates();">
          <option value="">All Statuses</option>
          <option value="true" ${active==='true'?'selected':''}>Active</option>
          <option value="false" ${active==='false'?'selected':''}>Inactive</option>
        </select>
        <button class="btn btn-ghost btn-sm" onclick="state.candidatePage=0;renderCandidates();">Filter</button>
      </div>
      <div class="table-wrap">
        <table>
          <thead><tr><th>Order</th><th>Candidate</th><th>Party</th><th>Symbol</th><th>Status</th><th>Actions</th></tr></thead>
          <tbody>
            ${(data.items || []).map(c => `
              <tr>
                <td class="mono">${c.displayOrder}</td>
                <td><div style="display:flex;align-items:center;gap:10px;">
                  ${c.photoUrl ? `<img class="avatar" src="${esc(c.photoUrl)}" alt=""/>` : '<div class="avatar" style="display:flex;align-items:center;justify-content:center;background:rgba(201,168,76,.1);">👤</div>'}
                  <div><strong>${esc(c.name)}</strong><div class="muted">${esc(c.description || '')}</div></div>
                </div></td>
                <td>${esc(c.party)}</td>
                <td><div style="display:flex;align-items:center;gap:8px;"><div class="c-symbol-wrap" style="width:34px;height:34px;">${renderSymbolVisual(c.symbolSvg, c.symbolImage)}</div><span>${esc(c.symbolName || 'Unassigned')}</span></div></td>
                <td><span class="chip ${c.active ? 'chip-green' : 'chip-muted'}">${c.active ? 'Active' : 'Inactive'}</span></td>
                <td style="display:flex;gap:6px;flex-wrap:wrap;">
                  ${canWrite ? `<button class="btn btn-ghost btn-sm" onclick="openCandidateModal(state.candidatesById.get(${c.candidateId}))">Edit</button>
                    <button class="btn btn-ghost btn-sm" onclick="uploadPhotoPrompt(${c.candidateId})">Photo</button>
                    ${!c.hasBallots ? `<button class="btn btn-danger btn-sm" onclick="deleteCandidate(${c.candidateId},this)">Delete</button>` : ''}` : '<span class="muted">Locked</span>'}
                </td>
              </tr>`).join('') || '<tr><td colspan="6" class="muted">No candidates found.</td></tr>'}
          </tbody>
        </table>
      </div>
      <div style="display:flex;justify-content:space-between;align-items:center;margin-top:14px;">
        <span class="muted">Page ${data.page + 1} of ${Math.max(1, data.totalPages)}</span>
        <div style="display:flex;gap:8px;">
          <button class="btn btn-ghost btn-sm" ${data.page<=0?'disabled':''} onclick="state.candidatePage--;renderCandidates()">Prev</button>
          <button class="btn btn-ghost btn-sm" ${data.page+1>=data.totalPages?'disabled':''} onclick="state.candidatePage++;renderCandidates()">Next</button>
        </div>
      </div>
    </div>`;
}

async function openCandidateModal(c = null) {
  try {
    const syms = await api(`/api/admin/symbols?electionId=${state.selectedElectionId}`);
    const symOpts = syms.filter(s => s.status === 'ACTIVE' && (!s.allocated || s.symbolId === c?.symbolId))
      .map(s => `<option value="${s.symbolId}" ${c?.symbolId === s.symbolId ? 'selected' : ''}>${esc(s.name)} (${esc(s.code)})</option>`).join('');
    openModal(c ? 'Edit Candidate' : 'Add Candidate', `
      <div class="form-grid">
        <div class="form-field"><label>Name</label><input type="text" id="cName" value="${esc(c?.name || '')}"/></div>
        <div class="form-field"><label>Party / Affiliation</label><input type="text" id="cParty" value="${esc(c?.party || '')}"/></div>
      </div>
      <div class="form-field"><label>Description</label><textarea id="cDesc">${esc(c?.description || '')}</textarea></div>
      <div class="form-grid">
        <div class="form-field"><label>Display Order</label><input type="number" id="cOrder" min="1" value="${c?.displayOrder || 1}"/></div>
        <div class="form-field"><label>Status</label><select id="cActive"><option value="true" ${c?.active !== false ? 'selected' : ''}>Active</option><option value="false" ${c?.active === false ? 'selected' : ''}>Inactive</option></select></div>
      </div>
      <div class="form-field"><label>Election Symbol</label><select id="cSymbol"><option value="">-- Unassigned --</option>${symOpts}</select></div>
      <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
        <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
        <button class="btn btn-gold" onclick="saveCandidate(${c?.candidateId || 'null'},this)">Save</button>
      </div>
    `);
  } catch (e) { toast(e.message || 'Unable to load candidate form.', 'error'); }
}

async function saveCandidate(candidateId, btn) {
  await runAction(btn, 'Saving...', async () => {
    const body = {
      name: document.getElementById('cName').value.trim(),
      party: document.getElementById('cParty').value.trim(),
      description: document.getElementById('cDesc').value.trim(),
      displayOrder: Number(document.getElementById('cOrder').value),
      active: document.getElementById('cActive').value === 'true'
    };
    const symId = document.getElementById('cSymbol').value;
    if (candidateId) {
      await api(`/api/admin/candidates/${candidateId}`, { method: 'PUT', headers: {'Content-Type':'application/json'}, body: JSON.stringify(body) });
      await api(`/api/admin/candidates/${candidateId}/symbol`, { method: 'PUT', headers: {'Content-Type':'application/json'}, body: JSON.stringify({ symbolId: symId || null }) });
    } else {
      body.symbolId = symId || null;
      await api(`/api/admin/elections/${state.selectedElectionId}/candidates`, { method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify(body) });
    }
    closeModal();
    toast('Candidate saved.');
    await renderCandidates();
  });
}

async function deleteCandidate(id, btn) {
  if (!confirm('Delete this candidate?')) return;
  await runAction(btn, 'Deleting...', async () => {
    await api(`/api/admin/candidates/${id}`, { method: 'DELETE' });
    toast('Candidate deleted.');
    await renderCandidates();
  });
}

function uploadPhotoPrompt(candidateId) {
  openModal('Upload Candidate Photo', `
    <p class="muted" style="margin-bottom:12px;">Accepted formats: PNG, JPEG, WEBP (max 2 MB).</p>
    <input type="file" id="candPhotoFile" accept="image/png,image/jpeg,image/webp"/>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:16px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" onclick="submitCandidatePhoto(${candidateId},this)">Upload</button>
    </div>
  `);
}

async function submitCandidatePhoto(candidateId, btn) {
  const file = document.getElementById('candPhotoFile').files[0];
  if (!file) return toast('Select a file first.', 'error');
  await runAction(btn, 'Uploading...', async () => {
    const fd = new FormData(); fd.append('file', file);
    await api(`/api/admin/candidates/${candidateId}/photo`, { method: 'POST', body: fd });
    closeModal();
    toast('Photo uploaded.');
    await renderCandidates();
  });
}

function openCsvImportModal() {
  openModal('Import Candidates via CSV', `
    <p class="muted" style="margin-bottom:10px;">Columns: <code>name,party,description,symbolCode,displayOrder</code></p>
    <textarea id="csvInput" placeholder="name,party,description,symbolCode,displayOrder&#10;Dr. Mira Rao,Civic Alliance,Education reform,BOOK,4"></textarea>
    <div style="display:flex;gap:10px;margin-top:10px;">
      <button class="btn btn-ghost" onclick="previewCsv(this)">Preview &amp; Validate</button>
    </div>
    <div id="csvPreviewBox" style="margin-top:14px;"></div>
  `);
}

let pendingCsvRows = [];
async function previewCsv(btn) {
  await runAction(btn, 'Validating...', async () => {
    const csv = document.getElementById('csvInput').value;
    const res = await api(`/api/admin/elections/${state.selectedElectionId}/candidates/csv/preview`, {
      method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({ csv })
    });
    pendingCsvRows = res.validRows || [];
    const errHtml = (res.errors || []).map(e => `<div style="color:var(--red);font-size:.8rem;">Row ${e.row}: ${esc(e.error)}</div>`).join('');
    const okHtml = pendingCsvRows.map(r => `<div style="font-size:.8rem;color:var(--green);">✓ ${esc(r.name)} (${esc(r.party)}) ${r.symbolCode ? '['+esc(r.symbolCode)+']' : ''}</div>`).join('');
    document.getElementById('csvPreviewBox').innerHTML = `
      ${errHtml}${okHtml}
      ${pendingCsvRows.length ? `<button class="btn btn-gold" style="margin-top:12px;" onclick="confirmCsv(this)">Confirm Import (${pendingCsvRows.length})</button>` : ''}
    `;
  });
}

async function confirmCsv(btn) {
  await runAction(btn, 'Importing...', async () => {
    const res = await api(`/api/admin/elections/${state.selectedElectionId}/candidates/csv/confirm`, {
      method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({ rows: pendingCsvRows })
    });
    closeModal();
    toast(`Imported ${res.imported} candidates.`);
    await renderCandidates();
  });
}

// ── 4. SYMBOLS ──
async function renderSymbols() {
  const el = document.getElementById('tab-symbols');
  const eid = state.selectedElectionId;
  const syms = await api('/api/admin/symbols' + (eid ? `?electionId=${eid}` : ''));
  const history = await api('/api/admin/symbols/allocations' + (eid ? `?electionId=${eid}` : ''));
  const candData = eid ? await api(`/api/admin/elections/${eid}/candidates?size=50`) : { items: [] };
  const q = (document.getElementById('symSearch')?.value || '').toLowerCase();
  const filter = document.getElementById('symFilter')?.value || 'ALL';
  const filtered = syms.filter(s => {
    if (q && !s.name.toLowerCase().includes(q) && !s.code.toLowerCase().includes(q)) return false;
    if (filter === 'AVAILABLE') return !s.allocated && s.status === 'ACTIVE';
    if (filter === 'ALLOCATED') return s.allocated;
    if (filter === 'INACTIVE') return s.status !== 'ACTIVE';
    return true;
  });

  el.innerHTML = `
    <div class="panel">
      <div class="panel-head">
        <div><div class="panel-title">Election Symbol Library (${syms.length})</div><div class="panel-sub">25 preloaded vector symbols + custom uploads. Duplicate allocation per election is prevented at the database level.</div></div>
        ${isWriteAdmin() ? '<button class="btn btn-gold" onclick="openCustomSymbolModal()">+ Upload Custom Symbol</button>' : ''}
      </div>
      <div class="toolbar">
        <input type="text" id="symSearch" autocomplete="off" value="${esc(q)}" placeholder="Search symbols..." oninput="filterSymbolsGrid()"/>
        <select id="symFilter" onchange="filterSymbolsGrid()">
          <option value="ALL" ${filter==='ALL'?'selected':''}>All</option>
          <option value="AVAILABLE" ${filter==='AVAILABLE'?'selected':''}>Available</option>
          <option value="ALLOCATED" ${filter==='ALLOCATED'?'selected':''}>Allocated</option>
          <option value="INACTIVE" ${filter==='INACTIVE'?'selected':''}>Inactive</option>
        </select>
      </div>
      <div class="symbol-grid" id="symbolGrid"></div>
    </div>
    <div class="panel">
      <div class="panel-title" style="margin-bottom:12px;">Symbol Allocation History</div>
      <div class="table-wrap">
        <table><thead><tr><th>Time</th><th>Action</th><th>Candidate ID</th><th>Symbol ID</th><th>Admin</th><th>Notes</th></tr></thead>
        <tbody>${history.map(h => `<tr><td class="mono" style="font-size:.76rem;">${esc(formatDateTime(h.createdAt))}</td><td><span class="chip chip-muted">${esc(h.action)}</span></td><td class="mono">#${h.candidateId}</td><td class="mono">${h.symbolId || '—'}</td><td>${esc(h.actorUsername || '')}</td><td>${esc(h.notes || '')}</td></tr>`).join('') || '<tr><td colspan="6" class="muted">No allocation changes recorded yet.</td></tr>'}</tbody></table>
      </div>
    </div>`;
  state.symbolsCache = syms;
  state.symbolCandidatesCache = candData.items || [];
  filterSymbolsGrid();
}

function filterSymbolsGrid() {
  const grid = document.getElementById('symbolGrid');
  if (!grid) return;
  const eid = state.selectedElectionId;
  const q = (document.getElementById('symSearch')?.value || '').toLowerCase();
  const filter = document.getElementById('symFilter')?.value || 'ALL';
  const unlocked = eid && ['DRAFT','SCHEDULED'].includes(selectedElection()?.status);
  const cands = state.symbolCandidatesCache || [];
  const filtered = (state.symbolsCache || []).filter(s => {
    if (q && !s.name.toLowerCase().includes(q) && !s.code.toLowerCase().includes(q)) return false;
    if (filter === 'AVAILABLE') return !s.allocated && s.status === 'ACTIVE';
    if (filter === 'ALLOCATED') return s.allocated;
    if (filter === 'INACTIVE') return s.status !== 'ACTIVE';
    return true;
  });
  grid.innerHTML = filtered.map(s => `
    <div class="symbol-tile ${s.allocated ? 'allocated' : ''}">
      <div class="symbol-icon-box">${renderSymbolVisual(s.iconSvg, s.imagePath)}</div>
      <div class="symbol-name">${esc(s.name)}</div>
      <div class="symbol-meta mono">${esc(s.code)}</div>
      <div style="margin-top:8px;">
        ${s.allocated
          ? `<span class="chip chip-gold" style="font-size:.66rem;">${esc(s.allocatedCandidateName)}</span>`
          : `<span class="chip ${s.status==='ACTIVE'?'chip-green':'chip-muted'}" style="font-size:.66rem;">${s.status==='ACTIVE'?'Available':'Inactive'}</span>`}
      </div>
      ${isWriteAdmin() && unlocked && s.allocated ? `<button class="btn btn-danger btn-sm" style="margin-top:8px;width:100%;" onclick="quickAssignSymbol(${s.allocatedCandidateId}, null, this)">Revoke</button>` : ''}
      ${isWriteAdmin() && unlocked && cands.length ? `
        <select style="margin-top:8px;width:100%;font-size:.75rem;padding:5px;" onchange="quickAssignSymbol(this.value, ${s.symbolId}, this)">
          <option value="">Assign to...</option>
          ${cands.map(c => `<option value="${c.candidateId}">${esc(c.name)}</option>`).join('')}
        </select>` : ''}
    </div>`).join('') || '<p class="muted">No matching symbols.</p>';
}

async function quickAssignSymbol(candidateId, symbolId, btn) {
  if (!candidateId) return;
  await runAction(btn && btn.tagName === 'BUTTON' ? btn : null, 'Updating...', async () => {
    await api(`/api/admin/candidates/${candidateId}/symbol`, {
      method: 'PUT', headers: {'Content-Type':'application/json'}, body: JSON.stringify({ symbolId })
    });
    toast(symbolId ? 'Symbol allocated.' : 'Symbol allocation revoked.');
    await renderSymbols();
  });
}

function openCustomSymbolModal() {
  openModal('Upload Custom Symbol', `
    <div class="form-field"><label>Symbol Name</label><input type="text" id="custSymName" autocomplete="off" placeholder="e.g. Compass"/></div>
    <div class="form-field"><label>Image File (PNG/JPEG/WEBP, max 512 KB)</label><input type="file" id="custSymFile" accept="image/png,image/jpeg,image/webp"/></div>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" onclick="submitCustomSymbol(this)">Upload Symbol</button>
    </div>
  `);
}

async function submitCustomSymbol(btn) {
  const name = document.getElementById('custSymName').value.trim();
  const file = document.getElementById('custSymFile').files[0];
  if (!name || !file) return toast('Provide a name and image file.', 'error');
  await runAction(btn, 'Uploading...', async () => {
    const fd = new FormData(); fd.append('name', name); fd.append('file', file);
    await api('/api/admin/symbols/custom', { method: 'POST', body: fd });
    closeModal();
    toast('Custom symbol uploaded.');
    await renderSymbols();
  });
}

// ── 5. VOTERS ──
function voterParticipationChip(st) {
  if (st === 'VOTED') return 'chip-green';
  if (st === 'APPROVED - NOT VOTED') return 'chip-blue';
  if (st === 'PENDING APPROVAL') return 'chip-gold';
  if (st === 'REVOKED') return 'chip-red';
  return 'chip-muted';
}

async function renderVoters() {
  const el = document.getElementById('tab-voters');
  const eid = state.selectedElectionId || '';
  const cur = selectedElection();
  const q = document.getElementById('vSearch')?.value || '';
  const elig = document.getElementById('vElig')?.value || '';
  const acc = document.getElementById('vAcc')?.value || '';
  const pStatus = document.getElementById('vPartStatus')?.value || '';
  const params = new URLSearchParams({ page: state.voterPage, size: 15 });
  if (eid) params.set('electionId', eid);
  if (q) params.set('q', q);
  if (elig) params.set('eligibility', elig);
  if (acc) params.set('account', acc);
  if (pStatus) params.set('participationStatus', pStatus);

  const data = await api('/api/admin/voters?' + params.toString());
  const canWrite = isWriteAdmin();
  state.visibleVoters = data.items || [];
  state.visibleVoters.forEach(v => {
    if (state.selectedVoterIds.has(v.userId)) state.selectedVoterMap.set(v.userId, v);
  });
  const allVisChecked = state.visibleVoters.length > 0 && state.visibleVoters.every(v => state.selectedVoterIds.has(v.userId));

  el.innerHTML = `
    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Registered Voters (${data.totalElements})</div>
          <div class="panel-sub">Identifiers are masked by default. Participation shown for: <strong>${cur ? `#${cur.electionId} ${esc(cur.title)} (${esc(cur.status)})` : 'No election selected'}</strong></div>
        </div>
        ${canWrite ? `<div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center;">
          <button class="btn btn-gold btn-sm" onclick="openVoterModal(null)">+ Add Voter</button>
          <button class="btn btn-ghost btn-sm" onclick="openVoterCsvModal()">Bulk Voter CSV</button>
          <button class="btn btn-gold btn-sm" id="bulkAssignBtn" ${state.selectedVoterIds.size === 0 ? 'disabled' : ''} onclick="openBulkAssignElectionModal()">Assign to Election (${state.selectedVoterIds.size})</button>
          <select id="bulkOp">
            <option value="GRANT_ELIGIBILITY">Bulk: Grant Eligibility</option>
            <option value="REVOKE_ELIGIBILITY">Bulk: Revoke Eligibility</option>
            <option value="SUSPEND_ACCOUNT">Bulk: Suspend Account</option>
            <option value="REACTIVATE_ACCOUNT">Bulk: Reactivate Account</option>
          </select>
          <button class="btn btn-ghost btn-sm" onclick="runBulkVoterOp(this)">Apply Selected</button>
        </div>` : ''}
      </div>
      <div class="toolbar">
        <input type="text" id="vSearch" autocomplete="off" value="${esc(q)}" placeholder="Search name or Voter ID..." onkeydown="if(event.key==='Enter'){state.voterPage=0;renderVoters();}"/>
        <select id="vElig" onchange="state.voterPage=0;renderVoters();"><option value="">All Eligibility</option><option value="ELIGIBLE" ${elig==='ELIGIBLE'?'selected':''}>Eligible</option><option value="REVOKED" ${elig==='REVOKED'?'selected':''}>Revoked</option></select>
        <select id="vAcc" onchange="state.voterPage=0;renderVoters();"><option value="">All Accounts</option><option value="ACTIVE" ${acc==='ACTIVE'?'selected':''}>Active</option><option value="SUSPENDED" ${acc==='SUSPENDED'?'selected':''}>Suspended</option></select>
        <select id="vPartStatus" onchange="state.voterPage=0;renderVoters();">
          <option value="">All Election Statuses</option>
          <option value="NOT_ENROLLED" ${pStatus==='NOT_ENROLLED'?'selected':''}>NOT ENROLLED</option>
          <option value="PENDING_APPROVAL" ${pStatus==='PENDING_APPROVAL'?'selected':''}>PENDING APPROVAL</option>
          <option value="APPROVED_NOT_VOTED" ${pStatus==='APPROVED_NOT_VOTED'?'selected':''}>APPROVED - NOT VOTED</option>
          <option value="VOTED" ${pStatus==='VOTED'?'selected':''}>VOTED</option>
          <option value="REVOKED" ${pStatus==='REVOKED'?'selected':''}>REVOKED</option>
        </select>
        <button class="btn btn-ghost btn-sm" onclick="state.voterPage=0;renderVoters();">Filter</button>
      </div>
      ${canWrite ? `
        <div style="display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap;padding:8px 12px;margin-bottom:12px;border-radius:8px;border:1px solid var(--border-subtle);background:rgba(201,168,76,.04);font-size:.82rem;">
          <div>Selected: <strong id="vSelectedCount" class="mono" style="color:var(--gold2);">${state.selectedVoterIds.size}</strong> voter(s)</div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;">
            <button class="btn btn-ghost btn-sm" onclick="selectAllFilteredVoters(this)">Select All Filtered (${data.totalElements})</button>
            <button class="btn btn-ghost btn-sm" onclick="clearVoterSelection()">Clear Selection</button>
          </div>
        </div>` : ''}
      <div class="table-wrap">
        <table>
          <thead><tr><th><input type="checkbox" id="vSelectAllVisible" aria-label="Select all visible voters" ${allVisChecked?'checked':''} onchange="toggleAllVisibleVoters(this.checked)"/></th><th>Name</th><th>Voter ID</th><th>Aadhaar</th><th>Phone</th><th>Election Status</th><th>Eligibility</th><th>Account</th><th>Actions</th></tr></thead>
          <tbody>
            ${(data.items || []).map(v => `
              <tr>
                <td><input type="checkbox" ${state.selectedVoterIds.has(v.userId)?'checked':''} onchange="toggleVoterSelect(${v.userId}, this.checked)"/></td>
                <td><strong>${esc(v.name)}</strong><div class="muted">${esc(v.gender)}${v.passwordConfigured===false?' · <span style="color:var(--orange);">Pending Setup</span>':''}</div></td>
                <td class="mono">${esc(v.voterIdMasked)}</td>
                <td class="mono">${esc(v.aadharMasked)}</td>
                <td class="mono">${esc(v.phoneMasked)}</td>
                <td><span class="chip ${voterParticipationChip(v.electionParticipationStatus)}">${esc(v.electionParticipationStatus || 'NOT ENROLLED')}</span></td>
                <td><span class="chip ${v.eligibilityStatus==='ELIGIBLE'?'chip-green':'chip-red'}">${esc(v.eligibilityStatus)}</span></td>
                <td><span class="chip ${v.accountStatus==='ACTIVE'?'chip-blue':'chip-red'}">${esc(v.accountStatus)}</span></td>
                <td style="display:flex;gap:6px;flex-wrap:wrap;">
                  <button class="btn btn-ghost btn-sm" onclick="viewVoterProfile(${v.userId}, false, this)">View Details</button>
                  ${canWrite ? `
                    <button class="btn btn-ghost btn-sm" onclick="openVoterModal(${v.userId}, this)">Edit</button>
                    <button class="btn btn-ghost btn-sm" onclick="setVoterElig(${v.userId}, '${v.eligibilityStatus==='ELIGIBLE'?'REVOKED':'ELIGIBLE'}', this)">${v.eligibilityStatus==='ELIGIBLE'?'Revoke':'Grant'}</button>
                    <button class="btn btn-ghost btn-sm" onclick="setVoterAcc(${v.userId}, '${v.accountStatus==='ACTIVE'?'SUSPENDED':'ACTIVE'}', this)">${v.accountStatus==='ACTIVE'?'Suspend':'Reactivate'}</button>
                  ` : ''}
                </td>
              </tr>`).join('') || '<tr><td colspan="9" class="muted">No voters found.</td></tr>'}
          </tbody>
        </table>
      </div>
      <div style="display:flex;justify-content:space-between;align-items:center;margin-top:14px;">
        <span class="muted">Page ${data.page + 1} of ${Math.max(1, data.totalPages)}</span>
        <div style="display:flex;gap:8px;">
          <button class="btn btn-ghost btn-sm" ${data.page<=0?'disabled':''} onclick="state.voterPage--;renderVoters()">Prev</button>
          <button class="btn btn-ghost btn-sm" ${data.page+1>=data.totalPages?'disabled':''} onclick="state.voterPage++;renderVoters()">Next</button>
        </div>
      </div>
    </div>`;
}

async function viewVoterProfile(userId, revealFull = false, btn = null) {
  await runAction(btn, 'Loading...', async () => {
    if (revealFull) {
      const ok = await promptReauth();
      if (!ok) return;
    }
    const p = await api(`/api/admin/voters/${userId}/${revealFull ? 'full' : 'profile'}`);
    const canWrite = isWriteAdmin();
    const unlockedElections = state.elections.filter(e => e.status === 'DRAFT' || e.status === 'SCHEDULED');
    const hist = p.electionHistory || [];

    openModal(`Voter Profile — ${esc(p.name)}`, `
      <div style="display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:14px;">
        <div class="muted">Registered: <span class="mono">${esc(formatDateTime(p.createdAt))}</span> · Password: <strong>${p.passwordConfigured ? 'Configured' : 'Pending Activation'}</strong></div>
        <div style="display:flex;gap:8px;flex-wrap:wrap;">
          ${canWrite && !p.fullIdentityRevealed ? `<button class="btn btn-gold btn-sm" onclick="viewVoterProfile(${userId}, true, this)">Show Full Details</button>` : ''}
          ${canWrite ? `<button class="btn btn-ghost btn-sm" onclick="issueVoterSetupLink(${userId}, this)">Generate Setup Link</button>` : ''}
        </div>
      </div>

      <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(190px,1fr));gap:10px;margin-bottom:16px;">
        <div class="kpi-card" style="padding:12px;"><div class="kpi-label">Voter ID</div><div class="mono" style="font-size:.98rem;">${esc(p.fullIdentityRevealed ? p.voterId : p.voterIdMasked)}</div></div>
        <div class="kpi-card" style="padding:12px;"><div class="kpi-label">Synthetic Aadhaar</div><div class="mono" style="font-size:.98rem;">${esc(p.fullIdentityRevealed ? p.aadharId : p.aadharMasked)}</div></div>
        <div class="kpi-card" style="padding:12px;"><div class="kpi-label">Synthetic Phone</div><div class="mono" style="font-size:.98rem;">${esc(p.fullIdentityRevealed ? p.phone : p.phoneMasked)}</div></div>
        <div class="kpi-card" style="padding:12px;"><div class="kpi-label">DOB / Gender</div><div class="mono" style="font-size:.92rem;">${esc(p.dob)} · ${esc(p.gender)}</div></div>
        <div class="kpi-card" style="padding:12px;"><div class="kpi-label">Account Status</div><div><span class="chip ${p.accountStatus==='ACTIVE'?'chip-blue':'chip-red'}">${esc(p.accountStatus)}</span></div></div>
        <div class="kpi-card" style="padding:12px;"><div class="kpi-label">General Eligibility</div><div><span class="chip ${p.eligibilityStatus==='ELIGIBLE'?'chip-green':'chip-red'}">${esc(p.eligibilityStatus)}</span></div></div>
      </div>

      ${canWrite ? `
        <div style="padding:12px;border:1px solid var(--border);border-radius:10px;margin-bottom:16px;background:rgba(255,255,255,.02);">
          <div style="font-weight:600;margin-bottom:8px;">Assign to Election (Electoral Roll)</div>
          ${unlockedElections.length ? `
            <div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center;">
              <select id="assignVoterElId" style="flex:1;min-width:200px;">
                ${unlockedElections.map(e => `<option value="${e.electionId}">#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`).join('')}
              </select>
              <select id="assignVoterElStatus">
                <option value="APPROVED">APPROVED</option>
                <option value="PENDING">PENDING</option>
              </select>
              <button class="btn btn-gold btn-sm" onclick="assignSingleVoterToElection(${userId}, this)">Assign to Election</button>
            </div>
          ` : '<div class="muted">No DRAFT or SCHEDULED elections available. Locked elections cannot be modified.</div>'}
        </div>` : ''}

      <div style="font-weight:600;margin-bottom:8px;">Election Enrollment &amp; Participation History (Secret Ballots Never Exposed)</div>
      <div class="table-wrap" style="max-height:240px;overflow-y:auto;">
        <table>
          <thead><tr><th>Election</th><th>Lifecycle</th><th>Voter Status</th><th>Enrolled At</th><th>Voted At</th></tr></thead>
          <tbody>
            ${hist.map(h => `
              <tr>
                <td>#${h.electionId} · ${esc(h.electionTitle)}</td>
                <td><span class="chip ${statusChipClass(h.electionStatus)}">${esc(h.electionStatus)}</span></td>
                <td><span class="chip ${voterParticipationChip(h.participationStatus)}">${esc(h.participationStatus)}</span></td>
                <td class="mono" style="font-size:.74rem;">${esc(formatDateTime(h.enrolledAt))}</td>
                <td class="mono" style="font-size:.74rem;">${esc(formatDateTime(h.votedAt))}</td>
              </tr>`).join('') || '<tr><td colspan="5" class="muted">No elections found.</td></tr>'}
          </tbody>
        </table>
      </div>
      <div style="display:flex;justify-content:flex-end;margin-top:14px;">
        <button class="btn btn-ghost" onclick="closeModal()">Close</button>
      </div>
    `);
  });
}

async function assignSingleVoterToElection(userId, btn) {
  const electionId = Number(document.getElementById('assignVoterElId').value);
  const approvalStatus = document.getElementById('assignVoterElStatus').value;
  await runAction(btn, 'Assigning...', async () => {
    await api(`/api/admin/voters/${userId}/assign-election`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ electionId, approvalStatus })
    });
    toast('Voter assigned to election.');
    await viewVoterProfile(userId, false);
    await renderVoters();
  });
}

async function issueVoterSetupLink(userId, btn) {
  await runAction(btn, 'Generating...', async () => {
    const res = await api(`/api/admin/voters/${userId}/setup-link`, { method: 'POST' });
    const fullUrl = location.origin + res.activationUrl;
    openModal('One-Time Voter Activation Link', `
      <p class="muted" style="margin-bottom:10px;">Share this single-use link with the synthetic voter. Expires in ${res.expiresInHours} hours. No shared or plaintext password is ever created.</p>
      <input type="text" readonly value="${esc(fullUrl)}" class="mono" onclick="this.select()"/>
      <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
        <a href="${esc(res.activationUrl)}" target="_blank" class="btn btn-ghost btn-sm">Open Activation Page ↗</a>
        <button class="btn btn-gold btn-sm" onclick="closeModal()">Done</button>
      </div>
    `);
  });
}

async function openVoterModal(userId = null, btn = null) {
  let p = {};
  if (userId) {
    p = await runAction(btn, 'Loading...', () => api(`/api/admin/voters/${userId}/profile`));
    if (!p) return;
  }
  openModal(userId ? 'Edit Voter #' + userId : 'Register Synthetic Voter', `
    <p class="muted" style="margin-bottom:12px;">Synthetic demonstration records only. Creating a voter does not automatically enroll them in any election.</p>
    <div class="form-field"><label>Full Name</label><input type="text" id="vmName" value="${esc(p.name || '')}" placeholder="e.g. Ananya Sharma"/></div>
    <div class="form-grid">
      <div class="form-field"><label>Voter ID (ABC1234567)</label><input type="text" id="vmVoterId" maxlength="10" value="" placeholder="${userId ? esc(p.voterIdMasked) + ' (blank to keep)' : 'ABC1234567'}"/></div>
      <div class="form-field"><label>Synthetic 12-Digit Aadhaar</label><input type="text" id="vmAadhar" maxlength="12" inputmode="numeric" value="" placeholder="${userId ? esc(p.aadharMasked) + ' (blank to keep)' : '12 digits'}"/></div>
    </div>
    <div class="form-grid">
      <div class="form-field"><label>Synthetic 10-Digit Phone</label><input type="text" id="vmPhone" maxlength="10" inputmode="numeric" value="" placeholder="${userId ? esc(p.phoneMasked) + ' (blank to keep)' : '9876543210'}"/></div>
      <div class="form-field"><label>Date of Birth (18+)</label><input type="date" id="vmDob" value="${esc(p.dob || '2000-01-01')}"/></div>
    </div>
    <div class="form-grid">
      <div class="form-field"><label>Gender</label><select id="vmGender"><option value="Male" ${p.gender==='Male'?'selected':''}>Male</option><option value="Female" ${p.gender==='Female'?'selected':''}>Female</option><option value="Other" ${p.gender==='Other'?'selected':''}>Other</option></select></div>
      <div class="form-field"><label>Account Status</label><select id="vmAcc"><option value="ACTIVE" ${p.accountStatus!=='SUSPENDED'?'selected':''}>ACTIVE</option><option value="SUSPENDED" ${p.accountStatus==='SUSPENDED'?'selected':''}>SUSPENDED</option></select></div>
    </div>
    <div class="form-field"><label>General Eligibility Status</label><select id="vmElig"><option value="ELIGIBLE" ${p.eligibilityStatus!=='REVOKED'?'selected':''}>ELIGIBLE</option><option value="REVOKED" ${p.eligibilityStatus==='REVOKED'?'selected':''}>REVOKED</option></select></div>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" onclick="saveVoterAccount(${userId || 'null'}, this)">${userId ? 'Save Changes' : 'Register Voter'}</button>
    </div>
  `);
}

async function saveVoterAccount(userId, btn) {
  await runAction(btn, 'Saving...', async () => {
    const body = {
      name: document.getElementById('vmName').value.trim(),
      voterId: document.getElementById('vmVoterId').value.trim().toUpperCase(),
      aadharId: document.getElementById('vmAadhar').value.trim(),
      phone: document.getElementById('vmPhone').value.trim(),
      dob: document.getElementById('vmDob').value,
      gender: document.getElementById('vmGender').value,
      accountStatus: document.getElementById('vmAcc').value,
      eligibilityStatus: document.getElementById('vmElig').value
    };
    const res = await api(userId ? `/api/admin/voters/${userId}` : '/api/admin/voters', {
      method: userId ? 'PUT' : 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    await renderVoters();
    if (!userId && res?.activationUrl) {
      const fullUrl = location.origin + res.activationUrl;
      openModal('Voter Registered — Activation Link', `
        <p class="muted" style="margin-bottom:10px;">Account created for <strong>${esc(res.voterIdMasked)}</strong>. Share this one-time setup link so the voter can set their own password (expires in ${res.expiresInHours}h):</p>
        <input type="text" readonly value="${esc(fullUrl)}" class="mono" onclick="this.select()"/>
        <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
          <a href="${esc(res.activationUrl)}" target="_blank" class="btn btn-ghost btn-sm">Open Activation Page ↗</a>
          <button class="btn btn-gold btn-sm" onclick="closeModal()">Done</button>
        </div>
      `);
    } else {
      closeModal();
      toast('Voter profile updated.');
    }
  });
}

function openVoterCsvModal() {
  openModal('Bulk Voter CSV Import (Synthetic Data)', `
    <p class="muted" style="margin-bottom:10px;">Format: <code>fullName,voterId,aadharId,dob,gender,phone,accountStatus,eligibilityStatus</code></p>
    <textarea id="voterCsvText" rows="7" placeholder="fullName,voterId,aadharId,dob,gender,phone,accountStatus,eligibilityStatus&#10;Riya Nair,VTR1002001,940000000001,1999-04-10,Female,9811100001,ACTIVE,ELIGIBLE"></textarea>
    <div style="display:flex;gap:8px;margin-top:10px;">
      <button class="btn btn-ghost btn-sm" onclick="previewVoterCsv(this)">Preview &amp; Validate</button>
    </div>
    <div id="voterCsvPreview" style="margin-top:12px;"></div>
  `);
}

async function previewVoterCsv(btn) {
  const csv = document.getElementById('voterCsvText').value;
  await runAction(btn, 'Validating...', async () => {
    const res = await api('/api/admin/voters/csv/preview', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ csv })
    });
    const validRows = res.validRows || [];
    const errors = res.errors || [];
    window._voterCsvValidRows = validRows;
    document.getElementById('voterCsvPreview').innerHTML = `
      <div class="muted" style="margin-bottom:8px;">Valid: <strong>${validRows.length}</strong> · Errors: <strong>${errors.length}</strong></div>
      ${errors.length ? `<div style="color:var(--red);font-size:.82rem;margin-bottom:8px;">${errors.map(e => `Row ${e.row}: ${esc(e.error)}`).join('<br/>')}</div>` : ''}
      ${validRows.length ? `<button class="btn btn-gold btn-sm" onclick="confirmVoterCsv(this)">Confirm Import (${validRows.length})</button>` : ''}`;
  });
}

async function confirmVoterCsv(btn) {
  await runAction(btn, 'Importing...', async () => {
    const res = await api('/api/admin/voters/csv/confirm', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ rows: window._voterCsvValidRows || [] })
    });
    await renderVoters();
    const links = res.setupLinks || [];
    openModal(`Imported ${res.imported} Voter(s)`, `
      <p class="muted" style="margin-bottom:10px;">Unique one-time activation links generated (no shared passwords):</p>
      <div style="max-height:240px;overflow-y:auto;">
        ${links.map(l => `<div style="margin-bottom:8px;"><span class="mono">${esc(l.voterIdMasked)}</span>: <input type="text" readonly value="${esc(location.origin + l.activationUrl)}" class="mono" onclick="this.select()"/></div>`).join('')}
      </div>
      <div style="display:flex;justify-content:flex-end;margin-top:12px;"><button class="btn btn-gold btn-sm" onclick="closeModal()">Done</button></div>
    `);
  });
}

function updateVoterSelectionUi() {
  const cnt = document.getElementById('vSelectedCount');
  if (cnt) cnt.textContent = String(state.selectedVoterIds.size);
  const btn = document.getElementById('bulkAssignBtn');
  if (btn) {
    btn.textContent = `Assign to Election (${state.selectedVoterIds.size})`;
    btn.disabled = state.selectedVoterIds.size === 0;
  }
  const allCb = document.getElementById('vSelectAllVisible');
  if (allCb) {
    allCb.checked = state.visibleVoters.length > 0 && state.visibleVoters.every(v => state.selectedVoterIds.has(v.userId));
  }
}

function toggleVoterSelect(id, checked) {
  if (checked) {
    state.selectedVoterIds.add(id);
    const v = state.visibleVoters.find(x => x.userId === id);
    if (v) state.selectedVoterMap.set(id, v);
  } else {
    state.selectedVoterIds.delete(id);
    state.selectedVoterMap.delete(id);
  }
  updateVoterSelectionUi();
}

function toggleAllVisibleVoters(checked) {
  state.visibleVoters.forEach(v => {
    if (checked) {
      state.selectedVoterIds.add(v.userId);
      state.selectedVoterMap.set(v.userId, v);
    } else {
      state.selectedVoterIds.delete(v.userId);
      state.selectedVoterMap.delete(v.userId);
    }
  });
  document.querySelectorAll('#tab-voters tbody input[type="checkbox"]').forEach(cb => { cb.checked = checked; });
  updateVoterSelectionUi();
}

async function selectAllFilteredVoters(btn) {
  const eid = state.selectedElectionId || '';
  const q = document.getElementById('vSearch')?.value || '';
  const elig = document.getElementById('vElig')?.value || '';
  const acc = document.getElementById('vAcc')?.value || '';
  const pStatus = document.getElementById('vPartStatus')?.value || '';
  const params = new URLSearchParams();
  if (eid) params.set('electionId', eid);
  if (q) params.set('q', q);
  if (elig) params.set('eligibility', elig);
  if (acc) params.set('account', acc);
  if (pStatus) params.set('participationStatus', pStatus);

  await runAction(btn, 'Selecting...', async () => {
    const res = await api('/api/admin/voters/filtered-ids?' + params.toString());
    const items = res.items || [];
    if (!items.length) return toast('No matching voters to select.', 'error');
    if (!confirm(`Select all ${items.length} filtered voter(s) across pages?`)) return;
    items.forEach(v => {
      state.selectedVoterIds.add(v.userId);
      state.selectedVoterMap.set(v.userId, v);
    });
    await renderVoters();
    toast(`Selected ${items.length} filtered voter(s).`);
  });
}

function clearVoterSelection() {
  state.selectedVoterIds.clear();
  state.selectedVoterMap.clear();
  document.querySelectorAll('#tab-voters tbody input[type="checkbox"]').forEach(cb => { cb.checked = false; });
  updateVoterSelectionUi();
}

function openBulkAssignElectionModal() {
  if (!state.selectedVoterIds.size) return toast('Select at least one voter first.', 'error');
  const unlocked = state.elections.filter(e => e.status === 'DRAFT' || e.status === 'SCHEDULED');
  if (!unlocked.length) {
    openModal('Assign Voters to Election', `
      <p class="muted" style="margin-bottom:14px;">No unlocked <strong>DRAFT</strong> or <strong>SCHEDULED</strong> elections are available. Electoral rolls for OPEN, CLOSED, RESULTS_DECLARED, and ARCHIVED elections are locked.</p>
      <div style="display:flex;justify-content:flex-end;"><button class="btn btn-ghost" onclick="closeModal()">Close</button></div>
    `);
    return;
  }
  const selectedList = [...state.selectedVoterIds].map(id => state.selectedVoterMap.get(id) || { userId: id, name: 'Voter #' + id, voterIdMasked: '—', eligibilityStatus: '—', accountStatus: '—' });
  const defaultEl = unlocked.find(e => e.electionId === Number(state.selectedElectionId)) || unlocked[0];

  openModal('Assign Selected Voters to Election', `
    <p class="muted" style="margin-bottom:14px;">Enroll selected registered voters into a specific unlocked election's electoral roll. Global eligibility and previous elections are not modified.</p>
    <div class="form-grid">
      <div class="form-field">
        <label for="bulkAssignElId">Destination Election (Unlocked Only)</label>
        <select id="bulkAssignElId" onchange="updateBulkAssignElectionMeta()">
          ${unlocked.map(e => `<option value="${e.electionId}" ${e.electionId===defaultEl.electionId?'selected':''}>#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`).join('')}
        </select>
      </div>
      <div class="form-field">
        <label for="bulkAssignStatus">Electoral Roll Approval Status</label>
        <select id="bulkAssignStatus">
          <option value="APPROVED" selected>APPROVED</option>
          <option value="PENDING">PENDING</option>
        </select>
      </div>
    </div>
    <div style="display:flex;gap:12px;align-items:center;flex-wrap:wrap;margin-bottom:12px;">
      <span>Election Status: <span id="bulkAssignElStatus" class="chip ${statusChipClass(defaultEl.status)}">${esc(defaultEl.status)}</span></span>
      <span>Selected Voters: <strong class="mono" style="color:var(--gold2);">${selectedList.length}</strong></span>
    </div>
    <div class="table-wrap" style="max-height:220px;margin-bottom:14px;">
      <table>
        <thead><tr><th>Name</th><th>Voter ID</th><th>Eligibility</th><th>Account</th></tr></thead>
        <tbody>
          ${selectedList.map(v => `
            <tr>
              <td><strong>${esc(v.name)}</strong></td>
              <td class="mono">${esc(v.voterIdMasked)}</td>
              <td><span class="chip ${v.eligibilityStatus==='ELIGIBLE'?'chip-green':'chip-red'}">${esc(v.eligibilityStatus)}</span></td>
              <td><span class="chip ${v.accountStatus==='ACTIVE'?'chip-blue':'chip-red'}">${esc(v.accountStatus)}</span></td>
            </tr>`).join('')}
        </tbody>
      </table>
    </div>
    <div id="bulkAssignSummaryBox"></div>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" id="confirmBulkAssignBtn" onclick="confirmBulkAssignElection(this)">Confirm Assignment</button>
    </div>
  `);
}

function updateBulkAssignElectionMeta() {
  const eid = Number(document.getElementById('bulkAssignElId')?.value);
  const el = state.elections.find(e => e.electionId === eid);
  const chip = document.getElementById('bulkAssignElStatus');
  if (chip && el) {
    chip.textContent = el.status;
    chip.className = 'chip ' + statusChipClass(el.status);
  }
}

async function confirmBulkAssignElection(btn) {
  const electionId = Number(document.getElementById('bulkAssignElId').value);
  const approvalStatus = document.getElementById('bulkAssignStatus').value;
  await runAction(btn, 'Assigning...', async () => {
    const res = await api('/api/admin/voters/bulk-assign-election', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ electionId, userIds: [...state.selectedVoterIds], approvalStatus })
    });
    state.selectedVoterIds.clear();
    state.selectedVoterMap.clear();
    await renderVoters();
    const failures = res.failures || [];
    document.getElementById('bulkAssignSummaryBox').innerHTML = `
      <div style="padding:12px 14px;border-radius:10px;border:1px solid rgba(201,168,76,.35);background:rgba(201,168,76,.06);margin-top:8px;">
        <div style="font-weight:700;color:var(--gold2);margin-bottom:8px;">Assignment Summary — #${res.electionId} ${esc(res.electionTitle)}</div>
        <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:8px;font-size:.82rem;">
          <div>Successfully Assigned: <strong style="color:var(--green);">${res.assigned}</strong></div>
          <div>Already Enrolled: <strong>${res.alreadyEnrolled}</strong></div>
          <div>Ineligible / Suspended: <strong style="color:var(--orange);">${res.ineligibleOrSuspended}</strong></div>
          <div>Pending Review: <strong>${res.pendingReview}</strong></div>
          <div>Failed / Preserved: <strong style="color:var(--red);">${res.failedCount}</strong></div>
        </div>
        ${failures.length ? `<div style="margin-top:10px;font-size:.78rem;color:var(--red);max-height:110px;overflow-y:auto;">${failures.map(f => `${esc(f.voterIdMasked)}: ${esc(f.reason)}`).join('<br/>')}</div>` : ''}
      </div>`;
    const confirmBtn = document.getElementById('confirmBulkAssignBtn');
    if (confirmBtn) confirmBtn.style.display = 'none';
    toast(`Assigned ${res.assigned} voter(s) to election #${res.electionId}.`);
  });
}
async function setVoterElig(id, status, btn) {
  await runAction(btn, 'Updating...', async () => {
    await api(`/api/admin/voters/${id}/eligibility`, { method:'PUT', headers:{'Content-Type':'application/json'}, body:JSON.stringify({ status }) });
    toast('Eligibility updated.'); await renderVoters();
  });
}
async function setVoterAcc(id, status, btn) {
  await runAction(btn, 'Updating...', async () => {
    await api(`/api/admin/voters/${id}/account-status`, { method:'PUT', headers:{'Content-Type':'application/json'}, body:JSON.stringify({ status }) });
    toast('Account status updated.'); await renderVoters();
  });
}
async function runBulkVoterOp(btn) {
  if (!state.selectedVoterIds.size) return toast('Select at least one voter.', 'error');
  const operation = document.getElementById('bulkOp').value;
  if (!confirm(`Apply ${operation} to ${state.selectedVoterIds.size} selected voter(s)?`)) return;
  await runAction(btn, 'Applying...', async () => {
    const res = await api('/api/admin/voters/bulk', {
      method:'POST', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({ userIds: [...state.selectedVoterIds], operation })
    });
    state.selectedVoterIds.clear();
    toast(`Updated ${res.updated} voters.`);
    await renderVoters();
  });
}

// ── 6. RESULTS & ANALYTICS ──
async function renderResults() {
  const el = document.getElementById('tab-results');
  const cur = selectedElection();
  if (!cur || !['CLOSED','RESULTS_DECLARED','ARCHIVED'].includes(cur.status)) {
    el.innerHTML = `<div class="panel"><div class="panel-title">Results Unavailable During Active Polling</div><p class="muted">Close the election first to compute candidate-wise results and analytics.</p></div>`;
    return;
  }
  const r = await api(`/api/admin/elections/${cur.electionId}/results`);
  const sorted = sortCandidatesForChart(r.candidates, state.chartSort);

  el.innerHTML = `
    ${r.integrityMismatch ? `<div class="panel" style="border-color:rgba(230,126,34,.45);background:rgba(230,126,34,.08);color:var(--orange);padding:12px 18px;margin-bottom:16px;">⚠ ${esc(r.integrityWarning)}</div>` : ''}
    <div class="kpi-grid">
      <div class="kpi-card"><div class="kpi-label">Total Valid Ballots</div><div class="kpi-val">${r.totalValidBallots}</div></div>
      <div class="kpi-card"><div class="kpi-label">Voter Turnout</div><div class="kpi-val">${r.turnoutPercentage}%</div><div class="kpi-sub">${r.participatedVoters} / ${r.eligibleVoters} eligible</div></div>
      <div class="kpi-card"><div class="kpi-label">Outcome</div><div class="kpi-val" style="font-size:1.3rem;">${r.tie ? 'TIE' : (r.winner ? esc(r.winner.name) : 'NO VOTES')}</div><div class="kpi-sub">${r.tie ? 'Tie detected' : 'Margin: ' + r.winningMargin}</div></div>
      <div class="kpi-card"><div class="kpi-label">NOTA Ballots</div><div class="kpi-val">${r.notaVotes}</div><div class="kpi-sub">${r.notaPercentage}%</div></div>
    </div>

    <div class="panel">
      <div class="panel-head">
        <div class="panel-title">Configurable Result Visualization</div>
        <div style="display:flex;gap:10px;flex-wrap:wrap;">
          <select onchange="state.chartType=this.value;renderResults()">
            <option value="horizontal_bar" ${state.chartType==='horizontal_bar'?'selected':''}>Horizontal Bar Chart</option>
            <option value="vertical_bar" ${state.chartType==='vertical_bar'?'selected':''}>Vertical Bar Chart</option>
            <option value="pie" ${state.chartType==='pie'?'selected':''}>Pie Chart</option>
            <option value="donut" ${state.chartType==='donut'?'selected':''}>Donut Chart</option>
          </select>
          <select onchange="state.chartSort=this.value;renderResults()">
            <option value="votes_desc" ${state.chartSort==='votes_desc'?'selected':''}>Sort: Votes (High → Low)</option>
            <option value="votes_asc" ${state.chartSort==='votes_asc'?'selected':''}>Sort: Votes (Low → High)</option>
            <option value="name_asc" ${state.chartSort==='name_asc'?'selected':''}>Sort: Name (A → Z)</option>
          </select>
        </div>
      </div>
      ${renderChartByType(sorted, state.chartType)}
    </div>

    <div class="panel">
      <div class="panel-title" style="margin-bottom:14px;">Detailed Results Table</div>
      <div class="table-wrap">
        <table><thead><tr><th>Rank</th><th>Candidate</th><th>Party</th><th>Symbol</th><th>Votes</th><th>Share %</th>${cur.votingMode==='OPEN_BALLOT_DEMO'?'<th>Demo Voters</th>':''}</tr></thead>
        <tbody>
          ${sorted.map(c => `<tr><td class="mono">#${c.rank}</td><td><strong>${esc(c.name)}</strong></td><td>${esc(c.party)}</td><td>${esc(c.symbolName || '—')}</td><td class="mono">${c.votes}</td><td class="mono">${c.percentage}%</td>${cur.votingMode==='OPEN_BALLOT_DEMO'?`<td><button class="btn btn-ghost btn-sm" onclick="openCandidateVotersModal(${cur.electionId},${c.candidateId},false,this)">View Voters</button></td>`:''}</tr>`).join('')}
          <tr><td class="mono">—</td><td><strong>NOTA</strong></td><td class="muted">None of the Above</td><td>⊘</td><td class="mono">${r.notaVotes}</td><td class="mono">${r.notaPercentage}%</td>${cur.votingMode==='OPEN_BALLOT_DEMO'?`<td><button class="btn btn-ghost btn-sm" onclick="openCandidateVotersModal(${cur.electionId},null,true,this)">View Voters</button></td>`:''}</tr>
        </tbody></table>
      </div>
    </div>`;
}

async function openCandidateVotersModal(electionId, candidateId, isNota, btn = null, q = null, page = 0) {
  const searchVal = q !== null ? q : (document.getElementById('cvSearch')?.value.trim() || '');
  await runAction(btn, 'Loading...', async () => {
    const p = new URLSearchParams({ nota: String(!!isNota), page: String(page), size: '15' });
    if (candidateId != null) p.set('candidateId', String(candidateId));
    if (searchVal) p.set('q', searchVal);
    const d = await api(`/api/admin/elections/${electionId}/results/candidate-voters?` + p.toString());
    const symHtml = d.symbolImage
      ? `<img src="${esc(d.symbolImage)}" alt="" style="width:32px;height:32px;object-fit:contain;"/>`
      : (d.symbolSvg || '✦');
    const photoHtml = d.photoUrl
      ? `<img src="${esc(d.photoUrl)}" alt="" style="width:46px;height:46px;border-radius:50%;object-fit:cover;border:1px solid rgba(201,168,76,.4);"/>`
      : '';
    const candParam = encodeURIComponent(d.candidateName || '');
    const qParam = encodeURIComponent(searchVal);

    openModal(`Candidate-Wise Demo Report — ${esc(d.candidateName)}`, `
      <div style="display:flex;align-items:center;gap:14px;padding:12px 14px;border:1px solid var(--border);border-radius:10px;background:rgba(201,168,76,.05);margin-bottom:14px;flex-wrap:wrap;">
        ${photoHtml}
        <div style="width:42px;height:42px;border-radius:10px;border:1px solid var(--border);display:flex;align-items:center;justify-content:center;color:var(--gold);background:rgba(201,168,76,.08);">${symHtml}</div>
        <div style="flex:1;min-width:160px;">
          <div style="font-weight:700;font-size:1.02rem;">${esc(d.candidateName)}</div>
          <div class="muted">${esc(d.party)} · Symbol: ${esc(d.symbolName || '—')} · ${esc(d.electionTitle)}</div>
        </div>
        <div style="text-align:right;">
          <div class="mono" style="font-size:1.15rem;color:var(--gold2);font-weight:700;">${d.totalVotes} votes (${d.voteSharePercentage}%)</div>
          <div class="muted">Out of ${d.totalValidBallots} valid ballots</div>
        </div>
      </div>

      <div class="toolbar">
        <input type="text" id="cvSearch" value="${esc(searchVal)}" autocomplete="off" placeholder="Search voter name or ID..." onkeydown="if(event.key==='Enter')openCandidateVotersModal(${electionId},${candidateId||'null'},${!!isNota},null,this.value,0)"/>
        <button class="btn btn-ghost btn-sm" onclick="openCandidateVotersModal(${electionId},${candidateId||'null'},${!!isNota},this,document.getElementById('cvSearch').value,0)">Search</button>
        <div style="margin-left:auto;display:flex;gap:6px;flex-wrap:wrap;">
          <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/open-ballot.csv?electionId=${electionId}&candidate=${candParam}&q=${qParam}&scope=filtered','candidate-voters-${electionId}.csv',this)">CSV</button>
          <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/open-ballot.xlsx?electionId=${electionId}&candidate=${candParam}&q=${qParam}&scope=filtered','candidate-voters-${electionId}.xlsx',this)">Excel</button>
          <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/open-ballot.pdf?electionId=${electionId}&candidate=${candParam}&q=${qParam}&scope=filtered','candidate-voters-${electionId}.pdf',this)">PDF</button>
        </div>
      </div>

      <div class="table-wrap" style="max-height:280px;">
        <table>
          <thead><tr><th>#</th><th>Voter Name</th><th>Voter ID</th><th>Election</th><th>Participation Date</th></tr></thead>
          <tbody>
            ${(d.voters || []).map(v => `
              <tr>
                <td class="mono">${v.serialNumber}</td>
                <td><strong>${esc(v.voterName)}</strong></td>
                <td class="mono">${esc(v.voterId)}</td>
                <td>${esc(v.electionName)}</td>
                <td class="mono" style="font-size:.76rem;">${esc(v.participationDate)}</td>
              </tr>`).join('') || '<tr><td colspan="5" class="muted">No synthetic voters recorded for this selection.</td></tr>'}
          </tbody>
        </table>
      </div>

      <div style="display:flex;justify-content:space-between;align-items:center;margin-top:12px;">
        <span class="muted">Page ${(d.page || 0) + 1} of ${Math.max(1, d.totalPages || 1)} (${d.totalElements || 0} matching)</span>
        <div style="display:flex;gap:8px;">
          <button class="btn btn-ghost btn-sm" ${(d.page||0)<=0?'disabled':''} onclick="openCandidateVotersModal(${electionId},${candidateId||'null'},${!!isNota},this,document.getElementById('cvSearch').value,${(d.page||0)-1})">Prev</button>
          <button class="btn btn-ghost btn-sm" ${(d.page||0)+1>=(d.totalPages||1)?'disabled':''} onclick="openCandidateVotersModal(${electionId},${candidateId||'null'},${!!isNota},this,document.getElementById('cvSearch').value,${(d.page||0)+1})">Next</button>
          <button class="btn btn-ghost btn-sm" onclick="closeModal()">Close</button>
        </div>
      </div>
    `);
  });
}

function sortCandidatesForChart(list, sort) {
  const copy = [...(list || [])];
  if (sort === 'votes_asc') copy.sort((a,b) => a.votes - b.votes);
  else if (sort === 'name_asc') copy.sort((a,b) => a.name.localeCompare(b.name));
  else copy.sort((a,b) => b.votes - a.votes);
  return copy;
}

function renderHorizontalBars(list) {
  return (list || []).map(c => `
    <div class="bar-row">
      <span><strong>${esc(c.name)}</strong></span>
      <div class="bar-track"><div class="bar-fill" style="width:${Math.min(100, c.percentage)}%"></div></div>
      <span class="mono">${c.votes} (${c.percentage}%)</span>
    </div>`).join('');
}

function renderChartByType(list, type) {
  if (!list.length) return '<p class="muted">No candidates.</p>';
  if (type === 'horizontal_bar') return renderHorizontalBars(list);
  if (type === 'vertical_bar') {
    const maxV = Math.max(1, ...list.map(c => c.votes));
    return `<div class="vbar-wrap">${list.map(c => `
      <div class="vbar-col">
        <span class="mono" style="font-size:.76rem;">${c.votes}</span>
        <div class="vbar" style="height:${Math.max(4, Math.round((c.votes / maxV) * 140))}px;"></div>
        <span style="font-size:.78rem;text-align:center;">${esc(c.name)}</span>
      </div>`).join('')}</div>`;
  }
  const palette = ['#C9A84C','#4A90E2','#2ECC71','#E67E22','#9B59B6','#E74C3C'];
  const total = Math.max(1, list.reduce((s,c) => s + c.votes, 0));
  let acc = 0;
  const stops = list.map((c, i) => {
    const start = (acc / total) * 360;
    acc += c.votes;
    const end = (acc / total) * 360;
    return `${palette[i % palette.length]} ${start.toFixed(1)}deg ${end.toFixed(1)}deg`;
  }).join(', ');
  const hole = type === 'donut' ? '<div style="position:absolute;inset:26%;background:var(--dark2);border-radius:50%;"></div>' : '';
  return `<div class="pie-layout">
    <div style="position:relative;width:190px;height:190px;border-radius:50%;background:conic-gradient(${stops});flex-shrink:0;">${hole}</div>
    <div style="display:flex;flex-direction:column;gap:8px;">
      ${list.map((c,i) => `<div style="display:flex;align-items:center;gap:8px;font-size:.84rem;"><span style="width:12px;height:12px;border-radius:3px;background:${palette[i % palette.length]};display:inline-block;"></span><strong>${esc(c.name)}</strong> <span class="mono muted">${c.votes} (${c.percentage}%)</span></div>`).join('')}
    </div>
  </div>`;
}

// ── 7. RESULT DECLARATION ──
function buildWinnerAnnouncementCard(r, isPublished = false) {
  const trophySvg = `<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M6 9H4.5a2.5 2.5 0 0 1 0-5H6"/><path d="M18 9h1.5a2.5 2.5 0 0 0 0-5H18"/><path d="M4 22h16"/><path d="M10 14.66V17c0 .55-.47.98-.97 1.21C7.85 18.75 7 20.24 7 22"/><path d="M14 14.66V17c0 .55.47.98.97 1.21C16.15 18.75 17 20.24 17 22"/><path d="M18 2H6v7a6 6 0 0 0 12 0V2Z"/></svg>`;
  if (r.outcomeStatus === 'WINNER_DETERMINED' && r.winner) {
    const w = r.winner;
    return `
      <div style="background:linear-gradient(135deg,rgba(201,168,76,.16),rgba(14,20,32,.96));border:1px solid rgba(201,168,76,.45);border-radius:12px;padding:22px;margin-bottom:18px;">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:16px;flex-wrap:wrap;margin-bottom:16px;">
          <div style="display:flex;align-items:center;gap:14px;">
            <div style="width:48px;height:48px;border-radius:50%;background:rgba(201,168,76,.18);border:1.5px solid var(--gold);display:flex;align-items:center;justify-content:center;color:var(--gold2);">${trophySvg}</div>
            <div>
              <div style="font-size:.72rem;letter-spacing:1.4px;text-transform:uppercase;color:var(--gold);font-weight:700;">${isPublished ? 'Declared Winner' : 'Projected Winner (Calculated)'}</div>
              <div style="font-family:'Playfair Display',serif;font-size:1.65rem;color:var(--white);">${esc(w.name)}</div>
              <div class="muted">${esc(w.party)} · Symbol: <strong style="color:var(--gold2);">${esc(w.symbolName || 'Assigned')}</strong></div>
            </div>
          </div>
          <div style="display:flex;align-items:center;gap:12px;">
            ${w.photoUrl ? `<img src="${esc(w.photoUrl)}" alt="" style="width:58px;height:58px;border-radius:50%;object-fit:cover;border:2px solid var(--gold);"/>` : ''}
            <div class="c-symbol-wrap" title="${esc(w.symbolName || '')}">${renderSymbolVisual(w.symbolSvg, w.symbolImage)}</div>
          </div>
        </div>
        <div class="kpi-grid" style="margin-bottom:0;">
          <div class="kpi-card"><div class="kpi-label">Votes Secured</div><div class="kpi-val">${w.votes}</div></div>
          <div class="kpi-card"><div class="kpi-label">Vote Share</div><div class="kpi-val">${w.percentage}%</div></div>
          <div class="kpi-card"><div class="kpi-label">Winning Margin</div><div class="kpi-val">${r.winningMargin}</div></div>
          <div class="kpi-card"><div class="kpi-label">Total Ballots Cast</div><div class="kpi-val">${r.totalValidBallots}</div></div>
        </div>
      </div>`;
  }
  const title = r.outcomeStatus === 'TIE'
    ? 'Official Tie Recorded — No Single Winner'
    : (r.outcomeStatus === 'NOTA_HIGHEST' ? 'NOTA Received Highest Votes — No Winner Declared' : 'No Valid Ballots Cast — No Winner Declared');
  return `
    <div style="background:rgba(201,168,76,.08);border:1px solid rgba(201,168,76,.35);border-radius:12px;padding:20px;margin-bottom:18px;">
      <div style="font-size:.72rem;letter-spacing:1.3px;text-transform:uppercase;color:var(--gold);margin-bottom:4px;">Outcome Notice</div>
      <div style="font-family:'Playfair Display',serif;font-size:1.35rem;color:var(--white);margin-bottom:6px;">${title}</div>
      <div class="muted">Total valid ballots: ${r.totalValidBallots} · NOTA: ${r.notaVotes} (${r.notaPercentage}%)</div>
    </div>`;
}

async function renderDeclaration() {
  const el = document.getElementById('tab-declaration');
  const cur = selectedElection();
  if (!cur || !['CLOSED','RESULTS_DECLARED','ARCHIVED'].includes(cur.status)) {
    el.innerHTML = `<div class="panel"><div class="panel-title">Declaration Pending Election Closure</div><p class="muted" style="margin-top:6px;">Close polling in the Elections tab before declaring and publishing results.</p></div>`;
    return;
  }
  const [r, history] = await Promise.all([
    api(`/api/admin/elections/${cur.electionId}/results`),
    api(`/api/admin/elections/${cur.electionId}/results/history`)
  ]);
  const canWrite = isWriteAdmin();

  el.innerHTML = `
    ${buildWinnerAnnouncementCard(r, cur.status === 'RESULTS_DECLARED')}

    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Automated Official Declaration — ${esc(cur.title)}</div>
          <div class="panel-sub">System-generated from persisted ballots (${esc(r.calculatedAt)}). Vote counts and percentages cannot be manually edited.</div>
        </div>
        <a href="results.html?electionId=${cur.electionId}" target="_blank" class="btn btn-ghost">Preview Public Page ↗</a>
      </div>

      <div style="background:rgba(245,240,232,.03);border-left:3px solid var(--gold);border-radius:6px;padding:14px 16px;margin-bottom:16px;font-size:.92rem;line-height:1.65;color:var(--white);">
        <div style="font-size:.7rem;text-transform:uppercase;letter-spacing:1.2px;color:var(--gold);margin-bottom:6px;">Generated Declaration Statement (Read-Only)</div>
        ${esc(r.generatedDeclaration || '')}
      </div>

      <div style="margin-bottom:18px;">
        <div class="panel-sub" style="margin-bottom:10px;text-transform:uppercase;letter-spacing:1px;">Result Preview</div>
        ${renderHorizontalBars(r.candidates)}
      </div>

      ${canWrite ? `
        <div class="form-field">
          <label for="pubAnnouncement">Additional Remarks (Optional — Congratulatory Note or Observations)</label>
          <textarea id="pubAnnouncement" placeholder="Optional administrator remarks displayed separately from calculated results..."></textarea>
        </div>
        <div class="form-grid">
          <div class="form-field"><label for="pubChart">Public Chart Type</label><select id="pubChart"><option value="horizontal_bar">Horizontal Bar</option><option value="vertical_bar">Vertical Bar</option><option value="pie">Pie</option><option value="donut">Donut</option></select></div>
          <div class="form-field"><label for="pubSchedule">Schedule Publication (optional — leave blank for immediate)</label><input type="datetime-local" id="pubSchedule"/></div>
        </div>
        <div style="display:flex;gap:10px;margin-top:12px;flex-wrap:wrap;">
          <button class="btn btn-gold" id="publishResultsBtn" onclick="publishResults(${cur.electionId})">Declare &amp; Publish Results</button>
          ${cur.status === 'RESULTS_DECLARED' ? `<button class="btn btn-danger" onclick="withdrawResults(${cur.electionId})">Withdraw Published Results</button>` : ''}
        </div>
      ` : '<p class="muted">Read-only administrators cannot publish or withdraw results.</p>'}
    </div>
    <div class="panel">
      <div class="panel-title" style="margin-bottom:12px;">Publication History</div>
      <div class="table-wrap">
        <table><thead><tr><th>Version</th><th>Status</th><th>Published By</th><th>Published At</th><th>Remarks / Withdrawal Info</th></tr></thead>
        <tbody>${history.map(h => `<tr><td class="mono">v${h.version}</td><td><span class="chip ${h.status==='PUBLISHED'?'chip-green':'chip-red'}">${esc(h.status)}</span></td><td>${esc(h.publishedByUsername)}</td><td class="mono">${esc(h.publishedAt)}</td><td class="muted">${h.withdrawnAt ? esc(h.withdrawnByUsername + ': ' + h.withdrawalReason) : esc(h.announcementText || '—')}</td></tr>`).join('') || '<tr><td colspan="5" class="muted">Not yet published.</td></tr>'}</tbody></table>
      </div>
    </div>`;
}

async function publishResults(electionId) {
  if (!confirm('Confirm official declaration and publication of these calculated results?')) return;
  const btn = document.getElementById('publishResultsBtn');
  if (btn) { btn.disabled = true; btn.textContent = 'Publishing...'; }
  try {
    await api(`/api/admin/elections/${electionId}/results/publish`, {
      method:'POST', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({
        announcementText: document.getElementById('pubAnnouncement').value.trim(),
        chartConfig: { chartType: document.getElementById('pubChart').value, sortBy: 'votes_desc' },
        resultsPublishAt: document.getElementById('pubSchedule').value || null
      })
    });
    toast('Official results declared and published.');
    await loadElections();
    renderDeclaration();
  } catch (e) {
    toast(e.message || 'Publication failed.', 'error');
    if (btn) { btn.disabled = false; btn.textContent = 'Declare & Publish Results'; }
  }
}

async function withdrawResults(electionId, btn) {
  const reason = prompt('Enter reason for withdrawing published results:');
  if (reason === null) return;
  await runAction(btn, 'Withdrawing...', async () => {
    await api(`/api/admin/elections/${electionId}/results/withdraw`, {
      method:'POST', headers:{'Content-Type':'application/json'}, body: JSON.stringify({ reason })
    });
    toast('Published results withdrawn.');
    await loadElections();
    await renderDeclaration();
  });
}

// ── 8. REPORTS ──
async function renderReports() {
  const eid = state.selectedElectionId;
  const el = document.getElementById('tab-reports');
  const openDemoElections = state.elections.filter(e => e.votingMode === 'OPEN_BALLOT_DEMO');
  const cancelledElections = state.elections.filter(e => e.status === 'CANCELLED');
  const cur = selectedElection();
  const demoEid = cur?.votingMode === 'OPEN_BALLOT_DEMO' ? cur.electionId : (openDemoElections[0]?.electionId || null);
  const cancelEid = cur?.status === 'CANCELLED' ? cur.electionId : (cancelledElections[0]?.electionId || null);

  el.innerHTML = `
    <div class="panel">
      <div class="panel-title" style="margin-bottom:8px;">Authorized Reports &amp; Exports</div>
      <p class="muted" style="margin-bottom:18px;">Aggregate reports exclude passwords, raw Aadhaar numbers, and voter-to-ballot associations. Candidate results reports are available after polling closes.</p>
      <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px;">
        <button class="btn btn-ghost" onclick="downloadFileWithFeedback('/api/admin/reports/candidates.csv?electionId=${eid}','candidates-${eid}.csv',this)">📄 Candidate &amp; Symbol CSV</button>
        <button class="btn btn-ghost" onclick="downloadFileWithFeedback('/api/admin/reports/turnout.csv?electionId=${eid}','turnout-${eid}.csv',this)">📄 Turnout Summary CSV</button>
        <button class="btn btn-ghost" onclick="downloadFileWithFeedback('/api/admin/reports/audit.csv','audit-logs.csv',this)">📄 Administrative Activity CSV</button>
        <button class="btn btn-gold" onclick="downloadFileWithFeedback('/api/admin/reports/results.csv?electionId=${eid}','results-${eid}.csv',this)">📊 Candidate Results CSV</button>
        <button class="btn btn-gold" onclick="downloadFileWithFeedback('/api/admin/reports/results.xlsx?electionId=${eid}','results-${eid}.xlsx',this)">📗 Candidate Results Excel</button>
        <button class="btn btn-gold" onclick="downloadFileWithFeedback('/api/admin/reports/summary.pdf?electionId=${eid}','election-summary-${eid}.pdf',this)">📕 Election Summary PDF</button>
        <button class="btn btn-ghost" onclick="printAnalyticalSummary(this)">🖨 Print Summary</button>
      </div>
    </div>

    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Voter Participation Report (All Elections)</div>
          <div class="panel-sub">Election-specific Voted / Not Voted status with masked Aadhaar &amp; phone numbers. Never reveals Secret Ballot choices.</div>
        </div>
        <span class="chip chip-gold">Secret Ballot Safe</span>
      </div>
      ${!state.elections.length
        ? '<p class="muted">No elections configured.</p>'
        : `
          <div class="toolbar">
            <select id="vpElectionId" onchange="loadParticipationPreview()">
              ${state.elections.map(e => `<option value="${e.electionId}" ${e.electionId===eid?'selected':''}>#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`).join('')}
            </select>
            <input type="text" id="vpSearch" autocomplete="off" placeholder="Search name or Voter ID..." onkeydown="if(event.key==='Enter')loadParticipationPreview()"/>
            <select id="vpStatus" onchange="loadParticipationPreview()">
              <option value="">All Statuses</option>
              <option value="VOTED">Voted</option>
              <option value="NOT_VOTED">Not Voted</option>
            </select>
            <select id="vpSortBy" onchange="loadParticipationPreview()">
              <option value="voterId">Sort: Voter ID</option>
              <option value="name">Sort: Voter Name</option>
              <option value="votingStatus">Sort: Status</option>
              <option value="votedAt">Sort: Participation Date</option>
            </select>
            <select id="vpSortDir" onchange="loadParticipationPreview()">
              <option value="asc">Asc</option>
              <option value="desc">Desc</option>
            </select>
            <button class="btn btn-ghost btn-sm" onclick="loadParticipationPreview()">Preview</button>
          </div>
          <div class="toolbar" style="justify-content:space-between;">
            <div style="display:flex;gap:8px;align-items:center;">
              <label class="muted" for="vpScope">Export Scope:</label>
              <select id="vpScope">
                <option value="filtered">Filtered Records</option>
                <option value="all">All Records</option>
              </select>
            </div>
            <div style="display:flex;gap:8px;flex-wrap:wrap;">
              <button class="btn btn-ghost btn-sm" onclick="downloadParticipation('csv',this)">📄 Download CSV</button>
              <button class="btn btn-gold btn-sm" onclick="downloadParticipation('xlsx',this)">📗 Download Excel (.xlsx)</button>
              <button class="btn btn-gold btn-sm" onclick="downloadParticipation('pdf',this)">📕 Download PDF</button>
            </div>
          </div>
          <div id="vpPreviewBox" class="table-wrap"><p class="muted">Loading preview...</p></div>
        `}
    </div>

    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Election Result Analysis Report</div>
          <div class="panel-sub">Aggregate overview, participation analysis, candidate-wise results, winner margin, and visual analytics (Secret Ballot &amp; Open Ballot Demo).</div>
        </div>
        <span class="chip chip-gold">Post-Closure Analytics</span>
      </div>
      ${!state.elections.length
        ? '<p class="muted">No elections configured.</p>'
        : `
          <div class="toolbar">
            <select id="raElectionId" onchange="loadResultAnalysisPreview()">
              ${state.elections.map(e => `<option value="${e.electionId}" ${e.electionId===eid?'selected':''}>#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`).join('')}
            </select>
            <button class="btn btn-ghost btn-sm" onclick="loadResultAnalysisPreview(this)">Preview Report</button>
            <div style="margin-left:auto;display:flex;gap:8px;flex-wrap:wrap;">
              <button class="btn btn-ghost btn-sm" onclick="downloadResultAnalysis('csv',this)">📄 Download CSV</button>
              <button class="btn btn-gold btn-sm" onclick="downloadResultAnalysis('xlsx',this)">📗 Download Excel (.xlsx)</button>
              <button class="btn btn-gold btn-sm" onclick="downloadResultAnalysis('pdf',this)">📕 Download PDF</button>
            </div>
          </div>
          <div id="raPreviewBox"><p class="muted">Click Preview Report or select a closed/declared/archived election.</p></div>
        `}
    </div>

    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Consolidated Election Report</div>
          <div class="panel-sub">Combines Election Overview, Executive Result Summary, Participation Analysis, Candidate Results, Statistical Charts, Winner Analysis, and Election-Specific Participation Records.</div>
        </div>
        <span class="chip chip-blue">5-Sheet Excel &amp; A4 PDF</span>
      </div>
      ${!state.elections.length
        ? '<p class="muted">No elections configured.</p>'
        : `
          <div class="toolbar">
            <select id="conElectionId" onchange="loadConsolidatedPreview()">
              ${state.elections.map(e => `<option value="${e.electionId}" ${e.electionId===eid?'selected':''}>#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`).join('')}
            </select>
            <button class="btn btn-ghost btn-sm" onclick="loadConsolidatedPreview(this)">Preview Report</button>
            <div style="margin-left:auto;display:flex;gap:8px;flex-wrap:wrap;">
              <button class="btn btn-ghost btn-sm" onclick="downloadConsolidated('csv',this)">📄 Download CSV</button>
              <button class="btn btn-gold btn-sm" onclick="downloadConsolidated('xlsx',this)">📗 Download Excel (.xlsx)</button>
              <button class="btn btn-gold btn-sm" onclick="downloadConsolidated('pdf',this)">📕 Download PDF</button>
            </div>
          </div>
          <div id="conPreviewBox"><p class="muted">Click Preview Report or select a closed/declared/archived election.</p></div>
        `}
    </div>

    <div class="panel" id="cancellationReportPanel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Cancellation Summary Report (Cancelled Elections)</div>
          <div class="panel-sub">CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED. Official termination record, cancellation reason, participation snapshot, and audit history.</div>
        </div>
        <span class="chip chip-red">${cancelledElections.length} Cancelled</span>
      </div>
      ${!cancelledElections.length
        ? '<p class="muted">No cancelled elections exist. Cancelled elections will appear here automatically for preview and export.</p>'
        : `
          <div class="toolbar">
            <select id="cancelReportElectionId" onchange="loadCancellationReportPreview()">
              ${cancelledElections.map(e => `<option value="${e.electionId}" ${e.electionId===cancelEid?'selected':''}>#${e.electionId} · ${esc(e.title)} (CANCELLED)</option>`).join('')}
            </select>
            <button class="btn btn-ghost btn-sm" onclick="loadCancellationReportPreview(this)">Preview Report</button>
            <div style="margin-left:auto;display:flex;gap:8px;flex-wrap:wrap;">
              <button class="btn btn-ghost btn-sm" onclick="downloadCancellationReport('csv',this)">📄 Download CSV</button>
              <button class="btn btn-gold btn-sm" onclick="downloadCancellationReport('xlsx',this)">📗 Download Excel (.xlsx)</button>
              <button class="btn btn-gold btn-sm" onclick="downloadCancellationReport('pdf',this)">📕 Download PDF</button>
            </div>
          </div>
          <div id="cancelReportPreviewBox"><p class="muted">Loading cancellation report preview...</p></div>
        `}
    </div>

    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Open Ballot Demo — Individual Selection Report</div>
          <div class="panel-sub">Strictly restricted to Open Ballot Demo elections using synthetic data. Secret Ballot elections cannot be exported here.</div>
        </div>
        <span class="chip chip-blue">Demo Mode Only</span>
      </div>
      ${!openDemoElections.length
        ? '<p class="muted">No Open Ballot Demo elections exist yet. Create an election with <strong>Open Ballot Demo</strong> mode in the Elections tab to preview and export individual candidate selections.</p>'
        : `
          <div class="toolbar">
            <select id="obElectionId" onchange="loadOpenBallotPreview()">
              ${openDemoElections.map(e => `<option value="${e.electionId}" ${e.electionId===demoEid?'selected':''}>#${e.electionId} · ${esc(e.title)} (${esc(e.status)})</option>`).join('')}
            </select>
            <input type="text" id="obSearch" autocomplete="off" placeholder="Search voter, ID, phone, candidate..." onkeydown="if(event.key==='Enter')loadOpenBallotPreview()"/>
            <select id="obStatus" onchange="loadOpenBallotPreview()">
              <option value="">All Statuses</option>
              <option value="VOTED">Voted</option>
              <option value="NOT_VOTED">Not Voted</option>
            </select>
            <input type="text" id="obCandidate" autocomplete="off" placeholder="Filter candidate..." onkeydown="if(event.key==='Enter')loadOpenBallotPreview()"/>
            <select id="obSortBy" onchange="loadOpenBallotPreview()">
              <option value="voterId">Sort: Voter ID</option>
              <option value="name">Sort: Voter Name</option>
              <option value="votingStatus">Sort: Status</option>
              <option value="candidate">Sort: Candidate</option>
              <option value="votedAt">Sort: Participation Date</option>
            </select>
            <select id="obSortDir" onchange="loadOpenBallotPreview()">
              <option value="asc">Asc</option>
              <option value="desc">Desc</option>
            </select>
            <button class="btn btn-ghost btn-sm" onclick="loadOpenBallotPreview()">Preview</button>
          </div>
          <div class="toolbar" style="justify-content:space-between;">
            <div style="display:flex;gap:8px;align-items:center;">
              <label class="muted" for="obScope">Export Scope:</label>
              <select id="obScope">
                <option value="filtered">Filtered Records</option>
                <option value="all">All Records</option>
              </select>
            </div>
            <div style="display:flex;gap:8px;flex-wrap:wrap;">
              <button class="btn btn-ghost btn-sm" onclick="downloadOpenBallot('csv',this)">📄 Download CSV</button>
              <button class="btn btn-gold btn-sm" onclick="downloadOpenBallot('xlsx',this)">📗 Download Excel (.xlsx)</button>
              <button class="btn btn-gold btn-sm" onclick="downloadOpenBallot('pdf',this)">📕 Download PDF</button>
            </div>
          </div>
          <div id="obPreviewBox" class="table-wrap"><p class="muted">Loading preview...</p></div>
        `}
    </div>`;

  if (state.elections.length) {
    loadParticipationPreview();
    loadResultAnalysisPreview();
    loadConsolidatedPreview();
  }
  if (cancelledElections.length) loadCancellationReportPreview();
  if (openDemoElections.length) loadOpenBallotPreview();
}

async function loadResultAnalysisPreview(btn = null) {
  const box = document.getElementById('raPreviewBox');
  const eid = document.getElementById('raElectionId')?.value;
  if (!box || !eid) return;
  const elObj = state.elections.find(x => String(x.electionId) === String(eid));
  if (elObj?.status === 'CANCELLED') {
    box.innerHTML = `<div style="padding:12px 14px;border-radius:8px;border:1px solid rgba(239,68,68,.38);background:rgba(239,68,68,.08);display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap;">
      <span style="color:#fca5a5;"><strong>CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED.</strong> Official result analysis is disabled for cancelled elections.</span>
      <button class="btn btn-gold btn-sm" onclick="openCancellationReportFor(${elObj.electionId})">Open Cancellation Summary Report →</button>
    </div>`;
    return;
  }
  await runAction(btn, 'Loading...', async () => {
    try {
      const d = await api(`/api/admin/reports/result-analysis/preview?electionId=${eid}`);
      box.innerHTML = renderResultAnalysisHtml(d, false);
    } catch (e) {
      box.innerHTML = `<p class="muted">${esc(e.message || 'Result Analysis is available after polling closes.')}</p>`;
    }
  });
}

function downloadResultAnalysis(ext, btn) {
  const eid = document.getElementById('raElectionId')?.value;
  if (!eid) return;
  downloadFileWithFeedback(`/api/admin/reports/result-analysis.${ext}?electionId=${eid}`, `result-analysis-${eid}.${ext}`, btn);
}

async function loadConsolidatedPreview(btn = null) {
  const box = document.getElementById('conPreviewBox');
  const eid = document.getElementById('conElectionId')?.value;
  if (!box || !eid) return;
  const elObj = state.elections.find(x => String(x.electionId) === String(eid));
  if (elObj?.status === 'CANCELLED') {
    box.innerHTML = `<div style="padding:12px 14px;border-radius:8px;border:1px solid rgba(239,68,68,.38);background:rgba(239,68,68,.08);display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap;">
      <span style="color:#fca5a5;"><strong>CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED.</strong> View or download the dedicated Cancellation Summary Report instead.</span>
      <button class="btn btn-gold btn-sm" onclick="openCancellationReportFor(${elObj.electionId})">Open Cancellation Summary Report →</button>
    </div>`;
    return;
  }
  await runAction(btn, 'Loading...', async () => {
    try {
      const d = await api(`/api/admin/reports/consolidated/preview?electionId=${eid}`);
      box.innerHTML = renderResultAnalysisHtml(d, true);
    } catch (e) {
      box.innerHTML = `<p class="muted">${esc(e.message || 'Consolidated Report is available after polling closes.')}</p>`;
    }
  });
}

function downloadConsolidated(ext, btn) {
  const eid = document.getElementById('conElectionId')?.value;
  if (!eid) return;
  downloadFileWithFeedback(`/api/admin/reports/consolidated.${ext}?electionId=${eid}`, `consolidated-report-${eid}.${ext}`, btn);
}

function openCancellationReportFor(electionId) {
  const sel = document.getElementById('cancelReportElectionId');
  const panel = document.getElementById('cancellationReportPanel');
  if (sel) sel.value = String(electionId);
  if (panel) panel.scrollIntoView({ behavior: 'smooth', block: 'start' });
  loadCancellationReportPreview();
}

async function loadCancellationReportPreview(btn = null) {
  const box = document.getElementById('cancelReportPreviewBox');
  const eid = document.getElementById('cancelReportElectionId')?.value;
  if (!box || !eid) return;
  await runAction(btn, 'Loading...', async () => {
    const d = await api(`/api/admin/reports/cancellation/preview?electionId=${eid}`);
    box.innerHTML = renderCancellationReportHtml(d);
  });
}

function downloadCancellationReport(ext, btn) {
  const eid = document.getElementById('cancelReportElectionId')?.value;
  if (!eid) return;
  downloadFileWithFeedback(`/api/admin/reports/cancellation.${ext}?electionId=${eid}`, `cancellation-report-${eid}.${ext}`, btn);
}

async function printAnalyticalSummary(btn) {
  const root = document.getElementById('printSummaryRoot');
  const eid = document.getElementById('raElectionId')?.value || document.getElementById('vpElectionId')?.value || state.selectedElectionId;
  if (!root || !eid) { toast('Select an election first.', 'err'); return; }
  await runAction(btn, 'Preparing Print...', async () => {
    const elObj = state.elections.find(x => String(x.electionId) === String(eid));
    let html = '';
    const hdr = `<div style="border:1.5px solid #b48c30;background:#faf5e8;padding:12px 16px;margin-bottom:14px;">
      <div style="font-family:'Playfair Display',serif;font-size:20px;font-weight:700;color:#222;">VotePro — Analytical Election Summary</div>
      <div style="font-size:11px;color:#8a6b22;font-weight:600;">VOTING PLATFORM · Printed: ${esc(new Date().toLocaleString('en-IN', { timeZone: 'Asia/Kolkata' }))} IST</div>
    </div>`;
    if (elObj?.status === 'CANCELLED') {
      const d = await api(`/api/admin/reports/cancellation/preview?electionId=${eid}`);
      const ei = d.electionInfo || {}, cd = d.cancellationDetails || {}, ps = d.participationSummary || {};
      html = hdr + `
        <div style="border:1.5px solid #dc2626;background:#fef2f2;color:#b91c1c;padding:10px 14px;margin-bottom:12px;font-weight:700;text-align:center;">
          ${esc(d.notice)} — Reason: ${esc(cd.cancellationReason)}
        </div>
        <table><thead><tr><th colspan="2">Election &amp; Cancellation Details</th></tr></thead><tbody>
          <tr><td>Election</td><td>#${esc(ei.electionId)} · ${esc(ei.electionName)} (${esc(ei.votingMode)})</td></tr>
          <tr><td>Original Schedule (IST)</td><td>${esc(ei.originalOpensAt)} → ${esc(ei.originalClosesAt)}</td></tr>
          <tr><td>Cancelled At (IST)</td><td>${esc(cd.cancelledAt)} by ${esc(cd.cancelledByDisplayName)} (${esc(cd.cancelledByUsername)})</td></tr>
          <tr><td>Approved Electors / Voted / Turnout</td><td>${ps.totalApprovedElectors ?? 0} / ${ps.votersParticipated ?? 0} (${ps.turnoutPercentage ?? 0}%)</td></tr>
          <tr><td>Official Statement</td><td>${esc(cd.officialStatement)}</td></tr>
        </tbody></table>`;
    } else if (elObj && ['CLOSED', 'RESULTS_DECLARED', 'ARCHIVED'].includes(elObj.status)) {
      const d = await api(`/api/admin/reports/result-analysis/preview?electionId=${eid}`);
      const ov = d.overview || {}, pa = d.participation || {}, wa = d.winnerAnalysis || {}, cands = d.candidates || [];
      html = hdr + `
        <table><thead><tr><th colspan="2">Election Overview &amp; Participation</th></tr></thead><tbody>
          <tr><td>Election</td><td>#${esc(ov.electionId)} · ${esc(ov.electionName)} (${esc(ov.votingMode)} · ${esc(ov.electionStatus)})</td></tr>
          <tr><td>Polling Window (IST)</td><td>${esc(ov.opensAt)} → ${esc(ov.closesAt)}</td></tr>
          <tr><td>Approved Electors / Participated / Turnout</td><td>${pa.eligibleVoters ?? 0} / ${pa.participatedVoters ?? 0} (${pa.turnoutPercentage ?? 0}%)</td></tr>
          <tr><td>Total Ballots Cast / NOTA</td><td>${pa.totalBallotsCast ?? 0} / ${pa.notaVotes ?? 0} (${pa.notaPercentage ?? 0}%)</td></tr>
          <tr><td>Outcome</td><td><strong>${esc(wa.outcomeStatus)}</strong>${wa.winner ? ' — ' + esc(wa.winner.name) + ' (' + esc(wa.winner.party) + ')' : ''}</td></tr>
          <tr><td>Declaration Statement</td><td>${esc(wa.declarationStatement || '—')}</td></tr>
        </tbody></table>
        <table><thead><tr><th>#</th><th>Rank</th><th>Candidate</th><th>Party</th><th>Symbol</th><th>Votes</th><th>Share %</th><th>Status</th></tr></thead><tbody>
          ${cands.map(c => `<tr><td>${c.serialNumber}</td><td>#${c.rank}</td><td>${esc(c.name)}</td><td>${esc(c.party)}</td><td>${esc(c.symbolName || 'Unassigned')}</td><td>${c.votes}</td><td>${c.percentage}%</td><td>${esc(c.resultStatus)}</td></tr>`).join('')}
        </tbody></table>`;
    } else {
      const d = await api(`/api/admin/dashboard?electionId=${eid}`);
      const e = d.election || elObj || {};
      html = hdr + `
        <table><thead><tr><th colspan="2">Active / Pre-Closure Election Summary</th></tr></thead><tbody>
          <tr><td>Election</td><td>#${esc(e.electionId)} · ${esc(e.title)} (${esc(e.votingMode)} · ${esc(e.status)})</td></tr>
          <tr><td>Schedule (IST)</td><td>${esc(formatDateTime(e.opensAt, 'Immediate'))} → ${esc(formatDateTime(e.closesAt, 'Manual'))}</td></tr>
          <tr><td>Eligible Electors</td><td>${d.eligibleVoters ?? 0}</td></tr>
          <tr><td>Participated Voters / Ballots Submitted</td><td>${d.participatedVoters ?? 0} / ${d.totalBallotsSubmitted ?? 0}</td></tr>
          <tr><td>Turnout</td><td>${d.voterTurnoutPercentage ?? 0}%</td></tr>
          <tr><td>Results Notice</td><td>Candidate-wise vote counts are withheld until polling closes.</td></tr>
        </tbody></table>`;
    }
    root.innerHTML = html;
    document.body.classList.add('printing-summary');
    const cleanup = () => document.body.classList.remove('printing-summary');
    window.addEventListener('afterprint', cleanup, { once: true });
    setTimeout(cleanup, 2000);
    window.print();
  });
}

function renderCancellationReportHtml(d) {
  const ei = d.electionInfo || {};
  const cd = d.cancellationDetails || {};
  const ps = d.participationSummary || {};
  const cands = d.candidates || [];
  const logs = d.auditHistory || [];
  return `
    <div style="border:1px solid var(--border);border-radius:10px;padding:16px;background:rgba(255,255,255,.015);">
      <div style="padding:12px 16px;border-radius:10px;border:1px solid rgba(239,68,68,.45);background:rgba(239,68,68,.1);color:#fca5a5;margin-bottom:14px;">
        <div style="font-weight:700;letter-spacing:.6px;margin-bottom:4px;">${esc(d.notice || 'CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED')}</div>
        <div style="font-size:.88rem;color:#fecaca;"><strong>Cancellation Reason:</strong> ${esc(cd.cancellationReason || '—')}</div>
        <div style="font-size:.82rem;color:rgba(254,202,202,.85);margin-top:4px;">${esc(cd.officialStatement || '')}</div>
      </div>

      <div class="kpi-grid" style="margin-bottom:14px;">
        <div class="kpi-card"><div class="kpi-label">Approved Electors</div><div class="kpi-val">${ps.totalApprovedElectors ?? 0}</div></div>
        <div class="kpi-card"><div class="kpi-label">Voted Before Cancel</div><div class="kpi-val">${ps.votersParticipated ?? 0}</div></div>
        <div class="kpi-card"><div class="kpi-label">Did Not Vote</div><div class="kpi-val">${ps.votersNotParticipated ?? 0}</div></div>
        <div class="kpi-card"><div class="kpi-label">Turnout at Cancel</div><div class="kpi-val">${ps.turnoutPercentage ?? 0}%</div></div>
        <div class="kpi-card"><div class="kpi-label">Recorded Ballots</div><div class="kpi-val">${ps.totalRecordedBallots ?? 0}</div></div>
        <div class="kpi-card"><div class="kpi-label">Candidates</div><div class="kpi-val">${ps.registeredCandidates ?? 0}</div></div>
      </div>

      <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(300px,1fr));gap:14px;margin-bottom:14px;">
        <div class="table-wrap">
          <table>
            <thead><tr><th colspan="2">A. Election Information</th></tr></thead>
            <tbody>
              <tr><td class="muted">Election</td><td><strong>#${esc(ei.electionId)} · ${esc(ei.electionName)}</strong></td></tr>
              <tr><td class="muted">Description</td><td>${esc(ei.description || '—')}</td></tr>
              <tr><td class="muted">Voting Mode</td><td>${esc(ei.votingMode)}</td></tr>
              <tr><td class="muted">Original Schedule (IST)</td><td class="mono" style="font-size:.76rem;">${esc(ei.originalOpensAt)} → ${esc(ei.originalClosesAt)}</td></tr>
              <tr><td class="muted">Actual Opening (IST)</td><td class="mono" style="font-size:.76rem;">${esc(ei.actualOpenedAt)}</td></tr>
              <tr><td class="muted">Status Transition</td><td><span class="chip chip-muted">${esc(ei.previousStatus)}</span> → <span class="chip chip-red">CANCELLED</span></td></tr>
            </tbody>
          </table>
        </div>
        <div class="table-wrap">
          <table>
            <thead><tr><th colspan="2">B. Cancellation Details</th></tr></thead>
            <tbody>
              <tr><td class="muted">Cancellation Reason</td><td><strong>${esc(cd.cancellationReason)}</strong></td></tr>
              <tr><td class="muted">Cancelled At (IST)</td><td class="mono" style="font-size:.76rem;">${esc(cd.cancelledAt)}</td></tr>
              <tr><td class="muted">Cancelled By</td><td>${esc(cd.cancelledByDisplayName)} (<span class="mono">${esc(cd.cancelledByUsername)}</span>)</td></tr>
              <tr><td class="muted">Confirmation</td><td>${esc(cd.confirmationStatus)}</td></tr>
              <tr><td class="muted">Generated (IST)</td><td class="mono" style="font-size:.76rem;">${esc(d.generatedAt)}</td></tr>
            </tbody>
          </table>
        </div>
      </div>

      <div class="table-wrap" style="margin-bottom:14px;">
        <table>
          <thead><tr><th>#</th><th>Candidate</th><th>Party / Affiliation</th><th>Allocated Symbol</th><th>Status</th></tr></thead>
          <tbody>${cands.map(c => `<tr><td class="mono">${c.serialNumber}</td><td><strong>${esc(c.name)}</strong></td><td>${esc(c.party)}</td><td>${esc(c.symbolName)}</td><td><span class="chip chip-muted">${c.active ? 'ACTIVE' : 'INACTIVE'}</span></td></tr>`).join('') || '<tr><td colspan="5" class="muted">No candidates configured.</td></tr>'}</tbody>
        </table>
      </div>

      <div class="table-wrap">
        <table>
          <thead><tr><th>Timestamp (IST)</th><th>Administrator</th><th>Action</th><th>Summary</th></tr></thead>
          <tbody>${logs.map(l => `<tr><td class="mono" style="font-size:.75rem;">${esc(l.timestampIst)}</td><td>${esc(l.actorUsername)}</td><td class="mono">${esc(l.action)}</td><td class="muted">${esc(l.summary)}</td></tr>`).join('') || '<tr><td colspan="4" class="muted">No audit history recorded.</td></tr>'}</tbody>
        </table>
      </div>
    </div>`;
}

function renderResultAnalysisHtml(d, isConsolidated) {
  const ov = d.overview || {};
  const pa = d.participation || {};
  const cands = d.candidates || [];
  const wa = d.winnerAnalysis || {};
  const win = wa.winner;
  const run = wa.runnerUp;
  const pRows = d.participationRecords || [];
  const openDemo = !!d.includeOpenBallotSelections;

  return `
    <div style="border:1px solid var(--border);border-radius:10px;padding:16px;background:rgba(255,255,255,.015);">
      ${pa.integrityMismatch ? `<div style="padding:10px 14px;margin-bottom:12px;border-radius:8px;border:1px solid rgba(230,126,34,.45);background:rgba(230,126,34,.08);color:var(--orange);font-size:.82rem;">⚠ ${esc(pa.integrityWarning)}</div>` : ''}
      ${ov.historicalRollUnverified ? `<div style="padding:10px 14px;margin-bottom:12px;border-radius:8px;border:1px solid rgba(230,126,34,.45);background:rgba(230,126,34,.08);color:var(--orange);font-size:.82rem;">Historical election with unverified roll — legacy records preserved without fabricating an electoral roll.</div>` : ''}
      <div class="kpi-grid" style="margin-bottom:14px;">
        <div class="kpi-card"><div class="kpi-label">Eligible Electors</div><div class="kpi-val">${pa.eligibleVoters ?? 0}</div><div class="kpi-sub">${pa.participatedVoters ?? 0} participated</div></div>
        <div class="kpi-card"><div class="kpi-label">Turnout %</div><div class="kpi-val">${pa.turnoutPercentage ?? 0}%</div><div class="kpi-sub">Non-part: ${pa.nonParticipationPercentage ?? 0}%</div></div>
        <div class="kpi-card"><div class="kpi-label">Total Ballots Cast</div><div class="kpi-val">${pa.totalBallotsCast ?? 0}</div><div class="kpi-sub">NOTA: ${pa.notaVotes ?? 0} (${pa.notaPercentage ?? 0}%)</div></div>
        <div class="kpi-card"><div class="kpi-label">Outcome (${ov.provisional ? 'Provisional' : 'Declared'})</div><div class="kpi-val" style="font-size:1.15rem;">${win ? esc(win.name) : esc(wa.outcomeStatus)}</div><div class="kpi-sub">Margin: ${wa.winningMarginVotes ?? 0} votes (${wa.winningMarginPctPoints ?? 0} pp)</div></div>
      </div>

      <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(220px,1fr));gap:10px;margin-bottom:14px;font-size:.82rem;">
        <div><span class="muted">Election:</span> <strong>#${ov.electionId} ${esc(ov.electionName)}</strong></div>
        <div><span class="muted">Mode / Status:</span> <strong>${esc(ov.votingMode)} · ${esc(ov.electionStatus)}</strong></div>
        <div><span class="muted">Polling Window:</span> <span class="mono">${esc(ov.opensAt)} → ${esc(ov.closesAt)}</span></div>
        <div><span class="muted">Declared:</span> <span class="mono">${esc(ov.declaredAt)}</span></div>
        <div><span class="muted">Runner-up:</span> <strong>${run ? `${esc(run.name)} (${run.votes} votes)` : '—'}</strong></div>
        <div><span class="muted">Generated:</span> <span class="mono">${esc(ov.generatedAt)}</span></div>
      </div>

      ${wa.declarationStatement ? `<div style="padding:10px 14px;border-radius:8px;border:1px solid rgba(201,168,76,.3);background:rgba(201,168,76,.05);margin-bottom:14px;font-size:.84rem;"><strong>Declaration:</strong> ${esc(wa.declarationStatement)}${wa.administratorRemarks && wa.administratorRemarks !== '—' ? `<div class="muted" style="margin-top:4px;">Remarks: ${esc(wa.administratorRemarks)}</div>` : ''}</div>` : ''}

      <div class="grid-2" style="margin-bottom:14px;">
        <div class="panel" style="margin-bottom:0;">
          <div class="panel-title" style="font-size:.95rem;margin-bottom:10px;">Vote Distribution</div>
          ${renderHorizontalBars(cands)}
        </div>
        <div class="panel" style="margin-bottom:0;">
          <div class="panel-title" style="font-size:.95rem;margin-bottom:10px;">Vote Share Donut &amp; Turnout</div>
          ${renderChartByType(cands, 'donut')}
        </div>
      </div>

      <div class="table-wrap" style="margin-bottom:${isConsolidated ? '14px' : '0'};">
        <table>
          <thead><tr><th>#</th><th>Rank</th><th>Candidate</th><th>Party</th><th>Symbol</th><th>Votes</th><th>Share %</th><th>Result Status</th></tr></thead>
          <tbody>
            ${cands.map(c => `<tr><td class="mono">${c.serialNumber}</td><td class="mono">#${c.rank}</td><td><strong>${esc(c.name)}</strong></td><td>${esc(c.party)}</td><td>${esc(c.symbolName || '—')}</td><td class="mono">${c.votes}</td><td class="mono">${c.percentage}%</td><td><span class="chip ${c.resultStatus==='Winner'?'chip-green':'chip-muted'}">${esc(c.resultStatus)}</span></td></tr>`).join('')}
            <tr><td class="mono">—</td><td class="mono">—</td><td><strong>NOTA</strong></td><td class="muted">None of the Above</td><td>NOTA</td><td class="mono">${pa.notaVotes ?? 0}</td><td class="mono">${pa.notaPercentage ?? 0}%</td><td><span class="chip chip-muted">NOTA</span></td></tr>
          </tbody>
        </table>
      </div>

      ${isConsolidated ? `
        <div class="panel-title" style="font-size:.95rem;margin:10px 0 8px;">Election-Specific Participation Records (${pRows.length})</div>
        <div class="table-wrap" style="max-height:260px;">
          <table>
            <thead><tr><th>#</th><th>Voter Name</th><th>Masked Aadhaar</th><th>Voter ID</th><th>Eligibility</th><th>Status</th>${openDemo?'<th>Candidate</th><th>Party</th><th>Symbol</th>':''}<th>Date</th><th>Time (IST)</th></tr></thead>
            <tbody>
              ${pRows.slice(0, 50).map(r => `<tr><td class="mono">${r.serialNumber}</td><td>${esc(r.voterName)}</td><td class="mono">${esc(r.maskedAadharId)}</td><td class="mono">${esc(r.voterId)}</td><td>${esc(r.eligibilityStatus)}</td><td><span class="chip ${r.votingStatus==='Voted'?'chip-green':'chip-muted'}">${esc(r.votingStatus)}</span></td>${openDemo?`<td>${esc(r.selectedCandidate||'—')}</td><td>${esc(r.party||'—')}</td><td>${esc(r.symbolName||'—')}</td>`:''}<td class="mono" style="font-size:.75rem;">${esc(r.participationDate)}</td><td class="mono" style="font-size:.75rem;">${esc(r.participationTime||'—')}</td></tr>`).join('') || '<tr><td colspan="11" class="muted">No participation records.</td></tr>'}
            </tbody>
          </table>
        </div>
      ` : ''}
    </div>`;
}

function participationQueryParams(includeScope = false) {
  const p = new URLSearchParams({
    electionId: document.getElementById('vpElectionId').value,
    sortBy: document.getElementById('vpSortBy').value,
    sortDir: document.getElementById('vpSortDir').value
  });
  const q = document.getElementById('vpSearch').value.trim();
  const vs = document.getElementById('vpStatus').value;
  if (q) p.set('q', q);
  if (vs) p.set('votingStatus', vs);
  if (includeScope) p.set('scope', document.getElementById('vpScope').value);
  return p.toString();
}

async function loadParticipationPreview() {
  const box = document.getElementById('vpPreviewBox');
  if (!box) return;
  try {
    const data = await api('/api/admin/reports/participation/preview?' + participationQueryParams(false));
    const rows = data.rows || [];
    const openDemo = !!data.includeOpenBallotSelections;
    const notice = data.historicalRollUnverified
      ? `<div style="padding:10px 14px;margin-bottom:10px;border-radius:8px;border:1px solid rgba(230,126,34,.45);background:rgba(230,126,34,.08);color:var(--orange);font-size:.82rem;">Historical election with unverified roll — showing legacy registered voter participation without fabricating an electoral roll.</div>`
      : '';
    box.innerHTML = `
      ${notice}
      <div class="muted" style="margin-bottom:8px;">Showing ${data.filteredCount} of ${data.totalCount} ${data.historicalRollUnverified ? 'registered voters' : 'enrolled electors'}</div>
      <table>
        <thead><tr><th>#</th><th>Voter Name</th><th>Masked Aadhaar</th><th>Voter ID</th><th>Masked Phone</th><th>Election</th><th>Eligibility</th><th>Voting Status</th>${openDemo?'<th>Selected Candidate</th><th>Party</th><th>Symbol</th>':''}<th>Participation Date</th><th>Time (IST)</th></tr></thead>
        <tbody>
          ${rows.map(r => `
            <tr>
              <td class="mono">${r.serialNumber}</td>
              <td><strong>${esc(r.voterName)}</strong></td>
              <td class="mono">${esc(r.maskedAadharId)}</td>
              <td class="mono">${esc(r.voterId)}</td>
              <td class="mono">${esc(r.maskedPhone)}</td>
              <td>${esc(r.electionName)}</td>
              <td><span class="chip ${r.eligibilityStatus==='APPROVED'||r.eligibilityStatus==='ELIGIBLE'?'chip-green':'chip-muted'}">${esc(r.eligibilityStatus || '—')}</span></td>
              <td><span class="chip ${r.votingStatus==='Voted'?'chip-green':'chip-muted'}">${esc(r.votingStatus)}</span></td>
              ${openDemo?`<td>${esc(r.selectedCandidate||'—')}</td><td>${esc(r.party||'—')}</td><td>${esc(r.symbolName||'—')}</td>`:''}
              <td class="mono" style="font-size:.76rem;">${esc(r.participationDate)}</td>
              <td class="mono" style="font-size:.76rem;">${esc(r.participationTime || '—')}</td>
            </tr>`).join('') || '<tr><td colspan="13" class="muted">No matching records.</td></tr>'}
        </tbody>
      </table>`;
  } catch (e) {
    box.innerHTML = `<p style="color:var(--red);">${esc(e.message)}</p>`;
  }
}

function downloadParticipation(ext, btn) {
  downloadFileWithFeedback(`/api/admin/reports/participation.${ext}?` + participationQueryParams(true), `voter-participation.${ext}`, btn);
}

function openBallotQueryParams(includeScope = false) {
  const p = new URLSearchParams({
    electionId: document.getElementById('obElectionId').value,
    sortBy: document.getElementById('obSortBy').value,
    sortDir: document.getElementById('obSortDir').value
  });
  const q = document.getElementById('obSearch').value.trim();
  const vs = document.getElementById('obStatus').value;
  const cand = document.getElementById('obCandidate').value.trim();
  if (q) p.set('q', q);
  if (vs) p.set('votingStatus', vs);
  if (cand) p.set('candidate', cand);
  if (includeScope) p.set('scope', document.getElementById('obScope').value);
  return p.toString();
}

async function loadOpenBallotPreview() {
  const box = document.getElementById('obPreviewBox');
  if (!box) return;
  try {
    const data = await api('/api/admin/reports/open-ballot/preview?' + openBallotQueryParams(false));
    const rows = data.rows || [];
    box.innerHTML = `
      <div class="muted" style="margin-bottom:8px;">Showing ${data.filteredCount} of ${data.totalCount} synthetic voter records</div>
      <table>
        <thead><tr><th>#</th><th>Voter Name</th><th>Synthetic Aadhaar</th><th>Synthetic Voter ID</th><th>Synthetic Phone</th><th>Election</th><th>Status</th><th>Selected Candidate</th><th>Party</th><th>Symbol</th><th>Participation Date</th></tr></thead>
        <tbody>
          ${rows.map(r => `
            <tr>
              <td class="mono">${r.serialNumber}</td>
              <td><strong>${esc(r.voterName)}</strong></td>
              <td class="mono">${esc(r.aadharId)}</td>
              <td class="mono">${esc(r.voterId)}</td>
              <td class="mono">${esc(r.phone)}</td>
              <td>${esc(r.electionName)}</td>
              <td><span class="chip ${r.votingStatus==='Voted'?'chip-green':'chip-muted'}">${esc(r.votingStatus)}</span></td>
              <td><strong>${esc(r.selectedCandidate)}</strong></td>
              <td>${esc(r.party)}</td>
              <td><div style="display:flex;align-items:center;gap:6px;">${r.symbolImage || r.symbolSvg ? `<span class="c-symbol-wrap" style="width:26px;height:26px;">${renderSymbolVisual(r.symbolSvg, r.symbolImage)}</span>` : ''}<span>${esc(r.symbolName)}</span></div></td>
              <td class="mono" style="font-size:.76rem;">${esc(r.participationDate)}</td>
            </tr>`).join('') || '<tr><td colspan="11" class="muted">No matching records.</td></tr>'}
        </tbody>
      </table>`;
  } catch (e) {
    box.innerHTML = `<p style="color:var(--red);">${esc(e.message)}</p>`;
  }
}

function downloadOpenBallot(ext, btn) {
  downloadFileWithFeedback(`/api/admin/reports/open-ballot.${ext}?` + openBallotQueryParams(true), `open-ballot-demo.${ext}`, btn);
}

// ── 9. AUDIT LOGS ──
async function renderAudit() {
  const el = document.getElementById('tab-audit');
  const q = document.getElementById('auditSearch')?.value || '';
  const params = new URLSearchParams({ page: state.auditPage, size: 20 });
  if (q) params.set('q', q);
  const data = await api('/api/admin/audit-logs?' + params.toString());
  el.innerHTML = `
    <div class="panel">
      <div class="panel-head"><div><div class="panel-title">Immutable Audit Logs (${data.totalElements})</div><div class="panel-sub">Append-only record of administrative and security events.</div></div></div>
      <div class="toolbar">
        <input type="text" id="auditSearch" autocomplete="off" value="${esc(q)}" placeholder="Search action, admin, or summary..." onkeydown="if(event.key==='Enter'){state.auditPage=0;renderAudit();}"/>
        <button class="btn btn-ghost btn-sm" onclick="state.auditPage=0;renderAudit();">Search</button>
      </div>
      <div class="table-wrap">
        <table><thead><tr><th>Time</th><th>Actor</th><th>Action</th><th>Target</th><th>Summary</th></tr></thead>
        <tbody>${(data.items || []).map(a => `<tr><td class="mono" style="font-size:.76rem;">${esc(a.createdAt)}</td><td>${esc(a.actorUsername || a.actorType)}</td><td><span class="chip chip-gold">${esc(a.action)}</span></td><td class="mono">${esc((a.targetType||'') + ' ' + (a.targetId||''))}</td><td>${esc(a.summary)}</td></tr>`).join('') || '<tr><td colspan="5" class="muted">No audit records.</td></tr>'}</tbody></table>
      </div>
      <div style="display:flex;justify-content:space-between;margin-top:12px;">
        <span class="muted">Page ${data.page + 1} of ${Math.max(1, data.totalPages)}</span>
        <div style="display:flex;gap:8px;">
          <button class="btn btn-ghost btn-sm" ${data.page<=0?'disabled':''} onclick="state.auditPage--;renderAudit()">Prev</button>
          <button class="btn btn-ghost btn-sm" ${data.page+1>=data.totalPages?'disabled':''} onclick="state.auditPage++;renderAudit()">Next</button>
        </div>
      </div>
    </div>`;
}

// ── 10. ACCESS & SECURITY ──
async function renderSecurity() {
  const el = document.getElementById('tab-security');
  const admins = await api('/api/admin/security/admins');
  el.innerHTML = `
    <div class="grid-2">
      <div class="panel">
        <div class="panel-title" style="margin-bottom:12px;">Two-Factor Authentication (TOTP)</div>
        <p class="muted" style="margin-bottom:14px;">Status: <strong style="color:${state.me.totpEnabled?'var(--green)':'var(--gold)'};">${state.me.totpEnabled ? 'Enabled' : 'Disabled'}</strong></p>
        ${state.me.totpEnabled
          ? `<button class="btn btn-danger" onclick="disable2fa()">Disable 2FA</button>`
          : `<button class="btn btn-gold" id="start2faBtn" onclick="begin2faEnroll(false)">Enroll TOTP 2FA</button><div id="enroll2faBox" style="margin-top:14px;"></div>`}
      </div>
      <div class="panel">
        <div class="panel-title" style="margin-bottom:12px;">Change Password</div>
        <div class="form-field"><label>Current Password</label><input type="password" id="secCurPw"/></div>
        <div class="form-field"><label>New Password (12–128 chars)</label><input type="password" id="secNewPw"/></div>
        <button class="btn btn-gold" onclick="changeAdminPw()">Update Password</button>
      </div>
    </div>
    <div class="panel">
      <div class="panel-head">
        <div class="panel-title">Administrator Accounts</div>
        ${isWriteAdmin() ? '<button class="btn btn-gold btn-sm" onclick="openNewAdminModal()">+ Create Admin</button>' : ''}
      </div>
      <div class="table-wrap">
        <table><thead><tr><th>Username</th><th>Display Name</th><th>Role</th><th>2FA</th><th>Last Login</th></tr></thead>
        <tbody>${admins.map(a => `<tr><td class="mono">${esc(a.username)}</td><td>${esc(a.displayName)}</td><td><span class="chip chip-gold">${esc(a.role)}</span></td><td>${a.totpEnabled?'Enabled':'Off'}</td><td class="mono">${esc(a.lastLoginAt || 'Never')}</td></tr>`).join('')}</tbody></table>
      </div>
    </div>`;
}

function updateAdminIdentityBox() {
  if (!state.me) return;
  document.getElementById('adminIdentity').innerHTML =
    `<strong>${esc(state.me.displayName || state.me.username)}</strong><span>${esc(state.me.role)} · ${state.me.totpEnabled ? '2FA On' : '2FA Off'}</span>`;
}

async function begin2faEnroll(isRegenerate = false) {
  const btn = document.getElementById(isRegenerate ? 'regen2faBtn' : 'start2faBtn');
  if (btn) { btn.disabled = true; btn.textContent = isRegenerate ? 'Regenerating...' : 'Generating...'; }
  try {
    const data = await api('/api/admin/security/2fa/enroll', { method: 'POST' });
    const box = document.getElementById('enroll2faBox');
    box.innerHTML = `
      <div style="background:rgba(245,240,232,.03);border:1px solid var(--border);padding:16px;border-radius:10px;font-size:.83rem;">
        <div style="display:flex;gap:18px;align-items:flex-start;flex-wrap:wrap;margin-bottom:14px;">
          <div style="padding:8px;background:#F5F0E8;border-radius:8px;border:2px solid var(--gold);line-height:0;flex-shrink:0;">${data.qrSvg || ''}</div>
          <div style="flex:1;min-width:210px;">
            <div style="margin-bottom:8px;color:var(--gold2);font-weight:600;">Scan QR Code with Authenticator App</div>
            <div style="margin-bottom:6px;"><strong>Setup Key:</strong> <span class="mono" style="color:var(--gold);user-select:all;">${esc(data.secret)}</span></div>
            <div class="muted" style="word-break:break-all;font-size:.75rem;margin-bottom:10px;">${esc(data.otpauthUri)}</div>
            <button class="btn btn-ghost btn-sm" id="regen2faBtn" type="button" onclick="begin2faEnroll(true)">↻ Regenerate Enrollment Key</button>
          </div>
        </div>
        <div id="enroll2faErr" style="display:none;background:rgba(231,76,60,.1);border:1px solid rgba(231,76,60,.35);color:var(--red);padding:9px 12px;border-radius:6px;margin-bottom:10px;font-size:.82rem;"></div>
        <div class="form-field" style="margin-bottom:12px;">
          <label for="confirm2faCode">Enter 6-Digit Verification Code</label>
          <input type="text" id="confirm2faCode" maxlength="6" inputmode="numeric" pattern="[0-9]{6}" autocomplete="one-time-code" placeholder="000000" class="mono" style="letter-spacing:4px;font-size:1.05rem;max-width:200px;" oninput="this.value=this.value.replace(/\\D/g,'').slice(0,6)" onkeydown="if(event.key==='Enter')confirm2faEnroll()"/>
        </div>
        <button class="btn btn-green btn-sm" id="verify2faEnrollBtn" type="button" onclick="confirm2faEnroll()">Verify &amp; Activate 2FA</button>
      </div>`;
    document.getElementById('confirm2faCode').focus();
    const startBtn = document.getElementById('start2faBtn');
    if (startBtn) startBtn.style.display = 'none';
    if (isRegenerate) toast('New enrollment key generated. Previous pending key invalidated.');
  } catch (e) {
    toast(e.message || 'Unable to start 2FA enrollment.', 'error');
    if (btn) { btn.disabled = false; btn.textContent = isRegenerate ? '↻ Regenerate Enrollment Key' : 'Enroll TOTP 2FA'; }
  }
}

function show2faEnrollError(msg) {
  const errEl = document.getElementById('enroll2faErr');
  if (errEl) {
    errEl.textContent = '⚠ ' + msg;
    errEl.style.display = 'block';
  }
  toast(msg, 'error');
}

async function confirm2faEnroll() {
  const input = document.getElementById('confirm2faCode');
  const btn = document.getElementById('verify2faEnrollBtn');
  const errEl = document.getElementById('enroll2faErr');
  if (errEl) errEl.style.display = 'none';

  const code = (input?.value || '').trim();
  if (!/^\d{6}$/.test(code)) {
    show2faEnrollError('Enter a valid 6-digit numerical verification code.');
    input?.focus();
    return;
  }

  if (btn) { btn.disabled = true; btn.textContent = 'Verifying...'; }
  try {
    const res = await api('/api/admin/security/2fa/confirm', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ code })
    });
    state.me.totpEnabled = true;
    updateAdminIdentityBox();
    toast('Two-factor authentication enabled!');
    openModal('Save Your One-Time Recovery Codes', `
      <p class="muted" style="margin-bottom:12px;">2FA is now <strong>Enabled</strong>. Store these one-time recovery codes securely:</p>
      <div class="mono" style="background:var(--dark);padding:14px;border-radius:8px;display:grid;grid-template-columns:1fr 1fr;gap:8px;">
        ${(res.recoveryCodes || []).map(c => `<div>${esc(c)}</div>`).join('')}
      </div>
      <button class="btn btn-gold" style="margin-top:14px;" onclick="closeModal();renderSecurity()">Done</button>
    `);
    renderSecurity().catch(() => {});
  } catch (e) {
    show2faEnrollError(e.message || 'Verification code is invalid or expired.');
    if (btn) { btn.disabled = false; btn.textContent = 'Verify & Activate 2FA'; }
  }
}

async function disable2fa() {
  try {
    await api('/api/admin/security/2fa/disable', { method: 'POST' });
    state.me.totpEnabled = false;
    updateAdminIdentityBox();
    toast('2FA disabled.');
    renderSecurity();
  } catch (e) {
    toast(e.message || 'Unable to disable 2FA.', 'error');
  }
}

async function changeAdminPw() {
  try {
    await api('/api/admin/security/change-password', {
      method:'POST', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({ currentPassword: document.getElementById('secCurPw').value, newPassword: document.getElementById('secNewPw').value })
    });
    toast('Password updated.');
    document.getElementById('secCurPw').value = '';
    document.getElementById('secNewPw').value = '';
  } catch (e) {
    toast(e.message || 'Password update failed.', 'error');
  }
}

function openNewAdminModal() {
  openModal('Create Administrator Account', `
    <div class="form-field"><label>Username</label><input type="text" id="newAdmUser" autocomplete="off"/></div>
    <div class="form-field"><label>Display Name</label><input type="text" id="newAdmName" autocomplete="off"/></div>
    <div class="form-field"><label>Role</label><select id="newAdmRole"><option value="ADMIN">ADMIN (Full Access)</option><option value="READ_ONLY_ADMIN">READ_ONLY_ADMIN</option></select></div>
    <div class="form-field"><label>Password (12–128 chars)</label><input type="password" id="newAdmPw" autocomplete="new-password"/></div>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" onclick="createAdminAccount(this)">Create Account</button>
    </div>
  `);
}

async function createAdminAccount(btn) {
  await runAction(btn, 'Creating...', async () => {
    await api('/api/admin/security/admins', {
      method:'POST', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({
        username: document.getElementById('newAdmUser').value.trim(),
        displayName: document.getElementById('newAdmName').value.trim(),
        role: document.getElementById('newAdmRole').value,
        password: document.getElementById('newAdmPw').value
      })
    });
    closeModal(); toast('Administrator created.'); await renderSecurity();
  });
}

// ── 11. SETTINGS ──
async function renderSettings() {
  const s = await api('/api/admin/settings');
  const el = document.getElementById('tab-settings');
  el.innerHTML = `
    <div class="panel" style="max-width:680px;">
      <div class="panel-title" style="margin-bottom:14px;">Platform &amp; Security Settings</div>
      <div class="form-field"><label>Portal Title</label><input type="text" id="setTitle" value="${esc(s['portal.title'] || '')}"/></div>
      <div class="form-grid">
        <div class="form-field"><label>Max Failed Admin Logins</label><input type="number" id="setMaxFail" min="3" max="20" value="${esc(s['security.max_failed_attempts'] || '5')}"/></div>
        <div class="form-field"><label>Lockout Duration (Minutes)</label><input type="number" id="setLockMin" min="1" max="120" value="${esc(s['security.lockout_minutes'] || '15')}"/></div>
      </div>
      ${isWriteAdmin() ? '<button class="btn btn-gold" style="margin-top:10px;" onclick="saveSettings(this)">Save Settings</button>' : ''}
    </div>`;
}

async function saveSettings(btn) {
  await runAction(btn, 'Saving...', async () => {
    await api('/api/admin/settings', {
      method:'PUT', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({
        'portal.title': document.getElementById('setTitle').value.trim(),
        'security.max_failed_attempts': document.getElementById('setMaxFail').value,
        'security.lockout_minutes': document.getElementById('setLockMin').value
      })
    });
    toast('Settings saved.');
  });
}

async function signOut() {
  try { await api('/api/admin/auth/logout', { method: 'POST' }); } catch {}
  location.replace('admin-login.html');
}

// ── 5B. ELECTORAL ROLL MANAGEMENT ──
async function renderElectoralRoll() {
  const el = document.getElementById('tab-electoral-roll');
  const cur = selectedElection();
  if (!cur) {
    el.innerHTML = '<div class="panel"><div class="panel-title">No Election Selected</div><p class="muted">Create an election first to manage its electoral roll.</p></div>';
    return;
  }
  const eid = cur.electionId;
  const q = document.getElementById('erSearch')?.value.trim() || '';
  const st = document.getElementById('erStatus')?.value || '';
  const p = new URLSearchParams({ page: state.electorPage, size: 20 });
  if (q) p.set('q', q);
  if (st) p.set('status', st);

  const data = await api(`/api/admin/elections/${eid}/electors?` + p.toString());
  const canWrite = isWriteAdmin();
  const locked = !!data.locked;
  const rows = data.items || [];

  el.innerHTML = `
    ${cur.rollReviewRequired ? `
      <div class="panel" style="border-color:rgba(230,126,34,.5);background:rgba(230,126,34,.08);margin-bottom:16px;">
        <div style="display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap;">
          <div>
            <strong style="color:var(--orange);">Historical Electoral Roll Review Required</strong>
            <div class="muted" style="margin-top:4px;">This pre-existing election uses legacy registered-voter eligibility until an administrator reviews its electoral roll.</div>
          </div>
          ${canWrite ? `<button class="btn btn-gold btn-sm" onclick="markElectoralRollReviewed(${eid},this)">Mark Roll Reviewed</button>` : ''}
        </div>
      </div>` : ''}

    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Electoral Roll — #${eid} ${esc(cur.title)}</div>
          <div class="panel-sub">Synthetic demonstration data only. Approved electors: <strong>${data.approvedCount || 0}</strong> · Status: <span class="chip ${statusChipClass(cur.status)}">${esc(cur.status)}</span> ${locked ? '· <span style="color:var(--orange);">Locked (Polling Started)</span>' : ''}</div>
        </div>
        <div style="display:flex;gap:8px;flex-wrap:wrap;">
          <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/electoral-roll.csv?electionId=${eid}','electoral-roll-${eid}.csv',this)">📄 Download Roll CSV</button>
          ${canWrite && !locked ? `
            <button class="btn btn-ghost btn-sm" onclick="openAssignVotersModal(${eid},this)">Assign Existing Voters</button>
            <button class="btn btn-ghost btn-sm" onclick="openElectorCsvModal(${eid})">Bulk CSV Import</button>
            <button class="btn btn-gold btn-sm" onclick="openElectorModal(${eid},null)">+ Add Elector</button>
          ` : ''}
        </div>
      </div>

      <div class="toolbar">
        <input type="text" id="erSearch" value="${esc(q)}" autocomplete="off" placeholder="Search name, Voter ID, Aadhaar..." onkeydown="if(event.key==='Enter'){state.electorPage=0;renderElectoralRoll();}"/>
        <select id="erStatus" onchange="state.electorPage=0;renderElectoralRoll()">
          <option value="" ${st===''?'selected':''}>All Approval Statuses</option>
          <option value="APPROVED" ${st==='APPROVED'?'selected':''}>APPROVED</option>
          <option value="PENDING" ${st==='PENDING'?'selected':''}>PENDING</option>
          <option value="REJECTED" ${st==='REJECTED'?'selected':''}>REJECTED</option>
          <option value="REVOKED" ${st==='REVOKED'?'selected':''}>REVOKED</option>
        </select>
        <button class="btn btn-ghost btn-sm" onclick="state.electorPage=0;renderElectoralRoll()">Filter</button>
      </div>

      <div class="table-wrap">
        <table>
          <thead><tr><th>Name</th><th>Voter ID</th><th>Masked Aadhaar</th><th>Masked Phone</th><th>DOB / Gender</th><th>Approval</th><th>Authorized By</th><th>Actions</th></tr></thead>
          <tbody>
            ${rows.map(r => {
              const chipCls = r.approvalStatus==='APPROVED'?'chip-green':(r.approvalStatus==='PENDING'?'chip-blue':'chip-red');
              return `<tr>
                <td><strong>${esc(r.fullName)}</strong></td>
                <td class="mono">${esc(r.voterId)}</td>
                <td class="mono">${esc(r.aadharMasked)}</td>
                <td class="mono">${esc(r.phoneMasked)}</td>
                <td class="muted">${esc(r.dob)} · ${esc(r.gender)}</td>
                <td><span class="chip ${chipCls}">${esc(r.approvalStatus)}</span></td>
                <td class="muted">${esc(r.approvedByUsername || '—')}</td>
                <td style="display:flex;gap:6px;flex-wrap:wrap;">
                  ${canWrite && !locked ? `
                    <button class="btn btn-ghost btn-sm" onclick="openElectorModal(${eid},${r.electorId})">Edit</button>
                    ${r.approvalStatus!=='APPROVED'?`<button class="btn btn-green btn-sm" onclick="setElectorStatus(${r.electorId},'APPROVED',this)">Approve</button>`:''}
                    ${r.approvalStatus!=='REJECTED'?`<button class="btn btn-danger btn-sm" onclick="setElectorStatus(${r.electorId},'REJECTED',this)">Reject</button>`:''}
                    ${r.approvalStatus==='APPROVED'?`<button class="btn btn-ghost btn-sm" onclick="setElectorStatus(${r.electorId},'REVOKED',this)">Revoke</button>`:''}
                  ` : '<span class="muted">Locked / Read-only</span>'}
                </td>
              </tr>`;
            }).join('') || '<tr><td colspan="8" class="muted">No electors enrolled for this election yet.</td></tr>'}
          </tbody>
        </table>
      </div>

      <div style="display:flex;justify-content:space-between;align-items:center;margin-top:14px;">
        <span class="muted">Page ${(data.page || 0) + 1} of ${Math.max(1, data.totalPages || 1)} (${data.totalElements || 0} total)</span>
        <div style="display:flex;gap:8px;">
          <button class="btn btn-ghost btn-sm" ${(data.page||0)<=0?'disabled':''} onclick="state.electorPage--;renderElectoralRoll()">Prev</button>
          <button class="btn btn-ghost btn-sm" ${(data.page||0)+1>=(data.totalPages||1)?'disabled':''} onclick="state.electorPage++;renderElectoralRoll()">Next</button>
        </div>
      </div>
    </div>`;

  window._electorsCache = new Map(rows.map(x => [x.electorId, x]));
}

function openElectorModal(electionId, electorId) {
  const r = electorId && window._electorsCache ? (window._electorsCache.get(electorId) || {}) : {};
  openModal(electorId ? 'Edit Elector #' + electorId : 'Add New Elector (Synthetic Data Only)', `
    <p class="muted" style="margin-bottom:12px;">Synthetic demonstration records only. Do not enter real Aadhaar numbers. No default password is created.</p>
    <div class="form-field"><label>Full Name</label><input type="text" id="elcName" value="${esc(r.fullName || '')}"/></div>
    <div class="form-grid">
      <div class="form-field"><label>Voter ID</label><input type="text" id="elcVoterId" value="${esc(r.voterId || '')}"/></div>
      <div class="form-field"><label>Synthetic 12-Digit Aadhaar</label><input type="text" id="elcAadhar" maxlength="12" placeholder="${electorId ? 'Leave blank to keep existing' : '12 digits'}" value=""/></div>
    </div>
    <div class="form-grid">
      <div class="form-field"><label>Synthetic 10-Digit Phone</label><input type="text" id="elcPhone" maxlength="10" placeholder="${electorId ? 'Leave blank to keep existing' : '10 digits'}" value=""/></div>
      <div class="form-field"><label>Date of Birth</label><input type="date" id="elcDob" value="${esc(r.dob || '2000-01-01')}"/></div>
    </div>
    <div class="form-grid">
      <div class="form-field"><label>Gender</label><select id="elcGender"><option value="Male" ${r.gender==='Male'?'selected':''}>Male</option><option value="Female" ${r.gender==='Female'?'selected':''}>Female</option><option value="Other" ${r.gender==='Other'?'selected':''}>Other</option></select></div>
      <div class="form-field"><label>Approval Status</label><select id="elcStatus"><option value="APPROVED" ${r.approvalStatus!=='PENDING'?'selected':''}>APPROVED</option><option value="PENDING" ${r.approvalStatus==='PENDING'?'selected':''}>PENDING</option><option value="REJECTED" ${r.approvalStatus==='REJECTED'?'selected':''}>REJECTED</option><option value="REVOKED" ${r.approvalStatus==='REVOKED'?'selected':''}>REVOKED</option></select></div>
    </div>
    <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
      <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
      <button class="btn btn-gold" onclick="saveElector(${electionId},${electorId||'null'},this)">Save Elector</button>
    </div>
  `);
}

async function saveElector(electionId, electorId, btn) {
  await runAction(btn, 'Saving...', async () => {
    const body = {
      fullName: document.getElementById('elcName').value.trim(),
      voterId: document.getElementById('elcVoterId').value.trim(),
      aadharId: document.getElementById('elcAadhar').value.trim(),
      phone: document.getElementById('elcPhone').value.trim(),
      dob: document.getElementById('elcDob').value,
      gender: document.getElementById('elcGender').value,
      approvalStatus: document.getElementById('elcStatus').value
    };
    await api(electorId ? `/api/admin/electors/${electorId}` : `/api/admin/elections/${electionId}/electors`, {
      method: electorId ? 'PUT' : 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    closeModal();
    toast(electorId ? 'Elector updated.' : 'Elector added.');
    await renderElectoralRoll();
  });
}

async function setElectorStatus(electorId, status, btn) {
  await runAction(btn, 'Updating...', async () => {
    await api(`/api/admin/electors/${electorId}/status`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ status })
    });
    toast(`Elector ${status.toLowerCase()}.`);
    await renderElectoralRoll();
  });
}

async function markElectoralRollReviewed(electionId, btn) {
  await runAction(btn, 'Confirming...', async () => {
    await api(`/api/admin/elections/${electionId}/electors/mark-reviewed`, { method: 'POST' });
    toast('Electoral roll marked as reviewed.');
    await loadElections();
    await renderElectoralRoll();
  });
}

async function openAssignVotersModal(electionId, btn) {
  await runAction(btn, 'Loading...', async () => {
    const voters = await api('/api/admin/voters?size=100');
    const list = voters.content || [];
    openModal('Assign Registered Voters to Election #' + electionId, `
      <p class="muted" style="margin-bottom:10px;">Select registered voters to enroll as APPROVED electors for this election.</p>
      <div style="max-height:300px;overflow-y:auto;border:1px solid var(--border);border-radius:8px;padding:8px;">
        ${list.map(v => `
          <label style="display:flex;align-items:center;gap:8px;padding:6px 4px;border-bottom:1px solid rgba(255,255,255,.04);cursor:pointer;">
            <input type="checkbox" class="assign-voter-cb" value="${v.userId}"/>
            <span><strong>${esc(v.fullName)}</strong> <span class="mono muted">(${esc(v.voterId)})</span></span>
          </label>`).join('') || '<p class="muted">No registered voters found.</p>'}
      </div>
      <div style="display:flex;justify-content:flex-end;gap:10px;margin-top:14px;">
        <button class="btn btn-ghost" onclick="closeModal()">Cancel</button>
        <button class="btn btn-gold" onclick="confirmAssignVoters(${electionId},this)">Assign Selected</button>
      </div>
    `);
  });
}

async function confirmAssignVoters(electionId, btn) {
  const userIds = [...document.querySelectorAll('.assign-voter-cb:checked')].map(cb => Number(cb.value));
  if (!userIds.length) return toast('Select at least one voter.', 'error');
  await runAction(btn, 'Assigning...', async () => {
    const res = await api(`/api/admin/elections/${electionId}/electors/assign`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ userIds, approvalStatus: 'APPROVED' })
    });
    closeModal();
    toast(`Enrolled ${res.added} voter(s).`);
    await renderElectoralRoll();
  });
}

function openElectorCsvModal(electionId) {
  openModal('Bulk Elector CSV Import', `
    <p class="muted" style="margin-bottom:10px;">Format: <code>fullName,voterId,aadharId,dob,gender,phone,approvalStatus</code> (synthetic data only).</p>
    <textarea id="electorCsvText" rows="7" placeholder="fullName,voterId,aadharId,dob,gender,phone,approvalStatus&#10;Aarav Mehta,ELX001,910000000001,2000-05-12,Male,9811000001,APPROVED"></textarea>
    <div style="display:flex;gap:8px;margin-top:10px;">
      <button class="btn btn-ghost btn-sm" onclick="previewElectorCsv(${electionId},this)">Preview &amp; Validate</button>
    </div>
    <div id="electorCsvPreview" style="margin-top:12px;"></div>
  `);
}

async function previewElectorCsv(electionId, btn) {
  const csv = document.getElementById('electorCsvText').value;
  await runAction(btn, 'Validating...', async () => {
    const res = await api(`/api/admin/elections/${electionId}/electors/csv/preview`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ csv })
    });
    const validRows = res.validRows || [];
    const errors = res.errors || [];
    window._electorCsvValidRows = validRows;
    const box = document.getElementById('electorCsvPreview');
    box.innerHTML = `
      <div class="muted" style="margin-bottom:8px;">Valid: <strong>${validRows.length}</strong> · Errors: <strong>${errors.length}</strong></div>
      ${errors.length ? `<div style="color:var(--red);font-size:.82rem;margin-bottom:8px;">${errors.map(e => `Row ${e.row}: ${esc(e.error)}`).join('<br/>')}</div>` : ''}
      ${validRows.length ? `<button class="btn btn-gold btn-sm" onclick="confirmElectorCsv(${electionId},this)">Confirm Import (${validRows.length})</button>` : ''}`;
  });
}

async function confirmElectorCsv(electionId, btn) {
  await runAction(btn, 'Importing...', async () => {
    const res = await api(`/api/admin/elections/${electionId}/electors/csv/confirm`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ rows: window._electorCsvValidRows || [] })
    });
    closeModal();
    toast(`Imported ${res.imported} elector(s).`);
    await renderElectoralRoll();
  });
}

// ── 10B. ARCHIVED ELECTIONS ──
async function renderArchived() {
  const el = document.getElementById('tab-archived');
  const [list, cancelledList] = await Promise.all([
    api('/api/admin/archived'),
    api('/api/admin/cancelled')
  ]);
  el.innerHTML = `
    <div class="panel">
      <div class="panel-head">
        <div>
          <div class="panel-title">Archived Elections — Historical Read-Only Console</div>
          <div class="panel-sub">Archived elections are hidden from voter-facing listings while remaining accessible to administrators for historical reporting and audit review.</div>
        </div>
        <span class="chip chip-muted">${list.length} Archived</span>
      </div>
      <div class="table-wrap">
        <table>
          <thead><tr><th>ID</th><th>Election Title</th><th>Mode</th><th>Closes At</th><th>Actions</th></tr></thead>
          <tbody>
            ${list.map(e => `
              <tr>
                <td class="mono">#${e.electionId}</td>
                <td><strong>${esc(e.title)}</strong></td>
                <td><span class="chip ${e.votingMode==='OPEN_BALLOT_DEMO'?'chip-blue':'chip-muted'}">${esc(e.votingMode||'SECRET_BALLOT')}</span></td>
                <td class="mono" style="font-size:.78rem;">${esc(formatDateTime(e.closesAt))}</td>
                <td style="display:flex;gap:8px;flex-wrap:wrap;">
                  <button class="btn btn-gold btn-sm" onclick="viewArchivedConsolidated(${e.electionId},this)">View Historical Record</button>
                  <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/result-analysis.pdf?electionId=${e.electionId}','result-analysis-${e.electionId}.pdf',this)">📕 Analysis PDF</button>
                  <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/consolidated.xlsx?electionId=${e.electionId}','consolidated-report-${e.electionId}.xlsx',this)">📗 Consolidated Excel</button>
                  <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/consolidated.pdf?electionId=${e.electionId}','consolidated-report-${e.electionId}.pdf',this)">📕 Consolidated PDF</button>
                </td>
              </tr>`).join('') || '<tr><td colspan="5" class="muted">No archived elections yet.</td></tr>'}
          </tbody>
        </table>
      </div>
    </div>

    <div class="panel" style="margin-top:18px;">
      <div class="panel-head">
        <div>
          <div class="panel-title">Cancelled Elections — Read-Only Records</div>
          <div class="panel-sub">CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED. Preserved configuration, electoral roll, participation records, and audit history.</div>
        </div>
        <span class="chip chip-red">${cancelledList.length} Cancelled</span>
      </div>
      <div class="table-wrap">
        <table>
          <thead><tr><th>ID</th><th>Election</th><th>Original Schedule</th><th>Cancelled At (IST)</th><th>Cancelled By</th><th>Reason</th><th>Eligible</th><th>Votes Recorded</th><th>Actions</th></tr></thead>
          <tbody>
            ${cancelledList.map(row => {
              const e = row.election;
              return `
              <tr>
                <td class="mono">#${e.electionId}</td>
                <td><strong>${esc(e.title)}</strong> <span class="chip chip-red" style="font-size:.66rem;margin-left:4px;">CANCELLED</span></td>
                <td class="mono" style="font-size:.75rem;">${esc(formatDateTime(e.opensAt))} → ${esc(formatDateTime(e.closesAt))}</td>
                <td class="mono" style="font-size:.75rem;">${esc(formatDateTime(e.cancelledAt))}</td>
                <td>${esc(e.cancelledByUsername || '—')}</td>
                <td class="muted" style="max-width:220px;">${esc(e.cancellationReason || '—')}</td>
                <td class="mono">${row.eligibleElectors ?? 0}</td>
                <td class="mono">${row.ballotsRecorded ?? 0}</td>
                <td style="display:flex;gap:8px;flex-wrap:wrap;">
                  <button class="btn btn-ghost btn-sm" onclick="viewCancelledConsolidated(${e.electionId},this)">View Cancelled Record</button>
                  <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/cancellation.csv?electionId=${e.electionId}','cancellation-report-${e.electionId}.csv',this)">📄 CSV</button>
                  <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/cancellation.xlsx?electionId=${e.electionId}','cancellation-report-${e.electionId}.xlsx',this)">📗 Excel</button>
                  <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/cancellation.pdf?electionId=${e.electionId}','cancellation-report-${e.electionId}.pdf',this)">📕 Cancellation PDF</button>
                </td>
              </tr>`;
            }).join('') || '<tr><td colspan="9" class="muted">No cancelled elections recorded.</td></tr>'}
          </tbody>
        </table>
      </div>
    </div>
    <div id="archivedDetailBox"></div>`;
}

async function viewCancelledConsolidated(electionId, btn) {
  await runAction(btn, 'Loading...', async () => {
    const d = await api(`/api/admin/cancelled/${electionId}/consolidated`);
    const box = document.getElementById('archivedDetailBox');
    const e = d.election;
    const s = d.summary || {};
    const cands = (d.candidates && d.candidates.items) || [];
    const rollItems = (d.roll && d.roll.items) || [];
    const logs = d.auditHistory || [];
    box.innerHTML = `
      <div class="panel" style="margin-top:18px;">
        <div class="panel-head">
          <div>
            <div class="panel-title">Cancelled Election Record — #${e.electionId} ${esc(e.title)}</div>
            <div class="panel-sub">CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED · Previous Status: ${esc(e.previousStatus || '—')}</div>
          </div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;">
            <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/cancellation.csv?electionId=${e.electionId}','cancellation-report-${e.electionId}.csv',this)">📄 Cancellation CSV</button>
            <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/cancellation.xlsx?electionId=${e.electionId}','cancellation-report-${e.electionId}.xlsx',this)">📗 Cancellation Excel</button>
            <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/cancellation.pdf?electionId=${e.electionId}','cancellation-report-${e.electionId}.pdf',this)">📕 Cancellation Summary PDF</button>
          </div>
        </div>
        <div style="padding:12px 16px;border-radius:10px;border:1px solid rgba(239,68,68,.4);background:rgba(239,68,68,.08);color:#fca5a5;margin-bottom:14px;">
          <strong>CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED.</strong> Cancelled on ${esc(formatDateTime(e.cancelledAt))} by <strong>${esc(e.cancelledByUsername || '—')}</strong>. Reason: ${esc(e.cancellationReason || '—')}
        </div>
        <div class="kpi-grid" style="margin-bottom:16px;">
          <div class="kpi-card"><div class="kpi-label">Eligible Electors</div><div class="kpi-val">${s.eligibleElectors ?? 0}</div></div>
          <div class="kpi-card"><div class="kpi-label">Votes Before Cancel</div><div class="kpi-val">${s.ballotsRecorded ?? 0}</div></div>
          <div class="kpi-card"><div class="kpi-label">Candidates Configured</div><div class="kpi-val">${cands.length}</div></div>
          <div class="kpi-card"><div class="kpi-label">Status</div><div class="kpi-val" style="font-size:1.1rem;color:#ef4444;">CANCELLED</div></div>
        </div>
        <div class="panel-title" style="font-size:.95rem;margin-bottom:8px;">Configured Candidates (${cands.length})</div>
        <div class="table-wrap" style="margin-bottom:16px;">
          <table><thead><tr><th>Name</th><th>Party</th><th>Symbol</th><th>Status</th></tr></thead>
          <tbody>${cands.map(c => `<tr><td><strong>${esc(c.name)}</strong></td><td>${esc(c.party)}</td><td>${esc(c.symbolName || 'Unassigned')}</td><td><span class="chip chip-muted">${c.active ? 'ACTIVE' : 'INACTIVE'}</span></td></tr>`).join('') || '<tr><td colspan="4" class="muted">No candidates configured.</td></tr>'}</tbody></table>
        </div>
        <div class="panel-title" style="font-size:.95rem;margin-bottom:8px;">Electoral Roll (${rollItems.length} records)</div>
        <div class="table-wrap" style="margin-bottom:16px;">
          <table><thead><tr><th>Name</th><th>Voter ID</th><th>Masked Aadhaar</th><th>Approval</th><th>Authorized By</th></tr></thead>
          <tbody>${rollItems.slice(0,25).map(x => `<tr><td>${esc(x.fullName)}</td><td class="mono">${esc(x.voterId)}</td><td class="mono">${esc(x.aadharMasked)}</td><td><span class="chip chip-muted">${esc(x.approvalStatus)}</span></td><td class="muted">${esc(x.approvedByUsername||'—')}</td></tr>`).join('') || '<tr><td colspan="5" class="muted">No electoral roll records.</td></tr>'}</tbody></table>
        </div>
        <div class="panel-title" style="font-size:.95rem;margin-bottom:8px;">Audit History (${logs.length} events)</div>
        <div class="table-wrap">
          <table><thead><tr><th>Time</th><th>Actor</th><th>Action</th><th>Summary</th></tr></thead>
          <tbody>${logs.slice(0,20).map(l => `<tr><td class="mono" style="font-size:.75rem;">${esc(formatDateTime(l.createdAt))}</td><td>${esc(l.actorUsername)}</td><td class="mono">${esc(l.action || l.actionType || '—')}</td><td class="muted">${esc(l.summary)}</td></tr>`).join('') || '<tr><td colspan="4" class="muted">No audit entries.</td></tr>'}</tbody></table>
        </div>
      </div>`;
  });
}

async function viewArchivedConsolidated(electionId, btn) {
  await runAction(btn, 'Loading...', async () => {
    const d = await api(`/api/admin/archived/${electionId}/consolidated`);
    const box = document.getElementById('archivedDetailBox');
    const r = d.results || {};
    const cands = r.candidates || [];
    const logs = d.auditHistory || [];
    const rollItems = (d.roll && d.roll.items) || [];
    const pubs = d.publications || [];
    const latestPub = pubs[0] || null;
    box.innerHTML = `
      <div class="panel">
        <div class="panel-head">
          <div>
            <div class="panel-title">Historical Archive — #${d.election.electionId} ${esc(d.election.title)}</div>
            <div class="panel-sub">${esc(d.election.description || '')}</div>
          </div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;">
            <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/electoral-roll.csv?electionId=${electionId}','archived-roll-${electionId}.csv',this)">📄 Roll CSV</button>
            <button class="btn btn-ghost btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/result-analysis.csv?electionId=${electionId}','result-analysis-${electionId}.csv',this)">📊 Analysis CSV</button>
            <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/consolidated.xlsx?electionId=${electionId}','consolidated-report-${electionId}.xlsx',this)">📗 Consolidated Excel</button>
            <button class="btn btn-gold btn-sm" onclick="downloadFileWithFeedback('/api/admin/reports/consolidated.pdf?electionId=${electionId}','consolidated-report-${electionId}.pdf',this)">📕 Consolidated PDF</button>
          </div>
        </div>
        <div class="kpi-grid" style="margin-bottom:16px;">
          <div class="kpi-card"><div class="kpi-label">Eligible / Enrolled</div><div class="kpi-val">${r.eligibleVoters ?? 0}</div></div>
          <div class="kpi-card"><div class="kpi-label">Total Valid Ballots</div><div class="kpi-val">${r.totalValidBallots ?? 0}</div></div>
          <div class="kpi-card"><div class="kpi-label">Turnout</div><div class="kpi-val">${r.turnoutPercentage ?? 0}%</div></div>
          <div class="kpi-card"><div class="kpi-label">Outcome</div><div class="kpi-val" style="font-size:1.15rem;">${r.tie ? 'TIE' : (r.winner ? esc(r.winner.name) : 'NO WINNER')}</div></div>
        </div>
        ${latestPub?.generatedStatement ? `<div style="padding:12px 16px;border-radius:10px;border:1px solid rgba(201,168,76,.3);background:rgba(201,168,76,.06);margin-bottom:16px;"><strong>Official Declaration:</strong> ${esc(latestPub.generatedStatement)}</div>` : ''}
        <div class="table-wrap" style="margin-bottom:16px;">
          <table><thead><tr><th>Rank</th><th>Candidate</th><th>Party</th><th>Symbol</th><th>Votes</th><th>Share %</th>${d.election.votingMode==='OPEN_BALLOT_DEMO'?'<th>Demo Voters</th>':''}</tr></thead>
          <tbody>${cands.map(c => `<tr><td class="mono">#${c.rank}</td><td><strong>${esc(c.name)}</strong></td><td>${esc(c.party)}</td><td>${esc(c.symbolName||'—')}</td><td class="mono">${c.votes}</td><td class="mono">${c.percentage}%</td>${d.election.votingMode==='OPEN_BALLOT_DEMO'?`<td><button class="btn btn-ghost btn-sm" onclick="openCandidateVotersModal(${electionId},${c.candidateId},false,this)">View Voters</button></td>`:''}</tr>`).join('') || '<tr><td colspan="6" class="muted">No candidate results.</td></tr>'}</tbody></table>
        </div>
        <div class="panel-title" style="font-size:.95rem;margin-bottom:8px;">Electoral Roll (${rollItems.length} records)</div>
        <div class="table-wrap" style="margin-bottom:16px;">
          <table><thead><tr><th>Name</th><th>Voter ID</th><th>Masked Aadhaar</th><th>Approval</th><th>Authorized By</th></tr></thead>
          <tbody>${rollItems.slice(0,25).map(x => `<tr><td>${esc(x.fullName)}</td><td class="mono">${esc(x.voterId)}</td><td class="mono">${esc(x.aadharMasked)}</td><td><span class="chip chip-muted">${esc(x.approvalStatus)}</span></td><td class="muted">${esc(x.approvedByUsername||'—')}</td></tr>`).join('') || '<tr><td colspan="5" class="muted">No electoral roll records (legacy/unverified).</td></tr>'}</tbody></table>
        </div>
        <div class="panel-title" style="font-size:.95rem;margin-bottom:8px;">Audit History (${logs.length} events)</div>
        <div class="table-wrap">
          <table><thead><tr><th>Time</th><th>Actor</th><th>Action</th><th>Summary</th></tr></thead>
          <tbody>${logs.slice(0,20).map(l => `<tr><td class="mono" style="font-size:.75rem;">${esc(formatDateTime(l.createdAt))}</td><td>${esc(l.actorUsername)}</td><td class="mono">${esc(l.action || l.actionType || '—')}</td><td class="muted">${esc(l.summary)}</td></tr>`).join('') || '<tr><td colspan="4" class="muted">No audit entries for this election.</td></tr>'}</tbody></table>
        </div>
      </div>`;
  });
}

bootstrap();
