# Companion: план робіт пакетами

2026-12-12. До `companion-architecture.md` (що будуємо) і `companion-mockups.md`
(як виглядає). Для оркестратора: сім пакетів, чотири хвилі; у хвилі 1 п'ять
агентів працюють одночасно й не чіпають спільних файлів.

Шляхи: `J` = `android/app/src/main/java/ua/megaopen/companion/`,
`T` = `android/app/src/test/java/ua/megaopen/companion/`,
`R` = `android/app/src/main/res/`.

## 1. Хвилі

| хвиля | пакети | одночасно |
| --- | --- | --- |
| 0 | **P01** Каркас і контракти | 1 агент |
| 1 | **P02** Сцена й Машинка · **P03** Оновлення · **P04** Налаштування · **P05** Сервіс · **P06** Огляд | 5 агентів |
| 2 | **P07** Прибирання й документи | 1 агент |
| 3 | **P08** Перевірка разом: емулятор, список для DUDU | оркестратор |

Залежності: P02…P06 — лише від P01. P07 — від усіх п'яти. P08 — від P07.

```
P01 ─┬─ P02 ─┐
     ├─ P03 ─┤
     ├─ P04 ─┼─ P07 ─ P08
     ├─ P05 ─┤
     └─ P06 ─┘
```

## 2. Правила для всіх пакетів

1. **Гілки.** Спільна гілка `feat/companion-v2` від `release/1.20`. Пакет —
   гілка `companion/pNN-<назва>` від `feat/companion-v2`, власний worktree
   `MegaOpen-wt/c-pNN`. Оркестратор вливає пакет у `feat/companion-v2`, коли його
   перевірку пройдено. **Не пушити, не тегати, не публікувати.**
2. **Свої файли.** Пакет міняє лише файли зі свого списку. Потрібна зміна в
   чужому файлі — це повідомлення оркестратору, а не правка.
3. **Старі екрани заморожені.** `J/ui/HomeScreen.kt`, `MoreScreen.kt`,
   `VoiceScreen.kt`, `ItpmsSettings.kt`, `J/car/CarSettingsSheet.kt`,
   `Telemetry.kt`, `CarControls.kt`: у хвилі 1 їх лише читають і **копіюють із
   них** у нові файли. Видаляє їх P07.
4. **Рядки — у власному файлі.** Пакет додає рядки лише у
   `R/values/strings_<пакет>.xml` і `R/values-uk/strings_<пакет>.xml` (обидва:
   lint валить збірку на відсутньому перекладі). Наявні рядки зі `strings.xml`
   можна вживати, сам файл не міняти.
5. **`App.kt`, `Settings.kt`, `AndroidManifest.xml`, `build.gradle.kts`** після
   P01 не міняє ніхто, крім названих винятків.
6. **Стан — із `AppGraph`.** Екран читає потік і викликає `set…`; жодних копій
   налаштувань, жодної мережі в `rememberCoroutineScope` (архітектура §4.1).
7. **Розміри й кольори — з `ui/Dimens`, `ui/Palette`**; текст 14 sp і більше.
8. **Знахідки поза задачею** — запис у `docs/BACKLOG.md` › Findings, без правки.
9. **Перевірка пакета** (мусить пройти перед здачею):

   ```
   gradle -p android testDebugUnitTest lintRelease assembleDebug
   ```

   PlatformIO й прошивку ці пакети не чіпають. Якщо на `C:` мало місця —
   будувати на `D:`.
10. **Емулятор один** (`emulator-5574`, `D:\Android\start-emulator.cmd`, лише
    debug-збірка: release без x86_64). Агент ставить на нього збірку лише з
    дозволу оркестратора, по черзі. Команди:

    ```
    adb -s emulator-5574 install -r android/app/build/outputs/apk/debug/app-debug.apk
    adb -s emulator-5574 shell am start -n ua.megaopen.companion.dev/ua.megaopen.companion.ui.MainActivity --es dest <адреса> --ez demo true
    adb -s emulator-5574 exec-out screencap -p > shot.png
    adb -s emulator-5574 shell wm size 800x1280      # портрет; назад: wm size reset
    ```

    `dest` і `demo` — налагоджувальні екстри з P01 (`demo` лише в debug: вмикає
    вигадану їзду, тож блоки й машинка живі без плати).

## 3. Пакети

### P01 — Каркас і контракти (хвиля 0)

