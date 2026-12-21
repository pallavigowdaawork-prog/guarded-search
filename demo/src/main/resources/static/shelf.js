const SAMPLES = ['What raises are planned this cycle?', 'How do I deploy on a Friday?',
  'How much do we spend on cloud hosting?', 'When is the office closed?'];
const GOOD_DISTANCE = 0.75;
const $ = id => document.getElementById(id);
const cap = text => text[0].toUpperCase() + text.slice(1);
const make = (tag, className, text) => {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
};

let people = {};
let state = { as: 'all', q: SAMPLES[0] };
let latest = 0;

async function api(path, params) {
  let response;
  try {
    response = await fetch(path + '?' + new URLSearchParams(params));
  } catch {
    throw new Error('The demo server did not answer. Check that it is running, then try again.');
  }
  const body = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(body.error || 'The server said ' + response.status + '.');
  return body;
}

function readUrl() {
  const params = new URLSearchParams(location.search);
  const as = params.get('as');
  state = { as: as === 'all' || as in people ? as : 'all', q: params.get('q') || SAMPLES[0] };
}

function go(change) {
  Object.assign(state, change);
  history.pushState(null, '', '?' + new URLSearchParams(state));
  syncControls();
  update();
}

function buildControls() {
  for (const name of [...Object.keys(people), 'all']) {
    const label = make('label', 'person');
    const input = make('input');
    input.type = 'radio';
    input.name = 'person';
    input.value = name;
    input.onchange = () => go({ as: name });
    label.append(input, make('span', '', name === 'all' ? 'All three' : cap(name)));
    $('people').append(label);
  }
  for (const sample of SAMPLES) {
    const button = make('button', '', sample);
    button.type = 'button';
    button.onclick = () => go({ q: sample });
    $('samples').append(button);
  }
  $('ask').onsubmit = event => {
    event.preventDefault();
    const q = $('question').value.trim();
    if (q) go({ q });
  };
}

function syncControls() {
  document.querySelector(`input[name=person][value=${state.as}]`).checked = true;
  $('question').value = state.q;
  document.querySelector('label[for=question]').textContent = state.as === 'all' ? 'ask' : 'asks';
}

function bookNode(book) {
  const item = make('li', 'book');
  item.dataset.group = book.group;
  item.dataset.id = book.id;
  const front = make('a', 'front');
  front.append(make('span', 'title', book.title));
  const flip = make('div', 'flip');
  flip.append(front, make('div', 'back'));
  item.append(flip);
  return item;
}

function shelfNode(books, compact) {
  const shelf = make('ul', compact ? 'shelf compact' : 'shelf');
  books.forEach(book => shelf.append(bookNode(book)));
  return shelf;
}

/** Only the classes change when the person changes, so books visibly turn and tilt instead of being redrawn. */
function paintShelf(shelf, books, good, name, linked) {
  const rank = new Map();
  good.forEach(hit => rank.has(hit.documentId) || rank.set(hit.documentId, rank.size + 1));
  for (const book of books) {
    const item = shelf.querySelector(`[data-id="${book.id}"]`);
    const place = rank.get(book.id);
    item.classList.toggle('turned', !book.readable);
    item.classList.toggle('hit', !!place);
    item.querySelector('.rank')?.remove();
    const front = item.querySelector('.front');
    if (book.readable) front.removeAttribute('aria-hidden');
    else front.setAttribute('aria-hidden', 'true');
    if (place) {
      item.append(make('b', 'rank', place));
    }
    if (place && linked) front.href = '#r-' + book.id;
    else front.removeAttribute('href');
    item.setAttribute('aria-label', book.readable
      ? `${book.title}, shared with ${book.sharedWith}` + (place ? `, answer ${place}` : '')
      : `A page ${cap(name)} cannot read, turned to the wall`);
  }
}

function buildLegend(books) {
  if ($('legend').firstChild) return;
  for (const group of new Set(books.map(book => book.group))) {
    const item = make('li');
    item.dataset.group = group;
    item.append(make('i'), group === 'personal' ? 'one person only' : group);
    $('legend').append(item);
  }
}

const split = hits => [hits.filter(hit => hit.distance <= GOOD_DISTANCE), hits.filter(hit => hit.distance > GOOD_DISTANCE)];

