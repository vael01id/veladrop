const api = globalThis.browser || globalThis.chrome;

const DEFAULT_SETTINGS = {
  port: 3102,
  token: '',
  autoSync: true,
};

let debounceTimer = null;
let lastSentSig = '';
let lastSentAt = 0;

function detectBrowserName() {
  const ua = (globalThis.navigator && globalThis.navigator.userAgent) || '';
  if (ua.includes('Edg/')) return 'Edge';
  if (ua.includes('Firefox/')) return 'Firefox';
  if (ua.includes('Brave')) return 'Brave';
  if (ua.includes('Vivaldi')) return 'Vivaldi';
  if (ua.includes('OPR/')) return 'Opera';
  if (ua.includes('Chrome/')) return 'Chrome';
  return 'Browser';
}

async function loadSettings() {
  try {
    const raw = await api.storage.local.get(['velaPort', 'velaToken', 'velaAutoSync']);
    const parsedPort = Number.parseInt(String(raw.velaPort ?? DEFAULT_SETTINGS.port), 10);
    return {
      port: Number.isFinite(parsedPort) && parsedPort >= 1024 && parsedPort <= 65535 ? parsedPort : DEFAULT_SETTINGS.port,
      token: typeof raw.velaToken === 'string' ? raw.velaToken.trim() : '',
      autoSync: raw.velaAutoSync !== false,
    };
  } catch {
    return { ...DEFAULT_SETTINGS };
  }
}

function isHandoffUrl(url) {
  if (typeof url !== 'string' || url.length === 0 || url.length > 2048) return false;
  return url.startsWith('http://') || url.startsWith('https://');
}

function buildEndpoint(port) {
  return `http://127.0.0.1:${port}/local/tab-handoff`;
}

async function postTabPayload(settings, payload) {
  if (!settings.token) {
    return { ok: false, error: 'Token required' };
  }
  try {
    const res = await fetch(buildEndpoint(settings.port), {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Vela-Ext-Token': settings.token,
      },
      body: JSON.stringify(payload),
    });
    const data = await res.json().catch(() => ({ ok: res.ok }));
    if (!res.ok) {
      return { ok: false, status: res.status, error: data.error || `HTTP ${res.status}` };
    }
    return { ok: true, data };
  } catch {
    return { ok: false, error: 'Vela PC not reachable on localhost' };
  }
}

async function fetchStatus(settings) {
  if (!settings.token) {
    return { ok: false, error: 'Paste token from Vela PC Settings' };
  }
  try {
    const res = await fetch(buildEndpoint(settings.port), {
      method: 'GET',
      headers: {
        'X-Vela-Ext-Token': settings.token,
      },
    });
    const data = await res.json().catch(() => ({ ok: false }));
    if (!res.ok) {
      return { ok: false, status: res.status, error: data.error || `HTTP ${res.status}` };
    }
    return { ok: true, data };
  } catch {
    return { ok: false, error: 'Vela PC not reachable on localhost' };
  }
}

async function queryActiveTab() {
  try {
    const tabs = await api.tabs.query({ active: true, lastFocusedWindow: true });
    return Array.isArray(tabs) && tabs.length > 0 ? tabs[0] : null;
  } catch {
    return null;
  }
}

async function syncActiveTab(force = false) {
  const settings = await loadSettings();
  if (!settings.token) {
    return { ok: false, error: 'Token required' };
  }
  if (!force && !settings.autoSync) {
    return { ok: true, skipped: true };
  }
  const tab = await queryActiveTab();
  if (!tab || tab.incognito || !isHandoffUrl(tab.url)) {
    return { ok: false, error: 'Active tab is not a shareable http(s) page' };
  }
  const title = (tab.title || '').trim().slice(0, 160);
  const sig = `${tab.url}|${title}`;
  const now = Date.now();
  if (!force && sig === lastSentSig && now - lastSentAt < 2500) {
    return { ok: true, skipped: true };
  }
  const result = await postTabPayload(settings, {
    url: tab.url,
    title,
    browser: detectBrowserName(),
    timestamp: now,
    cleared: false,
  });
  if (result.ok) {
    lastSentSig = sig;
    lastSentAt = now;
  }
  return result;
}

function scheduleSync() {
  if (debounceTimer !== null) {
    clearTimeout(debounceTimer);
  }
  debounceTimer = setTimeout(() => {
    debounceTimer = null;
    void syncActiveTab(false);
  }, 600);
}

api.tabs.onActivated.addListener(() => {
  scheduleSync();
});

api.tabs.onUpdated.addListener((_tabId, changeInfo, tab) => {
  if (!tab || !tab.active || tab.incognito) return;
  if (changeInfo.url || changeInfo.title || changeInfo.status === 'complete') {
    scheduleSync();
  }
});

if (api.windows && api.windows.onFocusChanged) {
  api.windows.onFocusChanged.addListener((windowId) => {
    if (windowId !== api.windows.WINDOW_ID_NONE) {
      scheduleSync();
    }
  });
}

api.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (!msg || typeof msg.type !== 'string') return false;

  if (msg.type === 'vela:status') {
    (async () => {
      const settings = await loadSettings();
      const [status, activeTab] = await Promise.all([fetchStatus(settings), queryActiveTab()]);
      sendResponse({
        settings,
        status,
        activeTab: activeTab && !activeTab.incognito && isHandoffUrl(activeTab.url)
          ? { url: activeTab.url, title: activeTab.title || activeTab.url }
          : null,
      });
    })();
    return true;
  }

  if (msg.type === 'vela:syncNow') {
    void syncActiveTab(true).then(sendResponse);
    return true;
  }

  if (msg.type === 'vela:saveSettings') {
    (async () => {
      const parsedPort = Number.parseInt(String(msg.port ?? DEFAULT_SETTINGS.port), 10);
      const port = Number.isFinite(parsedPort) && parsedPort >= 1024 && parsedPort <= 65535 ? parsedPort : DEFAULT_SETTINGS.port;
      const token = typeof msg.token === 'string' ? msg.token.trim() : '';
      const autoSync = msg.autoSync !== false;
      await api.storage.local.set({
        velaPort: port,
        velaToken: token,
        velaAutoSync: autoSync,
      });
      lastSentSig = '';
      const status = await fetchStatus({ port, token, autoSync });
      if (status.ok && autoSync) {
        await syncActiveTab(true);
      }
      sendResponse({ ok: status.ok, status });
    })();
    return true;
  }

  if (msg.type === 'vela:openUrl' && isHandoffUrl(msg.url)) {
    void api.tabs.create({ url: msg.url }).then(() => sendResponse({ ok: true }));
    return true;
  }

  return false;
});