**Мета.** Нова навігація з чотирма розділами працює, старий вміст видно через
тимчасові заглушки, а всі спільні типи й стани існують — щоб п'ять пакетів
хвилі 1 лише заповнювали власні файли.

**Створює**

| файл | що |
| --- | --- |
| `J/ui/shell/Dest.kt` | адреси розділів і сторінок, `Dest.parse` (архітектура §3.10) |
| `J/ui/shell/OverviewLayout.kt` | `of(widthDp, heightDp)` → Rail / Bar (§3.2) |
| `J/ui/shell/StageSlot.kt` | `of(dest, layout)` → None / Full / Side / Top / Under (§3.3); `Under` = Огляд у портреті: сцена на всю область, вміст поверх угорі |
| `J/ui/shell/AppShell.kt` | рейка або панель, `NavHost`, область сцени й область вмісту; сцену бере параметром `stage: @Composable (Modifier, hudTop: Dp) -> Unit` (`hudTop` — висота вмісту, що лежить поверх сцени; 0 поза `Under`) |
| `J/ui/shell/ListDetail.kt` | «список — сторінка» для Налаштувань і Сервісу (дві колонки / список і назад) |
| `J/ui/Dimens.kt`, `J/ui/Rows.kt` | розміри цілей; `ChoiceRow`, `PctRow`, `Swatch`, `ActionRow`, `StatusRow` (з `CarSettingsSheet` — копією) |
| `J/ui/overview/BlockSets.kt` | `Block`, `BlockSet`, `ALL`, `DEFAULT`, `parse`, `encode` (§4.7) |
| `J/ui/overview/Attention.kt` | `Attention`, `Kind`, чиста `attention(…)` (§4.5) |
| `J/perm/Permissions.kt` | стан і наміри всіх дозволів (§4.6) |
| `J/update/UpdateState.kt`, `UpdateRunner.kt` | типи повні; `UpdateRunner` — скелет: `state = Idle`, порожні `check/start/dismiss` |
| `J/car/Measures.kt`, `CarHistory.kt`, `CarPresence.kt` | `Measure`, `MEASURES`, `slips`, `withDerived`, `History` — переносом із `Telemetry` |
| заглушки екранів | `J/ui/overview/OverviewScreen.kt` (показує старий `HomeScreen`), `J/ui/carpane/CarPaneScreen.kt` (кнопка в `CarActivity`), `J/ui/settings/SettingsScreen.kt` + `pages/{Connection,AlertsVoice,Tyres,CarLook,CarBehaviour,OverviewSets,Updates,Permissions,Board}Page.kt`, `J/ui/service/ServiceScreen.kt` + `pages/{Link,Media,Beat,Can,TestAlerts,Manual,Snapshot}Page.kt` |
| `R/values{,-uk}/strings_shell.xml` | назви розділів і сторінок |

Кожна сторінка — `@Composable fun XxxPage(graph: AppGraph)`; підпис далі не
міняється. Заглушка показує старий екран, де він є (`AlertsVoicePage` →
`VoiceScreen`, `ConnectionPage` і `UpdatesPage` → `MoreScreen`, `BoardPage` →
`BoardScreen`, `CanPage` → `CanScreen`), інакше — рядок «ще не перенесено».

**Міняє**

- `J/ui/CompanionApp.kt` — видалити; `J/ui/MainActivity.kt` — `AppShell`,
  екстри `dest` і (debug) `demo`, `presence.set(Main, …)` в `onResume/onPause`.
- `J/App.kt` — `history`, `presence` (замість `carScreen`), `update`,
  `permissions`, `attention`.
- `J/settings/Settings.kt` — `overview: OverviewPrefs`, ключ `overview_sets`,
  `setOverviewSets`.
- `J/service/CompanionService.kt` — запис `history` раз на 100 мс;
  `presence.any` замість `carScreen`.
- `J/car/CarActivity.kt` — лише заміна `carScreen` → `presence`, власної
  `history` → `graph.history`.
- `J/car/Telemetry.kt` — дані беруться з `Measures`/`CarHistory` (малювання
  лишається до P07).

**Межі.** Жодного нового вигляду для водія; жодних видалень із `CarLook`;
старих екранів не міняти, крім названого.

**Done-when**

- Апка відкривається на «Огляді», 4 пункти в рейці (ландшафт) і в нижній
  панелі (портрет); усе, що було досяжне, досяжне через заглушки.
