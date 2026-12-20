# Завдання наступному AI/Kotlin-агенту — HomePod Music

Ти — Senior Android/Kotlin engineer із досвідом AirPlay 2, MediaProjection, AudioPlaybackCapture, Android MediaRoute2, mDNS/Bonjour та HomePod.

## Репозиторій

https://github.com/igor123412312/homepod

Починай з `main`, HEAD на 20.12.2026: `d67b5f87255f10555dfc282ea0112b980d4150d2`.

Перед будь-якими змінами прочитай `HANDOFF_HOMEpod_MUSIC_UK.md` і перевір стан коду самостійно. Репозиторій містить patch/overlay, не повний Android project: `prepare.py` клонує `g8row/centuryplay` v2.1.2 на commit `e241344a61008936186718ee0b2feec40ab81e79`, застосовує патчі й генерує `_centuryplay`.

## Продуктова мета

Власний Android app для Samsung Galaxy Fold 8 Ultra → YouTube Music → Apple HomePod mini через AirPlay 2. Без root, домашнього сервера та залежності від AirMusic. Користувач вже підтвердив, що AirMusic працює на цьому телефоні з цими колонками, але жодна версія HomePod Music ще не встановилася.

## Пріоритет №1 — встановлення

Користувач показував Google Play Protect warning про потенційний доступ до чутливих даних. Не припускай, що конкретна permission є єдиною причиною. В v0.9 уже видалені NotificationListenerService, Shizuku provider, зайвий ACCESS_LOCAL_NETWORK; debug HTTP log server bind to loopback. Потрібно:

1. Повністю проаналізувати merged Manifest з реального APK: всі permissions, services, exported components, providers, receivers, intent-filters, cleartext, backup, debuggable, Shizuku and notification remnants.
2. З'ясувати точний Android/One UI version Samsung Fold 8 Ultra і відтворити **чисту першу інсталяцію**.
3. Відокремити Google Play Protect від Samsung Auto Blocker, Package Installer, package/signature/ABI/minSdk errors. Попросити точний screenshot/error text, якщо не вистачає даних.
4. Не вимикати і не обходити Play Protect або Auto Blocker. При false positive — готувати коректну діагностику/офіційну апеляцію або офіційний тестовий distribution route.
5. Увімкнути стабільний signing key через GitHub Secret. Логи run v0.9 підтверджують, що `HOMEPOD_DEBUG_KEYSTORE_BASE64` був порожнім; кожна runner debug build може отримувати інший сертифікат. Репозиторій зараз public: приватні secrets/key не додавати, доки власник не переведе його в Private.

## Пріоритет №2 — перевірка та вибір рушія

Порівняй фактичний код і тести:
- centuryplay v2.1.2 (поточний engine, AGPL-3.0): https://github.com/g8row/centuryplay
- Airvia (MIT, Android Kotlin, AirPlay 2/HomePod): https://github.com/jazzy1133/airvia
- AirSonic (PolyForm Noncommercial; обережно з правами): https://github.com/chunguangwei/AirSonic
- airplay2-rs (GPL-3.0, alpha, Rust): https://github.com/lmcgartland/airplay2-rs
- AirMusic — proprietary working reference on user's Samsung: https://www.airmusic.app/

Попередній research (до 25.11.2026) назвав Airvia найперспективнішим новим кандидатом, але це не доводить, що він краще працює на конкретному HomePod. Перевір актуальні релізи на дату роботи. Не мігруй engine без build + hardware tests.

## Пріоритет №3 — YouTube Music audio capture

Поточний patch використовує Android `AudioPlaybackCaptureConfiguration` і `addMatchingUid(ytmUid)`, Shizuku вимкнений. Перевір на реальній версії YouTube Music, чи система реально віддає audio frames. Capture policy Android/джерела може блокувати запис; не обходити DRM чи політику джерела. Якщо capture returns silence, відокреми це від AirPlay/receiver transport failure.

## Пріоритет №4 — UX

Поточна v0.9 має programmatic native Android Views, темний UI, saved speaker, permission button, refresh, select, connect, stop, volume, open YTM, advanced/PIN, diagnostics, Quick Settings. Перевір актуальні файли `overlay/`. UI v0.9 модернізований, але не Jetpack Compose. Критично: вибір колонки не повинен одразу підключати її; Connect має бути явною дією.

## Поточний build/test статус

GitHub Actions run `45498091025` (24.11.2026) завершився SUCCESS:
- Python patch tests;
- Gradle assembleDebug + JVM tests + androidTest assembly;
- APK ZIP integrity;
- permission manifest check;
- apksigner checks;
- Android 15/API35 emulator UI smoke tests.

Це **не** тест Play Protect, не інсталяція на Samsung, не AirPlay pairing і не playback на реальному HomePod. Artifact `HomePod-Music-v0.9.0-debug-APK`, ID `14970516317`.

## Обов'язкові результати роботи

Не просто напиши план. Відтворюй build, виправляй код, додавай тести й показуй результати з посиланнями на workflow/artifacts. Чітко маркуй:

- PASS — реально виконаний автоматичний/емуляторний тест;
- NOT TESTED — потрібен фізичний Samsung/HomePod;
- BLOCKED — немає доступу або даних.

Після змін дай:
1. перелік змінених файлів;
2. root cause кожної знайденої проблеми з доказами;
3. звіт permissions/merged manifest/signing;
4. build + Python/JVM/UI test status;
5. APK/artifact link;
6. покрокові дії власника для фізичного тесту на Samsung;
7. що ще не можна гарантувати.

Не стверджуй, що HomePod відтворює звук, доки це не перевірено фізично. Не плутай Google Cast picker у YouTube Music із Android MediaRoute2 Output Switcher. Дотримуйся AGPL-3.0 або обґрунтовано переходь на ліцензійно сумісний рушій.
