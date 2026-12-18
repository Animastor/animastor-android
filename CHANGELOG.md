# Changelog — animastor-android

Нормативно — `animastor-docs` (`CHANGELOG.md`, `architecture/ORCHESTRATION_V2.md` §11,
паритет — `architecture/ANDROID_WEB_PARITY.md`). Здесь — краткая запись по репозиторию.

## 0.8.16 (53) — 2026-12-19 — редактор: перетаскивание границ юнитов без перекрытий (ветка `fix/editor-timing-drag`)

- Нормативно — `animastor-docs` `05-frontend/PLAYER_STATE.md` «Тайминги юнитов» (ручная правка), `05-frontend/VBOOK_V5_API.md`
  §4.4, `architecture/ANDROID_WEB_PARITY.md` (web `frontends/app` `timingDrag.ts`). Отчёт —
  `reports/2026-12-19/apk-0.8.15-and-manual-timings.md`.
- `TimingDrag.kt` `clampUnitDrag`: юнит ≥ 200 мс (`MIN_UNIT_MS`), маркер не заходит за соседа (не ближе 200 мс к началу
  предыдущего / концу следующего; последний — до конца аудио). `EditFragment.handleRangeChange` берёт его, маркер
  останавливается на пределе (`setSelectionRange`).
- Отказ `PUT /timings` (400 / 409, `@animastor/player` 0.5.2) или сбой → `loadTimelineData()` (раньше ошибка глоталась, на экране
  оставались несохранённые границы).
- Тесты: `TimingDragTest` (6), `PlayerQueueRefreshTest` +1 (смена только `?v=` сторибоарда → обновление очереди). Версия 0.8.16 (53).

## 0.8.15 (52) — 2026-12-19 — плеер: одни границы юнитов для смены модуля, субтитров и «Старт» (ветка `fix/player-unit-boundaries`)

- Нормативно — `animastor-docs` `05-frontend/PLAYER_STATE.md` «Тайминги юнитов», `architecture/ANDROID_WEB_PARITY.md`
  (web `@animastor/web-player` 0.3.2). Отчёт — `reports/2026-12-19/player-subtitles-out-of-sync.md`.
- `PlayerGate.unitStarts` — один список начал юнитов: свой `start_ms`, если есть и не раньше предыдущего, иначе начало предыдущего +
  `durationMs`; отсутствующий `start_ms` больше не читается как 0. `unitIndexAt` (цикл позиции в `PlayFragment`: смена модуля и
  субтитры), `unitStartMs` («Старт» с модуля), `unitEndMs` (гейт видео) берут его.
- Причина: `indexOfLast { (startMs ?: 0) <= pos }` при `start_ms: null` у юнитов 2 и 3 (sc-42f603b3, `@animastor/player` 0.5.0)
  с начала сцены выбирал юнит 3 — как в web.
- Версия 0.8.15 (52). Тест: `PlayerUnitTimingsTest` (6).

## 0.8.14 (51) — 2026-12-19 — плеер перечитывает очередь при показе вкладки (ветка `fix/player-stale-queue`)

- Нормативно — `animastor-docs` `05-frontend/PLAYER_STATE.md` «Повторный показ «Плеера»», `architecture/ANDROID_WEB_PARITY.md`
  (web `@animastor/web-player` 0.3.1). Отчёт — `reports/2026-12-19/voice-pin-not-applied.md`.
- `PlayFragment.onHiddenChanged(false)` → `PlaybackViewModel.refreshQueueIfChanged`: книга уже в плеере → `GET /playback-queue`;
  порядок / версионные URL / длительность / черновик отличаются (`queuePlaysDifferently`) → мягкое обновление, как после
  генерации; иначе ничего. Другая книга → `ensureInitialized`. Отложенный внешний переход (`pendingExternalSeek`) — свой путь.
- Версия 0.8.14 (51). Тест: `PlayerQueueRefreshTest`.

## 0.8.12 (49) — 2026-12-18 — окно входа не открывается пачкой (ветка `fix/auth-dialog-loop`)

- Нормативно — `animastor-docs` `architecture/AUTH_IMPLEMENTATION.md` §4, `architecture/ANDROID_WEB_PARITY.md`.
- Одно окно входа на приложение (`SingleWindow` в `AuthDialog`): пока форма или панель аккаунта на экране, новое окно не создаётся.
- «Отмена» = «не сейчас» (`AuthStore.dismissedWithoutLogin`): после закрытия формы без входа автоматические приглашения не
  открываются до явного действия — кнопка аккаунта, генерация, VBook, импорт, экспорт/скачивание, новая книга, смена экрана
  (`AuthStore.noteUserAction`) — или до входа.
- Фоновые GET не зовут вход (`LoginRequiredInterceptor.isBackground`): к `events|version|image-states` добавлены
  `generate/progress`, `generate/stream`, `progress-stream`, `agent-status`, `status`, `assets-state`, `layer-config`.
  `POST`/`PUT` по тем же путям приглашают, как раньше.
- Генератор при 401 не крутит опрос: пауза до входа (`PollLoginPause`), в строке сводки — «Войдите, чтобы видеть книгу и ход
  генерации». Без открытой книги прогресс не опрашивается. `ResilientReloader`: `LoginRequiredException` не повторяется.
- Версия 0.8.12 (49). Тесты: `LoginRequiredInterceptorTest`, `AuthStoreAutoPromptTest`, `SingleWindowTest`, `PollLoginPauseTest`;
  `testDebugUnitTest` 628/0. Отчёт — `reports/2026-12-18/android-auth-dialog-loop.md`.