- `am start … --es dest settings/updates` відкриває саме цю сторінку.
- У слоті лаунчера, як і раніше, відкривається `CarActivity`.

**Перевірка.** Тести: `T/ui/shell/DestTest`, `OverviewLayoutTest`,
`StageSlotTest`, `T/ui/overview/BlockSetsTest`, `AttentionTest`,
`T/car/CarPresenceTest`; наявні тести зелені. Емулятор: знімки чотирьох
розділів у ландшафті й портреті.

**Розмір.** Найбільший пакет; близько дня роботи агента.

---

### P02 — Сцена й Машинка (хвиля 1)

**Мета.** Одна спільна 3D-сцена: в області сцени каркаса, в розділі «Машинка»
і в `CarActivity`. PiP і слот показують лише машинку.

**Файли**

- створює `J/car/stage/CarStage.kt`, `CarStageView.kt`, `CarHud.kt`,
  `LookApplier.kt`; `R/values{,-uk}/strings_stage.xml`;
- заповнює `J/ui/carpane/CarPaneScreen.kt` (кнопки PiP, скинути ракурс, ⚙ →
  `settings/car-look`);
- переписує `J/car/CarActivity.kt`: сцена + HUD; мале вікно — лише машинка, тап
  → апка; на весь екран — кнопки Апка, PiP, скинути ракурс; `EXTRA_PIP`; без
  пейджера, аркуша, телеметрії, «перевірки вручну»; налагоджувальні екстри
  `test`/`view` лишаються;
- міняє `J/car/CarStatus.kt` (перехід у `CarHud`), `J/ui/MainActivity.kt`
  (створює `CarStage`, передає в `AppShell`), `J/service/DoorWindow.kt` (вигляд
  через `LookApplier`, решта без змін).

**Межі.** `:carview` не міняти. `CarLook.kt`, `CarSettingsSheet.kt`,
`Telemetry.kt` не чіпати (після переписання `CarActivity` вони стають
непотрібними; видалить P07). Вміст області показників — не тут.

**Залежності.** P01.

**Done-when**

- Огляд ↔ Машинка ↔ Налаштування › Машинка: вигляд: сцена та сама, рушій не
  перебудовується (у логу один `startScene` на активність).
- Зміна кольору чи якості в налаштуваннях видна на сцені без перезапуску;
  зміна кузова перезбирає модель.
- PiP із кнопки розділу «Машинка» відкриває мале вікно з самою машинкою.
- Вікно дверей у режимі «Авто» не з'являється, поки відкрито Огляд або Машинку.
- Сцена не малює, коли її місце `None` і коли активність не на екрані.

**Перевірка.** Тести: `T/car/stage/LookApplierTest` (яка різниця вигляду що
викликає), наявні `CarLookTest`, `ShutTimerTest`. Емулятор: знімки Машинки
(ландшафт, портрет) і PiP із кнопки (слот лаунчера на емуляторі не відтворити:
він у списку для DUDU); `adb logcat -s MegaOpen` без помилок 3D.

---

### P03 — Оновлення (хвиля 1)

**Мета.** Оновлення плати й апки з GitHub із прогресом кроками, яке не
обривається, коли користувач пішов зі сторінки.

**Файли**

- заповнює `J/update/UpdateRunner.kt` (логіка з `MoreScreen.UpdatesSection`,
  в `AppGraph.scope`);
- заповнює `J/ui/settings/pages/UpdatesPage.kt` (версії, канал rc, «Перевірити»,
  «Оновити», кроки з відсотком, відкат із причиною — макет «Оновлення»);
- `R/values{,-uk}/strings_update.xml`; тести `T/update/UpdateRunnerTest.kt`.

**Межі.** `Updater.kt`, `Releases.kt`, `BoardFlash.kt`, `InstallReceiver.kt` —
без змін по суті (дозволено лише відкрити для тесту те, що приватне).
`UpdateState.kt` — підписи не міняти (їх читає P06).

**Залежності.** P01.

**Done-when**

- Кроки йдуть у порядку: плата (завантаження, передача, запис, перезапуск,
  підтвердження), потім апка (завантаження, встановлення).
- Перехід на інший розділ під час оновлення нічого не зупиняє; повернення
  показує поточний крок.
- Немає дозволу на встановлення → стан `NeedsInstallPermission`, кнопка веде в
  `settings/permissions`; плата при цьому не починає оновлюватись.
