import { Capacitor } from '@capacitor/core';
import { homeView, openCar } from './app/appViews';
import { act, connectHost, connLabel, connListeners, currentLang, db, dbOrigin, host, langs, log, message, persistLog, pop, push, restoreDb, setLang, settings, takePreviousLog } from './app/core';
import { logPushSettings, uploadLog } from './logUpload';

const status = document.getElementById('status')!;
function showStatus(): void {
  const demo = settings.demo.get();
  status.textContent = demo ? 'демо' : (connLabel() ?? (host ? 'немає плати' : 'не підключено'));
  status.classList.toggle('on', demo || connLabel() !== null);
}
connListeners.add(showStatus);
window.addEventListener('storage', showStatus);
setInterval(showStatus, 1500);

document.getElementById('back')!.onclick = () => pop();

// The texts' language, changed where the text is read: one tap, the screen on show is redrawn.
const LANG_LABEL: Record<string, string> = { GB: 'EN' };
const langButton = document.getElementById('lang') as HTMLButtonElement;
function showLang(): void {
  const all = langs();
  langButton.hidden = all.length < 2;
  langButton.textContent = LANG_LABEL[currentLang()] ?? currentLang();
}
langButton.onclick = act(async () => {
  const all = langs();
  await setLang(all[(all.indexOf(currentLang()) + 1) % all.length]);
  showLang();
});
document.body.classList.toggle('native', Capacitor.isNativePlatform());

const previousLog = takePreviousLog();
document.addEventListener('visibilitychange', () => document.visibilityState === 'hidden' && persistLog());
window.addEventListener('pagehide', persistLog);

log(`RenScan ${__APP_VERSION__} · ${Capacitor.getPlatform()}`);
log(navigator.userAgent);
window.addEventListener('unhandledrejection', (e) => log(`помилка: ${message(e.reason)}`, 'err'));

showStatus();
restoreDb()
  .then(() => log(db.index ? `база: ${db.index.source}${dbOrigin === 'bundled' ? ' (вшита в апку)' : ''}` : 'база не завантажена'))
  .catch((e: unknown) => log(`база: ${message(e)}`, 'err'))
  .then(() => connectHost())
  .catch((e: unknown) => log(message(e), 'err'))
  .finally(() => {
    showLang();
    push(homeView());
    if (host) void openCar(host.target()).catch((e: unknown) => log(message(e), 'err'));
  });

// The previous run's log goes to GitHub on its own, so a session that froze is not lost.
if (host) {
  // Companion keeps the log.
} else if (previousLog && logPushSettings().hasToken) {
  uploadLog(previousLog, 'prev-session')
    .then((path) => log(`лог попереднього запуску надіслано: ${path}`))
    .catch((e: unknown) => log(`лог попереднього запуску не надіслано: ${message(e)}`, 'err'));
} else if (previousLog) {
  log('є лог попереднього запуску, але токен для GitHub не задано (Налаштування → Логи на GitHub)');
}