## 0.8.11 (48) — 2026-12-18 — «Проверьте ступни» у рефа A (ветка `feat/hero-check-feet`)

- Нормативно — `animastor-docs` `05-frontend/HERO_CARD.md` §6, `architecture/ANDROID_WEB_PARITY.md`.
- Кандидат A с `check_feet: true` — жёлтая строка «Проверьте ступни: подошвы у края кадра» вместо вердикта «не прошёл».
  Закреплённый реф A с `outfit.check_feet: true` — та же пометка и подсказка «Если ноги обрезаны, создайте новые варианты».
  Ключи `hero_feet_note`, `hero_outfit_feet_hint` (ru/en); без поля — ничего. Общая с web фикстура `imageProfile.fixture.json`.
- Версия 0.8.11 (48); APK release собран, не выложен. Тесты: `ImageProfileTest` (JVM), `testDebugUnitTest` — файл OK.

## 0.8.10 (47) — 2026-12-18 — экраны автоматических референсов и карточка героя (ветка `feat/image-refs-auto-ui`)

- Нормативно — `animastor-docs` `architecture/IMAGE_REFERENCES.md` §2, §5.4, §8.1, `05-frontend/HERO_CARD.md` §6, `VBOOK_V5_API.md` §4.6, §5.
- Настройки слоя «Изображение»: выбора «По описанию / По референсам» нет, остался режим «Качество / Черновик»; `PUT layer-config`
  шлёт только `image_reference_mode`, `affected` — только с режимом. Строка «Картинки рисуются по референсам героев» / «Картинки
  рисуются по описанию: нет подходящего GPU-сервера» в настройках и Генераторе.
- Генератор: «По тексту: имя — причина» для всех `image_refs_text`. Карусель: `no_reference` — без приглушения, «без референса»,
  не «Устарело»; подсказка «Нарисован по описанию героя, без референса». Ручная серия — 409 `no_reference_worker`: «Нет подходящего
  GPU-сервера для референсов. Кадры рисуются по описанию.». Общая с web фикстура `imageProfile.fixture.json`.
- Дополнение владельца 6–8: портрет, кандидаты портрета, реф одежды и его кандидаты в карточке героя открывают полноэкранный
  просмотр (крестик, клик вне, Esc, «Назад»; `dialog_edit_zoom`); пустой кандидат — «Создаётся» и три плавно растущие точки
  (`HeroCreatingDots`, без анимации при `ANIMATOR_DURATION_SCALE = 0`); иконка Генератора пульсирует золотым во время серии из
  карточки — `GenerateViewModel.noteHeroSeriesStarted` по `command_id` опрашивает `GET /generate/progress` (backend не менялся).
- Тесты (JVM): `ImageProfileTest`, `ImageStatesTest`, `HeroCardControllerTest` (6–8); `testDebugUnitTest` 614/0, `./apk-build.sh release` OK.
  На устройстве не проверено.

## 0.8.9 (46) — 2026-12-17 — профиль картинок книги и «Одежда» облика (ветка `feat/image-profile-ui`)

- Нормативно — `animastor-docs` `05-frontend/HERO_CARD.md` §6 «Экран рефа A», `architecture/IMAGE_REFERENCES.md` §2.3, §6.4, §7.1 (web — `bf34a2c`).
- Настройки слоя «Изображения»: «По описанию» / «По референсам», «Качество» / «Черновик» (`ImageProfileController`). Запись —
  только после числа устаревающих картинок и подтверждения; генерация не запускается.
- Карточка героя: блок «Одежда» (`HeroOutfitLogic`), «Проверьте приметы», предупреждение о пустой одежде, «Устарело картинок: N»
  с командой только картинок. На экране от 840dp — рядом с портретом, уже — под ним. Сервер без маршрута — блока нет.
- Портрет, закреплённый кодом (`origin: auto`), не запирает команды; «Создать заново» видна и при исчерпанных сериях.
- Генератор: «Готовим референсы: …», пропуски и 409 без референса героя; подпись под строкой — до трёх строк (была одна).
- Тексты 409 голоса, портрета и одежды различаются.
- Тесты (JVM): `ImageProfileTest` на общей с web фикстуре `imageProfile.fixture.json`. На устройстве не проверено.

## 0.8.8 (45) — 2026-12-17 — устаревшие кадры в карусели (ветка `feat/editor-image-states`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §7.5, `05-frontend/VBOOK_V5_API.md` §4.6 (web — `7588226`).
- `GET /book/{id}/image-states` (`ui/editor/ImageStates`): кадр изменился после генерации → картинка приглушена, плашка
  «Устарело» у соседней карточки, «Модуль N · устарело» у текущей, в зуме — только подпись; подсказка — долгим нажатием.
- Запрос один на книгу: открытие, любая запись в книгу, чужое изменение, конец генерации, закрытие «Героев», возврат в редактор.
  Ошибка, 401 или старый backend — плашек нет, вход не запрашивается.
- Исправлено: картинка модуля хранилась на устройстве без версии, и после перегенерации карусель и зум показывали старую.
  Теперь копия привязана к версии (`&v=`), хранится одна на модуль; при сбое сети показывается прежняя.
- Тесты (JVM): `ImageStatesTest`, `UnitPictureTest`, `LoginRequiredInterceptorTest`. На устройстве не проверено.

