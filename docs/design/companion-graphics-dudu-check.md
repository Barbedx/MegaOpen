# Графіка Companion: перевірка на DUDU7 (G7)

Для власника. Емулятор дає лише дим: якість картинки і fps рахуються тільки тут,
на магнітолі. Пороги взяті з `companion-graphics.md` §7 (таблиця G7), правила
«Авто» з §3. Цифри беріть із логу:

```
adb logcat -v time -s MegaOpen carview AndroidRuntime > dudu-gfx.log
```

Рядок регулятора раз на 5 с:
`gfx level=L/8 fps=N/30 p90=X scale=… thermal=… view=… surface=… preset=… scene=… backend=gles frameSource=gpu late=3/58` (кадрів із запізненням / усіх за 2 с);
у журнал застосунку (GitHub) той самий рядок іде раз на хвилину.
Крок регулятора: `gfx <view>: level A → B/8 (p90 X ms | fastest of few X ms, budget Y ms, fps N, late 3/58)`.
Зміна сцени: `scene <id> <px>px: decode … ms, cube+sh … ms, filter … ms, asked→drawn … ms`.
Клас пристрою: `gfx class=… gl="…" ram=… MB lowRam=…: Auto starts at …`.

Кожен пункт: ✅ / ❌ + рядок логу або знімок.

## 1. Пороги §7

| # | сценарій | як | поріг | результат |
| --- | --- | --- | --- | --- |
| 1 | Низька, повний екран, демо-їзда | Графіка › пресет Низька; Машинка, демо | p90 ≥ 28 fps | |
| 2 | Середня, повний екран | пресет Середня | p90 ≥ 28 fps; якщо ні, клас DUDU стає D (`gfx.json`, таблиця класів) | |
| 3 | Авто, повний екран | пресет Авто, 1 хв | рівень стабільний за ≤ 10 с, не більше 3 змін `level A → B` за хвилину | |
| 4 | PiP + Огляд + вікно дверей разом | Огляд, PiP Машинки, відчинити двері | кожне ≥ 25 fps (три рядки `gfx` з різними `view=`; не під пальцем: `surface=small`) | |
| 5 | Авто, 20 хв демо-їзди | залишити Машинку в демо | `thermal=` не доходить до `severe` (якщо магнітола його повідомляє; інакше лише `none`); fps наприкінці ≥ 90 % початкового | |
| 6 | зміна пресета | Графіка › пресет туди-назад | ≤ 300 мс, без чорного кадру (відео телефоном, якщо на око не видно) | |
| 7 | зміна сцени (з фільтром оточення) | чіп сцени в Машинці: 5 сцен scenes.json і «Як надворі» | ≤ 500 мс `asked→drawn`, без чорного кадру | |

Перший рядок `gfx class=…` після встановлення: записати `GL_RENDERER` і клас.
Якщо клас «невідомий» або не той, що показали пункти 1–2, GPU дописується в
таблицю сімейств `gfx.json` (§3, крок 1).

## 2. Додатково

### 2.1 Час зміни сцени: 512 проти 256

Оточення фільтрується на пристрої: 512 px для Середньої й вище, 256 px для
Низької і малих вікон (§2.3, рішення власника 3). У рядку `scene <id> <px>px:`
записати `filter` і `asked→drawn` для кожної сцени двічі: у Середній (512) і в
Низькій (256).

| сцена | 512: filter / asked→drawn | 256: filter / asked→drawn |
| --- | --- | --- |
| | | |

Поріг 500 мс для обох. Якщо 512 його не тримає, а 256 тримає, то DUDU
бере 256 і в Середній (рядок у `gfx.json`).

### 2.2 М'якість хрому

Середня або Висока, сцена Студія, ракурс збоку на бампер і дзеркала. Порівняти
відблиск хрому з 512 і 256 (Низька). Питання: хром «каламутний» або
«пластиковий»? Знімок обох (тест графіки нижче кладе їх у `Pictures/MegaOpen/gfx/`).

### 2.3 Регулятор при справжньому fps

