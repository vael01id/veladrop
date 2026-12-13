const api = globalThis.browser || globalThis.chrome;

const statusPill = document.getElementById('statusPill');
const remoteCard = document.getElementById('remoteCard');
const remoteFrom = document.getElementById('remoteFrom');
const remoteTitle = document.getElementById('remoteTitle');
const openRemoteBtn = document.getElementById('openRemoteBtn');
const activeTitle = document.getElementById('activeTitle');
const activeHost = document.getElementById('activeHost');
const autoSyncInput = document.getElementById('autoSyncInput');
const syncNowBtn = document.getElementById('syncNowBtn');
const tokenInput = document.getElementById('tokenInput');
const portInput = document.getElementById('portInput');
const saveBtn = document.getElementById('saveBtn');
const feedback = document.getElementById('feedback');

let remoteTabUrl = '';

function setStatus(ok, text) {
  statusPill.textContent = text;
  statusPill.classList.toggle('is-ok', Boolean(ok));
}

function setFeedback(text) {
  feedback.textContent = text || '';
}

function extractHost(url) {
  try {
    return new URL(url).host;
  } catch {
    return url;
  }
}

function renderState(res) {
  if (!res) return;
  const { settings, status, activeTab } = res;
  if (settings) {
    tokenInput.value = settings.token || '';
    portInput.value = String(settings.port || 3102);
    autoSyncInput.checked = settings.autoSync !== false;
  }

  if (activeTab) {
    activeTitle.textContent = activeTab.title || activeTab.url;
    activeHost.textContent = extractHost(activeTab.url);
    syncNowBtn.disabled = !settings?.token;
  } else {
    activeTitle.textContent = 'No shareable tab active';
    activeHost.textContent = 'Open an http(s) page to sync';
    syncNowBtn.disabled = true;
  }

  if (status && status.ok) {
    const enabled = status.data?.enabled !== false;
    setStatus(enabled, enabled ? 'Connected' : 'Disabled in PC');
    const rt = status.data?.remoteTab;
    if (rt && rt.url) {
      remoteTabUrl = rt.url;
      remoteFrom.textContent = rt.fromName || 'Device';
      remoteTitle.textContent = rt.title || rt.host || rt.url;
      remoteCard.classList.remove('hidden');
    } else {
      remoteTabUrl = '';
      remoteCard.classList.add('hidden');
    }
  } else {
    setStatus(false, settings?.token ? 'Offline' : 'Setup');
    remoteTabUrl = '';
    remoteCard.classList.add('hidden');
    if (status?.error) {
      setFeedback(status.error);
    }
  }
}

async function refresh() {
  const res = await api.runtime.sendMessage({ type: 'vela:status' });
  renderState(res);
}

saveBtn.addEventListener('click', async () => {
  setFeedback('Checking local Vela PC...');
  const res = await api.runtime.sendMessage({
    type: 'vela:saveSettings',
    port: portInput.value,
    token: tokenInput.value,
    autoSync: autoSyncInput.checked,
  });
  if (res && res.ok) {
    setFeedback('Connected to Vela PC');
  } else {
    setFeedback(res?.status?.error || 'Could not connect to Vela PC');
  }
  await refresh();
});

autoSyncInput.addEventListener('change', async () => {
  await api.runtime.sendMessage({
    type: 'vela:saveSettings',
    port: portInput.value,
    token: tokenInput.value,
    autoSync: autoSyncInput.checked,
  });
  setFeedback(autoSyncInput.checked ? 'Auto-sync enabled' : 'Manual sync mode');
});

syncNowBtn.addEventListener('click', async () => {
  setFeedback('Sending active tab...');
  const res = await api.runtime.sendMessage({ type: 'vela:syncNow' });
  if (res && res.ok) {
    setFeedback('Tab handed off to paired devices');
  } else {
    setFeedback(res?.error || 'Failed to hand off tab');
  }
});

openRemoteBtn.addEventListener('click', async () => {
  if (!remoteTabUrl) return;
  await api.runtime.sendMessage({ type: 'vela:openUrl', url: remoteTabUrl });
  window.close();
});

void refresh();
