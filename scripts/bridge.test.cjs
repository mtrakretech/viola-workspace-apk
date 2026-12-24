const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/android-bridge.js'), 'utf8');

function load(android = {}) {
  const clicks = [];
  const window = { ViolaAndroid: android, localStorage: {}, addEventListener() {} };
  const context = vm.createContext({ window, navigator: {}, document: { addEventListener(type, run) { if (type === 'click') clicks.push(run); } }, location: { origin: 'https://workspace.violakrd.com' } });
  vm.runInContext(source, context);
  return { window, context, click: target => clicks.forEach(run => run({ target })) };
}

test('tab requests call Android once each and reinjection does not duplicate feedback', () => {
  let calls = 0;
  const { window, context } = load({ tabHaptic: () => { calls++; } });
  window.violaTabHaptic();
  vm.runInContext(source, context);
  window.violaTabHaptic();
  assert.equal(calls, 2);
});

test('old native interfaces and bridge failures do not break navigation', () => {
  const { window } = load();
  assert.doesNotThrow(() => window.violaTabHaptic());
  window.ViolaAndroid.tabHaptic = () => { throw new Error('Unavailable'); };
  assert.doesNotThrow(() => window.violaTabHaptic());
});

test('ordinary browsers do not acquire a native haptic bridge', () => {
  const { window } = load(null);
  assert.equal(window.violaTabHaptic, undefined);
});

test('only the Stories gallery input asks for the photo picker', () => {
  let asked = 0;
  const { click } = load({ openGalleryNext: () => { asked++; } });
  const input = (accept, inStory, change = {}) => ({ tagName: 'INPUT', type: 'file', accept, closest: selector => (selector === '.st-viewer' && inStory ? {} : null), ...change });
  ['image/*,video/*', 'image/*', 'video/*'].forEach(accept => click(input(accept, true)));
  assert.equal(asked, 3);
  click(input('image/*,video/*', false));   // an upload elsewhere
  click(input('audio/*,video/*', true));    // the sound of a story
  click(input('image/*', true, { type: 'text' }));
  assert.equal(asked, 3);
});

test('an older native side without the photo picker keeps the file menu', () => {
  const { click } = load({});
  assert.doesNotThrow(() => click({ tagName: 'INPUT', type: 'file', accept: 'image/*', closest: selector => (selector === '.st-viewer' ? {} : null) }));
});

test('reminder cards: the page gets a token, hands the list over and takes a tapped reminder once', async () => {
  const seen = [];
  let tapped = 'r7';
  const android = { pushAvailable: () => true, getPushToken: id => setImmediate(() => window.__violaAndroid.resolve(id, 'token')), showReminders: text => seen.push(text), clearReminders: () => seen.push('clear'), takeReminder: () => { const id = tapped; tapped = null; return id; } };
  const { window } = load(android);
  const reminders = window.violaReminders;
  assert.equal(await reminders.token(), 'token');
  reminders.show({ at: 1, cards: [] });
  await reminders.keep([]);
  assert.deepEqual(seen, ['{"at":1,"cards":[]}', 'clear']);
  assert.equal(reminders.opened, 'r7');
  assert.equal(reminders.opened, 'r7');
  reminders.opened = null;
  assert.equal(reminders.opened, null);
});

test('an app without reminder cards does not offer them', () => {
  assert.equal(load({}).window.violaReminders, undefined);
});