Емулятор малює 1–5 fps, тож там регулятор судив за «fastest of few». На DUDU:

- у пресеті Авто, у рядках кроків, `p90 …`, а не `fastest of few`, при fps ≥ 8;
- немає «пилки» (вниз-вгору-вниз): після трьох гойдань стоїть `(pinned)`: вище не йде, вниз під навантаженням іде;
- вгору не частіше, ніж раз на 20 с;
- для перевірки шляху вниз: debug-збірка, `adb shell am start -n
  ua.megaopen.companion.dev/ua.megaopen.companion.car.CarActivity --ei gfxLoad 25`
  (рядок `gfx load=25 ms a frame`), рівень іде вниз сходинками; потім `--ei gfxLoad 0`, і
  за ≤ 60 с рівень вертається (§7, G3).

### 2.4 «Тест графіки» на DUDU

Сервіс › «Тест графіки», одна кнопка: 4 пресети × 5 сцен scenes.json, по 1,5 с розігріву
і 10 с заміру, разом ≈ 4 хв. У лозі: `gfx test: start, 20 runs`, далі по
рядку на прогін `gfx test: <preset>/<scene> fps p50=… p90=… thermal=…`, в кінці
`gfx test: done, report <шлях>`.

Де лежить:
- звіт: `Download/MegaOpen/gfx/gfx-report-<stamp>.json` (Android 10+);
  на старішому: `Android/data/ua.megaopen.companion/files/Pictures/MegaOpen/gfx/<stamp>/gfx-report.json`;
- копія останнього звіту: у файлах застосунку, `files/gfx/gfx-report.json` (читає
  «Знімок налаштувань»);
- знімки прогонів: `Pictures/MegaOpen/gfx/<stamp>/`.

Перевірити: файл є, у ньому `GL_RENDERER`, клас і 20 прогонів; знімки є;
Сервіс › Знімок (з платою) кладе в лог плати `settings gfx …`, `settings gfx class=…`
і `settings gfx test …`. Теку віддати агентові: це і є приймання.

### 2.5 Рушій вікна дверей тримає ядро (знахідка G3)

На емуляторі припаркований рушій вікна дверей (1×1 px, `paused`) тримав
`FEngine::loop` на ~105 % ядра. На DUDU, Машинка в демо, двері зачинені > 1 хв:

```
adb shell top -H -n 1 | grep -i -E "FEngine|ua.megaopen"
```

Якщо два `FEngine::loop` і другий не спить (> 10 %), то знахідка
підтверджена: вікно дверей у паркуванні має звільняти swap chain або рушій
(`service/DoorWindow.kt` `park`, `carview/FilamentCarView.kt` `paused`).

### 2.6 Холодний старт CarActivity (слот лаунчера)

На емуляторі машинка не малюється, коли CarActivity стартує холодно (G1: рушій
і оточення в лозі є, кадру нема; перестворення активності малює). На DUDU:
`adb shell am force-stop ua.megaopen.companion` (або перезавантаження
магнітоли), потім слот лаунчера з машинкою. Чи є машинка з першого разу? Тричі. Якщо
ні: лог від старту і знімок екрана.

### 2.7 Тайм-аут startForeground при запуску магнітоли

На стомленому емуляторі (S4) застосунок упав:
`ForegroundServiceDidNotStartInTimeException: Context.startForegroundService() did not then call Service.startForeground()`.
На DUDU: тричі холодне ввімкнення запалення, потім
`adb logcat -b crash -d` і `adb logcat -d -s AndroidRuntime`. Шукати
`ForegroundServiceDidNotStartInTimeException` або будь-який `FATAL EXCEPTION`
у `ua.megaopen.companion`. Код: `CompanionService.start/mic` → `startForeground`.

## 3. Наприкінці

- `adb logcat -d -s AndroidRuntime`: жодного `FATAL` за весь прогін;
- у лозі нема `E/Filament` і `GL error`;
- лог (`dudu-gfx.log`), теку `Download/MegaOpen/gfx/` і `Pictures/MegaOpen/gfx/`
  віддати агентові.
