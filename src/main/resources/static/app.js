// SentriLend's web page: plain JavaScript, no build step. It only calls the
// REST API, which enforces the roles; hiding a tab here is a convenience.

const TIERS = ['STANDARD', 'WATCH', 'STRESS', 'NPA'];
const TIER_NAME = { STANDARD: 'Healthy', WATCH: 'Watch', STRESS: 'Stressed', NPA: 'Non-performing' };
const TYPE_NAME = { HOME_LOAN: 'Home', VEHICLE_LOAN: 'Vehicle', PERSONAL_LOAN: 'Personal' };
const ROLE_NAME = { RISK_ANALYST: 'Risk analyst', LOAN_OFFICER: 'Loan officer', ADMIN: 'Admin' };
const STATUS_NAME = { RECEIVED: 'Queued', PROCESSING: 'Processing', COMPLETED: 'Finished', COMPLETED_WITH_ERRORS: 'Finished, some rows failed' };
const DEMO_PASSWORD = 'sentrilend-demo';

const view = document.getElementById('view');
const dialog = document.getElementById('loan');
let user = JSON.parse(sessionStorage.getItem('user') || 'null');
let visit = 0; // goes up on every page change, so slow replies for an old page are dropped

// ---------- helpers ----------

/** Builds an element. Text always goes in as text, never as HTML, so data can't inject markup. */
function h(tag, props = {}, ...children) {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (value === undefined || value === null || value === false) continue;
    if (key.startsWith('on')) el.addEventListener(key.slice(2), value);
    else if (key === 'style') el.style.cssText = value;
    else el.setAttribute(key, value === true ? '' : value);
  }
  el.append(...children.flat().filter(c => c !== null && c !== undefined && c !== false));
  return el;
}

function svg(tag, props, ...children) {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [key, value] of Object.entries(props)) el.setAttribute(key, value);
  el.append(...children);
  return el;
}

const rupees = n => '₹' + Number(n).toLocaleString('en-IN', { maximumFractionDigits: 0 });
function shortRupees(n) {
  if (n >= 1e7) return `₹${(n / 1e7).toFixed(2)} crore`;
  if (n >= 1e5) return `₹${(n / 1e5).toFixed(1)} lakh`;
  return rupees(n);
}
const day = d => new Date(d).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
const isoToday = () => new Date().toLocaleDateString('en-CA'); // yyyy-mm-dd, local time
const plural = (n, word) => `${n.toLocaleString('en-IN')} ${word}${n === 1 ? '' : 's'}`;
const can = (...roles) => roles.includes(user?.role);

async function api(path, options = {}) {
  const headers = { ...options.headers };
  if (user) headers.Authorization = `Bearer ${user.token}`;
  let res;
  try {
    res = await fetch('/api' + path, { ...options, headers });
  } catch {
    throw new Error('Can’t reach the server. Check your connection and try again.');
  }
  if (res.status === 401 && user) {
    signOut('Your session has ended. Sign in again.');
    throw new Error('Signed out');
  }
  const body = await res.json().catch(() => null);
  if (!res.ok) throw new Error(body?.message || body?.error || `The server answered with error ${res.status}.`);
  return body;
}

const problem = e => h('p', { class: 'message', role: 'alert' }, e.message);
const tierLabel = tier => h('span', { class: tier }, h('span', { class: 'dot' }), TIER_NAME[tier]);

function table(columns, rows, empty) {
  if (!rows.length) return h('p', { class: 'muted' }, empty);
  return h('div', { class: 'scroll' }, h('table', {},
    h('thead', {}, h('tr', {}, columns.map(c => h('th', { class: c.num && 'num', scope: 'col' }, c.name)))),
    h('tbody', {}, rows.map(r => h('tr', {}, columns.map(c => h('td', { class: c.num ? 'num' : c.wrap && 'wrap' }, c.cell(r))))))));
}

// ---------- signing in ----------

async function signIn(username, password, errorBox) {
  errorBox.replaceChildren();
  view.querySelectorAll('button').forEach(b => { b.disabled = true; });
  try {
    user = await api('/auth/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username, password }),
    });
    sessionStorage.setItem('user', JSON.stringify(user));
    location.hash = can('LOAN_OFFICER') ? '#payments' : '#portfolio';
    route();
  } catch (e) {
    errorBox.replaceChildren(problem(e));
    view.querySelectorAll('button').forEach(b => { b.disabled = false; });
  }
}

