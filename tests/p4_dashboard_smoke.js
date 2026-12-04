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
    children: [], dataset: {}, options:id === 'continuousApMethod' ?
      ['0','1','2','3'].map(value => ({value,disabled:false})) : [],
    append(...children) { this.children.push(...children); },
    replaceChildren(...children) { this.children = children; }
  });
  return elements.get(id);
}
const busButtons = [1, 2, 3].map(bus => ({dataset: {bus: String(bus)}}));
const document = {
  hidden: false,
  getElementById: element,
  querySelectorAll: selector => selector === '[data-bus]' ? busButtons : [],
  createElement: tag => ({tag, textContent: '', className: '', children: [],
    append(...children) { this.children.push(...children); }})
};

const state = {
  master: false, storage: false, recording: false, passwordRequired: false,
  masterError: false, busError: false, setupMode: false,
  features: {nag:false, fsd:false, r79:false, tlssc:false, blinker:false,
    dms:false, dnd:false, dcas:false, addw:false, shift:false,
    preheat:false, s3xy:false}, mux2Mode:0, mux2Profile:1, mux2Percent:10,
  mux2Conflict:false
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
    ok: true, setupMode: state.setupMode, nvsError: false, profile: 4,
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
    [{slot: 0, name: 'ev000007_manual', sequence: 7,
      summary: {reason: 'manual', frames: 42}}]);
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
  if (route === '/api/service-mode/stats') return response(200,
    {ok:true,replay331Enabled:state.replay331,canEnter:true});
  if (route === '/api/service-mode/331-replay') {
    state.replay331 = full.searchParams.get('enabled') === '1'; return response(200,{ok:true});
  }
  if (route === '/api/continuous-ap/config') {
    if (method === 'POST') {
      state.continuousAp = full.searchParams.get('enabled') === '1';
      state.continuousApMethod = Number(full.searchParams.get('method'));
      return response(200,{ok:true});
    }
    return response(200,{enabled:!!state.continuousAp,method:state.continuousApMethod||0,
      supported:true,stalkSupported:true,scrollSingleSupported:true,scrollDoubleSupported:true});
  }
  if (route === '/api/lab/auto-lane-change/stats') return response(200,
    {autoLaneChangeEnabled:!!state.autoLaneChange,autoLaneChangeTargetBus:state.autoLaneChangeBus||2});
  if (route === '/api/lab/auto-lane-change/update') {
    state.autoLaneChange = full.searchParams.get('enabled') === '1';
    state.autoLaneChangeBus = Number(full.searchParams.get('bus'));
    return response(200,{ok:true});
  }
  if (route.startsWith('/api/telemetry/')) {
    if (route === '/api/telemetry/charge-port') return response(200, {ok:true,profileSupported:false,seen:false});
    return response(200, {ok:true,buses:[{physical:1,role:'BODY',seen:true,ageMs:12}]});
  }
  const featureRoutes = {
    '/api/nag/config':['nag','enabled'], '/api/fsd/stats':['fsd','enabled'],
    '/api/r79/stats':['r79','hw3Enabled'], '/api/summon/stats':['tlssc','tlssc'],
    '/api/blinkA/stats':['blinker','enabled'],
    '/api/driver-monitoring/config':['dms','enabled'],
    '/api/emo-dnd/config':['dnd','enabled'],
    '/api/dcas-addw/stats':['dcas','dcas'],
    '/api/smartshift/stats':['shift','executionEnabled'],
    '/api/preheat/stats':['preheat','enabled'],
    '/api/s3xy/stats':['s3xy','bluetoothEnabled']
  };
  if (featureRoutes[route] && method === 'GET') {
    const [key, field] = featureRoutes[route];
    if (key === 'dcas') return response(200, {supported:true,
      dcas:state.features.dcas, addw:state.features.addw,
      mux2Mode:state.mux2Mode, profile:state.mux2Profile,
      percent:state.mux2Percent, mux2Conflict:state.mux2Conflict});
    return response(200, {[field]:state.features[key], supported:true,
      hw3Supported:true, profileSupported:true, values:0,
      apFirst:!!state.fsdApFirst,abortGuard:!!state.fsdAbortGuard,
      speedProfileOverride:!!state.fsdSpeedProfile,suspendDuringAp:false});
  }
  const updateRoutes = {
    '/api/nag/update':['nag','enabled'], '/api/fsd/update':['fsd','enabled'],
    '/api/r79/update':['r79','hw3Enabled'],
    '/api/driver-monitoring/config':['dms','enabled'],
    '/api/emo-dnd/config':['dnd','enabled'],
    '/api/dcas-addw/update':null,
    '/api/smartshift/update':['shift','enabled'],
    '/api/preheat/set':['preheat','enabled'],
    '/api/features/s3xy':['s3xy','enabled']
  };
  if (method === 'POST' && Object.hasOwn(updateRoutes, route)) {
    if (route === '/api/fsd/update') {
      assert.equal(full.searchParams.get('values'), '0');
      if (full.searchParams.has('apFirst')) {
        state.fsdApFirst = full.searchParams.get('apFirst') === '1';
        state.fsdAbortGuard = full.searchParams.get('abortGuard') === '1';
        state.fsdSpeedProfile = full.searchParams.get('speedProfileOverride') === '1';
      }
    }
    if (route === '/api/dcas-addw/update') {
      if (full.searchParams.has('dcas')) state.features.dcas = full.searchParams.get('dcas') === '1';
      if (full.searchParams.has('addw')) state.features.addw = full.searchParams.get('addw') === '1';
      if (full.searchParams.has('mux2Mode')) {
        state.mux2Mode = Number(full.searchParams.get('mux2Mode'));
        state.mux2Profile = Number(full.searchParams.get('profile'));
        state.mux2Percent = Number(full.searchParams.get('percent'));
      }
    } else {
      const [key, field] = updateRoutes[route];
      state.features[key] = full.searchParams.get(field) === '1';
    }
    return response(200, {ok:true});
  }
  if (method === 'POST' && route.startsWith('/api/summon/tlssc-')) {
    state.features.tlssc = route.endsWith('-enable'); return response(200,{ok:true});
  }
  if (method === 'POST' && route.startsWith('/api/blinkA/')) {
    state.features.blinker = route.endsWith('/enable'); return response(200,{ok:true});
  }
  throw new Error(`Unexpected API ${method} ${route}`);
}