## 0.8.7 (44) — 2026-12-13 — карусель с постоянными слотами (ветка `feat/carousel-slots`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §7.1, задача 12б (web — 7д).
- Три слота постоянной ширины (`CarouselSizes`), каждая карточка — по центру своего: текущая не сдвигается от картинок
  соседей. Без картинки — 3:4 и не шире слота (было 480×320dp на 1280×800, стало 240×320dp). Соседняя — не шире 0,8
  текущей и не выше её.
- Кнопка сворачивания — отдельной строкой над карточками, правую не перекрывает.
- Текст на карточке без картинки — целыми строками по её высоте (`PaperText`), подпись — в одну строку.
- Тесты (JVM): `CarouselSizesTest`. На устройстве не проверено.

## 0.8.6 (43) — 2026-12-13 — события «книгу изменили» (ветка `feat/book-events`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §6.3, `05-frontend/EDITOR_ENTITY_CRUD.md` «События
  книги», задача 13г (web и Android).
- `network/BookEvents` (OkHttp `EventSource`): пока редактор на экране — `GET /book/{id}/events`. Чужое событие → книга
  перечитывается, черновик сверяется по §6.3; своё — нет. Обрыв → снова через 3 с; поток не открылся дважды подряд →
  `GET /book/{id}/version` раз в 30 с. Редактор скрыт — подписки нет, пропущенное видно по версии при возврате.
  401/403/404 (в том числе backend без событий) → подписка молча выключается.
- `X-Client-Id` (случайный на процесс) во всех записях (`ClientIdInterceptor`).
- Перечитывание по чужому событию ждёт конца своего сохранения.
- Тесты (JVM): `BookEventsTest`, `EditorViewModelTest`, `PollRequestsTest`. На устройстве не проверено.

## 0.8.5 (42) — 2026-12-13 — планшет в альбомной, сетка «Герои» (ветка `feat/tablet-landscape`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §7.2, §7.3, `05-frontend/HERO_CARD.md` §2, задача 12.
- Планшет в альбомной (`EditorLayout.isWide`: `smallestWidth` ≥ 600dp, ширина окна ≥ 800dp): лента слева, посередине
  карусель, чипы, дорожка и развёрнутый быстрый блок, справа инспектор (`InspectorPanel`, 38 % ширины, не уже 420dp) —
  вместо шторки. По умолчанию «Модуль», выбор держится между модулями; на странице — её «Ещё».
- Поворот: открытая шторка становится инспектором и обратно (`EditorViewModel.frame`), черновик цел.
- «Герои»: плиток в ряд — сколько помещается по 140dp (`HeroGrid`), портрет 3:4 в рамке, у «Только голос» рамка
  пунктирная, у диктора значок динамика (`HeroFrameView`).
- Тесты (JVM): `EditorLayoutTest`, `HeroCardControllerTest`. На устройстве не проверено.

## 0.8.4 (41) — 2026-12-13 — `if_rev` у сцены, страницы и локации (ветка `feat/entity-rev`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §6.3, задача 13в (web и Android).
- `DraftSaver`: `PATCH` модуля, сцены, страницы и локации несёт `if_rev` — `rev` книги, с которой сверен черновик, или
  более новый из ответа (модуль и сцена делят один `rev`). Backend без `rev` → поля `if_rev` нет, тела прежние.
- 409 `rev_conflict`: правки цели ждут, у первого изменённого поля и в списке правок — «Сцену изменили в другом месте» с
  выбором; «Оставить моё» повторяет со свежим `rev`. Если на сервере другое значение у того же поля, вопрос один — у поля.
- Тесты (JVM): `DraftTest`, `EditorViewModelTest` (тела на проводе). На устройстве не проверено.

## 0.8.3 (40) — 2026-12-13 — дорожка по сцене, «Готово», модуль без id (ветка `feat/quick-gaps`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §2, §4, задача 11г (web и Android).
- Дорожка (`TrackLoads`, `EditFragment.loadTimelineData`): читается один раз на сцену или страницу. Смена модуля в той же
  сцене двигает только выделение, звук не обрывается. Законченная генерация и внешнее изменение книги — читается заново;
  идущий звук генерация не обрывает. Новая сцена останавливает звук сразу, а не после ответа сервера.
- Раскрытое поле быстрого блока: кнопка «Готово»; она и нажатие на название закрывают поле и прячут клавиатуру.
- Шторка «Модуль» у модуля без `id`: «У модуля нет id, поля недоступны» вместо пустой.
- Превью — до двух строк, текст модуля — до трёх (`EditorLayout.previewLines`; вид не изменился, web приведён к нему).
- Тесты (JVM): `TrackLoadsTest` (новый), `EditorLayoutTest`. На устройстве не проверено.

## 0.8.2 (39) — 2026-12-13 — доводка быстрого блока, портреты в сетке «Герои» (ветка `feat/quick-polish`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §2, §4, §4.2, §6.6, задача 11в (web и Android).
- Чипы кадра — сразу под каруселью (`chipsFrame`), рассказчика в них нет (`EditorLayout.chipHeroIds`).
- Раскрытая строка быстрого блока: только название и поле. `FullTextNotice` в быстром блоке — одна строка.
- `PreviewText` режет превью по месту: «…» встаёт вместо знака препинания перед ним.
- Сетка «Герои»: портрет через `HeroPortraitView`, монограмма — если портрета нет. Устаревший портрет ещё и обесцвечен,
  как на web.
- Тесты (JVM): `EditorLayoutTest`. Ключи черновика и тела запросов прежние. На устройстве не проверено.