function signOut(message) {
  user = null;
  sessionStorage.removeItem('user');
  dialog.close();
  showSignIn(message);
}

function showSignIn(message) {
  visit++;
  document.getElementById('bar').hidden = true;
  const errors = h('div', {}, message ? h('p', { class: 'message', role: 'status' }, message) : null);
  const username = h('input', { name: 'username', autocomplete: 'username', required: true });
  const password = h('input', { name: 'password', type: 'password', autocomplete: 'current-password', required: true });
  view.replaceChildren(h('div', { class: 'signin' },
    h('div', {},
      h('h1', {}, 'See which loans are going bad before they do.'),
      h('p', {}, 'SentriLend scores every loan from how it is being repaid, warns the loan officer when one slips, and processes bulk payment files without ever counting a payment twice.'),
      h('div', { class: 'specimen', 'aria-hidden': 'true' },
        [['STANDARD', 9], ['STANDARD', 6], ['STANDARD', 7], ['STANDARD', 4], ['WATCH', 5], ['STRESS', 3], ['NPA', 4]]
          .map(([tier, size]) => h('div', { class: `tile ${tier}`, style: `flex-grow:${size}` }))),
      h('div', { class: 'demo' },
        h('h2', {}, 'Try the demo'),
        h('button', { type: 'button', onclick: () => signIn('demo_analyst', DEMO_PASSWORD, errors) }, 'Explore as a risk analyst'),
        h('button', { type: 'button', onclick: () => signIn('demo_officer', DEMO_PASSWORD, errors) }, 'Process payments as a loan officer'),
        h('p', { class: 'muted' }, 'All people and loans in the demo are made up.'))),
    h('form', { onsubmit: e => { e.preventDefault(); signIn(username.value, password.value, errors); } },
      h('h2', {}, 'Sign in'), errors,
      h('label', {}, 'Username', username),
      h('label', {}, 'Password', password),
      h('button', {}, 'Sign in'))));
}

// ---------- loans ----------

/**
 * Treemap: gives each loan a rectangle whose area matches its amount. Splits
 * the list into two halves of similar value, cuts the box to match along its
 * longer side, and repeats inside each half. Order is kept.
 */
function layout(loans, box, out = []) {
  if (loans.length === 1) { out.push({ loan: loans[0], ...box }); return out; }
  const total = loans.reduce((sum, l) => sum + l.principal, 0);
  let cut = 1, first = loans[0].principal;
  while (cut < loans.length - 1 && first + loans[cut].principal / 2 < total / 2) first += loans[cut++].principal;
  const share = first / total;
  const wide = box.w >= box.h;
  layout(loans.slice(0, cut), { ...box, [wide ? 'w' : 'h']: (wide ? box.w : box.h) * share }, out);
  return layout(loans.slice(cut), wide
    ? { ...box, x: box.x + box.w * share, w: box.w * (1 - share) }
    : { ...box, y: box.y + box.h * share, h: box.h * (1 - share) }, out);
}

function book(loans) {
  const sorted = [...loans].sort((a, b) =>
    TIERS.indexOf(b.riskTier) - TIERS.indexOf(a.riskTier) || b.principal - a.principal);
  const map = h('div', { class: 'map' });
  let drawnWidth = 0;
  new ResizeObserver(() => {
    const W = map.clientWidth, H = map.clientHeight;
    if (!sorted.length || W === drawnWidth) return;
    drawnWidth = W;
    map.replaceChildren(...layout(sorted, { x: 0, y: 0, w: W, h: H }).map(({ loan: l, x, y, w, h: tall }) => {
      const label = `${l.borrowerName}, ${shortRupees(l.principal)}, ${TIER_NAME[l.riskTier]}, score ${l.healthScore}`;
      const fits = w > 84 && tall > 46;
      return h('button', {
        type: 'button', class: `tile ${l.riskTier}`, title: label, 'aria-label': label,
        style: `left:${x}px;top:${y}px;width:${w - 3}px;height:${tall - 3}px`, onclick: () => openLoan(l),
      }, fits ? [l.borrowerName, h('span', {}, shortRupees(l.principal))] : null);
    }));
  }).observe(map);
  return h('div', {}, map,
    h('ul', { class: 'key' }, TIERS.map(t => h('li', {}, tierLabel(t), ` ${loans.filter(l => l.riskTier === t).length}`))));
}

