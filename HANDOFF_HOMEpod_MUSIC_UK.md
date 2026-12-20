# HomePod Music — технічна передача іншому розробнику

**Дата зрізу:** 20.12.2026  
**GitHub:** https://github.com/igor123412312/homepod  
**Гілка:** `main`  
**Перевірений HEAD до цього документа:** `d67b5f87255f10555dfc282ea0112b980d4150d2`  
**Остання успішна CI-збірка:** [run 45498091025 — HomePod Music v0.9.0](https://github.com/igor123412312/homepod/actions/runs/45498091025)

## 1. Мета продукту

Створити персональний Android-застосунок для Samsung Galaxy Fold 8 Ultra, який передає звук **YouTube Music на Apple HomePod mini через AirPlay 2**.

Обмеження та очікування власника:

- Працювати без iPhone, root, домашнього сервера, Raspberry Pi та залежності від встановленого AirMusic.
- Телефон і HomePod mini перебувають в одній домашній Wi-Fi мережі.
- Користувач один раз вибирає/запам'ятовує HomePod; далі підключення має бути максимально простим.
- Підключення запускається з HomePod Music або Quick Settings; після готового AirPlay-сеансу застосунок відкриває YouTube Music.
- Потрібні: пошук колонок, вибір, збереження останнього пристрою, Connect, Stop, гучність, ручне оновлення пошуку, Quick Settings tile, повторне підключення, діагностика.
- Захоплювати тільки звук YouTube Music, а не всі аудіо інших програм.
- Кінцева бажана поведінка — по можливості показати HomePod як доступний output route у системному Android Output Switcher. Не обіцяти появу саме у внутрішньому Google Cast-пікері YouTube Music: Google Cast і AirPlay — різні протоколи/механізми.

**Критично:** користувач повідомив, що попередній APK заблокував Google Play Protect і **жодна версія HomePod Music ще не була успішно встановлена на його Samsung**. Реальне підключення до фізичного HomePod та відтворення звуку нашим APK не підтверджені.

## 2. Поточний репозиторій та структура

Репозиторій публічний: https://github.com/igor123412312/homepod

Це **не повний Android Studio project у Git**. Репозиторій містить overlay/patch scripts та CI. Повний Android-проєкт генерується під час build:

1. `prepare.py` клонує upstream `g8row/centuryplay`.
2. Перевіряє точний SHA upstream.
3. Модифікує визначені Kotlin/Gradle/Manifest файли.
4. Копіює overlay-код у `_centuryplay`.
5. GitHub Actions збирає APK із `_centuryplay`.

`_centuryplay` є тимчасовим згенерованим каталогом і не є канонічним вихідним кодом у репозиторії.

### Файли та призначення

| Шлях | Для чого |
|---|---|
| `prepare.py` | Головний Python patcher. Визначає upstream URL/ref/SHA, package ID, патчить Gradle/Manifest/audio capture/permissions/tile/diagnostics. |
| `overlay/HomePodMusicLauncherActivity.kt` | Основний персональний екран. Нативні Android Views, не Jetpack Compose. Пошук, вибір, Connect, Stop, гучність, YouTube Music launch, додаткове керування/PIN, діагностика. |
| `overlay/QuickConnectPolicy.kt` | Чиста Kotlin-логіка вибору збереженого пристрою та правил кнопок/станів. |
| `overlay/PolicyJUnitTest.kt` | JUnit wrapper для policy checks у Gradle. |
| `overlay/androidTest/LauncherSmokeTest.kt` | UI smoke tests для Android emulator (не тестує HomePod або реальний AirPlay). |
| `overlay/ic_homepod_music.xml` | Значок застосунку. |
| `tests/test_prepare.py` | Python regression tests для patcher та source fixtures. |
| `tests/PolicyChecks.kt` | JVM перевірки політики Connect/Stop/volume/favorite. |
| `.github/workflows/build-apk.yml` | CI: Python, JDK, Android SDK/NDK/CMake, clone+patch, Gradle build, APK checks, signature audit, emulator UI tests, artifacts. |
| `build-linux.sh` / `build-windows.ps1` | Локальні scripts build. |
| `README_UK.md`, `INSTALL_SAMSUNG_UK.md`, `QA_REPORT.md`, `TEST_MATRIX_UK.md`, `TEST_RESULTS.txt`, `RESEARCH_UK.md`, `FIXES_v0.7_UK.md`, `SAMSUNG_QA_V0.8_UK.md`, `V0_9_RESEARCH_AND_QA_UK.md` | Документація. Частина ранніх документів застаріла й усе ще описує v0.6/v0.7; не вважати її описом актуальної v0.9 без перевірки. |

### Вихідний AirPlay engine

- Upstream: https://github.com/g8row/centuryplay
- Зафіксований ref: `v2.1.2`
- Перевірений upstream commit: `e241344a61008936186718ee0b2feec40ab81e79`
- Upstream license: **AGPL-3.0**. Перед будь-яким розповсюдженням APK потрібно окремо перевірити виконання вимог AGPL щодо похідного/модифікованого коду та надання відповідного source/license notices.

### Параметри застосунку (з patcher)

- `applicationId`: `ua.homepodmusic.personalcast`
- `versionName`: `0.9.0`
- `versionCode`: `11`
- `minSdk`: upstream 30 (Android 11+)
- `targetSdk`: 35
- `compileSdk`: 35
- JDK: 17
- Android build-tools: 35.0.0
- NDK: 27.2.12479018
- CMake: 3.22.1

## 3. Поточна логіка застосунку

Планований основний flow:

1. Відкрити HomePod Music.
2. Якщо дозволи ще не надані — показати явну кнопку надання дозволів; не викликати системні діалоги автоматично при звичайному старті.
3. Запустити mDNS/Bonjour discovery.
4. Показати AirPlay devices; користувач вибирає потрібний HomePod. Натискання на device card має лише вибирати пристрій, не починати несподіване підключення.
5. Натиснути Connect.
6. Android показує системну MediaProjection/audio-capture згоду. Це обов'язковий user-consent flow; не обходити його.
7. `StreamController` запускає AirPlay engine. Для HomePod потрібні AirPlay 2 transient pairing/HAP, RTSP SETUP, timing та зашифрований аудіопотік.
8. Коли session state готовий і capture активний — відкрити YouTube Music.
9. Зупинити трансляцію через головний екран або Quick Settings.

### Захоплення звуку

`prepare.py` патчить `AudioCaptureService.kt`:

- використовує Android `AudioPlaybackCaptureConfiguration`;
- додає usage filters;
- додає `addMatchingUid(ytmUid)` для `com.google.android.apps.youtube.music`;
- Shizuku capture гілка примусово вимкнена в персональній версії.

Це не гарантує захоплення всього контенту YouTube Music: джерело Android може заборонити playback capture, а DRM/protected content не можна обійти. Перевіряти на реальному телефоні та конкретній версії YouTube Music.

### Важливе розрізнення Cast / MediaRoute2

- Google Cast picker усередині YouTube Music — не те саме, що Android system output switcher.
- AirPlay 2 device не стає Chromecast автоматично.
- upstream centuryplay має MediaRoute2 integration; потрібно окремо перевірити її на Galaxy Fold та в поточній версії YouTube Music.
- Не заявляти, що HomePod обов'язково з'явиться саме в меню Cast YouTube Music, доки це не підтверджено фізичним тестом.

## 4. Остання перевірена збірка

[GitHub Actions run 45498091025](https://github.com/igor123412312/homepod/actions/runs/45498091025)

- Workflow: `Test and build HomePod Music v0.9.0`
- HEAD: `d67b5f87255f10555dfc282ea0112b980d4150d2`
- Статус: **success** (перевірено через GitHub API 20.12.2026)
- Кроки, що пройшли:
  - Python patch tests
  - upstream checkout + patch application
  - Gradle `assembleDebug`, JVM tests, `assembleDebugAndroidTest`
  - APK ZIP integrity
  - merged Manifest permission checks
  - APK signature check
  - Android 15/API 35 emulator UI smoke tests
- Artifact: `HomePod-Music-v0.9.0-debug-APK`, artifact ID `14970516317`
- Signing report artifact: `HomePod-Music-v0.9.0-signing-report`, artifact ID `14970186704`

**Що НЕ пройдено / НЕ перевірено:**

- немає успішної інсталяції на фізичний Samsung Galaxy Fold 8 Ultra;
- Play Protect acceptance не перевірено на v0.9;
- Auto Blocker/One UI sideload не перевірено на реальному пристрої;
- немає фізичного тесту mDNS discovery/HomePod HAP pairing/RTSP SETUP;
- немає перевірки реального звуку, затримки, reconnect, lock-screen/background;
- Android 15 emulator UI smoke tests не перевіряють протокол або фізичний HomePod.

### Signing problem — підтверджено логом

У run `45498091025` змінна `HOMEPOD_DEBUG_KEYSTORE_BASE64` була порожня. CI вивів warning: `No stable keystore secret; a new runner debug key may block APK upgrades.`

Отже, на кожному ephemeral GitHub runner може бути новий debug certificate. Це **не пояснює початкову першу відмову встановлення**, але може ламати оновлення вже встановленої версії. Потрібно:

1. зробити приватний backup keystore;
2. зробити репозиторій Private перед додаванням секрету (він зараз public);
3. зберігати base64 keystore у GitHub Actions Secret `HOMEPOD_DEBUG_KEYSTORE_BASE64`;
4. ніколи не commit-ити keystore/passwords у Git;
5. перевіряти сертифікат кожної збірки.

Див. workflow signing step. У поточній CI-логіці використовується стандартний Android debug keystore path; це для персонального тестування, а не release distribution.

## 5. Історія проблем встановлення

Користувач показував screenshot, де Google Play Protect блокував APK із попередженням про потенційний доступ до чутливих даних. У старій upstream версії був `NotificationListenerService` із `BIND_NOTIFICATION_LISTENER_SERVICE`; у v0.6.1 patcher почав його видаляти. У пізніших патчах також:

- прибрано зайвий `ACCESS_LOCAL_NETWORK` для targetSdk 35;
- прибрано зайвий Shizuku provider із merged manifest і його provider dependency;
- `allowBackup=false`;
- діагностичний HTTP log server обмежено loopback, щоб не відкривав логи у Wi-Fi LAN.

Але **не доведено**, що `NotificationListenerService` був єдиною причиною першого Play Protect блокування. На v0.9 користувач ще не підтвердив спробу встановлення; не робити висновку, що v0.9 уже блокується або проходить.

Розділяти можливі причини:

1. Google Play Protect malware/sensitive-permission warning;
2. Samsung Auto Blocker / sideload restrictions;
3. Android Package Installer / parsing error;
4. package/signature conflict;
5. unsupported ABI/minSdk/device policy.

Попросити точний screenshot і точну фразу помилки. Не вимикати/не обходити Play Protect та Auto Blocker, не просити користувача встановлювати сумнівні APK. Для false positive — перевірити рекомендації Google Play Protect appeal / офіційний тестовий канал.

## 6. Ресерч конкурентів (останній огляд був до 25.11.2026; перевірити релізи ще раз перед зміною engine)

| Проєкт | Суттєве для передачі |
|---|---|
| [AirMusic](https://www.airmusic.app/) | Закритий комерційний еталон. Користувач особисто підтвердив, що AirMusic працював на його Samsung + HomePod mini + YouTube Music. |
| [Airvia](https://github.com/jazzy1133/airvia) | Kotlin Android sender, MIT. Автор заявляє реальний HomePod mini test, transient HAP pairing, ALAC, AudioPlaybackCapture, per-app capture, Quick Settings, diagnostics. На останньому огляді стабільний реліз був v1.3.5 (31.10.2026), v1.3.9 (25.11.2026) був prerelease. Найперспективніший альтернативний engine для proof-of-concept, але фізично на цьому Samsung не тестувався. |
| [centuryplay](https://github.com/g8row/centuryplay) | Kotlin Android sender, AGPL-3.0. Поточний engine. Має AirPlay 2, transient pairing, MediaRoute2, Quick Settings, HomePod mini SETUP fixes. |
| [AirSonic](https://github.com/chunguangwei/AirSonic) | Android AirPlay/DLNA; останній відомий реліз v1.0.0 (26.08.2026). PolyForm Noncommercial — не переносити код у комерційний/публічний продукт без перевірки ліцензії та дозволу. |
| [airplay2-rs](https://github.com/lmcgartland/airplay2-rs) | Rust sender, GPL-3.0, alpha. README повідомляє про discovery/pairing/RTSP/audio і PTP/multi-room тести з HomePod mini; багато TODO/unstable API. Не готовий drop-in Android engine. |
| [AirAudio](https://play.google.com/store/apps/details?id=net.thankai.airaudiostream), [ToneRelay](https://tonerelay.com/android/), [Passerelle](https://play.google.com/store/apps/details?id=ch.quantumliquid.passerelle) | Комерційні конкуренти/еталони функцій. Код/реалізацію не можна вважати відкритою. |

Ліцензійний ризик: перехід на Airvia MIT може спростити форк/інтеграцію, але треба порівняти якість, тести, модульність і підтвердження реальної роботи на HomePod. Не переписувати engine лише через новизну проєкту.

## 7. Рекомендований план для наступного агента

### P0 — встановлення та безпека (до подальшого UI/функцій)

1. Взяти чистий clone `main` і відтворити v0.9 build.
2. Проаналізувати **реальний merged AndroidManifest** і повний permission/component inventory. Не лише grep для трьох permission strings.
3. Переглянути всі exported Activities/Services/Providers, intent-filters, receivers, cleartext traffic, debug endpoints, backup, debuggable, Shizuku remnants, notification listener remnants.
4. Витягти APK signing certificate та package metadata.
5. Окремо відтворити чисту першу інсталяцію на Samsung Fold 8 Ultra/Android & One UI versions. Зафіксувати Play Protect / Auto Blocker / Package Installer result. Жодних security bypasses.
6. Зробити мінімальний тестовий build із тим самим package/signing profile (і, якщо потрібно, окремий throwaway package для чистого install test), щоб відділити installation classification від функціональної помилки.
7. Налаштувати стабільний keystore secret (після переведення public repo в private) і test certificate continuity.

### P1 — вибір AirPlay engine

1. Взяти Airvia stable release, не prerelease, перевірити LICENSE/MIT, build instructions, actual code/tests, minimum Android/targetSdk, dependency inventory.
2. Порівняти Airvia і centuryplay на однакових сценаріях: HomePod discovery, transient HAP pairing, RTSP SETUP, timing, ALAC/PCM, reconnect, MediaRoute2, background capture, Android 17 permissions.
3. Не замінювати engine без вимірювань і регресійних тестів. Користувач має AirMusic як working reference на тому самому обладнанні.

### P2 — YouTube Music source capture

1. Перевірити Android AudioPlaybackCapture source policy у фактичній версії YouTube Music на Samsung.
2. Перевірити чи `addMatchingUid(ytmUid)` справді повертає frames; якщо 0 frames, відобразити `source app blocks capture` окремим state.
3. Тестувати без захоплення DRM/protected content і не обходити capture policy.
4. Порівняти app-specific capture з повним capture upstream (тільки в тестовому build), щоб довести, що тиша пов'язана саме з UID filter чи source policy.

### P3 — UX

1. Зберегти вибір HomePod окремо від Connect.
2. Показувати окремі кроки: permission → device found → pairing → stream setup → capture active → audio sent.
3. Залишити Stop/Volume/Refresh/Quick Settings/diagnostics.
4. Перевірити зовнішній і внутрішній екрани Fold та landscape.
5. Зробити accessibility labels, disabled/loading/error states, без автоматичного Connect при простому виборі пристрою.

### P4 — апаратна валідація

Обов'язково протестувати на реальному Samsung + HomePod mini:

- first install;
- запуск після перезавантаження;
- local Wi-Fi device discovery;
- pairing + RTSP SETUP;
- реальний звуковий сигнал / чутний трек YouTube Music;
- remote volume;
- screen off 10–30 хвилин;
- Wi-Fi off/on, перемикання точки доступу;
- Stop/reconnect;
- Quick Settings;
- HomePod update/software version;
- повторний запуск без випадкової зміни збереженої колонки.

## 8. Команди та build

На корені репозиторію:

```bash
python3 -m unittest discover -s tests -v
bash build-linux.sh
```

Windows: PowerShell `./build-windows.ps1`.

Потрібні Git, Python 3, JDK 17, Android SDK platform 35, build-tools 35.0.0, NDK 27.2.12479018, CMake 3.22.1. `prepare.py` клонує upstream і створює `_centuryplay`; далі Gradle task у `_centuryplay`.

GitHub Actions: вкладка Actions → `Test and build HomePod Music v0.9.0`; актуальний workflow `.github/workflows/build-apk.yml`.

## 9. Що не можна вважати встановленим фактом

- Не підтверджено, що v0.9 проходить Play Protect на Fold.
- Не підтверджено, що HomePod mini реально pairing/connect/play з нашим APK.
- Не підтверджено, що YouTube Music на твоїй версії Android дозволяє AudioPlaybackCapture.
- Не підтверджено, що HomePod з'явиться саме у внутрішньому Cast меню YouTube Music.
- Емуляторні тести не перевіряють AirPlay/HomePod hardware.
- Попередні твердження в чаті про повне/«фізичне» тестування не підтримані наявними фактами.

Наступний агент має починати з репозиторію та відтворюваних тестів, а не з довіри до попередніх розмовних підсумків.