## 0.8.1 (38) — 2026-12-13 — текст модуля и негатив в быстром блоке, портреты в чипах (ветка `feat/quick-text`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §4, §4.2, §11 П2; паритет —
  `architecture/ANDROID_WEB_PARITY.md` (E4). Эталон — web `7e5f756` (задача 7г).
- Быстрый блок модуля: `text` — первой строкой (до трёх строк превью), под ней `FullTextNotice`; `image.negative` — вторым
  полем раскрытого промпта, в свёрнутой строке — «+ негатив». В шторке «Модуль» остались id, тип и `audio.*`.
- Переход к негативу из списка несохранённого раскрывает промпт (`EditorLayout.QUICK_ROW_OF`).
- `ui/heroes/HeroPortrait.kt` (новый): портрет героя в чипе кадра, монограмма — если картинки нет. Кэш превью по sha общий
  с карточкой героя. Ключи черновика и тела запросов прежние.
- Тесты (JVM): `EditorLayoutTest`. На устройстве не проверено.

## 0.8.0 (37) — 2026-12-13 — новая раскладка редактора и автосохранение (ветка `feat/layout-v2`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` (§2–§9, §12 задачи 10 и 11), паритет —
  `architecture/ANDROID_WEB_PARITY.md` (E2–E10). Эталон — web `16fbf8b`.
- Вкладки, плавающий «+», «+/−» и кнопка «Сохранить» убраны. Экран: позиция со значком черновика → карусель → дорожка →
  быстрый блок и чипы → лента кнопок. Уже 420dp — только иконки; при открытой клавиатуре лента скрыта.
- `FrameSheet` — шторки «Модуль», «Сцена», «Аудио», «Глава»; `BookScreenDialog` / `HeroCardDialog` — «Книга», «Герои»,
  «Локации» на весь экран. Шторка и экраны переживают поворот (`EditorViewModel.screens`, `childFragmentManager`).
- `QuickBlock` — промпт, действие, план; у страницы — текст, озвучка, стиль и «Ещё». Чипы героев и локации кадра.
- `CarouselLayout` — свайп, карточка по пропорциям картинки (не выше 40% экрана), обводка текущей, «⋮».
- Автосохранение (`DraftSaver.autosave`): уход из поля, смена единицы, закрытие шторки и экрана, уход в фон. Не больше
  одного отложенного; поле с ошибкой или конфликтом ждёт, остальные уходят; после обрыва сети — повтор сам.
- `FullTextNotice` — «Пересобрать из модулей». Времена дорожки — под волной. Новая сцена и модуль встают после текущих.
- Исправлено: плитка «Добавить героя» при чётном числе героев схлопывалась в 1 px; кнопки без заливки не читались в
  тёмной теме.
- Тесты (JVM): `EditorLayoutTest`, `AutosaveTest`, правки `DraftTest`, `EditorViewModelTest`, `EditorScreenTest`. На
  устройстве не проверено.

## 0.7.5 (36) — 2026-12-13 — единый черновик редактора (ветка `feat/editor-draft`)

- Нормативно — `animastor-docs` `05-frontend/EDITOR_LAYOUT_V2.md` §6 и §11 (П3, П4), паритет —
  `architecture/ANDROID_WEB_PARITY.md` (E1). Раскладка вкладок не менялась (задача 10).
- `ui/editor/` (новое): `DraftStore` / `DraftFields` / `DraftSaver` — чистый Kotlin, близнецы web `draftStore` /
  `draftFields` / `draftSave`; `DraftStorage` — файл черновика по `book_id` (`noBackupFilesDir/editor-drafts`, tmp +
  rename); `EditorViewModel` (activity) — черновик, вкладка, открытая карточка героя, вопрос при уходе из книги;
  `DraftViews`, `SceneLookPatch` — поля и состояние на экране.
- Одна «Сохранить» на весь редактор, страницы и карточку героя: запрос на цель, только изменённые поля, затем одно
  перечитывание книги. Своих кнопок у страницы и карточки героя больше нет. Переход по ленте и вкладкам правок не теряет;
  открытие, импорт, создание другой книги и удаление открытой спрашивают «Сохранить / Не сохранять / Отмена».
- Конфликты (значение изменилось на сервере, 409 `rev_conflict`) — «Взять с сервера / Оставить моё».
- Исправлено: очистка метаданных книги, «Без озвучки» и очистка паузы страницы до сервера не доходили (Gson выбрасывал
  `null` из тела); локации уходили целиком, а не изменёнными полями; поворот экрана повторно импортировал `.vbook`, с
  которым открыли приложение.
- Тесты (JVM): `DraftTest`, `EditorViewModelTest`, `EditorScreenTest`, `SceneSaveTest`. На устройстве не проверено.

## 0.7.4 (35) — 2026-12-12 — редактор портил юнит при сохранении (ветка `fix/editor-save-fix`)

- Нормативно — `animastor-docs` `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-12), web — та же ветка.
- Было: PATCH нёс поля всех открытых вкладок вместе с `unit_id`, и сервер писал их в юнит. Правка вкладок «Сцена» и
  «Аудио» терялась, в юнит попадали `scene_title`, `style`, `location`, `env`, `voice`, `full_text`.
- `ui/SceneSave.kt` (новый): тело по активной вкладке, только изменённые поля; `unit_id` — только у «Модуля»; голос и
  текст сцены — `audio.voice` / `audio.full_text`. Без изменений запрос не уходит.
- Тесты (JVM): `SceneSaveTest` — те же случаи, что web `sceneSave.test.ts`.

## 0.7.3 (34) — 2026-12-12 — карточка героя: устаревший референс (ветка `feat/hero-reference-staleness`)

Версия поднята — APK не собран и не выложен.

- Нормативно — `animastor-docs` `architecture/IMAGE_REFERENCES.md` §7.1, `05-frontend/HERO_CARD.md` §6; паритет —
  `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-12), web — та же ветка.