async function openLoan(loan) {
  const body = h('div', {}, h('p', { class: 'muted' }, 'Loading the schedule…'));
  dialog.replaceChildren(
    h('div', { class: 'head' }, h('h2', { id: 'loan-title' }, loan.borrowerName),
      h('button', { class: 'quiet', type: 'button', onclick: () => dialog.close() }, 'Close')),
    h('dl', { class: 'facts' }, [
      ['Health score', `${loan.healthScore} of 100`], ['Risk', tierLabel(loan.riskTier)],
      ['Loan', `${TYPE_NAME[loan.loanType]}, ${shortRupees(loan.principal)}`],
      ['Interest', `${loan.interestRate}% a year`], ['Monthly instalment', rupees(loan.emiAmount)],
      ['Started', day(loan.disbursementDate)],
    ].map(([k, v]) => h('div', {}, h('dt', {}, k), h('dd', {}, v)))),
    body);
  dialog.showModal();
  try {
    const rows = await api(`/loans/${loan.id}/installments`);
    const today = isoToday();
    const kind = i => i.status === 'PAID' ? 'paid' : i.dueDate < today ? 'missed' : i.totalPaid > 0 ? 'part' : '';
    const text = { paid: 'paid', missed: 'missed', part: 'partly paid', '': 'not due yet' };
    const missed = rows.filter(i => kind(i) === 'missed').length;
    body.replaceChildren(
      h('h2', {}, missed ? `${plural(missed, 'instalment')} missed` : 'Every instalment due so far is paid'),
      h('div', { class: 'strip', role: 'list' }, rows.map(i => {
        const label = `Instalment ${i.installmentNumber}, due ${day(i.dueDate)}, ${rupees(i.totalAmount)}: ${text[kind(i)]}`;
        return h('div', { class: `cell ${kind(i)}`, role: 'listitem', title: label, 'aria-label': label }, String(i.installmentNumber));
      })),
      h('p', { class: 'muted' }, 'One box per monthly instalment. Filled: paid. Red: missed. Empty: not due yet.'));
  } catch (e) { body.replaceChildren(problem(e)); }
}

async function showLoans(show) {
  const loans = await api('/loans');
  const list = h('div', {});
  const tier = h('select', { onchange: draw }, h('option', { value: '' }, 'All'), TIERS.map(t => h('option', { value: t }, TIER_NAME[t])));
  const name = h('input', { type: 'search', oninput: draw });
  function draw() {
    const rows = loans
      .filter(l => (!tier.value || l.riskTier === tier.value) && l.borrowerName.toLowerCase().includes(name.value.trim().toLowerCase()))
      .sort((a, b) => a.healthScore - b.healthScore);
    list.replaceChildren(table([
      { name: 'Borrower', cell: l => h('button', { class: 'quiet', type: 'button', onclick: () => openLoan(l) }, l.borrowerName) },
      { name: 'Risk', cell: l => tierLabel(l.riskTier) },
      { name: 'Score', num: true, cell: l => String(l.healthScore) },
      { name: 'Type', cell: l => TYPE_NAME[l.loanType] },
      { name: 'Amount', num: true, cell: l => rupees(l.principal) },
      { name: 'Instalment', num: true, cell: l => rupees(l.emiAmount) },
      { name: 'Started', cell: l => day(l.disbursementDate) },
    ], rows, 'No loans match. Clear the search or choose another risk level.'));
  }
  draw();
  show(h('h1', {}, 'Loans'), h('p', { class: 'muted' }, 'Lowest scores first. Open a borrower to see their payment schedule.'),
    h('div', { class: 'tools' }, h('label', {}, 'Risk', tier), h('label', {}, 'Borrower name', name)), list);
}

// ---------- portfolio ----------

