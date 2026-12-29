// Shows the karaoke web page as a Windows app. The page is loaded from GitHub Pages,
// so updating index.html there updates the app too; the installer rarely needs rebuilding.
const { app, BrowserWindow, Menu, powerSaveBlocker, session, shell } = require('electron');
const fs = require('fs');
const path = require('path');

const ORIGIN = 'https://nukky2611-png.github.io';
const HOME = ORIGIN + '/karaoke/';
const SMOKE = process.argv.includes('--smoke-test'); // used by the GitHub build to check the finished app
let win = null;

const originOf = url => { try { return new URL(url).origin; } catch (e) { return ''; } };
const isOurs = url => originOf(url) === ORIGIN;
const openOutside = url => { if (/^https?:\/\//i.test(url)) shell.openExternal(url); };

app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required'); // songs in a room start by themselves
if (SMOKE) app.commandLine.appendSwitch('use-fake-device-for-media-stream');

if (!SMOKE && !app.requestSingleInstanceLock()) app.quit();
else app.whenReady().then(start);

app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });
app.on('window-all-closed', () => app.quit());

function start() {
  setPermissions(session.defaultSession);
  Menu.setApplicationMenu(Menu.buildFromTemplate([
    { label: 'แอป', submenu: [
      { label: 'โหลดหน้าใหม่ (รับเวอร์ชันล่าสุด)', accelerator: 'Ctrl+R', click: () => win && win.webContents.reloadIgnoringCache() },
      { role: 'togglefullscreen', label: 'เต็มจอ' },
      { type: 'separator' },
      { role: 'resetZoom', label: 'ขนาดปกติ' }, { role: 'zoomIn', label: 'ขยาย' }, { role: 'zoomOut', label: 'ย่อ' },
      { type: 'separator' },
      { role: 'quit', label: 'ออก' },
    ] },
  ]));

  win = new BrowserWindow({
    width: 1360, height: 860, minWidth: 380, minHeight: 560,
    backgroundColor: '#0a0914', autoHideMenuBar: true, title: 'ร้องสด คาราโอเกะ',
    webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true, backgroundThrottling: false },
  });
  if (!SMOKE) win.maximize();
  const web = win.webContents;
  // look like normal Chrome to YouTube; KaraokeApp tells our page to hide its download buttons
  web.setUserAgent(web.getUserAgent().replace(/ (karaoke-desktop|Karaoke|Electron)\/\S+/g, '') + ' KaraokeApp/1');

  web.setWindowOpenHandler(({ url }) => { openOutside(url); return { action: 'deny' }; });
  web.on('will-navigate', e => { if (!isOurs(e.url)) { e.preventDefault(); openOutside(e.url); } });
  web.on('did-fail-load', (e, code, text, url, mainFrame) => {
    if (mainFrame && code !== -3 && isOurs(url)) win.loadFile(path.join(__dirname, 'offline.html'));
  });
  powerSaveBlocker.start('prevent-display-sleep');
  win.on('closed', () => { win = null; });

  if (SMOKE) smoke(web); else win.loadURL(HOME);
}

function setPermissions(s) {
  const ours = new Set(['media', 'display-capture', 'fullscreen', 'clipboard-sanitized-write', 'speaker-selection']);
  const allowed = (permission, origin) => permission === 'fullscreen' || (ours.has(permission) && isOurs(origin));
  s.setPermissionRequestHandler((web, permission, done, details) => done(allowed(permission, details.requestingUrl || web.getURL())));
  s.setPermissionCheckHandler((web, permission, origin) => allowed(permission, origin));
  // recording: capture this window's own sound (YouTube + voices) without asking which tab to share
  s.setDisplayMediaRequestHandler((request, done) => {
    if (!request.frame || !isOurs(request.frame.url)) return done({});
    done({ video: request.frame, audio: request.frame, enableLocalEcho: true });
  });
}

async function smoke(web) {
  const out = {};
  const file = process.env.SMOKE_FILE || path.join(app.getPath('temp'), 'karaoke-smoke.json');
  const finish = code => { fs.writeFileSync(file, JSON.stringify(out, null, 1)); app.exit(code); };
  setTimeout(() => { out.error = 'timed out'; finish(1); }, 60000);
  try {
    await win.loadURL(HOME);
    out.title = web.getTitle();
    const run = js => web.executeJavaScript('(async()=>{' + js + '})().catch(e=>"ERR "+e.name+": "+e.message)', true);
    out.search = await run("await ytSearch('คู่ชีวิต');return document.querySelectorAll('#ytRes .it').length");
    out.mic = await run("await startMic();return !!micStream&&micStream.getAudioTracks()[0].readyState");
    out.camera = await run("const s=await getCamStream('user');const r=s.getVideoTracks()[0].readyState;s.getTracks().forEach(t=>t.stop());return r");
    out.peer = await run("await loadPeerJs();const p=await openPeer(null);const ok=!!p.id;p.destroy();return ok");
    out.tabAudio = await run("const c=await captureTabAudio();const r=c.audio?c.audio.getAudioTracks()[0].readyState:'none '+c.err;if(c.full)c.full.getTracks().forEach(t=>t.stop());return r");
    finish(out.title.includes('คาราโอเกะ') && out.mic === 'live' ? 0 : 1);
  } catch (e) { out.error = String(e); finish(1); }
}