const context = vm.createContext({
  window: {}, document, fetch, URL, URLSearchParams, TextEncoder,
  setInterval: () => 0, confirm: () => true, console
});
for (const match of iosPage.matchAll(/<script>([\s\S]*?)<\/script>/g)) {
  new vm.Script(match[1], {filename: 'p4_dashboard.html'}).runInContext(context);
}
const diagnosticDownloads = [];
context.window.__t2canDiagnosticDownload = (path, filename) => diagnosticDownloads.push({path,filename});

(async () => {
  await context.refresh();
  assert.match(element('currentProfile').textContent, /Model 3 Highland/);
  assert.doesNotMatch(element('currentProfile').textContent, /1 路 CHASSIS/);
  assert.match(element('buses').children[0].textContent, /1 路 BODY/);
  assert.match(element('buses').children[1].textContent, /2 路 CHASSIS/);
  assert.match(element('buses').children[2].textContent, /3 路 PARTY/);
  assert.equal(element('storageInit').hidden, false);
  assert.equal(element('featureControls').hidden, false);

  await element('loadFeatures').onclick();
  assert.equal(element('replay331').hidden, false);
  await element('toggle331').onclick();
  assert.equal(state.replay331, true);
  element('continuousApMethod').value = '2';
  await element('toggleContinuousAp').onclick();
  assert.equal(state.continuousAp, true);
  assert.equal(state.continuousApMethod, 2);
  element('autoLaneChangeBus').value = '2';
  await element('toggleAutoLaneChange').onclick();
  assert.equal(state.autoLaneChange, true);
  assert.equal(state.autoLaneChangeBus, 2);
  element('fsdApFirst').checked = true;
  element('fsdAbortGuard').checked = true;
  await element('saveFsdAdvanced').onclick();
  assert.equal(state.fsdApFirst, true);
  assert.equal(state.fsdAbortGuard, true);
  await element('loadTelemetry').onclick();
  assert.match(element('telemetry').textContent, /胎压 · 1 路 BODY/);
  assert.doesNotMatch(element('telemetry').textContent, /充电口/);
  assert.equal(element('featureRows').children.length, 12);
  assert.equal(element('mux2Controls').hidden, false);
  assert.equal(element('mux2Mode').value, '0');
  for (const key of ['NAG','FSD 设置','R79 HW3','TLSSC','自动打灯',
    '摄像头 DMS 控制','免打扰组合','DCAS mux0','ADDW mux0',
    'SmartShift','电池预热','S3XY 按钮蓝牙']) {
    const row = element('featureRows').children.find(r => r.children?.[0]?.textContent === key);
    assert(row, `${key} visible; rows: ${element('featureRows').children.map(r => r.textContent).join('; ')}`);
    const before = calls.length;
    await row.children[1].onclick();
    assert.equal(calls.slice(before).filter(call => call.startsWith('GET ')).length, 1,
      `${key} refreshes only its own settings`);
  }
  assert(Object.values(state.features).every(Boolean));
  assert(calls.some(call => call.includes('POST /api/emo-dnd/config?enabled=1')));
  assert(calls.some(call => call.includes('POST /api/dcas-addw/update?dcas=1')));
  element('mux2Mode').value = '1'; element('mux2Profile').value = '4';
  element('mux2Percent').value = '5';
  const beforeMux2 = calls.length;
  await element('saveMux2').onclick();
  assert.equal(state.mux2Mode, 1);
  assert.equal(state.mux2Profile, 4);
  assert.equal(state.mux2Percent, 5);
  assert.equal(calls.slice(beforeMux2).filter(call => call.startsWith('GET ')).length, 1);
  assert(calls.some(call => call.includes('POST /api/dcas-addw/update?mux2Mode=1&profile=4&percent=5')));

  state.setupMode = true;
  await context.profile(); await context.master();
  assert.equal(element('featureControls').hidden, true);
  assert.equal(element('masterOn').disabled, true);
  state.setupMode = false;
  await context.profile(); await context.master();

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
  assert.equal(element('diagnosticFiles').children.length, 2);
  element('diagnosticFiles').children[0].onclick();
  assert.deepEqual(diagnosticDownloads[0],
    {path:'/api/blackbox/file?slot=0&sequence=7&type=log',
      filename:'ev000007_manual.log'});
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