function trend(history) {
  const points = [...history].reverse();
  const W = 520, H = 190, L = 34, R = 44, T = 14, B = 26;
  const values = points.map(p => p.avgHealthScore);
  const lo = Math.floor(Math.min(...values) / 5) * 5 - 5, hi = Math.min(100, Math.ceil(Math.max(...values) / 5) * 5);
  const x = i => L + i * (W - L - R) / Math.max(1, points.length - 1);
  const y = v => T + (hi - v) * (H - T - B) / (hi - lo);
  const last = points.length - 1;
  const chart = svg('svg', { class: 'trend', viewBox: `0 0 ${W} ${H}`, role: 'img',
    'aria-label': `Average health score, from ${values[0].toFixed(1)} on ${day(points[0].snapshotDate)} to ${values[last].toFixed(1)} on ${day(points[last].snapshotDate)}` });
  for (const v of [lo, (lo + hi) / 2, hi]) {
    chart.append(svg('line', { x1: L, x2: W - R, y1: y(v), y2: y(v), stroke: '#d9ddea' }),
      svg('text', { x: L - 6, y: y(v) + 4, 'text-anchor': 'end' }, String(v)));
  }
  chart.append(
    svg('polyline', { points: values.map((v, i) => `${x(i)},${y(v)}`).join(' '), fill: 'none', stroke: '#3a3f9e', 'stroke-width': 2.5, 'stroke-linejoin': 'round' }),
    svg('circle', { cx: x(last), cy: y(values[last]), r: 4, fill: '#3a3f9e' }),
    svg('text', { x: x(last) + 8, y: y(values[last]) + 4, style: 'font-weight:700;fill:#1b1f3b' }, values[last].toFixed(1)),
    svg('text', { x: L, y: H - 6 }, day(points[0].snapshotDate)),
    svg('text', { x: W - R, y: H - 6, 'text-anchor': 'end' }, day(points[last].snapshotDate)));
  points.forEach((p, i) => chart.append(svg('rect', { x: x(i) - 7, y: T, width: 14, height: H - T - B, fill: 'transparent' },
    svg('title', {}, `${day(p.snapshotDate)}: ${p.avgHealthScore.toFixed(1)}`))));
  return chart;
}

async function showPortfolio(show) {
  const [latest, history, loans] = await Promise.all([api('/portfolio/latest'), api('/portfolio/history'), api('/loans?status=ACTIVE')]);
  const types = [['Home', latest.homeLoansExposure], ['Vehicle', latest.vehicleLoansExposure], ['Personal', latest.personalLoansExposure]];
  const biggest = Math.max(...types.map(t => t[1]), 1);
  const bad = loans.filter(l => l.riskTier === 'NPA').length;
  show(
    h('h1', {}, `${shortRupees(latest.totalExposure)} lent across ${plural(loans.length, 'loan')}. ${bad === 0 ? 'None are' : bad === 1 ? 'One is' : bad + ' are'} non-performing.`),
    h('p', { class: 'muted' }, `Scores and totals from ${day(latest.snapshotDate)}. They are updated every night.`),
    h('section', {}, h('h2', {}, 'The loan book'),
      h('p', { class: 'muted' }, 'One tile per loan, sized by the amount lent, riskiest first. Select one to see its payments.'), book(loans)),
    h('div', { class: 'split' },
      h('section', {}, h('h2', {}, 'Average health score, last 30 days'), trend(history)),
      h('section', {}, h('h2', {}, 'Amount lent by loan type'),
        h('div', { class: 'bars' }, types.flatMap(([name, amount]) => [
          h('span', {}, name), h('i', { style: `width:${Math.max(1, amount / biggest * 100)}%` }), h('span', {}, shortRupees(amount))])))));
}

// ---------- alerts ----------