- `stale`: портрет / кнопка воспроизведения приглушены, «… референс устарел», «Перегенерировать»; команды голоса и закрепление
  доступны без «Открепить» (`VoiceBlock.locked`). Загруженный — предупреждение (`HeroModel.passportChangedNote`).

## 0.7.2 (33) — 2026-12-12 — история чата ИИ-ассистента (ветка `fix/assistant-chat-history`)

Версия поднята, **готово к публикации** — APK не собран и не выложен.

- Нормативно — `animastor-docs` `architecture/AI_ASSISTANT_HISTORY.md`, паритет —
  `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-12), web `fix/assistant-chat-history`. Backend —
  `@animastor/assistant` 0.7.0 и список сессий (`updated_at DESC`, без пустых, `preview`).
- `network/PollRequests.kt`: `/ai/sessions` в `NO_STORE_GET_PATHS`.
- `ui/AiAssistantFragment.kt`: при входе и по «+» сессия в БД не создаётся (её создаёт сервер с первым
  сообщением, `session_id` приходит в meta/done); открывается первая строка серверного списка; ошибка загрузки
  списка — сообщение об ошибке, а не пустой список; режим сессии применяется при открытии
  (`AssistantMode.getById`).
- `ui/AiSessionListHelpers.kt` (новый): результат загрузки (`Loaded` / `Failed`) и строка списка — время
  изменения + `preview` (первое сообщение), `mode` только запасной текст.
- `repository/ChatSessionModels.kt` — `ChatSessionApi.preview`.
- Тесты (JVM): `AiSessionListHelpersTest` (ошибка сети ≠ пустой список), `PollRequestsTest` (+`/ai/sessions`).
  `lintVitalRelease` и APK не собирались; на устройстве не проверено.

## 0.7.0 (31) — 2026-12-12 — редактор: страницы в карусели (ветка `feat/editor-pages-carousel`)

Версия поднята, **готово к публикации** — APK не собран и не выложен.

- Нормативно — `animastor-docs` `05-frontend/VBOOK_V5_API.md` §8 «Лента редактора»; паритет —
  `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-12), web `feat/editor-pages-carousel`. Backend не менялся.
- `ui/EditorTape.kt`: лента из `playback_order` — сцена даёт свои юниты, страница один элемент. По ней работают
  карусель, стрелки и зум; ручной обход `chapters[].scenes[]` в `updateCarousel` / `navigateUnit` убран.
- Карточка страницы: `GET /scene/:book/_pages/:page_id/image` (`Repository.getPageImage`, копия в памяти
  ревалидируется по ETag), «Не сгенерировано», зум, подпись с сервера.
- Панель страницы в редакторе вместо `PageEditorDialog` (удалён); на обложке — «Удалить обложку», на титуле главы —
  «Пересобрать титул». Таймлайн — озвучка страницы целиком без маркеров, без озвучки скрыт.
- Поздний ответ картинки прежнего элемента не ложится на новую карточку; переход на другой юнит / страницу из
  Навигатора сбрасывает несохранённые поля (раньше — только смена сцены).
- Тесты (JVM): `testDebugUnitTest` 475/0 (`EditorTapeTest`, `PageImageTest`), `lintVitalRelease` OK. На устройстве
  не проверено.

## 0.6.0 (30) — 2026-12-12 — карточка героя: портреты обликов и кандидаты (ветка `feat/hero-portraits`)

- Нормативно — `animastor-docs` `architecture/IMAGE_REFERENCES.md` §6.4, §9.5, `05-frontend/HERO_CARD.md` §6; паритет —
  `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-12, п. 12 закрыт), web `feat/hero-portraits`. Backend — deploy-f91f64d.
- Полоса портретов обликов, блок кандидатов (вердикт, закрепить, «Использовать всё равно» с подтверждением, снять,
  удалить, «Создать заново», ручная серия, загрузка), превью / «Сделать портретом» / удаление у `image_refs[]`.
- Ревью против маршрутов прода: при выборе облика читаются его кандидаты (раньше блок оставался пустым); список
  одного облика не показывается под другим; файлы картинок и голоса без `@Streaming` (тело читалось в главном потоке);
  миниатюры кэшируются по sha256 и не качаются заново на каждом опросе; двойной тап не шлёт команду дважды; кроп,
  `outdated`, вердикт закреплённого и `warnings` — как в web.
- Тесты (JVM): `testDebugUnitTest` 467/0; `./apk-build.sh release` — BUILD SUCCESSFUL (lintVital). На устройстве не проверено.

## 0.5.0 (29) — 2026-12-10 — плеер: черновой просмотр несгенерированного (ветка `feat/player-preview`)

- Нормативно — `animastor-docs` `architecture/VBOOK_FORMAT_V5.md` решения 21 (поправка 10.12) и 23,
  `05-frontend/VBOOK_V5_API.md` §4, `05-frontend/PLAYER_STATE.md` «Черновой просмотр»; паритет —
  `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-10), web `@animastor/web-player` 0.3.0. Backend —
  `@animastor/player` 0.4.0.
