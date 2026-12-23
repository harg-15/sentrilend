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
// Dates belong to the lender in India, so a visitor in another time zone sees the same ones.
const INDIA = { timeZone: 'Asia/Kolkata' };
const serverTime = text => new Date(`${text.slice(0, 19)}${text.length > 10 ? '' : 'T00:00:00'}+05:30`);
const day = text => serverTime(text).toLocaleDateString('en-IN', { ...INDIA, day: 'numeric', month: 'short', year: 'numeric' });
const isoToday = () => new Date().toLocaleDateString('en-CA', INDIA); // yyyy-mm-dd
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
  if (!res.ok) throw Object.assign(new Error(body?.message || body?.error || `The server answered with error ${res.status}.`), { status: res.status });
  return body;
}

/** The server sends loans a page at a time; the search and the counts here need all of them. */
async function allLoans(filter = '') {
  const size = 200, loans = [];
  for (let page = 0; ; page++) {
    const part = await api(`/loans?page=${page}&size=${size}${filter}`);
    loans.push(...part);
    if (part.length < size) return loans;
  }
}

const problem = e => h('p', { class: 'message', role: 'alert' }, e.message);
const tierLabel = tier => h('span', { class: tier }, h('span', { class: 'dot' }), TIER_NAME[tier]);

/**
 * Engraved line patterns like the ones on banknotes and loan bonds: the same
 * wave drawn several times, shifted a little each time.
 */
function rosette() {
  const art = svg('svg', { class: 'rosette', viewBox: '-500 -500 1000 1000', 'aria-hidden': 'true' });
  const ring = (radius, swing, petals, lines, colour) => {
    for (let k = 0; k < lines; k++) {
      let d = '';
      for (let i = 0; i <= 720; i++) {
        const a = i * Math.PI / 360;
        const r = radius + swing * Math.sin(petals * a + k * 2 * Math.PI / lines) * (0.72 + 0.28 * Math.cos(petals / 2 * a));
        d += `${i ? 'L' : 'M'}${(r * Math.cos(a)).toFixed(1)} ${(r * Math.sin(a)).toFixed(1)}`;
      }
      art.append(svg('path', { d, fill: 'none', stroke: colour, 'stroke-width': 1.1 }));
    }
  };
  ring(455, 26, 48, 6, '#f2bd45');
  ring(335, 88, 16, 16, '#9fd1b9');
  ring(205, 58, 12, 12, '#f2bd45');
  ring(120, 24, 24, 5, '#9fd1b9');
  art.append(svg('text', { x: 0, y: 44, 'text-anchor': 'middle' }, '₹'));
  return art;
}

function ribbon() {
  const art = svg('svg', { class: 'ribbon', viewBox: '0 0 1000 300', preserveAspectRatio: 'xMaxYMid slice', 'aria-hidden': 'true' });
  for (let k = 0; k < 18; k++) {
    let d = '';
    for (let x = 0; x <= 1000; x += 5) {
      const y = 130 + 95 * Math.sin(x / 95 + k * Math.PI / 9) * Math.cos(x / 310 + k / 40);
      d += `${x ? 'L' : 'M'}${x} ${y.toFixed(1)}`;
    }
    art.append(svg('path', { d, fill: 'none', stroke: k % 3 ? '#9fd1b9' : '#f2bd45', 'stroke-width': 0.9 }));
  }
  return art;
}

/** The green band with the page's title, then its content. */
const page = (title, intro, ...content) => [
  h('div', { class: 'lead' }, ribbon(), h('h1', {}, title), h('p', {}, intro)),
  h('div', { class: 'wrap' }, content)];

function table(columns, rows, empty, onRow) {
  if (!rows.length) return h('p', { class: 'muted' }, empty);
  return h('div', { class: 'scroll' }, h('table', {},
    h('thead', {}, h('tr', {}, columns.map(c => h('th', { class: [c.num && 'num', c.extra && 'extra'].filter(Boolean).join(' ') || null, scope: 'col' }, c.name)))),
    h('tbody', {}, rows.map(r => h('tr', { class: onRow && 'go', onclick: onRow && (() => onRow(r)) },
      columns.map(c => h('td', { class: [c.num && 'num', c.wrap && 'wrapped', c.extra && 'extra'].filter(Boolean).join(' ') || null, 'data-label': c.name }, c.cell(r))))))));
}