async function showAlerts(show) {
  const alerts = await api(can('LOAN_OFFICER') ? `/alerts/officer/${user.userId}` : '/alerts');
  const editable = can('LOAN_OFFICER', 'ADMIN');
  const order = ['OPEN', 'ACKNOWLEDGED', 'RESOLVED'];
  const names = { OPEN: 'Open', ACKNOWLEDGED: 'Being handled', RESOLVED: 'Resolved' };
  const errors = h('div', {});
  async function move(alert, status) {
    try {
      await api(`/alerts/${alert.id}/status`, { method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ status }) });
      route();
    } catch (e) { errors.replaceChildren(problem(e)); }
  }
  alerts.sort((a, b) => order.indexOf(a.status) - order.indexOf(b.status) || TIERS.indexOf(b.newTier) - TIERS.indexOf(a.newTier));
  const open = alerts.filter(a => a.status === 'OPEN').length;
  show(h('h1', {}, open ? `${plural(open, 'open alert')}` : 'No open alerts'),
    h('p', { class: 'muted' }, 'An alert is raised when a loan’s nightly score drops it into a worse risk level.'), errors,
    table([
      { name: 'Borrower', cell: a => a.borrowerName },
      { name: 'Was', cell: a => tierLabel(a.previousTier) },
      { name: 'Now', cell: a => tierLabel(a.newTier) },
      { name: 'Raised', cell: a => day(a.alertDate) },
      { name: 'Status', cell: a => names[a.status] },
      ...(editable ? [{ name: 'Action', cell: a => a.status === 'RESOLVED' ? '' : h('button', {
        class: 'quiet', type: 'button', onclick: () => move(a, a.status === 'OPEN' ? 'ACKNOWLEDGED' : 'RESOLVED'),
      }, a.status === 'OPEN' ? 'Start handling' : 'Mark resolved') }] : []),
    ], alerts, 'Nothing has slipped. New alerts appear here after the nightly scoring.'));
}

// ---------- payments ----------

/** A realistic file: payments for real instalments, one repeated line and two broken ones. */
async function sampleFile() {
  const loans = (await api('/loans?status=ACTIVE')).filter(l => l.riskTier === 'STANDARD').sort(() => Math.random() - 0.5).slice(0, 6);
  if (!loans.length) throw new Error('There are no active loans to make a sample from.');
  const schedules = await Promise.all(loans.map(l => api(`/loans/${l.id}/installments`)));
  const today = isoToday();
  const run = Date.now().toString(36);
  const lines = schedules.flat().filter(i => i.status !== 'PAID' && i.dueDate > today)
    .map((i, n) => `${run}-${n + 1},${i.id},100.00,${today}`);
  lines.push(lines[0], `${run}-x1,not-a-number,100.00,${today}`, `${run}-x2,999999999,100.00,${today}`);
  return new File(['externalTransactionId,installmentId,amountPaid,paymentDate\n' + lines.join('\n') + '\n'],
    `sample-${run}.csv`, { type: 'text/csv' });
}