- Очередь (`repository/BookModels.kt` `queueRefs`): элементы `GET /playback-queue` с `mode` `ready` или `preview`
  (`none` пропускается; без `mode` — старый сервер — по `playable`). `SceneRef.preview`, `previewText`;
  длительность черновика — `preview_duration_sec`; аудио и видео у черновика не запрашиваются.
- Сцена-preview — тихий путь (`handleSilentChunk`): юниты сторибоарда на их `duration_ms`, субтитры,
  «Не сгенерировано» на юните без картинки, затем следующий элемент. Страница-preview — шторы + `preview_text`
  крупно по центру (`pageText` в `fragment_play.xml`, `pageUnit()`) на `preview_duration_sec`.
- Метка «Черновик» (`draftLabel`, сверху слева, мелко), пока текущий элемент — черновик и плеер не IDLE;
  подсказка «Начните генерацию…» — только если нет ни ready, ни preview (`PlayOverlay.kt`: `shownCount`,
  `currentPreview` → `draft`).
- Тихий путь: старт с юнита внешней перемотки (по id) или восстановленной позиции (таймлайн юнитов,
  `silentUnitAt`), «позиционированная пауза» при внешней загрузке; при повороте позиция тихого элемента —
  начало текущего юнита (`silentUnitStartMs`).
- Тесты (JVM): `PlayerPreviewTest` (очередь ready/preview/none, старый сервер, страница-preview, сцена-preview,
  позиция), `PlayOverlayTest` (черновик, подсказка). `testDebugUnitTest` 455/0; `./apk-build.sh release` —
  BUILD SUCCESSFUL (lintVital).

## 0.4.1 (28) — 2026-12-09 — плеер: «Не сгенерировано» не перекрывает подсказку (ветка `fix/player-not-generated-overlay`)

- Нормативно — `animastor-docs` `05-frontend/PLAYER_STATE.md` «Подсказка и бейдж «Не сгенерировано»»; паритет —
  `architecture/ANDROID_WEB_PARITY.md` (решение 2026-12-09), web `@animastor/web-player` 0.2.1.
- В очереди `GET /playback-queue` нет ни одного `playable` → в центре только подсказка «Начните генерацию…
  «Генератор»», без бейджа; строка статуса — одна: «Не сгенерировано» (не повторяет подсказку).
- Есть играемые, а текущий элемент не сгенерирован → бейдж `iuMissingOverlay` вверху сцены
  (`top|center_horizontal`, отступ 12dp), не по центру; статус — фаза плеера, без второго «Не сгенерировано».
- Решение — чистая функция `ui/PlayOverlay.kt` (`playOverlay`), вход — число играемых из очереди и флаги движка;
  готовность на клиенте не вычисляется. Тест `PlayOverlayTest` (те же случаи, что web `playOverlay.test.tsx`).

## 0.4.0 (27) — 2026-12-08 — VBook 5, шаг 5b: тонкий клиент (ветка `feat/vbook-v5`)

- Нормативно — `animastor-docs` `05-frontend/VBOOK_V5_API.md` §1–§7; паритет — `architecture/ANDROID_WEB_PARITY.md`
  («VBook 5 — шаг 5 (web) → шаг 6 (Android)»), повтор web-шага 5 (`animastor-web` `feat/vbook-v5`).
- Главное правило: порядок, подписи (`label`, `display_label`), готовность (`state`, `playable`), длительности и
  версии медиа приходят **только с сервера**. Клиент ничего не нумерует, не собирает URL и не выводит готовность.
- Модели/API: `book.cover`, `structure.parts[]`, глава `title`/`type`/`number_text`/`display_label`/`title_page`/
  `part_id`, сцена `display_label`, `playback_order[]`, `layer_config`; методы `getPlaybackQueue`, `patchPage`,
  `addCover`, `deleteCover`, `rebuildTitlePage`.
- Удалено: `/chunk/*` и `ChunkResponse.kt`, `GET /book/{id}/cover` и обложка-битмап, lazy-parse, `cover_iu_*`,
  `*_real`, `total_chunks`, `scene_list`, `is_special`, `display_number`, `display_index`, `chapter_title`,
  `chapter_index`, `chunk_id`, обход сцен `sceneRefs`, глава-обложка, `cancel-worker type:"cover"` и строки `cover`.
- Плеер: очередь — только `GET /playback-queue`; играются элементы `playable: true`, остальные пропускаются.
  Страница — одна картинка на `duration_sec` + её аудио; нет картинки → шторы. Фон до старта — `background.image`,
  иначе шторы. Кэш медиа — по полному URL с `?v=` (новая версия → новый файл, старые вытесняются).
  Позиция — пара `gen_chapter_id`/`gen_scene_id` (страница — `_pages`/`page_id`); очередь перезапрашивается после
  генерации.
- Навигатор: строки из `playback_order` (`label`), главы — `display_label`, страницы — отдельные строки, состояние —
  `state` очереди (`navigate_state_*`), миниатюры — `image.url` сторибоарда.
- Генератор: подписи из `label`/`labels.*`, счётчики «сцены N/M · страницы N/M» (`by_layer[].items`), `assets-state` v5
  (`states`, `audio_placeholder`, `scenes`, `pages`), скоуп «с текущего места» от страницы, 409
  `book_not_registered` → `layer_config_not_registered`.
