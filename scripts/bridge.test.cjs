const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/android-bridge.js'), 'utf8');

function load(android = {}) {
  const window = { ViolaAndroid: android, localStorage: {}, addEventListener() {} };
  const context = vm.createContext({ window, navigator: {}, document: { addEventListener() {} }, location: { origin: 'https://workspace.violakrd.com' } });
  vm.runInContext(source, context);
  return { window, context };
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
