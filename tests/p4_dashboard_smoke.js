// Exercise the shipped P4 page against representative firmware API responses.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '..');
const iosPage = fs.readFileSync(path.join(root,
  'T2CANConfig/T2CANConfig/Resources/p4_dashboard.html'), 'utf8');
const androidPage = fs.readFileSync(path.join(root,
  'Android/T2CANConfig/app/src/main/assets/p4_dashboard.html'), 'utf8');
assert.equal(androidPage, iosPage, 'Both platforms must ship the same P4 page');

const elements = new Map();
function element(id) {
  if (!elements.has(id)) elements.set(id, {
    id, value: '', textContent: '', className: '', hidden: false, disabled: false,
    children: [], dataset: {}, replaceChildren(...children) { this.children = children; }
  });
  return elements.get(id);
}
const busButtons = [1, 2, 3].map(bus => ({dataset: {bus: String(bus)}}));
const document = {
  hidden: false,
  getElementById: element,
  querySelectorAll: selector => selector === '[data-bus]' ? busButtons : [],
  createElement: tag => ({tag, textContent: '', className: ''})
};

const state = {
  master: false, storage: false, recording: false, passwordRequired: false,
  masterError: false, busError: false
};
const calls = [];
const response = (status, body) => ({
  ok: status >= 200 && status < 300, status, json: async () => body
});
async function fetch(url, options = {}) {
  const full = new URL(url, 'http://local');
  const route = full.pathname, method = options.method || 'GET';
  calls.push(`${method} ${route}${full.search}`);
  if (route === '/api/profile/status') return response(200, {
    ok: true, setupMode: false, nvsError: false, profile: 4,
    profileName: 'Model 3 Highland', topology: 2,
    topologyName: 'BODY + CHASSIS + PARTY', turn: 2,
    // Logical CAN A/B names deliberately differ from physical 1/2 roles.
    canA: 'CHASSIS', canB: 'BODY', canExtra: 'PARTY'
  });
  if (route === '/api/profile/select') return response(200, {ok: true, rebooting: true});
  if (route === '/api/can/master') {
    if (method === 'POST') {
      if (state.masterError) return response(503, {error: 'save-failed'});
      state.master = full.searchParams.get('enabled') === '1';
      return response(200, {ok: true});
    }
    return response(200, {enabled: state.master, txHeld: !state.master});
  }
  if (route === '/api/can/live') return state.busError ?
    response(503, {error: 'bus-unavailable'}) : response(200, {ok: true, buses: [
      {physical: 1, role: 'BODY', online: true, rx: 10, tx: 0, busOff: 0},
      {physical: 2, role: 'CHASSIS', online: true, rx: 20, tx: 0, busOff: 0},
      {physical: 3, role: 'PARTY', online: false, rx: 0, tx: 0, busOff: 1}
    ]});
  if (route === '/api/can/frames') return response(200, {
    ok: true, physical: Number(full.searchParams.get('bus')), role: 'CHASSIS',
    frames: [{id: 0x3fd, dlc: 8, hex: '0102030405060708', ageMs: 12, count: 3}]
  });
  if (route === '/api/blackbox/status') return response(200, {
    enabled: state.recording, storage: state.storage, psram: true,
    capacity: 1024, armed: state.recording, saving: false,
    saveError: false, captures: 2, drops: 0
  });
  if (route === '/api/blackbox/storage/init') {
    assert.equal(full.searchParams.get('confirm'), 'INIT_BLACKBOX_STORAGE');
    state.storage = true; return response(200, {storage: true});
  }
  if (route === '/api/blackbox/enable') {
    state.recording = full.searchParams.get('enabled') === '1';
    return response(200, {enabled: state.recording});
  }
  if (route === '/api/blackbox/mark') return response(200, {enabled: true});
  if (route === '/api/blackbox/list') return response(200,
    [{slot: 0, summary: {reason: 'manual', frames: 42}}]);
  if (route === '/api/wifi/status') return response(200, {
    ok: true, ssid: 'P4-CAN-TEST', passwordRequired: state.passwordRequired,
    ip: '192.168.4.1', networkState: 'NOT_STARTED'
  });
  if (route === '/api/wifi/apply') {
    assert.equal(full.searchParams.get('ssid'), 'P4-CAN-TEST');
    state.passwordRequired = full.searchParams.has('password');
    return response(200, {ok: true, ssid: 'P4-CAN-TEST', reconnecting: false});
  }
  if (route === '/api/wifi/diagnostic/start') return response(200, {
    ok: true, ssid: 'P4-CAN-TEST', passwordRequired: state.passwordRequired,
    ip: '192.168.4.1', networkState: 'AP_READY'
  });
  throw new Error(`Unexpected API ${method} ${route}`);
}

const context = vm.createContext({
  window: {}, document, fetch, URL, URLSearchParams, TextEncoder,
  setInterval: () => 0, confirm: () => true, console
});
for (const match of iosPage.matchAll(/<script>([\s\S]*?)<\/script>/g)) {
  new vm.Script(match[1], {filename: 'p4_dashboard.html'}).runInContext(context);
}

(async () => {
  await context.refresh();
  assert.match(element('currentProfile').textContent, /Model 3 Highland/);
  assert.doesNotMatch(element('currentProfile').textContent, /1 路 CHASSIS/);
  assert.match(element('buses').children[0].textContent, /1 路 BODY/);
  assert.match(element('buses').children[1].textContent, /2 路 CHASSIS/);
  assert.match(element('buses').children[2].textContent, /3 路 PARTY/);
  assert.equal(element('storageInit').hidden, false);

  element('profile').value = '4'; element('turn').value = '2';
  await element('saveProfile').onclick();
  assert(calls.some(call => call.includes('/api/profile/select?profile=4&topology=2&turn=2')));
  await element('masterOn').onclick();
  assert.equal(state.master, true);
  assert.equal(element('masterState').textContent, '已开启');
  await busButtons[1].onclick();
  assert(calls.some(call => call === 'GET /api/can/frames?bus=2'));
  assert.match(element('frames').textContent, /3FD/);

  await element('storageInit').onclick();
  assert.equal(state.storage, true);
  await element('blackboxOn').onclick();
  assert.equal(state.recording, true);
  await element('mark').onclick();
  await element('list').onclick();
  assert.match(element('events').textContent, /manual/);

  element('wifiPassword').value = '12345678';
  await element('wifiSavePassword').onclick();
  assert.equal(state.passwordRequired, true);
  assert.equal(element('wifiPassword').value, '');
  await element('wifiStart').onclick();
  assert.match(element('wifiState').textContent, /需要密码/);
  await element('wifiOpen').onclick();
  assert.equal(state.passwordRequired, false);
  assert(calls.some(call => call.includes('/api/wifi/apply?ssid=P4-CAN-TEST&open=1')));

  state.masterError = true;
  await element('masterOff').onclick();
  assert.equal(element('message').textContent, 'save-failed');
  state.busError = true;
  await context.refresh();
  assert.equal(element('message').textContent, 'bus-unavailable');
  console.log('P4 dashboard API smoke passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