function resultNode(hit, short) {
  const item = make('li');
  item.id = 'r-' + hit.documentId;
  item.dataset.group = hit.group;
  const why = make('p', 'why', hit.reason);
  const passage = make('p', 'passage', hit.passage.replace(/^#[^\n]*\n/, '').trim());
  const how = make('details');
  how.append(make('summary', '', 'How close?'), `Distance ${hit.distance.toFixed(2)}. Smaller is closer; the search ranks by it.`);
  item.append(make('h3', '', hit.title), why, passage, how);
  if (short) passage.textContent = passage.textContent.slice(0, 140) + (passage.textContent.length > 140 ? '…' : '');
  return item;
}

function renderResults(answer, name) {
  const [good, weak] = split(answer.hits);
  const body = $('results-body');
  body.replaceChildren(make('p', 'status', `${cap(name)} asked: “${state.q}”`));
  if (!good.length) {
    body.append(make('p', 'weak-line', `No page ${cap(name)} can read answers this well.`));
  } else {
    const list = make('ol', 'cols');
    good.forEach(hit => list.append(resultNode(hit)));
    body.append(list);
  }
  if (weak.length) {
    body.append(make('p', 'weak-line', good.length ? 'The rest are weak matches, not answers:' : 'The closest pages are listed below, but they are not answers:'));
    const list = make('ul', 'cols weaker');
    weak.forEach(hit => list.append(resultNode(hit)));
    body.append(list);
  }
  const lost = answer.hits.length - answer.filteredAfterwards;
  const note = make('p', 'afterwards');
  note.append(make('strong', '', 'Demo only. '), `A search that took the nearest passages of everything and filtered afterwards would have kept ${answer.filteredAfterwards} of these ${answer.hits.length}`,
    lost ? ` and lost ${lost}.` : '.', ' The library never does this, and a real application must not show this number.');
  body.append(note);
}

function renderError(error) {
  const retry = make('button', '', 'Try again');
  retry.type = 'button';
  retry.onclick = update;
  $('results-body').replaceChildren(make('p', 'weak-line', error.message), retry);
}

const shelfData = name => Promise.all([api('/api/demo/shelf', { as: name }), api('/api/search', { as: name, q: state.q, limit: 5 })]);

async function update() {
  const mine = ++latest;
  $('results-body').replaceChildren(make('p', 'status', 'Searching…'));
  try {
    if (state.as === 'all') await renderAll(mine);
    else await renderOne(mine);
  } catch (error) {
    if (mine !== latest) return;
    $('shelves').replaceChildren(); // it may still be the previous person's
    renderError(error);
  }
}

async function renderOne(mine) {
  const [books, answer] = await shelfData(state.as);
  if (mine !== latest) return;
  buildLegend(books);
  let shelf = $('shelves').querySelector('.shelf:not(.compact)');
  if (!shelf || $('shelves').children.length !== 1) {
    shelf = shelfNode(books, false);
    $('shelves').replaceChildren(wrap(shelf));
  }
  paintShelf(shelf, books, split(answer.hits)[0], state.as, true);
  renderResults(answer, state.as);
}

async function renderAll(mine) {
  const names = Object.keys(people);
  const data = await Promise.all(names.map(shelfData));
  if (mine !== latest) return;
  buildLegend(data[0][0]);
  $('shelves').replaceChildren(...names.map((name, i) => {
    const [books, answer] = data[i];
    const shelf = shelfNode(books, true);
    paintShelf(shelf, books, split(answer.hits)[0], name);
    const titles = split(answer.hits)[0].map(hit => hit.title);
    const glance = titles.length ? 'Answers: ' + titles.join('; ') : 'No page answers this well.';
    return wrap(shelf, cap(name), people[name].groups.join(', '), glance);
  }));
  $('results-body').replaceChildren(make('p', 'status', `The question was: “${state.q}”. Choose one person for the full passages.`));
}

function wrap(shelf, name, groups, glance) {
  const section = make('section', 'shelf-wrap');
  if (name) {
    const heading = make('h2', '', name);
    heading.append(make('small', '', 'groups: ' + groups), make('b', '', glance));
    section.append(heading);
  }
  section.append(shelf);
  return section;
}

// following a book to its passage also fires popstate; only a changed person or question searches again
addEventListener('popstate', () => {
  const before = JSON.stringify(state);
  readUrl();
  if (JSON.stringify(state) === before) return;
  syncControls();
  update();
});

(async () => {
  try {
    people = await api('/api/people', {});
  } catch (error) {
    renderError(error);
    return;
  }
  buildControls();
  readUrl();
  syncControls();
  update();
})();