- Редактор: панель страницы (`PATCH /pages/:pageId`: текст, озвучка/голос, стиль, промпт, `hold_seconds`, «без
  озвучки»), «Добавить/Удалить обложку» с подтверждением и `cleanup`, «Пересобрать титул», название главы — `title`.
- Импорт: позиция после импорта — первый элемент `playback_order`; подписи ассистента и карточки героя — с сервера.
- Тесты: `VBookV5Test` (фикстуры §2/§4.1: очередь, навигатор, редактор страницы, прогресс, assets-state),
  `TaskStatusHelpersTest` переписан на `label` очереди; `testDebugUnitTest` 435/0.

## 0.3.13 (26) — 2026-12-06 — автореференс голоса, этап 1 (ветка `feat/auto-voice-reference`)

- Нормативно — `animastor-docs` `architecture/AUTO_VOICE_REFERENCE.md` §0, `05-frontend/HERO_CARD.md` §2, §6;
  backend `feat/auto-voice-reference` (orchestration 2.1.0, vbook-runtime 0.9.0).
- Панель генерации: у строки аудио — «Готовим голоса: диктор, Иван» (`voices_preparing` команды) и
  «Пропущено сцен: N — голос не удалось создать» (`skipped_voice_auto_failed` / `skipped_voice_reference_broken`).
- 409 при старте: `voice_reference_required` (сломанный референс) и новый `auto_exhausted` — свой текст по коду
  («Откройте карточку героя… «Создать заново»»), диктор называется «диктор»; ссылки на несуществующую вкладку
  «Голоса» больше нет.
- Карточка героя: «создан автоматически» + «Заменить» (вместо «Открепить»), жёлтый «прослушайте» (`verdict: review`),
  «Создать заново» → `POST /voice/auto-reset` (сломанный референс; без референса — сброс счёта попыток),
  «Перегенерировать N сцен» → `GET /voice/affected` (чтение) и по нажатию `POST /generate {scope: scenes, layers}`;
  у кандидата — «авто · серия S, кандидат N».
- Сетка героев: цветная точка «●» под строкой характеристик плитки героя с автоголосом (жёлтая — «прослушайте»).
- Исправлено: тост на 409 показывал английское сообщение сервера — теперь свой текст по коду (`StartError.VoiceRequired`).
- Тесты: `TaskStatusHelpersTest`, `GenerateApiV2Test`, `HeroCardControllerTest` (+4), сторожа `GeneratorButtonsTest`
  (путь POST /generate из карточки — только по нажатию) и `GenerationStartArmingTest`; `testDebugUnitTest` 414/0.

## 0.3.12 (25) — 2026-12-06 — референс голоса: вердикт approved / review / retry_needed (ветка `feat/voice-ref-verdict-tail`)

- Паритет с web (`HeroCard.tsx` `VerdictNotes`), нормативно — `animastor-docs` `architecture/VOICE_REFERENCES.md` §5.6,
  `05-frontend/HERO_CARD.md` §6. Backend policy 3: `verdict`, `verdict_warnings`, `head_check`, `tail_check`.
- `review` (verification `passed`): «Сделать референсом» остаётся, состояние «проверьте» и жёлтая строка
  «Проверьте: <причины>» (расхождение текста, секунды до первого / после последнего слова, лишние слова там,
  «нет разметки слов»); распознанный текст — и при `transcript_review`.
- `retry_needed` из-за `head_excess` / `tail_excess` — как failed (без «Использовать всё равно»), с секундами.
- `approved` = как passed; сервер без `verdict` — поведение прежнее.
- Хелперы `HeroModel.isReviewCandidate / verdictNotes / secondsLabel`, `HeroCardLogic.verdictLine`;
  `VoiceEdgeCheck` в `HeroApi.kt`. JVM-тесты на тех же случаях, что web.

## 0.3.11 (24) — 2026-12-05 — плеер: сцена без готового аудио играет заглушку (ветка `fix/player-placeholder-fallback`)

- Причина: `reports/2026-12-05/player-placeholder-fallback.md` — после озвученной главы плеер
  останавливался на неозвученной: «Scene …: Audio not ready for …». Нормативно — `animastor-docs`
  `05-frontend/PLAYER_STATE_MACHINE_DESIGN.md` §«Сцена без готового аудио». Паритет с web
  (`@animastor/web-player` 0.1.1, `sceneFallback.ts`).
- `PlaybackViewModel.fetchSceneData`: `audio_ready=false` — не исключение, а сцена с пустым аудио и юнитами
  раскадровки (заглушка: тишина, юниты по `duration_ms`, субтитры, картинка или плейсхолдер). Исключение —
  только при сбое запроса статуса.
- `PlayerSceneFallback.kt` (чистый): `resolveScenePlayback` → `AUDIO` / `PLACEHOLDER` / `NOTHING`;
  `NOTHING` — сообщение на 2 с и переход к следующей сцене (`PlayFragment.handleNothingToPlay`).
  `emitScene` сбрасывает `errorMessage` предыдущей сцены (как web).
- Тихий цикл юнитов больше не стоит на сцене без картинок (раньше — опрос раз в 5 с без конца);
  Play/Pause на беззвучной сцене до первого ExoPlayer ставит паузу, а не перезапускает сцену.
- Тесты: `PlayerSceneFallbackTest.kt` (фикстуры web-набора).

## 0.3.10 (23) — 2026-12-05 — референс голоса: распознанный текст, «Использовать всё равно» (ветка `feat/voice-ref-cer-override`)