// ---------- signing in ----------

async function signIn(username, password, errorBox) {
  errorBox.replaceChildren();
  view.querySelectorAll('button').forEach(b => { b.disabled = true; });
  const slow = setTimeout(() => errorBox.replaceChildren(h('p', { role: 'status' },
    'Waking the server up. It sleeps when nobody is using it, so this can take a minute.')), 2500);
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
  } finally {
    clearTimeout(slow);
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
  const demo = (name, title, detail) => h('button', { type: 'button', onclick: () => signIn(name, DEMO_PASSWORD, errors) },
    title, h('span', {}, detail));
  view.replaceChildren(h('div', { class: 'signin' }, rosette(),
    h('div', { class: 'copy' },
      h('strong', { class: 'brand' }, h('img', { src: '/favicon.svg', alt: '' }), 'SentriLend'),
      h('h1', {}, 'Spot bad loans early.'),
      h('p', {}, 'SentriLend scores every loan from how it is being repaid, warns the loan officer when one slips, and processes bulk payment files without counting a payment twice.'),
      h('div', { class: 'demo' },
        demo('demo_analyst', 'Explore as a risk analyst', 'See the loan book, scores and alerts'),
        demo('demo_officer', 'Process payments as a loan officer', 'Upload a file and watch it run')),
      errors,
      h('p', { class: 'small' }, 'This is a demo. All people and loans are made up.'),
      h('details', {}, h('summary', {}, 'Sign in with your own account'),
        h('form', { onsubmit: e => { e.preventDefault(); signIn(username.value, password.value, errors); } },
          h('label', {}, 'Username', username),
          h('label', {}, 'Password', password),
          h('button', { class: 'quiet' }, 'Sign in'))))));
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
  const map = h('div', { class: 'map fresh' });
  let drawnWidth = 0;
  new ResizeObserver(() => {
    const W = map.clientWidth, H = map.clientHeight;
    if (!sorted.length || W === drawnWidth) return;
    if (drawnWidth) map.classList.remove('fresh'); // animate the first drawing only
    drawnWidth = W;
    map.replaceChildren(...layout(sorted, { x: 0, y: 0, w: W, h: H }).map(({ loan: l, x, y, w, h: tall }, i) => {
      const label = `${l.borrowerName}, ${shortRupees(l.principal)}, ${TIER_NAME[l.riskTier]}, score ${l.healthScore}`;
      const fits = w > 84 && tall > 62;
      const roomy = w > 120 && tall > 115;
      return h('button', {
        type: 'button', class: `tile ${l.riskTier}`, title: label, 'aria-label': fits ? null : label,
        style: `left:${x}px;top:${y}px;width:${w - 5}px;height:${tall - 5}px;--i:${i}${fits ? '' : ';padding:0'}`, onclick: () => openLoan(l),
      }, fits ? [l.borrowerName, h('span', {}, shortRupees(l.principal)), roomy && h('b', {}, String(l.healthScore))] : null);
    }));
  }).observe(map);
  return h('div', {}, map,
    h('ul', { class: 'key' }, TIERS.map(t => h('li', {}, tierLabel(t), h('b', {}, String(loans.filter(l => l.riskTier === t).length)))),
      h('li', { class: 'hint' }, 'Bigger tile, bigger loan. The number is its health score.')));
}

function scoreRing(loan) {
  const circle = props => svg('circle', { cx: 60, cy: 60, r: 50, fill: 'none', 'stroke-width': 13, ...props });
  return svg('svg', { class: `ring ${loan.riskTier}`, viewBox: '0 0 120 120', role: 'img', 'aria-label': `Health score ${loan.healthScore} of 100` },
    circle({ stroke: '#e4eeea' }),
    circle({ style: 'stroke:var(--tier)', pathLength: 100, 'stroke-dasharray': `${loan.healthScore} 100`, transform: 'rotate(-90 60 60)' }),
    svg('text', { x: 60, y: 72, 'text-anchor': 'middle' }, String(loan.healthScore)));
}

