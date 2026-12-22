import './dev';
import { homeView, openCar } from './app/appViews';
import { act, connectHost, connLabel, connListeners, currentLang, db, fillFlags, host, langs, log, message, pop, push, restoreDb, setLang, settings } from './app/core';

// This page is MegaOpen Companion's «Діагностика» tab: without the app there is no way to a car.
if (!host) {
  document.getElementById('page')!.textContent = 'Ця сторінка працює лише у вкладці «Діагностика» застосунку MegaOpen Companion.';
  throw new Error('no host');
}

const status = document.getElementById('status')!;
function showStatus(): void {
  const demo = settings.demo.get();
  status.textContent = demo ? 'демо' : (connLabel() ?? 'немає плати');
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
log(`RenScan ${__APP_VERSION__}`);
log(navigator.userAgent);
window.addEventListener('unhandledrejection', (e) => log(`помилка: ${message(e.reason)}`, 'err'));

showStatus();
restoreDb()
  .then(() => log(db.index ? `база: ${db.index.source}` : 'база не завантажена'))
  .catch((e: unknown) => log(`база: ${message(e)}`, 'err'))
  .then(() => connectHost())
  .then(() => fillFlags())
  .catch((e: unknown) => log(message(e), 'err'))
  .finally(() => {
    showLang();
    push(homeView());
    void openCar(host.target()).catch((e: unknown) => log(message(e), 'err'));
  });