- Відкат плати показує, що працює і чому.

**Перевірка.** `UpdateRunnerTest` на підроблених `Updater`/`Board`: щасливий
шлях, немає плати, відмова SHA, відкат, запізнення, скасований перехід.
Емулятор (з дозволу): сторінка проти bench-плати (за IP), лише
«Перевірити» — саме оновлення плати запускає тільки власник.

---

### P04 — Налаштування (хвиля 1)

**Мета.** Усі налаштування апки в одному розділі; жодного іншого місця.

**Файли** (`J/ui/settings/pages/`)

| файл | вміст | звідки копія |
| --- | --- | --- |
| `ConnectionPage.kt` | спосіб, плата по Bluetooth (вибір), адреса WiFi, автозапуск | `MoreScreen.ConnectionSection`, `BleBoardRow`, `BlePicker` |
| `AlertsVoicePage.kt` | голос, «що казати», сповіщення, вікно поверх | `VoiceScreen` (без шин і без кнопок дозволів) |
| `TyresPage.kt` | пороги, км навчання, хід навчання, кнопка «запам'ятати норму» з питанням | `ItpmsSettings`, `Telemetry.TyresResettable` |
| `CarLookPage.kt` | колір, покриття, диски, фари, номер, кузов, дорога, графіка | `CarSettingsSheet` |
| `CarBehaviourPage.kt` | PiP при виході, слот, вікно дверей (Завжди/Авто/Вимк, розмір, прозорість, лише машинка) | `CarSettingsSheet` |
| `OverviewSetsPage.kt` | набори: вимикач і порядок (▲ ▼); прозорість карток у портреті (`car.pageOpacity`) | нове, `BlockSets`; `CarSettingsSheet` |
| `PermissionsPage.kt` | шість дозволів: стан і кнопка | `Permissions` |
| `BoardPage.kt` | вебсторінка плати | `BoardScreen` (виклик) |

Ще: `R/values{,-uk}/strings_settings.xml`; рядок «Режим розробника» в списку —
правкою `J/ui/settings/SettingsScreen.kt` (цей файл у хвилі 1 міняє лише P04).

**Межі.** `UpdatesPage.kt` — P03. `Settings.kt`, `CarLook.kt` не міняти: усі
потрібні `set…` уже є (`setCar`, `setItpms`, `setOverviewSets`, …). Сцену поруч
зі сторінкою «Вигляд» ставить каркас; сторінка про неї не знає.

**Залежності.** P01.

**Done-when**

- Кожен пункт таблиці §3.8 архітектури є, діє одразу й зберігається після
  перезапуску апки.
- У ландшафті дві колонки, у портреті список → сторінка → назад.
- Рядок списку ≥ 64 dp; немає пунктів `fps`, `демо`. «Прозорість сторінок»
  стає «Прозорість карток» на сторінці «Огляд» (`car.pageOpacity`).
- На сторінці «Дозволи» кожен ненаданий дозвіл має кнопку, що веде в потрібне
  системне вікно.

**Перевірка.** Тест `T/ui/settings/OverviewSetsOrderTest` (перестановка й
вимикання дають очікуваний `encode`). Емулятор: знімок кожної сторінки;
змінити колір, перезапустити апку, перевірити, що лишився.

---

### P05 — Сервіс (хвиля 1)

**Мета.** Уся діагностика й налагодження в одному розділі, поза очима водія.

**Файли** (`J/ui/service/pages/`)

| файл | вміст | звідки копія |
| --- | --- | --- |
| `LinkPage.kt` | USB / BLE / WiFi, лічильники, USB-пристрої, прошивка, `slotLine` | `HomeScreen.Ways`, `LinkRow`; `MoreScreen.DiagnosticsSection`, `LinkStatsNote`, `UsbDevices` |
| `MediaPage.kt` | доступ, слухач, сесії, позиція, відповідь плати (один раз), обкладинка бітами, adb | `HomeScreen.MediaDiagBlock`, `CoverView`, `sentText` |
| `BeatPage.kt` | перевірка Visualizer | `HomeScreen.VisualizerTestBlock` |
| `CanPage.kt` | виклик `CanScreen` | — |
| `TestAlertsPage.kt` | 7 кнопок | `HomeScreen` «Перевірка» |
| `ManualPage.kt` | чіпи дверей/світла/руху, демо-їзда, fps, джерело кадру, графіки набору «Динаміка» | `CarControls`, `CarActivity.hand` |
| `SnapshotPage.kt` | знімок налаштувань у лог плати | `MoreScreen.SnapshotRow` |