async function openLoan(loan) {
  const body = h('div', {}, h('p', { class: 'muted' }, 'Loading the schedule…'));
  dialog.replaceChildren(
    h('div', { class: 'head' }, h('h2', { id: 'loan-title' }, loan.borrowerName),
      h('button', { class: 'quiet', type: 'button', onclick: () => dialog.close() }, 'Close')),
    h('div', { class: 'verdict' }, scoreRing(loan),
      h('div', {}, h('strong', {}, tierLabel(loan.riskTier)), h('p', { class: 'muted' }, 'Health score out of 100, from how the loan is being repaid.'))),
    h('dl', { class: 'facts' }, [
      ['Loan', `${TYPE_NAME[loan.loanType]}, ${shortRupees(loan.principal)}`],
      ['Interest', `${loan.interestRate}% a year`], ['Monthly installment', rupees(loan.emiAmount)],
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
      h('h2', {}, missed ? `${plural(missed, 'installment')} missed` : 'Every installment due so far is paid'),
      h('div', { class: 'strip', role: 'list' }, rows.map(i => {
        const label = `Installment ${i.installmentNumber}, due ${day(i.dueDate)}, ${rupees(i.totalAmount)}: ${text[kind(i)]}`;
        return h('div', { class: `cell ${kind(i)}`, role: 'listitem', title: label, 'aria-label': label }, String(i.installmentNumber));
      })),
      h('p', { class: 'muted' }, 'One box per monthly installment. Green is paid, red is missed, empty is not due yet.'));
  } catch (e) { body.replaceChildren(problem(e)); }
}

async function showLoans(show) {
  const loans = await allLoans();
  const list = h('div', {});
  const tier = h('select', { onchange: draw }, h('option', { value: '' }, 'All'), TIERS.map(t => h('option', { value: t }, TIER_NAME[t])));
  const name = h('input', { type: 'search', oninput: draw });
  function draw() {
    const rows = loans
      .filter(l => (!tier.value || l.riskTier === tier.value) && l.borrowerName.toLowerCase().includes(name.value.trim().toLowerCase()))
      .sort((a, b) => a.healthScore - b.healthScore);
    list.replaceChildren(table([
      { name: 'Borrower', cell: l => h('button', { class: 'link', type: 'button' }, l.borrowerName) }, // the row handles the click
      { name: 'Risk', cell: l => tierLabel(l.riskTier) },
      { name: 'Health score', cell: l => h('span', { class: `meter ${l.riskTier}` }, h('b', {}, String(l.healthScore)), h('i', { style: `--score:${l.healthScore}%` })) },
      { name: 'Type', cell: l => TYPE_NAME[l.loanType] },
      { name: 'Amount', num: true, cell: l => rupees(l.principal) },
      { name: 'Installment', num: true, extra: true, cell: l => rupees(l.emiAmount) },
      { name: 'Started', extra: true, cell: l => day(l.disbursementDate) },
    ], rows, 'No loans match. Clear the search or choose another risk level.', openLoan));
  }
  draw();
  show(...page('Loans', 'Lowest scores first. Select a loan to see its payment schedule.',
    h('div', { class: 'panel' }, h('div', { class: 'tools' }, h('label', {}, 'Risk', tier), h('label', {}, 'Borrower name', name)), list)));
}

// ---------- portfolio ----------

function trend(history) {
  const points = [...history].reverse();
  const W = window.innerWidth < 640 ? 340 : 640, H = 230, L = 34, R = 12, T = 12, B = 28;
  const values = points.map(p => p.avgHealthScore);
  const lo = Math.floor(Math.min(...values) / 5) * 5 - 5, hi = Math.min(100, Math.ceil(Math.max(...values) / 5) * 5);
  // Placed by date, not by position, so a night without a snapshot leaves a gap of the right size.
  const times = points.map(p => serverTime(p.snapshotDate).getTime());
  const span = times.at(-1) - times[0] || 1;
  const x = i => L + (times[i] - times[0]) / span * (W - L - R);
  const y = v => T + (hi - v) * (H - T - B) / (hi - lo);
  const last = points.length - 1;
  const number = h('b', {}), when = h('span', { class: 'muted' });
  const guide = svg('line', { y1: T, y2: H - B, stroke: '#93afa5' });
  const dot = svg('circle', { r: 6, fill: '#0d6b58', stroke: '#fff', 'stroke-width': 2.5 });
  const pick = i => {
    number.textContent = values[i].toFixed(1);
    when.textContent = `average on ${day(points[i].snapshotDate)}`;
    guide.setAttribute('x1', x(i)); guide.setAttribute('x2', x(i));
    dot.setAttribute('cx', x(i)); dot.setAttribute('cy', y(values[i]));
  };
  const chart = svg('svg', { class: 'trend', viewBox: `0 0 ${W} ${H}`, role: 'img',
    'aria-label': `Average health score, from ${values[0].toFixed(1)} on ${day(points[0].snapshotDate)} to ${values[last].toFixed(1)} on ${day(points[last].snapshotDate)}` });
  for (const v of [lo, (lo + hi) / 2, hi]) {
    chart.append(svg('line', { x1: L, x2: W - R, y1: y(v), y2: y(v), stroke: '#dbe7e1' }),
      svg('text', { x: L - 8, y: y(v) + 5, 'text-anchor': 'end' }, String(v)));
  }
  const line = values.map((v, i) => `${x(i)},${y(v)}`).join(' ');
  chart.append(
    svg('polygon', { points: `${x(0)},${H - B} ${line} ${x(last)},${H - B}`, fill: '#9fd1b9', 'fill-opacity': 0.35 }),
    svg('polyline', { points: line, fill: 'none', stroke: '#0d6b58', 'stroke-width': 3, 'stroke-linejoin': 'round', 'stroke-linecap': 'round' }),
    guide, dot,
    svg('text', { x: L, y: H - 6 }, day(points[0].snapshotDate)),
    svg('text', { x: W - R, y: H - 6, 'text-anchor': 'end' }, day(points[last].snapshotDate)));
  chart.addEventListener('pointermove', e => {
    const box = chart.getBoundingClientRect();
    const at = (e.clientX - box.left) / box.width * W;
    pick(points.reduce((best, _, i) => Math.abs(x(i) - at) < Math.abs(x(best) - at) ? i : best, 0));
  });
  chart.addEventListener('pointerleave', () => pick(last));
  pick(last);
  return h('div', {}, h('p', { class: 'now' }, number, when), chart);
}

async function showPortfolio(show) {
  const [latest, history, loans] = await Promise.all([
    api('/portfolio/latest').catch(e => { if (e.status === 404) return null; throw e; }), // no nightly run yet
    api('/portfolio/history'), allLoans('&status=ACTIVE')]);
  if (!latest || !loans.length) {
    show(...page('Nothing to show yet', 'The portfolio appears here after the first nightly run with active loans.'));
    return;
  }
  const types = [['Home', latest.homeLoansExposure], ['Vehicle', latest.vehicleLoansExposure], ['Personal', latest.personalLoansExposure]];
  const biggest = Math.max(...types.map(t => t[1]), 1);
  const bad = loans.filter(l => l.riskTier === 'NPA').length;
  show(...page(
    `${shortRupees(latest.totalExposure)} lent. ${bad === 0 ? 'No loans have' : bad === 1 ? 'One loan has' : `${bad}\u00a0loans have`} gone bad.`,
    `${plural(loans.length, 'active loan')}, scored on ${day(latest.snapshotDate)}. Select a tile to see its payments.`,
    book(loans),
    h('div', { class: 'split' },
      h('section', { class: 'panel' }, h('h2', {}, 'Health of the loan book'), trend(history)),
      h('section', { class: 'panel' }, h('h2', {}, 'Amount lent by loan type'),
        h('div', { class: 'bars' }, types.map(([name, amount]) => h('section', {},
          h('div', {}, h('span', {}, name), h('b', {}, shortRupees(amount))), h('i', { style: `width:${Math.max(1, amount / biggest * 100)}%` }))))))));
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
  show(...page(open ? plural(open, 'open alert') : 'No open alerts',
    'An alert is raised when a loan’s nightly score drops it into a worse risk level.', h('div', { class: 'panel' }, errors,
    table([
      { name: 'Borrower', cell: a => a.borrowerName },
      { name: 'Was', cell: a => tierLabel(a.previousTier) },
      { name: 'Now', cell: a => tierLabel(a.newTier) },
      { name: 'Raised', cell: a => day(a.alertDate) },
      { name: 'Status', cell: a => h('span', { class: `status ${a.status}` }, names[a.status]) },
      ...(editable ? [{ name: 'Action', cell: a => a.status === 'RESOLVED' ? '' : h('button', {
        class: 'quiet', type: 'button', onclick: () => move(a, a.status === 'OPEN' ? 'ACKNOWLEDGED' : 'RESOLVED'),
      }, a.status === 'OPEN' ? 'Start handling' : 'Mark resolved') }] : []),
    ], alerts, 'Nothing has slipped. New alerts appear here after the nightly scoring.'))));
}

// ---------- payments ----------

/** A realistic file: payments for real installments, one repeated line and two broken ones. */
async function sampleFile() {
  const loans = (await allLoans('&status=ACTIVE')).filter(l => l.riskTier === 'STANDARD').sort(() => Math.random() - 0.5).slice(0, 6);
  if (!loans.length) throw new Error('There are no active loans to make a sample from.');
  const schedules = await Promise.all(loans.map(l => api(`/loans/${l.id}/installments`)));
  const today = isoToday();
  const run = Date.now().toString(36);
  const lines = schedules.flat().filter(i => i.dueDate > today && i.totalAmount - i.totalPaid >= 100)
    .map((i, n) => `${run}-${n + 1},${i.id},100.00,${today}`);
  lines.push(lines[0], `${run}-x1,not-a-number,100.00,${today}`, `${run}-x2,999999999,100.00,${today}`);
  return new File(['externalTransactionId,installmentId,amountPaid,paymentDate\n' + lines.join('\n') + '\n'],
    `sample-${run}.csv`, { type: 'text/csv' });
}

async function showPayments(show, isCurrent) {
  const result = h('section', { class: 'panel', 'aria-live': 'polite', hidden: true });
  const recent = h('div', {});

  const drawRecent = async () => {
    const batches = await api('/settlements/batches');
    recent.replaceChildren(table([
      { name: 'File', cell: b => h('button', { class: 'link', type: 'button', onclick: () => follow(b.id).catch(e => result.replaceChildren(problem(e))) }, b.sourceFileName) },
      { name: 'Uploaded', cell: b => serverTime(b.createdAt).toLocaleString('en-IN', { ...INDIA, dateStyle: 'medium', timeStyle: 'short' }) },
      { name: 'Status', cell: b => STATUS_NAME[b.status].split(',')[0] },
      { name: 'Rows', num: true, extra: true, cell: b => b.totalRecords.toLocaleString('en-IN') },
      { name: 'Recorded', num: true, cell: b => b.processedCount.toLocaleString('en-IN') },
      { name: 'Already seen', num: true, cell: b => b.duplicateCount.toLocaleString('en-IN') },
      { name: 'Failed', num: true, cell: b => b.failedCount.toLocaleString('en-IN') },
    ], batches, 'No files yet. Upload one, or try the sample file.'));
  };

  let following = 0;
  async function follow(id, file) {
    const turn = ++following;
    result.hidden = false;
    result.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    let lost = 0;
    for (;;) {
      let b;
      try {
        b = await api(`/settlements/batch/${id}`);
        lost = 0;
      } catch (e) {
        // The file carries on after a restart, so keep asking for up to two minutes.
        if (!user || turn !== following || !isCurrent()) return;
        if ((e.status && e.status < 500) || ++lost > 40) throw e;
        result.replaceChildren(h('h2', {}, 'Lost contact with the server'), h('p', {}, 'Your file is saved. Reconnecting…'));
        await new Promise(r => setTimeout(r, 3000));
        continue;
      }
      if (turn !== following || !isCurrent()) return;
      const done = b.completedAt !== null;
      const known = b.processedCount + b.duplicateCount;
      const part = n => `width:${n / b.totalRecords * 100}%`;
      const failures = done && b.failedCount ? await api(`/settlements/batch/${id}/failures`) : [];
      if (turn !== following || !isCurrent()) return;
      result.replaceChildren(...[
        h('h2', {}, `${b.sourceFileName}: ${done && !known ? 'finished, every row failed' : STATUS_NAME[b.status].toLowerCase()}`),
        h('div', { class: 'progress', 'aria-hidden': 'true' }, h('i', { class: 'new', style: part(b.processedCount) }),
          h('i', { class: 'dup', style: part(b.duplicateCount) }), h('i', { class: 'bad', style: part(b.failedCount) })),
        h('div', { class: 'counts' }, [['new', b.processedCount, 'recorded'], ['dup', b.duplicateCount, 'already seen, skipped'], ['bad', b.failedCount, 'failed']]
          .map(([kind, n, label]) => h('div', {}, h('b', {}, n.toLocaleString('en-IN')), h('i', { class: kind }), label))),
        done && file && known > 0 && h('div', { class: 'row' }, h('button', { class: 'quiet', type: 'button', onclick: () => upload(file) }, 'Upload the same file again'),
          h('span', { class: 'muted' }, 'Every payment will be recognised and none counted twice.')),
        failures.length ? table([
          { name: 'Line', num: true, cell: f => String(f.rowNumber) },
          { name: 'Problem', wrap: true, cell: f => f.errorMessage || 'Unknown' },
          { name: 'Row in the file', wrap: true, cell: f => f.rawLine.slice(0, 80) }], failures, '') : null].filter(Boolean));
      if (done) { await drawRecent(); return; }
      await new Promise(r => setTimeout(r, 700));
    }
  }

  async function upload(file) {
    following++; // stop showing the previous file
    result.hidden = false;
    if (file.size > 2 * 1024 * 1024) {
      result.replaceChildren(problem(new Error(`${file.name} is larger than 2 MB. Split it into smaller files.`)));
      return;
    }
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
  const drop = h('div', { class: 'drop panel',
    ondragover: e => { e.preventDefault(); drop.classList.add('over'); },
    ondragleave: () => drop.classList.remove('over'),
    ondrop: e => { e.preventDefault(); drop.classList.remove('over'); if (e.dataTransfer.files[0]) upload(e.dataTransfer.files[0]); },
  }, svg('svg', { viewBox: '0 0 56 56', 'aria-hidden': 'true' },
    svg('path', { d: 'M10 4h25l11 11v37H10z', fill: '#9fd1b9' }), svg('path', { d: 'M35 4v11h11z', fill: '#0d6b58' }),
    svg('path', { d: 'M28 44V24m-9 9 9-9 9 9', fill: 'none', stroke: '#0b3b34', 'stroke-width': 4, 'stroke-linecap': 'round', 'stroke-linejoin': 'round' })),
  h('div', {}, h('strong', {}, 'Drop a CSV file here'), h('div', { class: 'muted' }, 'Columns: externalTransactionId, installmentId, amountPaid, paymentDate')),
  h('div', { class: 'row' }, h('button', { type: 'button', onclick: () => picker.click() }, 'Choose a file'), sample, picker));

  await drawRecent();
  show(...page('Payment files',
    'Upload the file a payment gateway or bank sends. Bad rows are listed and the rest still go through. If the server stops halfway, it carries on where it left off.',
    drop, result, h('section', { class: 'panel' }, h('h2', {}, 'Recent files'), recent)));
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
  const current = allowed.includes(location.hash.slice(1)) ? location.hash.slice(1) : allowed[0];
  document.getElementById('bar').hidden = false;
  document.getElementById('who').textContent = `${user.username} (${ROLE_NAME[user.role]})`;
  document.getElementById('nav').replaceChildren(...allowed.map(p =>
    h('a', { href: '#' + p, 'aria-current': p === current && 'page' }, PAGES[p].name)));
  const mine = ++visit;
  dialog.close();
  const isCurrent = () => mine === visit;
  const show = (...content) => { if (isCurrent()) view.replaceChildren(...content); };
  show(...page(PAGES[current].name, 'Loading…'));
  try { await PAGES[current].render(show, isCurrent); } catch (e) { show(...page(PAGES[current].name, 'This page couldn’t be loaded.', problem(e))); }
}

document.getElementById('signout').addEventListener('click', () => signOut());
dialog.addEventListener('click', e => { if (e.target === dialog) dialog.close(); });
window.addEventListener('hashchange', () => { view.focus(); route(); });
route();