- Паритет с web (`HeroCard.tsx` `VoiceReferenceBlock`): у непрошедшего кандидата — «Распознано: …»
  (лишнее — выделено, недостающее — зачёркнуто, `transcript_diff`) и «расхождение N % при пороге M %»;
  «Использовать всё равно» (только при `overridable`) → AlertDialog → `POST /voice/reference {override: true}`
  (`HeroCardController.pinOverride`); бейдж «подтверждён вручную» (`reference_verification_override`).
- «Закрепить» → «Сделать референсом»; подсказка в блоке без референса (`HeroModel.showChooseHint`).
- Хелперы `HeroModel.canOverrideCandidate / transcriptSegments / cerPercent / showChooseHint`,
  `HeroCardLogic.canOverride / showHeard / heardText` — JVM-тесты на фикстурах web.

## 0.3.8 (21) — 2026-11-28 — удалена legacy-оркестрация (ветка `chore/remove-legacy-orchestration`)

- Убран индикатор «книга изменена» на экране Редактора (решение владельца 28.11): `GenerateViewModel.dirtySummary`,
  наблюдатель и `updateDirtyIndicator` в `EditFragment`, `TextView dirtyIndicator` в `fragment_edit.xml` (строка
  сохранения теперь крепится к `updateNotice`). Источником значения был ответ удалённого `/regenerate`. Модель
  `DiffSummary` осталась — это часть ответа `diffBook`. Индикатор героя (`HeroModel.dirtySummary`) не тронут.
  Паритет: web `EditPage` (`edit-dirty`).
- Генератор: отрисовка остановленной строки — только `failed`; `blocked` / `interrupted` были состояниями
  legacy-реестра задач, оркестрация v2 их не выдаёт. Удалены строки `task_status_blocked`, `task_status_interrupted`,
  `task_interrupted`, `task_blocked_no_worker`. Классификатор `TaskStatusHelpers` не менялся (как пакет
  `@animastor/web-generator` в web). Паритет: web `GeneratePage`.
- Версия 0.3.8 (21): изменился код, который попадает в сборку.

## 0.3.7 (20) — 2026-11-28 — удалены legacy-эндпоинты backend: чистка клиента (ветка `chore/remove-legacy-endpoints`)

- `network/PollRequests.kt`: из no-store убраны `progress-panel` и `generation*` (роуты удалены на backend,
  `ORCHESTRATION_V2.md` §11.3) — паритет с web `api/client.ts` и backend `middleware/no-store.js`.
- `ui/TaskStatusHelpers.kt` `classifyStartError`: отказ старта распознаётся только в форме `/generate`
  (`code: layer_disabled`, `disabled_layers`) — паритет с web `commandErrors.ts`.
- Комментарии (`BackendApi.kt`, GenerateViewModel / Fragment, GeneratorCommands, GenerationStartArming) обновлены.
  UI не менялся. `testDebugUnitTest` 379/0 (+1). Версия APK 0.3.7 (20).

## 0.3.6 (19) — 2026-11-27 — no-store для `/book/:id/generate/*` (ветка `fix/gen-listen-nostore`)

- `network/PollRequests.kt` `isNoStorePath`: добавлен `/book/:id/generate(/…)` — `GET /generate/progress` идёт с
  `Cache-Control: no-store` (`NoStoreInterceptor`); `/generate-next` — по умолчанию. Тот же список, что у web
  `api/client.ts` и backend `middleware/no-store.js`. `PollRequestsTest` — те же фикстуры, что web.
  `testDebugUnitTest` 378/0. Версия APK 0.3.6 (19).

## 0.3.5 (18) — 2026-11-27 — generate API v2 (ветка `feat/generate-api-v2`)

- Генератор говорит с новым API оркестрации (ADR ORCHESTRATION_V2 §11.1–11.2):
  `POST /book/:id/generate` `{scope, layers, mode, client_action_id}`, `POST /generate/stop`,
  `GET /generate/progress`, SSE `GET /generate/stream` (`network/GenProgressStream.kt`).
  Вместо `/regenerate`, `cancel-generation`, `progress-panel`; `build_id` из ответа больше не читается.
- Диалог масштаба слоя — две кнопки: «Сгенерировать недостающее» (`mode:"missing"`) и
  «Перегенерировать» (`mode:"all"`, подтверждение, если область шире сцены). VBook «Сгенерировать всё» — без изменений.
- `client_action_id` = id нажатия (`GeneratorCommands.userAction`); повтор того же id сервер возвращает
  как `existing`.
- Стоп трёх видов: ■ строки → `{command_id}`, ■ раздела → `{layer}`, «Стоп всё» → `{}`; VBook / обложка —
  по-прежнему `cancel-worker` (не слои оркестрации, задача H).
- Прогресс — агрегат §9 (`GenerateApiV2.aggregateToPanel` → прежняя модель строк); `/progress-stream`
  остаётся только для событий VBook / анализа.
- Удалены мёртвые декларации: `resumeBootstrap`, `triggerNextWindow`, `getGenerationState`,
  `regenerateBook(new_book)` (+ `regenerateBookScoped`, `cancelGeneration`, `getProgressPanel`) и их модели.
- Тесты: `GenerateApiV2Test` (те же фикстуры, что web `generateApi.test.ts`), `GeneratorButtonsTest`,
  `GeneratorCommandsTest`, `BootstrapIdempotencyTest` обновлены.
- **Совместимость:** нужен backend с `/generate*` (ветка `feat/generate-api-v2` backend). APK 0.3.4 и старше
  продолжают работать на старых именах до шага 5 удаления legacy.