Ще: `R/values{,-uk}/strings_service.xml`. `ManualPage` видно лише з `car.dev`;
`graph.car.manual` скидається, коли сторінку покинуто.

**Межі.** `canview/*` не міняти. Кнопок дозволів тут нема — посилання на
`settings/permissions`. Сцену над чіпами «Машинки вручну» ставить каркас.

**Залежності.** P01.

**Done-when**

- Усе з позначкою **Д** в аудиті є тут і ніде більше не потрібне.
- Відповідь плати на трек показано один раз.
- «Машинка вручну»: чіп «двері» відчиняє двері на сцені; після виходу зі
  сторінки машинка знову показує дані плати.

**Перевірка.** Наявні тести `canview`, `MediaDiagTest`, `VisualizerProbeTest`
зелені. Емулятор: знімок кожної сторінки; `ManualPage` з `--ez demo true`.

---

### P06 — Огляд (хвиля 1)

**Мета.** Область показників Огляду: колода наборів, блоки, трек, рядок дії,
швидкий вимикач голосу.

**Файли**

- заповнює `J/ui/overview/OverviewScreen.kt`;
- створює `J/ui/overview/Deck.kt` (пейджер наборів із `settings.overview.sets`,
  крапки, розкладка до 4 місць), `Header.kt` (назва набору, голос, значок
  оновлення з `graph.update`), `AttentionLine.kt`, `TrackRow.kt`,
  `blocks/TyresBlock.kt`, `ValueBlock.kt`, `LampsBlock.kt`, `MediaBlock.kt`;
- `R/values{,-uk}/strings_overview.xml`; тести `T/ui/overview/DeckLayoutTest.kt`.

Блоки малюються за зразком `Telemetry.Wheels`/`Spark` (копія), дані — з
`graph.car.frames`, `graph.history`, `graph.tyres`, `graph.media`.

**Межі.** Сцени й HUD не чіпати (P02): швидкість, значок зв'язку й лампи над
машинкою — не тут. `BlockSets.kt`, `Attention.kt` — підписи не міняти.
Налаштування наборів — сторінка P04.