async function showPayments(show, isCurrent) {
  const result = h('section', { 'aria-live': 'polite', hidden: true });
  const recent = h('div', {});

  const drawRecent = async () => {
    const batches = await api('/settlements/batches');
    recent.replaceChildren(table([
      { name: 'File', cell: b => h('button', { class: 'quiet', type: 'button', onclick: () => follow(b.id) }, b.sourceFileName) },
      { name: 'Uploaded', cell: b => new Date(b.createdAt).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' }) },
      { name: 'Status', cell: b => STATUS_NAME[b.status] },
      { name: 'Rows', num: true, cell: b => b.totalRecords.toLocaleString('en-IN') },
      { name: 'Recorded', num: true, cell: b => b.processedCount.toLocaleString('en-IN') },
      { name: 'Already seen', num: true, cell: b => b.duplicateCount.toLocaleString('en-IN') },
      { name: 'Failed', num: true, cell: b => b.failedCount.toLocaleString('en-IN') },
    ], batches, 'No files yet. Upload one, or try the sample file.'));
  };

  let following = 0;
  async function follow(id, file) {
    const turn = ++following;
    result.hidden = false;
    for (;;) {
      const b = await api(`/settlements/batch/${id}`);
      if (turn !== following || !isCurrent()) return;
      const done = b.completedAt !== null;
      const part = n => `width:${n / b.totalRecords * 100}%`;
      const failures = done && b.failedCount ? await api(`/settlements/batch/${id}/failures`) : [];
      if (turn !== following || !isCurrent()) return;
      result.replaceChildren(
        h('h2', {}, `${b.sourceFileName}: ${STATUS_NAME[b.status].toLowerCase()}`),
        h('div', { class: 'progress', 'aria-hidden': 'true' }, h('i', { class: 'new', style: part(b.processedCount) }),
          h('i', { class: 'dup', style: part(b.duplicateCount) }), h('i', { class: 'bad', style: part(b.failedCount) })),
        h('p', {}, `${plural(b.processedCount, 'payment')} recorded, ${b.duplicateCount} already seen and skipped, ${b.failedCount} failed, out of ${plural(b.totalRecords, 'row')}.`),
        done && file && h('p', {}, h('button', { class: 'quiet', type: 'button', onclick: () => upload(file) }, 'Upload the same file again'),
          h('span', { class: 'muted' }, ' Every payment will be recognised and none counted twice.')),
        failures.length ? table([
          { name: 'Line', num: true, cell: f => String(f.rowNumber) },
          { name: 'Problem', wrap: true, cell: f => f.errorMessage || 'Unknown' },
          { name: 'Row in the file', cell: f => f.rawLine.slice(0, 80) }], failures, '') : null);
      if (done) { await drawRecent(); return; }
      await new Promise(r => setTimeout(r, 700));
    }
  }

  async function upload(file) {
    result.hidden = false;
    result.replaceChildren(h('p', {}, `Uploading ${file.name}…`));
    try {
      const form = new FormData();
      form.append('file', file);
      const batch = await api('/settlements/batch', { method: 'POST', body: form });
      await follow(batch.id, file);
    } catch (e) { result.replaceChildren(problem(e)); }
  }

  const picker = h('input', { type: 'file', accept: '.csv,text/csv', hidden: true, onchange: () => { if (picker.files[0]) upload(picker.files[0]); picker.value = ''; } });
  const sample = h('button', { class: 'quiet', type: 'button', onclick: async () => {
    sample.disabled = true;
    try { await upload(await sampleFile()); } catch (e) { result.hidden = false; result.replaceChildren(problem(e)); }
    sample.disabled = false;
  } }, 'Try a sample file');
  const drop = h('div', { class: 'drop',
    ondragover: e => { e.preventDefault(); drop.classList.add('over'); },
    ondragleave: () => drop.classList.remove('over'),
    ondrop: e => { e.preventDefault(); drop.classList.remove('over'); if (e.dataTransfer.files[0]) upload(e.dataTransfer.files[0]); },
  }, h('div', {}, h('strong', {}, 'Drop a CSV file here'), h('div', { class: 'muted' }, 'Columns: externalTransactionId, installmentId, amountPaid, paymentDate')),
  h('div', { class: 'row' }, h('button', { type: 'button', onclick: () => picker.click() }, 'Choose a file'), sample, picker));

  await drawRecent();
  show(h('h1', {}, 'Payment files'),
    h('p', {}, 'Upload the file a payment gateway or bank sends. Bad rows are listed and the rest still go through. If the server stops halfway, it carries on where it left off.'),
    drop, result, h('section', {}, h('h2', {}, 'Recent files'), recent));
}

// ---------- navigation ----------

const PAGES = {
  portfolio: { name: 'Portfolio', roles: ['RISK_ANALYST', 'ADMIN'], render: showPortfolio },
  payments: { name: 'Payments', roles: ['LOAN_OFFICER', 'ADMIN'], render: showPayments },
  loans: { name: 'Loans', roles: ['RISK_ANALYST', 'LOAN_OFFICER', 'ADMIN'], render: showLoans },
  alerts: { name: 'Alerts', roles: ['RISK_ANALYST', 'LOAN_OFFICER', 'ADMIN'], render: showAlerts },
};

async function route() {
  if (!user) { showSignIn(); return; }
  const allowed = Object.keys(PAGES).filter(p => can(...PAGES[p].roles));
  const page = allowed.includes(location.hash.slice(1)) ? location.hash.slice(1) : allowed[0];
  document.getElementById('bar').hidden = false;
  document.getElementById('who').textContent = `${user.username} (${ROLE_NAME[user.role]})`;
  document.getElementById('nav').replaceChildren(...allowed.map(p =>
    h('a', { href: '#' + p, 'aria-current': p === page && 'page' }, PAGES[p].name)));
  const mine = ++visit;
  const isCurrent = () => mine === visit;
  const show = (...content) => { if (isCurrent()) view.replaceChildren(...content); };
  show(h('p', { class: 'muted' }, 'Loading…'));
  try { await PAGES[page].render(show, isCurrent); } catch (e) { show(problem(e)); }
}

document.getElementById('signout').addEventListener('click', () => signOut());
dialog.addEventListener('click', e => { if (e.target === dialog) dialog.close(); });
window.addEventListener('hashchange', () => { view.focus(); route(); });
route();