**Залежності.** P01. (Сцена поруч з'явиться з P02; до того там заглушка.)

**Done-when**

- Ландшафт: область показників праворуч від сцени, як макет 1.
- *(Замінено 2026-12-16, #421: портрет і слот — `CompactOverview`, зони довкола машинки, без карток
  2×2 і наборів; companion-architecture.md. Пункт нижче — історія.)*
- Портрет (рішення власника 2026-12-12, макет 2): машинка на всю область;
  показники — один компактний напівпрозорий блок поверх неї вгорі, не вищий за
  третину вікна: заголовок, до чотирьох малих карток 2×2 (підпис і значення,
  без графіка; набір «Шини» — чотири колеса), крапки. Прозорість — з
  `car.pageOpacity`. Трек — чіп унизу, а не рядок.
- Дотик по картках гортає набори й не крутить машинку; поза картками машинка
  крутиться.
- Нічого не прокручується.
- Свайп у колоді гортає набори; порядок і склад — із налаштувань; вимкнено всі
  → типові.
- Блок без даних показує «—», а не зникає; стан шин — колір і слово.
- Рядок дії є лише за проблеми й веде на потрібну сторінку.
- Число в блоці ≥ 28 sp, підпис ≥ 14 sp.

**Перевірка.** `DeckLayoutTest` (скільки місць займає набір, поділ на 2×2 і
стовпчик, поведінка у низькому вікні). Емулятор із `--ez demo true`: знімки
трьох наборів у ландшафті й портреті, знімок із рядком дії (без плати).

---

### P07 — Прибирання й документи (хвиля 2)

**Мета.** Старе видалено, дублів і мертвого коду нема, документи кажуть правду.

**Файли**

- видаляє `J/ui/HomeScreen.kt`, `MoreScreen.kt`, `VoiceScreen.kt`,
  `ItpmsSettings.kt`, `J/car/CarSettingsSheet.kt`, `Telemetry.kt`,
  `CarControls.kt`, `CarStatus.kt` (що лишилось), їхні тести, якщо осиротіли
  (`TelemetryTest` → на `Measures`);
- `J/car/CarLook.kt`, `J/settings/Settings.kt`: геть `showFps`, читання
  `car_doorWindow` (`pageOpacity` лишається: прозорість карток Огляду);
- `R/values{,-uk}/strings.xml`: геть рядки без ужитку (lint `UnusedResources`
  як список), зокрема `voice_speeds_note`, `tab_*`;
- `docs/design/companion-app.md` (шари, екрани), `android/README.md`,
  `CHANGELOG.md` (Unreleased), `docs/BACKLOG.md` (закриті знахідки → Done).

**Межі.** Жодної нової поведінки. Що не збирається після видалення — це
недороблений пакет хвилі 1: повернути оркестратору, не латати.

**Залежності.** P02…P06 влито.

**Done-when**

- `grep` не знаходить `HomeScreen`, `MoreScreen`, `VoiceScreen`,
  `CarSettingsSheet`, `carScreen`, `doorWindow` в `android/`.
- У `J/ui/` і `J/car/` немає `rememberCoroutineScope` з мережею й жодного
  `SharedPreferences`, крім `ItpmsStore` і `SettingsSnapshot`.
- Перевірка з правила 9 зелена; lint без нових попереджень.

---

### P08 — Перевірка разом (хвиля 3, оркестратор)

**Мета.** `feat/companion-v2` готова до показу власникові.

**Емулятор** (debug, `--ez demo true`), знімки в `MegaOpen-wt/shots/companion-next/`:

1. Огляд: ландшафт і портрет, три набори, рядок дії без плати.
2. Машинка: ландшафт і портрет; PiP із кнопки.
3. Налаштування: кожна сторінка; колір машинки міняється наживо.
4. Сервіс: кожна сторінка; «Машинка вручну» відчиняє двері.
5. Оновлення: «Перевірити» проти bench-плати.
6. `adb logcat -s MegaOpen AndroidRuntime`: без падінь за прохід.

**Список для DUDU** (робить власник; у звіт — як пункти):

- слот лаунчера показує машинку, тап відкриває апку;
- PiP: лише машинка; з кнопки розділу «Машинка» входить у PiP;
- вікно дверей: Завжди / Авто / Вимк; «Авто» мовчить, поки відкрито Огляд;
- три рушії разом (PiP + Огляд + двері «Завжди»): fps і пам'ять із логу плати;
- ритм на платі йде, поки апка на Огляді й коли згорнута;
- оновлення плати й апки з прогресом, перехід між розділами під час нього.

**Done-when.** Знімки є, падінь нема, список для DUDU передано власникові.
Публікація — лише за його словом.

## 4. Хто який файл міняє (хвиля 1)

| файл або тека | P02 | P03 | P04 | P05 | P06 |
| --- | --- | --- | --- | --- | --- |
| `J/car/stage/*`, `J/car/CarActivity.kt`, `CarStatus.kt` | ✎ | | | | |
| `J/ui/carpane/*`, `J/ui/MainActivity.kt`, `J/service/DoorWindow.kt` | ✎ | | | | |
| `J/update/UpdateRunner.kt`, `J/ui/settings/pages/UpdatesPage.kt` | | ✎ | | | |
| `J/ui/settings/SettingsScreen.kt`, решта `pages/*` | | | ✎ | | |
| `J/ui/service/pages/*` | | | | ✎ | |
| `J/ui/overview/*` крім `BlockSets.kt`, `Attention.kt` | | | | | ✎ |
| `strings_<пакет>.xml` | stage | update | settings | service | overview |
| `App.kt`, `Settings.kt`, `CarLook.kt`, `ui/shell/*`, `ui/Rows.kt`, `ui/Dimens.kt`, `BlockSets.kt`, `Attention.kt`, `UpdateState.kt`, `perm/*`, маніфест, gradle | — | — | — | — | — |

Останній рядок — контракти P01: у хвилі 1 їх не міняє ніхто. Якщо контракт
виявився хибним, агент зупиняється й пише оркестратору; правку робить один
агент окремою гілкою, решта її підтягує.

## 5. Що лишається поза планом

- редактор складу блоків у наборі;
- кнопки керування треком;
- авто-PiP при виході з `MainActivity` (тепер PiP — це `CarActivity`);
- будь-які зміни прошивки, вебсторінки плати, `:carview`.
