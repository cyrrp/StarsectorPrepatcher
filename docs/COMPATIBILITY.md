> Project home:
> [StarsectorPrepatcher — overview, installation and downloads](https://github.com/kirpoly/StarsectorPrepatcher)

---

# Совместимость и применение патчей

Единый agent не сравнивает SHA-256 игры, JAR или target-классов. Каждый `patch.*`, включая
hyperspace-патчи из `starfarer.api.jar` и `starfarer_obf.jar`, независимо проверяет локальный
контракт фактически загружаемого JVM bytecode и точное число изменяемых sites.

Поэтому перевод, меняющий строки или constant pool класса, не требует отдельного снимка hash. Если
локальная структура нужного метода сохранилась, патч применяется; если изменилась — fail-open
пропускает только этот патч и оставляет соответствующий участок vanilla.

## Classloader-архитектура и Faster Rendering

Prepatcher 0.25.1 targets Starsector 0.98.5a-RC10 on Windows and Linux. The agent manifest declares `Can-Retransform-Classes: false`. Selection occurs before game targets load.

The build adapts the agent's private ASM reader to accept the JVM preview minor version
for the highest class file major version that ASM already accepts. The reader preserves the
preview flag. This does not enable preview features in the JVM or add support for new bytecode
structures. The build stops for review if ASM changes the expected version check.

- `JAVA17_STANDARD` uses normal instrumentation on Java 17–26.
- `JAVA27_STANDARD` covers vanilla Java 27+, including Java 28. Before patch matching it repairs illegal dotted obfuscator member names in game classes. The replacement preserves UTF-8 length and declaration/reference agreement.
- `FR_AGENT_CHAIN` consumes the bytes repaired by Faster Rendering. Load one merged FR agent with `Premain-Class: com.genir.renderer.agent.Agent` before Prepatcher. Versions v1.0.8, v1.1.0 and v1.1.1 use this probe. A temporary observer checks a synthetic declaration, its self-call and the defined method bodies.

On Java 27+ Prepatcher checks the effective agent arguments and requires its own agent to be last. An unchanged probe with no active FR selects vanilla. An unsafe mutation, failed configured FR probe, orphaned FR runtime or ambiguous agent configuration aborts startup with `fatal-incompatible-java-route`. The chosen profile and probe outcome are published in `starsector.prepatcher.javaCompatibilityProfile` and `starsector.prepatcher.javaCompatibilityProbe`.

Все patch stages входят в один `OrderedTransformerPipeline`. Каждый stage получает текущие bytes;
его `null` означает «оставить текущие», а не «вернуться к исходному JAR». Порядок закреплён в
metadata: AoTD economy completion → scheduler bridge → fork compatibility → fast-forward
presentation → structural plan → read-only UI economy → Market/Trade/Industry mutation →
detached-cargo contract → market-open localization → commodity-data contract → AoTD market-open
context → AoTD detached-cargo context → direct-market observer. Вход класса сохраняется до
завершения всей атомарной цепочки; явный отказ stage или необработанное исключение откатывает класс
к этому входу. Stage возвращает invocation-local outcome; system properties служат диагностикой,
а не каналом управления. Повторный отказ с той же причиной не становится успехом. Вложенный вызов
pipeline имеет отдельную транзакцию, параллельные вызовы не разделяют её состояние.

Статусы и сообщения об успехе публикуются после решения транзакции. При откате предварительные
`APPLIED`/`READY`/`PASSED` заменяются на `ROLLED_BACK_PIPELINE`, успехи не увеличивают счётчики;
причина отказавшего stage сохраняется. `ALREADY_APPLIED` описывает существующий входной post-state.
У самостоятельного transformer вне pipeline диагностика публикуется при его завершении записи.
Java-27 normalization остаётся входом транзакции, поэтому откат не возвращает незаконные имена.

The instrumentation callback excludes bootstrap and platform classloaders before creating a diagnostic transaction. Injected payload classes belong to the game lookup anchor's loader.

```text
agent loader
└─ com.starsector.prepatcher.agent.*       config, ASM, transformer, RuntimeInstaller

system/game loader
├─ com.fs.starfarer.api.Global             lookup anchor
├─ com.fs.starfarer.api.StarsectorPrepatcherRuntimeBridge
├─ com.fs.starfarer.api.StarsectorPrepatcherHooks
├─ com.fs.starfarer.api.StarsectorPrepatcherHyperspaceHooks
├─ com.fs.starfarer.api.StarsectorPrepatcherTempModHooks
└─ com.fs.*                                transformed targets and argument types
```

Payload-classfile'ы остаются обычными entries внутри agent JAR, но control plane никогда не
ссылается на них статически. `RuntimeInstaller` читает entries с префиксом
`com/fs/starfarer/api/StarsectorPrepatcher` как bytes, получает `Global` через system loader и
определяет payload через `MethodHandles.privateLookupIn(...).defineClass(...)`. Exact-пакет
`com.fs.starfarer.api` нужен для package lookup. Внешний descriptor configuration bridge содержит
только JDK types (`Object`, `Path`), поэтому agent control plane не разрешает payload-классы.

Transformer регистрируется лишь после успешной установки и настройки всего payload. Для каждого
target, который вызывает typed runtime, loader должен быть identity-equal loader'у runtime. При
несовпадении bytes не меняются, а статус становится `SKIPPED_LOADER`, что предотвращает поздний
`LinkageError` и делает несовместимость видимой.

В `sound.Sound` патч `patch.startupLogAggregation` удаляет сопоставленный pure-INFO блок inline. Для этого участка достаточно structural marker и точного числа sites. В поставляемых профилях патч отключён.

## Карты нормалей GraphicsLib

[Карты нормалей](PATCHES.md#карты-нормалей-graphicslib) используют общую область
`startupScope` в игровом `ResourceLoaderState`. В `TextureLoader` после
`startupLogAggregation` проверяются формат, происхождение буфера, оба способа загрузки
в GL и освобождение того же буфера. Для FR проверяется передача того же объекта данных
от декодирования до объекта текстуры с согласованными размерами. Если точка получения
пикселей не найдена, загрузчик не меняется. В таком случае сравнение в GraphicsLib
возможно только после штатного чтения с GPU.

При публикации текстуры без отпечатка RGB или RGBA через уже проверенную точку
`newVanillaTextureHandler` допускается запрос к `com.genir.renderer.bridge.context.DeferredDDS`
из того же загрузчика, что и объект данных FR. Проверяются методы и типы результатов
`capture`, `matches`, `pending`, `content`, `observe`, `uploaded` и `decoder`.
В игровом байткоде нет прямой ссылки на эту необязательную возможность FR.
Проверка опирается на идентичность объекта текстуры, регистрации, её данных и менеджера,
сверяет GL ID, путь, размеры и число уровней. До и после чтения файла FR подтверждает
состояние `UNLOADED` и тот же обработчик. При передаче имени или повторном использовании
номера другой текстурой прежняя запись недействительна.

При отсутствии связи DDS с пикселями запоминаются байты успешной передачи из
зарегистрированного обработчика FR. Для записи связи требуется подтверждение FR
о привязке и размерах при чтении уровня 0 и соответствие результата тому же запросу
GraphicsLib. Удаление или изменение через менеджер текстур снимает подтверждение.
При отсутствии API, сведений об окружении или действующей отложенной загрузки остаётся
штатное чтение с GPU. Проверка готового PNG и выбор поставщика выполняются также
при наличии связи DDS. Подтверждённое чтение при первом проходе позволяет пропустить
временную загрузку нерезидентной карты по тем же условиям. Для прямого запроса
разрешения на пропуск нет. При отключении `patch.graphicsLibPerSpriteNormalCache`
Prepatcher не собирает связи DDS.

Сжатые [копии нормалей](PATCHES.md#сжатые-копии-автоматических-нормалей)
используют те же точки начала и конца обхода и подтверждения PNG. Отдельных
правок байткода GraphicsLib для BC7 нет. После закрытия приёма исходных текстур
Prepatcher ищет `com.genir.renderer.overrides.loading.textures.NormalMaps` в том же
загрузчике, что и каталог FR. Проверяются сигнатуры `pixels`, `mipmaps`, `enable`
и поддержка OpenGL 4.2 либо `GL_ARB_texture_compression_bptc`. При восстановлении
AFAP без обхода FR может вызвать `resumeBc7(Class)` из `initFastRendering()V`
для подключения чтения и обработки оставшихся заданий до входа в игру.

При отсутствии интерфейса или поддержки GPU остаётся PNG. Библиотека из `lib/bc7`
загружается при первой потребности в кодировании. Ошибка загрузки или записи
не отменяет генерацию PNG и проверку уже готовых копий. Сжатие применяется к PNG
RGBA8 со сторонами от 1 до 8192. Приоритет уже выбранного DDS Vram Optimizer
и специальная обработка `TEXTURE_ALPHA_ADDER` сохраняются. Для автоматически
созданного имени `cache/<ключ>___<тип и кадр>_normal.png` FR проверяет путь
выбранного ресурса GraphicsLib. Для потока без пути требуется совпадение байтов
с файлом GraphicsLib. При неверном DDS или
отказе GL используется исходная PNG. В очереди FR размеры известны сразу, а запрос
внутреннего формата получает фактический ответ GL после выполнения команды.

Второе чтение готового PNG перед пропуском временной загрузки можно опустить только
на потоке обхода, в том же вызове и с той же записью индекса. Обе проверки должны
видеть штатный `com.fs.starfarer.settings.StarfarerSettings$1` из загрузчика игры
и один и тот же `LinkedHashSet` в единственном открытом статическом поле типа `Set`
у `com.fs.graphics.TextureLoader`. Проверяются размер, время записи и создания,
а также ключ файла, если его предоставляет система. Символические ссылки запрещены.
При изменении атрибутов, неизвестном обработчике, для новой карты, после постановки
задания BC7 или ошибки при его подготовке требуется проверка всего содержимого.
Повторная проверка поставщика, регистрации исходного спрайта и его геометрии обязательна.

Для штатного запроса mipmap предполагается, что внутри этого вызова никто не переписывает
файл с восстановлением всех проверяемых атрибутов. Такая правка может остаться незамеченной
до следующего запроса. Для новой проверки, в том числе между запусками, это допущение
не используется.

Цели FR и GraphicsLib необязательны. Агент не загружает их для поиска. Для
`FileLoaderFast` требуется именно загрузчик игры, для `TextureData` допускается и
потомок. Оба должны видеть привязки своих помощников из загрузчика игры. Для GraphicsLib
проверяются также `SpriteAPI` и `Global`. Чужой загрузчик или подмена привязки дают
`SKIPPED_LOADER`. В FR проверяются запись корней в конструкторе, поиск в каталоге
и classpath, создание адаптера и единое место возврата списка потоков. После правки
дополнительно проверяются поле экземпляра и привязки конструкторов. Без изменения FR
его каталог сохраняет обычные правила видимости новых файлов.

После освобождения области отдельный запрос может найти список новых имён через
текущий `FileLoaderFast`. Проверяются единственная фабрика `C`, тип загрузчика,
синтетическое поле `spp$issuedNormals`, тип списка и его принадлежность загрузчику.
Перед публикацией повторно проверяется, что каталог по-прежнему активен. Если доступ
к полю невозможен или каталог сменился, список прежнего загрузчика не пополняется.
Разрешение публикации отдельного запроса не даёт разрешения на пропуск загрузки.

Для `TextureData` выбор и правка выполняются одним планом. Требуются оба обхода, запись
общего хеша, переход от проверки флага к исходному спрайту, чтение GL, обе загрузки карты,
выбор файла и кодировщика, обработка результата записи, флаги mipmap и ветка публикации
с учётом видеопамяти. Удаление временной текстуры должно быть вызовом `glDeleteTextures(I)V`
у `org/lwjgl/opengl/GL11` или моста FR. Несовпадение общей части запрещает правку класса.

- Публикация новых PNG в каталоге FR (бит 8) не требует совпадения формулы. Нужен
  подтверждённый кодировщик JDK и совпадение результата с прочитанным файлом. Иной
  кодировщик обслуживает исходный вызов, его результат не даёт разрешения на пропуск.
- Замену арифметики (бит 4) и кэш (бит 1) разрешает только полное совпадение обработки
  пикселей, размытия, вычисления нормалей и упаковки каналов. Проверяются источники
  значений и отсутствие использования временных переменных за границами заменяемой области.
  При несовпадении обе части исключаются. Остаётся исходная формула, индекс для этой
  операции не читается и не пополняется.
- Подбор кандидатов для предзагрузки (бит 2) требует трёх форм обхода и всех связей
  между внутренними методами. Публичный вход сохраняется и не получает чужой индекс.
  При несовпадении остаются списки поставщика.

Только при выборе вычисления изображения план добавляет начало сбора имён перед
аргументом первого обхода и передачу имени между проверкой алиаса и флагом генерации.
Обработчик изображения получает запись именно текущего вызова. Эти три точки проверяются
вместе. Выбор пути выполняет текущий каталог FR на потоке загрузчика. Подготовка не читает
classpath, не закрывает неоткрытый файловый адаптер и не меняет порядок поставщиков.
Приём результата не зависит от того, совпали ли имена или порядок с первым обходом.

Причина исключения компонента записывается в журнал. Для `ALREADY_APPLIED` требуются маска
выбранного плана, обёртки, точное расположение вызовов, передача записи одного запроса,
границы и цели переходов. Частичная установка или несогласованная маска дают
`SKIPPED_STRUCTURAL`. Ошибка проверки исходника или PNG запрещает попадание, ошибка
сохранения индекса не прерывает загрузку текстур. Версия архива и его хеш не заменяют
структурную проверку.

## Звук на Windows

[Смена устройства вывода](PATCHES.md#смена-устройства-вывода) входит в structural plan.
LWJGL проверяется отдельно от обязательных игровых классов. Уже загруженный AL остаётся
без изменений (`SKIPPED_LOADED`). Для другого загрузчика, неоднозначной цепочки от массива
путей до `nCreate`, неизвестного порядка инициализации или неполного набора внедрений
трансформация не выполняется. Все три вызова проверяются вместе. На Linux и при выключенном
ключе класс не переписывается и DLL не загружаются.

При создании звука агент использует `lib/windows/FollowDefaultAudioDevice.dll` и собственную
сборку [OpenAL Soft 1.25.2](https://github.com/kcat/openal-soft/releases/tag/1.25.2)
под именем `StarsectorPrepatcherOpenAL.dll`. Она содержит [изменения стереомикшера](PATCHES.md#смена-устройства-вывода).
Лицензии и архив изменённых исходников `openal-soft-1.25.2.tar.gz` лежат рядом с DLL.
В архив входят описание изменений `STARSECTOR.txt`, применённый патч и сценарий сборки
`build-starsector.sh` для MinGW-w64.
Проверяются функции и поддержка уведомлений, версия игры и хеши DLL не участвуют в выборе.
При недоступной библиотеке или отсутствии поддержки сохраняется исходный поиск LWJGL.
После неудачной попытки открыть устройство остаются штатные кандидаты. При активном патче
другой OpenAL-прокси может не получить управление. Для работы такого прокси отключите патч.

Обработчик события только отмечает смену устройства воспроизведения. Переключение и остановка
наблюдения синхронизированы. Успех требует и открытия выхода, и подтверждения `ALC_CONNECTED`.
Если выход недоступен, монитор повторяет попытку
через две секунды без пересоздания контекста или загрузки другой DLL посреди игры.

## Кэш привязок RC10

Кэш создаётся при первом запуске и хранится в одном локальном файле. Архив мода поставляется
без него. При обновлении поверх старой установки агент проверяет оставшийся файл по обычным
правилам при старте в `premain`. В ключ входят
содержимое каждого источника, из которого поиск получает байткод, его роль и порядок разрешения,
реализация правил поиска и формат записи. Для проверки содержимого используется SHA-256.
Это ключ повторного использования результата. Новая контрольная сумма запускает обычный поиск
по установленным файлам Windows или Linux.

Сохраняются имена, дескрипторы и определённые по байткоду причины отсутствия привязок.
Текущий профиль выбирает компоненты заново при каждом запуске. Ошибка чтения игрового источника
требует диагностики и исключает повторное использование результата для этого источника.
Отсутствующий, повреждённый или устаревший кэш пересчитывается автоматически. Новый снимок
публикуется атомарно из временного файла в том же каталоге. При невозможности записи текущий
процесс использует найденные в памяти привязки. Загрузка класса по-прежнему проверяет точки
патча в байтах, полученных после предыдущего агента.

## Native game namespaces

Builder and agent derive bindings from the installed game. The build uses a private JAR view for
typed Java payloads and tests. At runtime the bindings connect the names used in matchers and
payloads to the corresponding native classes and members. Collisions receive reversible aliases.
A round trip must preserve instructions, declarations and metadata. The player archive contains
neither the build view nor a mapping table.

The transaction consumes canonical bytes, converts a successful result back to native
names before committing diagnostics, and rolls back to its original native input on
failure. Mandatory Java-27+ name repair remains preserved on rollback. Runtime payloads
are translated before definition in the game loader, including the selection-indicator
reflection bridge; repaired member names must not become illegal again after Faster
Rendering has run. On Java 17–26, output translation preserves the exact incoming native
member spelling by owner, kind and descriptor, including declarations and handle references.
A dotted member is restored to its underscore spelling only when that exact repaired symbol
was present in the input and the dotted symbol was absent. Plain Java 17 keeps its original
dotted names; this does not enable global name repair on that route.

Bootstrap- and platform-loader classes are excluded before parsing, regardless of their
package names. In particular, Java 28's `org.xml.sax` and `org.w3c.dom` classes must never
reach the game-bytecode ASM remapper. This is a loader-ownership boundary, not a growing
package exclusion list. Application and child mod loaders still reach normal patch checks.

Both builders create canonical compile-time JAR copies only under `.build/canonical-core`.
Native game/runtime validation remains separate from this build-time representation.

## Жизненный цикл патча

1. Найти ровно один целевой метод по имени и descriptor.
2. Найти ожидаемые symbolic call/field/allocation sites.
3. Через ASM `Analyzer<SourceValue>` проверить происхождение receiver, аргументов и local values.
4. Отличить три состояния: исходный код, уже установленный этим агентом патч и
   конфликт/неоднозначность. Владение подтверждается отдельным private synthetic marker вместе с
   полной postcondition, а не только похожим вызовом hook или inline guard. Для inline fast paths
   дополнительно сверяются вся входная последовательность, data-flow полей и исходный remainder
   метода. Marker использует стабильную версию patch schema и не меняется при обычном SemVer bump
   релиза.
5. Изменить отдельную копию текущего класса.
6. Проверить postconditions: точные имена/descriptors и число hooks, отсутствие заменённых sites,
   точную wiring-схему wrapper и неизменность public/protected API.
7. Сериализовать, повторно прочитать класс и прогнать все concrete methods через
   `Analyzer<BasicValue>` + `BasicVerifier`.
8. Передать проверенный candidate следующему stage. Внутри structural envelope отказ отдельного
   патча сохраняет предыдущий candidate; во внешнем `OrderedTransformerPipeline` явный отказ stage
   откатывает всю объявленную class-level группу. Успехи structural envelope до завершения этой
   транзакции предварительны.

Строковые литералы, constant-pool ordering, line numbers и debug metadata не являются частью
решения о совместимости. Поэтому переводы и изменения несвязанных методов не блокируют патчи.

### Адаптированные startup и terrain surfaces

[Разбор JSON](PATCHES.md#разбор-json-при-запуске) применяется к текущему `LoadingUtils`
после `loadingTextReader` и `startupLogAggregation`. Эти два патча остаются независимыми.
Проверяются статический метод с двумя строками, входы локального буфера, единственный
конструктор из его текста, прямой возврат результата и границы обработчика `JSONException`.
Между `NEW JSONObject` и вызовом конструктора допустимы метки и номера строк, но не
кадр стека. Такой кадр может ссылаться на удаляемую инструкцию создания объекта.
Дополнительное чтение состояния, пути или посторонний вызов внутри пропускаемого участка
исключают применение. Повторная проверка требует маркер, обе привязки к исходному тексту,
переход при промахе на исходную нормализацию и возврат только при попадании. Помощники
вызываются как статические методы класса. В кадре стека при промахе ожидается одна
ссылка типа `JSONObject`, в начале аварийной очистки одна ссылка типа `Throwable`.

Проверка переходов охватывает также цели вне линейного участка нормализации.
Переход с подменой текста по имени файла, вход в обработчик в обход исключения
и выход в обход очистки исключают применение соответствующей части плана.

В `ResourceLoaderState` проверяются передача загрузчика в `SpecStore` и последующие
`ModPlugin.onApplicationLoad` либо цепочка FR `initFileLoaders → initSpecStore → initMods`
на том же экземпляре. Обе формы требуют единственного нормального выхода. Установленный
план дополнительно требует охвата всей области обработчиком, который освобождает таблицу
и повторно бросает исходное исключение. При несовпадении формы класса применяется обычное
правило `SKIPPED_STRUCTURAL` для этого класса. Один план `startupScope` проверяет маску
и аргумент входа. Бит 1 включает таблицу документов, бит 2 — таблицу пикселей. При нулевой
маске область не открывается. Обе таблицы освобождаются и при исключении. Вне области
документы разбираются штатно, попадание в индекс нормалей требует чтения пикселей GL.

Для FR вход `init(Map)` остаётся у FR и AFAP. Восстановление AFAP, которое не вызывает
`initMain`, не открывает область. При создании снимка область уже закрыта до входа в
титульный экран. Получение текста средствами FR или AFAP и актуальность предоставленного
ими текста остаются ответственностью поставщика.

[Диагностика строк CSV](PATCHES.md#диагностика-строк-csv) затрагивает отдельный
статический метод. Требуются единственные места записи ячейки, добавления объекта
и формирования сообщения о последней строке. Проверяются источники массива и объекта,
сброс состояния парсера и переход к следующей записи. После добавления объекта
не должно быть пути к его изменению до создания новой строки. Любое несовпадение
оставляет метод без изменений с `SKIPPED_STRUCTURAL`. Повторная проверка требует
единственного вызова помощника с исходным массивом и отсутствия прежнего форматирования.

При замене загрузчика CSV агентом FR проверка читает полученный от него класс.
Входной метод передаёт исходный текст и флаг диагностики в `parseCSV(String, boolean)`,
возвращающий `CSVLoader$CSVData`, и добавляет результат `csvRow(List, List)` в массив.
Вход и сборка строки не должны форматировать объект. Единственный вызов
`JSONObject.toString(2)` в парсере должен передавать результат прямо в сообщение
`last added row` и далее в выбрасываемое `JSONException`. При выполнении этих условий
`NOT_NEEDED` сохраняет байткод FR без маркера Prepatcher. Проверка повторяется
после следующих преобразований класса. Несовпадение даёт `SKIPPED_STRUCTURAL`.

[Поиск при сборке данных](PATCHES.md#поиск-при-сборке-данных) использует отдельные
участки загрузчиков. Для `Rules` порядок применения — `startupLogAggregation`,
`rulesLiteralParser`, `ruleIdIndex`. Последний проверяет обход набора, конфликт
идентификаторов, ветвление и добавление именно в просмотренный набор. В `SpecStore`
после `startupLogAggregation` проверяются восемь вызовов обработки фракций, привязки
обработчиков, выбор коллекции и отдельный обход частот корпусов. Подбор не меняет
порядок вызовов и не подменяет их тела. Патчи читают результат предыдущих правок,
а прежние постусловия проверяются повторно.

Для AshLib и AoTD допустим загрузчик игры или его потомок. AshLib должна видеть
привязки помощника из загрузчика игры. Чужой загрузчик даёт `SKIPPED_LOADER`. У AshLib
требуются все три вызова из загрузки одного корабля, у AoTD — ветка промаха после
проверки карты и исходный `String.contains`. Изменения веток, источников запроса или
привязок исключают правку соответствующего класса. В загрузчиках с локальным индексом
проверяются единственная инициализация при входе, все чтения и отсутствие перезаписи.
Для частных копий методов проверяются дескриптор, передача добавленного аргумента и кадры
стека. В фильтре пакетов чертежей все три метода меняются вместе, только при совпадении
получателя итератора, исходной проверки тегов, удаления элементов и последующей сортировки.

The unique `Rules` loader body with descriptor `(Ljava/lang/String;Lcom/fs/starfarer/loading/ResourceLoaderState;)V` must contain all nine literal parsing sites. Its orchestration caller is preserved.

`LoadingUtils.o00000(Ljava/io/InputStream;)Ljava/lang/String;` requires the eleven-call reader body, including the final BOM test and conditional removal on the same local. Only this complete shape may use `readUtf8NormalizedWithoutBom`. This patch is disabled in shipped profiles.

`DynamicParticleGroup.advance(F)V` additionally recognizes the allocation-free array-compaction
body used by current Faster Rendering. This is a read-only absence contract: non-static
`particlesArray:BaseParticle[]` and `particlesNum:int`, every opcode/operand/branch of the complete
loop, one `BaseParticle.advance` and `isExpired`, last-element replacement, trailing null, count
decrement and survivor-only index increment must match the owned contract template. Debug/frame
encoding may differ. A foreign marker, changed branch/call/field, allocation, handler or extra work
is refused. A match reports `NOT_NEEDED` without hooks, ownership or counter changes; later stages
must preserve the complete body. Vanilla still receives the original stable cleanup patch.
The FR body's existing particle order and immediate removal semantics remain FR-owned; this
patch does not convert them to vanilla ordering. There is no FR version/hash gate or linkage.

`BaseTiledTerrain.render` and `isTileVisible` form one atomic viewport-bounds surface.
Both methods must already use viewport height for yEnd and the inner array length for the assignment. The patch changes each clamp comparison to use that same inner length. A partial pair or damaged postcondition is refused.

## Owned fork как first-class compatibility surface

AoTD Scheduler Fork принадлежит тому же проекту и рассматривается как обязательная compatibility
surface для затрагиваемых vanilla-классов. Любой новый exact-class guard должен сопровождаться
inventory fork subclasses/overrides. Возможны только четыре документированных результата: inherited
optimized path, отдельная трансформация fork-owned метода, отсутствие соответствующего subclass,
либо локальный fail-closed raw fallback. Проверки должны использовать реальный fork JAR и negative
fixture будущего override; name-only allowlist недостаточен.

## Owned AoTD market-share subclass

`AoTDCommodityMarketData` является намеренно поддерживаемым subclass vanilla
`CommodityMarketData`. Market-share patches не полагаются только на имя или версию форка: loader-local
`StarsectorPrepatcherMarketShareRuntime` допускает его после одноразовой проверки, что весь
critical market-share surface по-прежнему объявлен vanilla-классом. Изменение форка, добавляющее
любой из этих overrides, локально возвращает raw behavior; no-op write suppression в унаследованном
`getMarketShareData()` остаётся независимым. Решение хранится в `ClassValue`, поэтому child
classloader не становится strong root.

## Owned AoTD economy и construction surfaces

Проверка выполняется по реальному `AoTDToolboxTheory.jar`, а не по имени класса.

| Поверхность форка | Результат |
|---|---|
| `AoTDCommodityOnMarket` + `AoTDAvailableStat` + `AoTDSupplyDemandData` | `patch.localResourcesNoColdMarketData` читает только уже опубликованное состояние и применяет тот же calculation script; lazy materialization не вызывается. Изменённый контракт локально возвращается к raw getter. |
| `AoTDCommodityMarketData` | `patch.marketShareLinearAggregation` наследует линейный путь, пока пять critical methods остаются vanilla-owned. |
| `AoTDReachEconomy` | `patch.economyGroupIndex` наследует wrapper только при vanilla ownership четырёх critical read/mutation methods. Exact supplied JAR отдельно проверяется на one-super-call `addMarket`; future critical read override fail-closed, а changed `addMarket` без `super` восстанавливается через source identity/size и bounded ordered audit вместо обещания немедленной epoch-инвалидации. |
| `AoTDEconomy` + `AoTDReachEconomy` standard/UI paths | Standard `nextStep(EconWorkParams)`, `doubleStep()`, `tripleStep()` and Reach `nextStep(EconWorkParams)` are verified as unconditional all-market paths. Exact UI call-site guards may instead invoke the one public final fork dispatcher for market-open, Cargo or market-mutation intents. Ownership is proven against the loader-local callbacks registered by the transformed Scheduler Bridge, so the supported child mod loader is accepted while an equal-name class from another loader is rejected. The real-JAR gate verifies both sides of this boundary; a future override/revision is denied dispatch and keeps the original virtual global call. |
| `AoTDEconomy` | `Economy.advance` не переопределён, поэтому объединённый economy plan применяется к vanilla owner один раз. Bulk initial population покрывается source identity/size validation и ordered audit. |
| `AoTDAvailableStat.advance(float)` | Exact fork method делегирует один раз в `MutableStatWithTempMods.advance`; temp-mod scheduler сохраняет inherited optimized path. |
| `AoTDCommodityOnMarket.reapplyEventMod()` | Exact no-op; `commodityEventModDirtyCache` намеренно не нужен этому override, остальные commodity temporal surfaces наследуются/проверяются отдельно. |
| `AoTDFarming`, `AoTDToolboxPopAndInfra` | Наследуют поддержанные `BaseIndustry` surfaces; dormant/no-op eligibility остаётся dynamic и отклоняет custom override. |
| `AoTDConstructionSite` | Completion paths уже имеют source-level bridge boundaries. Exact fork-owned `setAssignedWonder(String)` дополнительно трансформируется в `before/afterMarketMutation` `try/finally`, чтобы `building=true` немедленно менял scheduler construction policy. Changed future body remains raw. |
| Command/Colonies `F`, commodity-detail V2/legacy, `MarketCMD.showDefenses` | The read-only UI patch removes only the exact vanilla UI-triggered `Global.getSector → getEconomy → tripleStep` chain. Full-JAR inventory confirms no AoTD descendant/override; a future descendant fails the compatibility gate pending review. |
| Остальные target families | В fork JAR нет descendants/overrides для map, Intel, core-worlds, strategic jump, hyperspace, loading/save, ship/particle и presentation targets; они остаются vanilla-owned. |

Compatibility accessors используют `ClassValue`; нет process-lifetime strong map по optional
`Class`, `Method`, `ClassLoader` или mod object. Economy-group arrays находятся только в transient
owner-local field `ReachEconomy`; construction wrapper не добавляет instance state, listener или
cache. Dispatcher lookup is call-local and is not stored in a static `Method`/`Class` cache. Fork
loader identity is recorded weakly from the two loader-local callbacks at registration; runtime state adds no
strong `ClassLoader` field or loader map.
Market-open, Cargo and trade guards retain no fork context. The remaining UI mutation context is an
agent-internal weak one-shot between an exact vanilla setter/industry wrapper and its shared helper;
it is cleared on consume, mismatch and epoch transition. A separate same-thread poison is monotonic
within the current setter batch: any exceptional preparation/snapshot/publication path forces the
next helper guard to preserve the original global step. Coordinator форка сохраняет только primitive
revisions, identity hash и market ID.

## Vanilla live-market localization

`patch.vanillaMarketOpenLocalization` is limited to the exact stock `Economy`, `ReachEconomy`,
`Market` and Cargo-panel bytecode in the supported game builds. It does not activate for
subclasses or replacement economies. The initial market-open step is replaced only after both
final-class semantic contracts are READY and the market is an identity member of that economy.
The immediate Cargo guard consumes the weak token under lock and compares the thread, economy and
market identities before reading commodities. Only a matching token permits a second fingerprint,
computed outside the lock. Both fingerprints read the raw `CommodityOnMarket.commodityMarketData`
field through the shared VarHandle. A cold field stays null. An unavailable handle, a non-stock
commodity or a changed fingerprint keeps Cargo's original `tripleStep()`.


## UI market-mutation refresh

The [V11 bridge](#aotd-scheduler-fork) requires UI dispatch and economy restore in every profile.
After restore proof, safe negotiates `0x5ff`. Enabling market-mutation refresh adds bit 9 (`0x7ff`).
The dispatcher receives an action, detail value and, when needed, an immutable sorted `String[]`
of affected commodity IDs.

The vanilla path is enabled only when the final stock `CommodityMarketData(String,String)` bytecode
matches its constructor, market enumeration, max-supply/demand update, market-data publication and
market-share adjustment contract. A targeted commit still scans all markets for each affected ID; it
does not claim that global market-share data can be rebuilt from one market alone.

Trade IDs come only from immutable bought/sold cargo in `PlayerMarketTransaction`. Free-port changes
and three industry actions (start upgrading, downgrade, cancel upgrade) compare the local commodity
vector before and after the mutation. Those industry actions use the local industry/state refresh
when the vector is unchanged. The dialog matcher also requires both `removeIndustry` sites. Each
invalidates pending UI state and leaves the shared panel's global step active for vanilla and AoTD.
Administrator assignment,
construction queue, custom industry providers and unknown shared-helper callers retain their original
global steps. An unregistered fork, missing optional capability, structural drift, replacement
economy, stale epoch or exceptional path also retains the original step.

In `campaign.ui.o0OO.confirmTransaction()V`, preparation runs immediately before `twConfirm()V`.
The matcher checks that `CampaignEngine.reportPlayerMarketTransaction(PlayerMarketTransaction)`,
`EconomyAPI.doubleStep()V` and `Market.updatePriceMult()V` follow in that order. The guard skips
the original `doubleStep` only after a completed vanilla refresh or accepted AoTD dispatch.
The false edge must reload the same receiver and invoke that single call. The true edge must
land on the first executable instruction after it. Trade and Cargo both reject a changed
continuation, including a branch past `updatePriceMult`.
Any failed transaction, cargo, stack or proof read leaves that single call in place.

`AoTDDetachedCargoContextTransformer` reads the output of `TradeMarketMutationTransformer`
and patches the independent Cargo constructor. Verify both postconditions on first and repeated
application. A Cargo rejection rolls back the class, including the trade marker.

`patch.uiMarketMutationRefresh` also covers `marketinfo.s.actionPerformed(Object,Object)V`.
It requires the expected setters and five calls to the same `recreateWithEconUpdate()V` helper.
The helper uses the raw or repaired market field selected from the current class bytes.
Trade confirmation uses the instance field of `this` that supplies both the market argument of
`PlayerMarketTransaction` and the receiver of `updatePriceMult()`. Both reads must agree in the
incoming bytes, including after member-name repair.
Wrappers attempt to deliver pending scheduler debt before invoking the original setter or industry
mutator. Only eligible actions publish a one-shot context after that call returns normally. The
original mutation is outside instrumentation `catch` regions, executes exactly once, and propagates
its own exception unchanged. Preparation, before/after snapshots and context publication catch
`Throwable`; failure poisons the setter batch even when the market itself could not be read. It holds
its market weakly; consume additionally requires the same thread, market identity, campaign epoch and
economy epoch. The shared helper consumes the context or poison before deciding between the vanilla
local path, dispatch to the registered fork and the preserved virtual global call; the fork's standard step
methods never inspect it.

The following policy scopes are local because they do not require a global commodity rebuild:

- immigration closed/open when the branch does not actually change free-port state;
- immigration incentives;
- use-stockpiles-for-shortages policy.

A free-port change requires the affected-commodity contract; if that contract is unavailable its
exact wrapper records an unsafe/global scope and executes the original `tripleStep()`. Admin
assignment, stabilization, pure construction
queue actions and unknown callers of the shared helper have no eligible context and also remain
global. Any missing/duplicate call, altered
branch shape, exception, cross-thread consume, epoch change or unsupported economy preserves the
original global call.

For the registered AoTD fork, the shared helper passes packed reason/scope and affected IDs only through
`dispatchPrepatcherUiEconomyStep`. The dispatcher validates the action and optional capability,
converts supported scopes into existing `MarketRegistry` dirty masks and runs the immediate
single-market refresh. `GLOBAL_TOPOLOGY`, a failed debt barrier, an unsupported action, missing
capability, `false` or a pre-commit exception leaves the original virtual invocation active. All
optimization reads used to prove market/economy identity, membership, affected IDs and fork
capability, including diagnostics performed before semantic commit, are inside the fail-open
boundary. A successful dispatcher/local refresh is the commit point: subsequent fork and Prepatcher
diagnostics are contained, so their failure cannot revoke the committed `true` or activate a second
global call.
Because all four standard fork step methods are global, this fallback cannot accidentally become a
local refresh.
AoTD `doubleStep()`/`tripleStep()` retain the original two/three global-step multiplicity.
No second scheduler or per-commodity revision vector is introduced.

## AoTD economy-restore boundary

`patch.aotdEconomyRestoreCoordination` owns one exact transformation surface:
`CoreLifecyclePluginImpl.econPostSaveRestore()V`. Admission requires a concrete public static method,
one `Industry.doPostSaveRestore()`, one `MarketAPI.reapplyConditions()`, one
`MarketAPI.reapplyIndustries()`, their original order, the proven final iterator branch and exactly
one successful `RETURN`. The hook is inserted immediately before that return, after both complete
game passes. Any changed call count, ordering, exception region, tail or loader relationship leaves
the method unchanged and keeps capability bit 10 unavailable.

The injected call itself is O(1): `StarsectorPrepatcherAotdContract` invokes one `Runnable`
registered by the exact V11 fork and never enumerates the economy. A missing callback or
`LinkageError` clears only `ECONOMY_RESTORE_COORDINATION`; all failures are contained so no fork
exception can escape into Starsector's save/load lifecycle. The bridge stores no market or campaign
object for this feature.

The fork uses the signal as a barrier, not as a request for synchronous calculation. Restore-time
commodity conversion is structural-only. Once all vanilla maps have been recreated and reapplied,
the fork coalesces affected markets into ordinary scheduler work and publishes one atomic revision
per market. Snapshot-stage unavailability is `NOT_READY`: the previous committed revision and dirty
generation remain intact, with no ERROR, failure count or quarantine. Calculation-script exceptions
occur after a complete snapshot and remain visible. Derived per-industry cache contents and their
`MutableStat` references are not serialized in new saves; compatibility loading must normalize
older fields and rebuild them after the barrier.

The three switches `patch.commandTabNoGlobalEconomyStep`,
`patch.commodityDetailNoGlobalEconomyStep`, and `patch.marketDefensesNoGlobalEconomyStep` are pure
inline removals. They introduce no typed runtime dependency, so only the target class loader and the
exact local bytecode contract matter. Every target must contain one class-local call and an exact
receiver chain; target-specific control-flow anchors are checked before modification.

Commodity V2 and legacy classes are independent targets. Vanilla `MarketCMD.showDefenses()` and
optional Nexerelin `Nex_MarketCMD.showDefenses()` are also independent class surfaces. Each requires
proof that interaction/station state is captured before its owner-local call and that the null-guard
branch rejoins immediately after it. Any descriptor, invocation kind, branch, call count, ownership
marker or postcondition mismatch produces `SKIPPED_STRUCTURAL` and preserves that class's original
behavior. Safe profile disables the feature group; other shipped profiles enable it.

## Read-only UI-only global-step removal

The three switches above are pure inline removals: they retain no market, commodity, game object or
mod classloader. The real-fork inventory gate requires the maintained fork JAR to have no descendant
or override on the vanilla-owned surfaces. The reviewed Nexerelin surface is transformed directly
without linking its child loader to a runtime helper.

## Статусы

В `logs/prepatcher.log` для каждого загруженного target выводится один из статусов:

- `APPLIED` — контракт совпал, результат верифицирован и принят содержащей его транзакцией;
- `ALREADY_APPLIED` — точный postcondition уже присутствует;
- `NOT_NEEDED` — matcher доказал отсутствие устраняемой стоимости; bytes, ownership marker
  и счётчики применений/пропусков не меняются, отсутствие повторно проверяется при композиции;
- `SKIPPED_STRUCTURAL` — site отсутствует, неоднозначен или конфликтует;
- `SKIPPED_LOADER` — target и typed runtime принадлежат разным classloader'ам; target оставлен vanilla;
- `SKIPPED_ERROR` — анализ/сериализация завершились непредвиденной ошибкой;
- `ROLLED_BACK_PIPELINE` — предварительный успех отменён из-за отказа содержащей его class-level
  транзакции; возвращены её входные bytes.

Количество применённых и пропущенных патчей также экспортируется в system properties и
показывается bootstrap-плагином в `starsector.log`.

## MutableStatWithTempMods: принятая aggressive-семантика

`patch.tempModExpiryScheduler` не меняет публичные methods, descriptors, тип `Map` или save graph.
Transformer сохраняет exact vanilla bodies как private synthetic methods и добавляет в target только
private transient scalar state. O(1) hot path не создаёт отдельный State object, не вызывает
reflection и не обновляет atomic counters.

Ближайший expiry ведётся покадровым `float countdown -= days`. Это намеренно повторяет vanilla
округление для текущего minimum и исправляет расхождение прежнего double-clock scheduler. Один map
pass на deadline одновременно materialize'ит survivors, удаляет due entries в `LinkedHashMap` order,
вызывает `unmodify(source)` и строит следующий minimum/tie count. Условие
`deferredDays >= scheduledMin` запрещено: оно способно удалить modifier на один frame раньше.

Перед `addTemporaryMod*`, `removeTemporaryMod`, public `getMods` и `writeReplace` deferred state
синхронизируется. `hasMod()` не materialize'ит survivor fields: deadline sweep уже удалил expired
entries до возврата из `advance()`. После первого public `getMods()` конкретный stat permanently
переходит на retained vanilla path, потому что external code может хранить и позже менять live map.
То же происходит для subclass owner, необычного backing-map, прямой внешней смены размера и runtime
anomaly. Fail-open локален одному экземпляру.

Мод, который reflection'ом читает `TemporaryStatMod.timeRemaining` без публичного `getMods()`, между
sync points увидит последнее материализованное значение. Для non-min survivors один aggregate float
subtraction на sweep может отличаться на несколько ULP от всей последовательности vanilla
subtractions; полностью устранить это без хранения/replay всей истории frame deltas нельзя. Exact
float countdown гарантирован для текущего nearest deadline, tied minima и removal order; directed
ULP fixtures входят в actual-agent regression suite.

Все synthetic fields имеют `private transient synthetic`. `writeReplace()` сначала materialize'ит
время; XStream smoke подтверждает, что поля scheduler не входят в XML/save, а загруженный object
заново строит schedule лениво.

## Основные data-flow контракты

- `H.renderStuff`: один semantic group содержит `LinkedHashMap.keySet() -> Set.retainAll(entityList)` с отброшенным результатом, локальный `ArrayList(Collection)` entity snapshot и локальный `HashSet()` class set. Все три сайта обязаны иметь доказанный non-escape/use contract и один полный `beginScratchScope/endScratchScope`; mixed/partial state не изменяется.
- `H.getTextAlignmentFor`: `getIcons` backing field -> `LinkedHashMap.values -> iterator`.
- `H.getIntelIconEntity`: одна iterated Intel list, `customData[INTEL_ICON_DATA_KEY]`, identity
  comparison с argument plugin и `null` на miss.
- `H.updateSystemNebulas`: три output lists сопоставляются по `createNebula`,
  `createConstellationLabel` и `StarSystemAPI.getStar`, а не по порядку полей.
- `H.Ø00000(F)V`: четыре `FLOAD / 2000f / FDIV / F2I` bounds и один
  `2000f * mapScale` step после starscape guard. Radar constant не меняется.
- `EventsPanel.addMissingIconsAndRows`: entity local берётся из результата
  `H.getIntelIconEntity`; missing-list должен быть свежим локальным `ArrayList`.
- На классе `A` план `mapInteractionPlan` сначала применяет `patch.intelCallbackCache` в
  `o00000(Lcom/fs/starfarer/util/oOOO/new;)V`, затем `patch.mapHitTest` внутри
  `for(FFF)Lcom/fs/starfarer/api/campaign/SectorEntityToken;`. Для второго компонента нужны
  единственное поле типа `H`, вызовы `getLocation`, `getFactor`, `getIcons` и доказательство,
  что временные список и точка остаются внутри метода. Имя и сигнатура метода сохраняются.
  Область scratch закрывается на каждом возврате и при исключении. Если один компонент не
  совпал при выборе, план сохраняет другой и проверяет итоговую маску целиком. Старый wrapper
  или частично установленные hooks нарушают владение и отменяют план. У `intelCallbackCache`
  в `EventsPanel` отдельная область и проверка.
- `CampaignEngine.advance`: receiver — `this`; backing systems/hyperspace fields выводятся из
  реализации `readdChangeListeners` и передаются hook напрямую.
- `patch.entityLookupIndexRepair` and `patch.campaignListenerThrottle` share the
  `CampaignEngine.advance(FLcom/fs/starfarer/util/oOOO/new;)V` listener-restoration boundary and apply
  only through `campaignListenerPlan`. Repair inserts a guarded rebuild after
  `readdChangeListeners()V`. Throttle then rewrites that invocation in place. The repair matcher
  recognizes both the raw virtual boundary and its throttled static form. The
  repair also structurally reads the private `rebuildIDToEntityMap()V`, its `getEntityById(String)`
  call/data flow and the map allocation/write region; it inserts only a private transient synthetic
  readiness bit and a guarded rebuild directly after the listener boundary. The other
  `CampaignEngine` patch ids (`coreWorldsExtentCache`, `campaignCacheLifecycle`, `marketScheduler`)
  stay separate because their surfaces are genuinely disjoint from the listener-restoration
  boundary.
- `BaseLocation.advance` и `advanceEvenIfPaused`: matcher требует соответственно ровно три и два
  `new ArrayList(Collection)`, каждый результат должен сразу записываться в отдельный local.
  Data-flow разрешает только ожидаемые вызовы `List.iterator()` от этого local (один на snapshot,
  кроме одного paused snapshot с двумя итерациями), без merge, mutation, escape или иных uses.
- `BaseCampaignEntity.runScripts`: исходный метод должен начинаться с единственного
  `new ArrayList(this.scripts)`, сразу записанного в local и использованного ровно одним
  `List.iterator()`. Inline guard читает то же поле `this.scripts`, возвращает только на
  `isEmpty()` и на non-empty branch попадает в исходную первую инструкцию. Сторонний исполняемый
  пролог, другой receiver, partial guard или иные uses дают `SKIPPED_STRUCTURAL`.
- `Memory.advance`: expire iterator должен происходить именно от `this.expire`, а require
  iterator — от `this.require.values()`. Единственный `CampaignClock.convertToDays(F)F` остаётся
  после restore/pause path и до обоих scans; expire iterator предшествует require iterator.
  Inline guard читает те же два поля, стоит после исходного pause-return и до clock conversion.
  В новой форме после require iterator допускается только null-initialized deferred-removal list;
  пустой require scan обязан переходить через проверку этой null-ссылки сразу к финальному RETURN.
  Дополнительный List.iterator относится к непустой отложенной очистке и сохраняется.
  Partial/raw-hook mixture, другой map receiver, изменённый порядок и лишние sites отвергаются.
- Persistent Economy/Market snapshots: synthetic owner fields must be private, transient, and
  initialized in constructors plus `readResolve`; `Market.clone()` receives independent state.
  Transformed public mutators mark the exact owner epoch after a confirmed structural mutation.
  Accessors return concrete `ArrayList` point-in-time snapshots. Rebuild is copy-on-write: an old
  snapshot is never cleared or reused while an outer/nested callback may still iterate it. Direct
  mutation of vanilla live lists bypasses epochs and is intentionally visible only at the configured
  identity/order audit (`economy.structureAuditMs` or `market.structureAuditFrames`). Missing,
  foreign, disabled, or malformed state fails open to a fresh `new ArrayList(source)`.
- `CommodityOnMarket.reapplyEventMod`: принимается только точная vanilla-цепочка
  `getCombinedTradeModQuantity -> unmodifyFlat("eMod") -> getModValueForQuantity -> modifyFlat`
  с отдельной zero-quantity веткой и общим `RETURN`. Inline-патч добавляет один private transient
  synthetic known-absent flag. Nonzero-ветка сохраняет исходный порядок remove -> calculate ->
  conditional add; zero-ветка пропускает только повторное удаление после успешного remove.
  Partial/foreign shape отвергается.
- `MutableStatWithTempMods`: принимаются exact `advance/getMods/getMod/removeTemporaryMod/hasMod/
  writeReplace`, семь внутренних вызовов `getMods`, один iterator removal и один `unmodify(source)`.
  Исходные тела переименовываются в private synthetic methods; wrappers обязаны синхронизировать
  state перед mutation/read/save. Private transient state field, полная wrapper wiring и отсутствие
  public `getMods` calls внутри raw methods входят в postcondition.
- `BaseIndustry.advance`: exact base method должен содержать один `isDisrupted`, один
  `disruptionFinished`, чтение `building/wasDisrupted` и запись `wasDisrupted`. Исходное тело
  переносится в private synthetic raw method; wrapper допускает skip только после полного вызова,
  exact class-eligibility и состояния `!building && !wasDisrupted`. `setDisrupted(FZ)` получает
  branchless wake-prologue. Partial fields/raw method, неизвестный override contract или leaked
  template owner дают `SKIPPED_STRUCTURAL`/vanilla fallback.
- `CampaignEngine.setInstance/resetInstance`: существует единственное static поле типа
  `CampaignEngine`; `setInstance` записывает в него argument 0, а `resetInstance` — `null`.
  Begin-hooks с сохранением transition token должны непосредственно предшествовать подтверждённым
  singleton `PUTSTATIC`; completion-hooks с тем же token должны непосредственно предшествовать
  каждому normal `RETURN` обоих методов.
- `O0Oo`: system/anchor locals выводятся из identity comparisons с destination location и
  hyperspace anchor; номера local slots не фиксируются.
- Scratch locals принимаются только при точном наборе receiver/argument uses. Для pooled
  `H/A/Z`, label-candidate, Intel-contains и `BaseLocation` путей ставится depth-indexed reentrant
  scope с
  очисткой на каждом normal/exceptional exit; catch-all handler получает явный `F_FULL` frame
  с исходными locals.
- `DynamicParticleGroup.advance(F)V` и `Ship.advance(F)V`: `match` связывает receivers
  scratch collection calls с непосредственными `ASTORE` исходных allocations до изменения
  bytecode. Между store и call не допускается повторный `ASTORE` в тот же slot;
  последующее переиспользование slot разрешено. Particle требует один `List.add`, Ship —
  три scratch `List.add`, один `Set.add` и один `Set.addAll`; четвёртый vanilla `List.add`
  Ship остаётся без замены. Plan содержит подтверждённые call sites. Неподходящий receiver,
  включая `ACONST_NULL` при сохранённых counts, отвергается в `match` без изменения candidate.
  Для исходных game jars transformation и postconditions остаются прежними.
- Два internal-read sites `HyperspaceTerrainPlugin` могут читать `HyperspaceAutomaton.cells`
  напрямую только для точного vanilla runtime owner и только когда buffer-reuse transformation
  подтверждена. Для subclass, неподтверждённого patch state или недоступного поля используется
  исходный virtual `getCells()`; такое чтение считается public escape и безопасно запрещает reuse.
- Wrapper сохраняет исходные declaration/type/parameter annotations и parameter metadata,
  переносит реализацию в private synthetic method и при повторной трансформации заново
  проверяет semantic contract оригинала и точную последовательность wrapper-инструкций.

## Observation transformer для mod bytecode

`patch.directMarketObservation` регистрирует отдельный observation-only transformer после
основного engine transformer. Он не меняет публичные interfaces и не определяет runtime types в
mod loader: typed hook уже находится в game/system loader, а изменённый mod bytecode только
вызывает этот hook.

Класс рассматривается только если:

- его loader совпадает с game runtime loader или является его потомком;
- system-loader class имеет `CodeSource` внутри `mods/`;
- источник не является core/API/common/sound JAR или самим Prepatcher;
- bytecode содержит точный direct call `MarketAPI.advance(F)V` либо concrete
  `Market.advance(F)V`.

Каждый call site заменяется синхронным wrapper-вызовом с тем же receiver и `float amount` на
operand stack. Wrapper всегда вызывает original market до возврата. Поэтому не меняются:

- число и порядок direct calls;
- thread и синхронный post-call contract;
- exception propagation;
- callback cadence;
- save state.

После успешной bytecode verification transformer немедленно регистрирует metadata site через
loader-neutral bridge. Поэтому `call-sites.csv` является manifest найденных sites и не зависит от
того, исполнилась ли соответствующая ветка мода. Если eager registration недоступна, runtime wrapper
сохраняет прежний lazy fail-open путь.

Entry probe concrete `Market.advance()` отличает central scheduler, planet-condition
scheduler/immediate, save/direct origins через `ThreadLocal`. Непомеченный вход лишь считает и
bounded-sample'ит stack. Unknown stack budget обновляется каждый report interval, а signature map
атомарно отсоединяется при отчёте: ранний частый caller не может исчерпать sampling на весь процесс.

Изменения, которые мод теоретически может наблюдать: дополнительный wrapper frame в stack,
изменённые class bytes до JVM definition и небольшой sampling overhead. Self-integrity моды могут
отказаться принимать transformed bytes; structural/loader ошибка в таком классе даёт fail-open и
оставляет его bytecode vanilla. Reflection/MethodHandle paths остаются синхронными и попадают в
bounded `UNKNOWN_DIRECT`, если не имеют известного engine origin.

`session.json` schema 3 содержит `sessionOrigin`. Обычная игра использует `game`; startup/FR
validation smoke получают отдельную метку и префикс каталога. Observer не удерживает ссылки на
markets, а file/telemetry error не подавляет original call.

## Контракт единого market scheduler

`patch.marketScheduler` сохраняет точную последовательность входных `amount` в RLE-history и
агрегирует cadence по render batch. Callback всего рынка может быть coalesced, но подтверждённые
vanilla-компоненты `MilitaryBase`, `LionsGuardHQ` и `RecentUnrest` воспроизводят исходные шаги
локально. Их наличие не делает рынок full-rate.

Условия, при которых строительство требует обновления всего рынка на каждом шаге, перечислены
в [каталоге планировщика](PATCHES.md#единый-market-scheduler). Порядок завершения строительства
и запуска очереди распределён по `Market.advance()`. Mutation barriers exact-replay’ят старую history до изменений `Market`,
`BaseIndustry` и `ConstructionQueue`. Mutation epoch запускает следующий полный detector scan;
без мутаций используется редкий safety audit, а не обход industries на каждом simulation tick.

Direct, core event и fail-open calls остаются синхронными: старая history выполняется первой,
текущий шаг — отдельно. Save по умолчанию coalesced с batch context; диагностическая настройка
`market.remote.exactReplayBeforeSave=true` выполняет все pending steps отдельно.

Runtime state weak-identity keyed и process-local. Component replay stack thread-local, reentrant и
market-specific. Исключение callback пробрасывается и изолирует конкретный рынок. Mod-компоненты не
переводятся автоматически в full-rate; optional `observer.marketAdvanceSemanticRisks` только
создаёт статический CSV risk report и в observer-only режиме не меняет class bytes.

Deferral активируется только после регистрации всех core и semantic capabilities: `CampaignState`,
`CampaignEngine`, `Economy`, `BaseCampaignEntity`, save barrier, `Market.advancePlan`, wrappers
`MilitaryBase`/`LionsGuardHQ`/`RecentUnrest`, barriers `BaseIndustry`/`ConstructionQueue`. Если
любой компонент структурно пропущен, scheduler остаётся synchronous fail-open.

Callback multiplicity обычных mod-компонентов при coalescing остаётся изменённой и не считается
полностью совместимым контрактом. Для обнаружения риска используются категории interval/random/
single-transition/structure-mutation; ручной opt-out остаётся
`$starsectorPrepatcher_perSimulationTickMarket=true`.

Local replay сохраняет исходную последовательность внутри конкретного компонента, но не глобальное
чередование нескольких компонентов между шагами. Поэтому общий RNG order и наблюдение
промежуточных shared-market состояний не считаются доказанными до campaign-level differential
tests. Save callback, который уже начался и завершился исключением, не повторяется автоматически:
его detached debt отбрасывается, рынок переводится в synchronous fail-open, а save прерывается.

## Ограничения

Статический анализ не может доказать намерение произвольного стороннего патча. Если target
сохраняет похожие инструкции, но меняет их смысл так, что контракт перестаёт быть однозначным,
соответствующий блок должен дать `SKIPPED_STRUCTURAL`. Hook-и дополнительно сохраняют vanilla
fallback на отключённой настройке, cache miss и runtime error.

Route indexes намеренно имеют TTL: size/first/last проверяются на каждом hit, полный identity/
relationship snapshot — раз в `route.indexTtlMs`. Это сохраняет быстрый hit path и ограничивает
видимость прямой мутации сторонним модом. Значение TTL `0` отключает runtime index; в
`profiles/safe.properties` route patch отключён полностью.

В [плане стратегических прыжков](PATCHES.md#unified-strategic-jump-destination-plan)
индекс проверяет фактический результат `destination-first` на рабочей копии. Старые
раздельные маркеры и посторонние вызовы хуков не принимаются.

`patch.strategicJumpDestinationFirst` не использует route index, TTL или runtime helper. Это
inline-компонент `StrategicModule.findNearestSafeJumpPoint`: accepted destination
predicate остаётся vanilla, а `getNumHostileMarkets` лениво выполняется не более одного раза на
принятый jump point. Поэтому патч не зависит от `patch.routeJumpPointIndex` и не делит с ним
transformation surface. Несовпадение radius/multiplier/control-flow либо foreign lazy-state оставляет
весь класс без изменений со `SKIPPED_STRUCTURAL`.

Если изменена только ветвь истечения плана в `updateJumpPlanTo`, сохраняется
`destination-first` с маской 1. Индекс требует обеих своих правок и привязки
`CampaignEngine.advance`. Для его активации также нужны owned lifecycle-maintenance hook,
`JumpPoint` destination mutators, `JumpDestination.setDestination` и membership hooks `BaseLocation`.
До загрузки всех поверхностей capability остаётся `PENDING`, partial index не публикуется.

`strategicJumpDestinationIndex` остаётся отдельным patch id на `JumpPoint`,
`JumpPointAPI$JumpDestination` и `BaseLocation`: эти topology surfaces genuinely disjoint от
`StrategicModule` destination plan — они находятся в других классах и ни один из них не читает и
не изменяет `findNearestSafeJumpPoint`/`updateJumpPlanTo`. Исключение индекса из плана
`StrategicModule` не блокирует проверку этих участков.

Runtime не использует route-widget cache и не определяет тип current location. Каждый запрошенный
`LocationAPI` принимается одинаково, с bounded admission rate и bounded LRU. Первый lookup только
регистрирует demand; точный ordered index строится и проверяется в campaign maintenance под общим
wall-clock/work-unit budget. Полная длительность maintenance — включая lock, выбор задачи, очереди,
retry heap, LRU и cleanup — вычитается из token bucket; линейного поиска retry/audit state в общем LRU
нет. Пока state `BUILDING`, `REFRESHING` или `FAILED_COOLDOWN`, внешний цикл получает пустой source
вместо полного vanilla list. В `BUILDING`/`REFRESHING` истёкший существующий `JumpPlan` остаётся
активным, а флот без плана повторяет rebuild позже; `FAILED_COOLDOWN` очищает stale plan и также ждёт
ограниченного retry. Следовательно, патч намеренно допускает задержку маршрута на несколько кадров,
но не меняет candidate result после READY.

Exact target и исходный hyperspace fallback объединяются по identity в vanilla outer order, а один
jump point присутствует в union один раз. Проверенный destination miss кешируется как пустой результат.
Нормальные API-мутации обновляют один point или запускают budgeted replacement source build; прямые
mutable-list edits обнаруживает непрерывный budgeted audit. Ошибки одной location получают cooldown и
редкий ограниченный retry, поэтому несовместимый getter не вызывает полный rebuild на каждом lookup.
Неожиданная ошибка самого runtime hook считается capability failure: оптимизация отключается и только
в этом аварийном случае возвращается vanilla source.

Memory retention ограничена числом LRU states, idle TTL, campaign-generation reset, фиксированным
weak-identity owner accelerator и фиксированным merge cache. Capacity pressure вытесняет только
готовый или failed state; незавершённый build не перезапускается из-за admission churn. Due failures
хранятся по одному разу в indexed bounded heap, READY audit — по одному разу в intrusive queue.
Внешний index state не добавляется в save и не полагается на weak-key map, value которой через
`JumpPoint` снова удерживает location key.

Comm-relay index намеренно использует такой же bounded-staleness контракт. Size/radius и identity
первой/последней системы проверяются на каждом запросе, а полный ordered identity/coordinate audit
выполняется раз в `commRelay.indexTtlMs`. Владелец релиза явно принимает задержку до TTL для прямого
перемещения или замены средней системы сторонним модом; vanilla distance/tag/memory/tie loop над
возвращёнными candidates не меняется. Для того же ключа единый план проверяет обе выборки
в `findNearestCommRelayToReceive`, включая единственный вызов поиска тега `comm_relay`
в гиперпространстве. Подмена проверяется вместе с получателем, аргументом и исходным
обходом результата. Слот списка привязан к поколению кампании, использует слабые ссылки
и сбрасывается при смене кампании. Значение `0` отключает оба кэша.

Persistent economy snapshots intentionally accept bounded behavior changes for mods that mutate
`Economy.getMarkets()`, `Market.getConditions()`, or `Market.getIndustries()` live lists directly
instead of using the corresponding mutators. Standard transformed mutators and replacement of the
backing list invalidate immediately; identity/order edits inside the same list may remain invisible
until the audit. State is private/transient and owner-local, so reflection code that enumerates all
declared members must ignore synthetic fields/methods. The optimized callbacks still receive the
same eager ordered objects once a snapshot is rebuilt.

### Dormant inherited BaseIndustry

`patch.marketNoOpCallbacks` является явно aggressive-исключением из общего правила сохранения
callback cadence. Он не затрагивает `MarketConditionPlugin`, `SubmarketPlugin`, custom Industry
`advance()` или любой runtime class, который переопределяет `isDisrupted()`/`getDisruptedKey()`.
Только exact inherited `BaseIndustry.advance()` после полного vanilla-вызова может перейти в dormant
state.

В dormant state wrapper каждый attempted market tick всё равно читает `building` и `wasDisrupted`.
Обычный `setDisrupted()` сбрасывает state до выполнения исходного метода. Раз в
`market.noOpIndustryAuditFrames` выполняется полный raw call, поэтому прямое изменение disruption
memory в обход API имеет bounded visibility. Это намеренное изменение поведения: число вызовов
унаследованного base callback уменьшается, а private-memory mutation может задержаться до audit.

Class eligibility кэшируется через `ClassValue`, а per-instance state находится в двух private
transient synthetic fields; глобальной strong/identity map нет. На fast path нет helper-call,
reflection, counter или allocation. State не входит в save. Safe profile выключает patch.

### Commodity temporal active set

Порядок правок `Economy.advance(F)V` и `Market.advance(F)V` и зависимость от границ
планировщика указаны в [таблице планов](#выбор-компонентов-rc10).

`patch.commodityTemporalFastPath` применяется только к точным vanilla `Market`,
`MutableStat` и `MutableStatWithTempMods` с точным vanilla `CommodityOnMarket` или парой commodity/stat зарегистрированного V11 форка. Market-state сохраняет исходный
identity/order live commodity list; active subset всегда перестраивается в том же порядке.
Публичные API signatures, callback cadence conditions/industries/submarkets и save graph не
меняются.

Standard MutableStat mutators немедленно ставят dirty bit через private owner/role binding. Binding
допускает ровно одного owner: shared stat, повторная роль одного stat внутри commodity, неизвестный subclass или
foreign backing map переводят соответствующий entry на полный vanilla loop. Synthetic fields private
and transient; reflection-код модов должен игнорировать synthetic members.

Прямая mutation live map/list в обход штатного mutator обнаруживается bounded audit, а не
same-frame. Public `getMods()` materialize'ит direct expiry state и оставляет конкретный stat на
retained vanilla scheduler; market active set всё равно может исключить пустой exposed stat и снова
активировать его после audit. Same-size direct replacement в середине deferred interval не содержит
информации о точном моменте mutation, поэтому audit применяет накопленное elapsed время как
агрегат. Это принято только в default/aggressive profile; safe profile отключает patch.

Internal `eMod` notification подавляется, потому что это собственная запись
`CommodityOnMarket.reapplyEventMod()`. Все прочие relevant mutations вызывают оригинальный
`reapplyEventMod()` перед возвратом entry в inactive state. Если callback одного commodity меняет
другой inactive commodity, второй допускается обработать на следующем market tick, а не позже в том
же исходном list pass. Первый full audit staggered между markets; четыре high-volume counters sampled
раз в 64 calls. Helper exception или lifecycle boundary unbind'ит state и использует vanilla
fallback; ни один cache не сериализуется.

Commodity event-mod cache предполагает, что vanilla-private source id `eMod` принадлежит
`CommodityOnMarket.reapplyEventMod`. Прямая запись сторонним модом в `available` stat с тем же id
при сохранении нулевого combined trade quantity не инвалидирует known-absent flag и поэтому не
поддерживается. Обычные public trade-mod методы поддерживаются: nonzero transition сначала очищает
flag и выполняет полную vanilla-цепочку; первый zero-вызов после load тоже выполняет remove.

Hyperspace diagnostics не участвует в tile-level clock/counter hot path. Значение
`pooledRandomApprox` является накопительным и монотонным с запуска JVM: опубликованные пачки
дополняются live pending tails из weak registry активных `RandomPool`. Приблизительность остаётся
из-за concurrent snapshot и weak lifecycle pool, но незаполненный хвост учитывается, пока pool жив.
Automaton counters также накопительные; поэтому редкие rollover/reuse остаются видимыми после
последующих интервалов логирования.

Telemetry публикует `pooledRandomApprox` и
`automatonInternalReads`. Статические `cullHeight`/`yClamp` отсутствуют в runtime stats.
Анализатор старых и новых сессий должен различать schema: отсутствие удалённого поля не означает
нулевой activity или structural skip.

Structural proof показывает однозначность site, linkage, no-escape и verifier postconditions, но
не доказывает величину ускорения. Runtime и performance evidence создаётся в `.build/reports/`;
проверенные выводы и остаточные риски фиксируются в отчёте соответствующего выпуска, например
[отчёте 0.19.1](releases/0.19.1.md).

Если несколько javaagent меняют одни и те же классы, располагайте Prepatcher после них:
transformer увидит bytes, возвращённые ранее зарегистрированными агентами. Installer обеспечивает
этот порядок для vanilla `vmparams` и Faster Rendering `starsector-core/fr.vmparams`:

```bat
StarsectorPrepatcher.bat install Vanilla
StarsectorPrepatcher.bat install FasterRendering
StarsectorPrepatcher.bat install All
```

Без параметров единый Windows-launcher показывает меню и поясняет назначение каждой операции.
Каждый изменяемый файл получает отдельный timestamped backup; повторный вызов идемпотентен.
Если telemetry или другой agent был установлен позднее, installer нужно запустить ещё раз, чтобы
Prepatcher снова стал последним `-javaagent`.

### Windows Mikohime: владелец конфигурации

Цель `Mikohime` различает генераторы по структуре `Configure_Me.cmd`, без проверки версии,
хеша или наличия `DefaultVM`. В модульном Gaius v0.8.3 генератор задаёт `GenerationModule` как
`!WindowsConfigRoot!\Configurator.Generation.cmd`, вызывает его `BuildPendingFiles` и
ведёт `PrepatcherStatus`. Эти признаки выбирают передачу управления конфигуратору.

Для этого варианта install/uninstall показывают инструкцию включить/отключить
`StarsectorPrepatcher` в `Configure_Me.cmd` и заново создать конфигурацию. Они завершаются
без ошибки и без заявления об установке или удалении агента. Файлы Mikohime, включая текущий
`Miko_Simple.txt`, генератор, модули, лаунчеры и оставшийся от старой установки `DefaultVM`,
не изменяются; backups для них не создаются. Наличие агента в текущем argfile не означает,
что он выбран в конфигураторе. Передача управления работает и до первой генерации argfile.

Оригинальный Mikohime без встроенной интеграции обслуживается нашим installer-ом:
`Miko_Simple.txt`, `mikohime/DefaultVM`, `Configure_Me.cmd` и `Miko_Rouge.bat` проходят общую
предварительную проверку; запись выполняется с отдельными timestamped backups и rollback.
Агент выводится генератором перед classpath, после rendering agent; из `DefaultVM` его
управляемые записи удаляются. Повторная установка идемпотентна. Поддерживаются пути без кавычек, путь в кавычках и весь аргумент в кавычках.
Неизвестная структура или отсутствие обязательного launch-файла остаётся ошибкой до записи;
это сообщение не приписывает отсутствие файла неправильному размещению мода.

Для объединённого агента Fast Rendering установщик проверяет `Premain-Class: com.genir.renderer.agent.Agent` в объединённом `fr.jar`. Оригинальный Mikohime выводит его перед Prepatcher и сохраняет пользовательский `FR_status`, другие агенты и настройки памяти.
На файлы конфигуратора Gaius это правило записи не распространяется: он остаётся их владельцем.

При комбинированном выборе и `All` пути Vanilla/FasterRendering обрабатываются независимо
от передачи Mikohime конфигуратору; их обязательные файлы по-прежнему проверяются до записи.
Цель FasterRendering означает отдельный `fr.vmparams`, а не включение FR внутри Mikohime.
Перед удалением папки мода пользователь Gaius должен отключить агент и пересоздать конфигурацию.

## Presentation и structural patches

Общие классы не полагаются на случайный порядок двух независимых transformer-ов. Поддерживаемая
runtime-последовательность остаётся `presentation → structural`. Все presentation
target-классы проверяются по локальной структуре методов; SHA-256 класса и JAR не участвуют в
compatibility decision. Presentation pass публикует владельца и маску выбранных компонентов
класса. Structural pass проверяет их и точный набор хуков до анализа и после каждого commit.
Если до мутации не нашлось нужных привязок presentation, независимые structural patches
могут продолжить работу на своих участках.

Для [расчётов кампании](PATCHES.md#расчёты-в-больших-секторах) на `CampaignFleet` после
presentation проверяются выбранная маска и все вызовы представления в `advance(F)V`.
Только затем меняются оба места выбора порога в `updateCounts()V` вместе с закрытым
синтетическим методом. На `BaseLocation` проверка пар требует привязку `campaign.advance`.
Она идёт после тегов, снимков коллекций и уведомлений об изменении состава локации.
Участки независимы. Итоговая проверка повторно подтверждает предыдущие преобразования.
Для `TacticalModule` проверяются границы обоих циклов, переходы по идентичности, флаги и
узел сравнения расстояний. Каждый компаратор долей проверяется при загрузке своего класса
по владельцу, мосту, геттерам и арифметике. Преобразования самого `CommodityMarketData`
не затрагиваются. Каждая сторона сравнения эквивалентна штатной и может работать отдельно.

Для `patch.orbitProjectionCache` единственная цель — вложенный класс орбиты, указанный
в [каталоге](PATCHES.md#расчёты-в-больших-секторах). Перед заменой проверяются текущий
метод проекции, поля орбиты и вызовы векторных операций. Имена обфусцированных методов
и полей `Utils` определяются по потоку данных в ресурсах загрузчика игры. Табличный поиск
должен читать только неизменяемые входы и не иметь побочных эффектов. Проверяются создание
таблицы и доступ к ней из `Utils` и его вложенных классов. При промахе используется
сама функция игры, поэтому её арифметика может меняться. Сторонняя трансформация после чтения
ресурсов этой проверкой не охватывается. Добавление поля и замена метода атомарны.
Повторная проверка охватывает поле и всё тело проекции. При несовместимой структуре
действует штатный `SKIPPED_STRUCTURAL`.

На том же классе `patch.distantOrbitCadence` применяется после `patch.orbitProjectionCache`
и работает также при отключённом кэше. Проверяются исходный поток интерполяции в `advance`,
объявления зависимостей, временное поле, входная ветвь и оба добавленных метода.
Проекция вызывается в её текущем виде.

У `patch.campaignSnapshotReuse` две области временных копий проверяются и устанавливаются
вместе. Дополнительный компонент `patch.hyperspacePointGroups` требует исходный
`ObjectRepository.getList(CampaignEntity.class)` перед первым копированием в обоих проходах.
При несовместимом источнике остаются полные снимки. В `BaseCampaignEntity`, `JumpPoint`,
`Memory` и `BaseLocation$LocationToken` уведомления на входах методов устанавливаются
последними для каждого класса. Требуются все уведомления класса. Пока не готовы поколение
кампании, четыре группы уведомлений, обе оптимизации точек и частота дальних орбит,
снимки остаются полными. Счётчик орбиты разрешается только после установки её патча.

В `BaseLocation` проверка `patch.distantPointUpdates` идёт после `patch.campaignSnapshotReuse`
и до изменений стратегических переходов и встреч. Она принимает оба источника снимка,
проверяет два обхода, переходы и кадры стека, а также методы индикатора из ресурсов
загрузчика игры. Оба прохода, получение и возврат буфера и проверка паузы перед
пропуском вызова применяются вместе. Требуется привязка `campaign.advance`.

В `BaseLocation.advance` после проверки встреч `patch.distantPointSleep` проверяет
цикл сущностей, включая оба варианта получения снимка, вход, освещение, вызов сущности,
индикатор и продолжение движения. Переход на движение сохраняет оба пути обхода.
Требуются `campaign.advance` и совместимые поля штатных точек, памяти и контактов.
Патчи на телах методов сущности действуют при каждом фактическом вызове.
Ключ `patch.remoteAsteroidSleep` выбирает тот же участок цикла. Одна проверка,
один переход и общий вызов обслуживают оба ключа. При включённых точках владелец
группы — `distantPointSleep`, при одних астероидах — `remoteAsteroidSleep`.
Проверка родителя астероида и методов доступа к орбите, углу и вращению относится
только к астероидам. При её неудаче сон точек остаётся доступен.
Затем `patch.systemAnchorMotion` проверяет независимый участок токенов,
включая используемые геттеры, обновление орбиты и обе компоненты скорости.

В `ContrailEngineV2.render(F)V` группа `patch.contrailVectorReuse` проверяет все восемь
мест создания векторов, их потребителей, кадры стека и использование аргументов
в методе пересечения из ресурсов игры. Вложенная отрисовка получает собственные векторы.
Снимок `patch.mapRenderStuff` ограничен проверенными вызовами интерфейса `List` внутри
одной области. Передача списка наружу или требование конкретного типа исключает замену.

В `BaseCampaignEntity` проверка `patch.distantIdleContacts` принимает исходные вызовы
и действующие обёртки презентации, требует привязку `selection.advance`, проверяет
поля менеджера и единственный фейдер выделения. Ветвь возвращается к работе с памятью
до обработки скриптов и рынка. Затем применяются `patch.entityScriptSnapshotReuse`
и планировщик рынков. Ключи презентации и `patch.staticSensorContacts` остаются независимыми.

Для `patch.tooltipDistanceCull` тип второго аргумента определяется по сигнатуре обновления
и вызову итератора входных событий. До и после переноса границы проверяются исключение
игрока, фильтры, переходы и кадры стека в цикле, формула расстояния и обе ветви выбора.
Имена типов ввода могут различаться в Windows, Linux и каноническом представлении.
Для `patch.hyperspaceCursorRadar` вызов отбора включается в общий план подсказок,
а вызов радара — в `mapRenderStuff` перед получением временного списка. Компоненты
независимы. Неопознанный источник сущностей или отсутствующий режим радара исключает
сам отбор для радара. Повторная проверка охватывает аргументы отбора и источник списка.

В `HyperspaceTerrainPlugin` патч `patch.abyssLayerDepth` идёт после отсечения слоёв,
повторного использования генератора и чтения клеток автомата. Он принимает предыдущие
изменения в `renderQuad`, проверяет получение глубины для игрока и устанавливает
обёртку слоя, чтение и временные поля одной операцией.

В `SensorContactIndicatorManager.advance(F)V` этап presentation оборачивает единственный
вызов `SensorContactIndicator.advance(F)V` внутри цикла. Для исходного вызова и обёртки
должны определяться источники получателя и аргумента времени. Обёртка получает тот же
индикатор и вычисленное к моменту вызова значение `amount`. Другой мод может задать
собственную формулу или константу, включая ноль. Проверка не требует загрузки `amount`
из параметра метода. Затем `patch.staticSensorContacts`
меняет отдельный переход при исходно отсутствующем списке. Очистка последнего индикатора
в цикле сохраняет обычный путь. Тип индикатора определяется по результату `getIndicator()`
и получателю запроса цвета. Проверяются обновления таймеров, исходная ветвь полной
видимости и выход, а после установки также условия и порядок обоих вызовов `fadeIn()`.
Ключи независимы. При наличии обёртки второй этап проверяет её сохранность.
Для обеих оптимизаций несовместимая структура даёт `SKIPPED_STRUCTURAL`.

Для Transverse Jump сверяется реализация публичного поиска и единственный вызов в
`isUsable()Z`, который получает `NASCENT_JUMP_DIST` и возвращает `true` при ненулевом
результате. Замена вызова и добавление закрытого метода атомарны. Повторно проверяются
границы раннего выхода, исходный алгоритм и вызов `getNearestWell` для подклассов.

## AoTD Scheduler Fork

The bridge transformer verifies the V11 fields and methods from the bridge's own CodeSource
before rewriting any method. The bridge and construction patches require the same public static
final schema and marker fields. On repeat, the bridge verifies the direct calls, their arguments
and return instructions in each rewritten method. The generated code reads `FORK_VERSION` with `GETSTATIC`.
Its value is diagnostic only. Changing it alone neither blocks registration nor makes an
incompatible bridge eligible. For the game and fork builds under test, see the
[0.25.1 release report](releases/0.25.1.md).

| Owner in `data.kaysaar.aotd.tot.compat` | Required public static final fields |
|---|---|
| `PrepatcherContract` | `String MOD_ID = "aotd_theory_of_toolbox"`, `String FORK_VERSION`, `long PRODUCTION_CAPABILITIES = 0x5ffL`, `long DECLARED_CAPABILITIES = 0x7ffL` |
| `SchedulerBridge` | `int BRIDGE_SCHEMA = 11`, `String BRIDGE_MARKER = "AOTD_SCHEDULER_BRIDGE_V11"` |

Bits 0 through 10, in order, mean `CONTRACT_HANDSHAKE`, `NATIVE_DELIVERY_EVENTS`,
`NATIVE_MUTATION_BOUNDARIES`, `MARKET_GENERATIONS`, `AUTHORITATIVE_MARKET_STATE`,
`PURE_PRICE_OFFLOAD`, `GLOBAL_PHASE_COORDINATION`, `RUNTIME_EPOCH_COORDINATION`,
`UI_ECONOMY_DISPATCH`, `UI_MARKET_MUTATION_REFRESH` and `ECONOMY_RESTORE_COORDINATION`.
Only bit 9 is optional at negotiation. The fork always declares all eleven.
The commodity notification is a required V11 method and uses the existing commodity patch switch.

All methods below on `SchedulerBridge` are public static concrete. The transformer links the
standalone stubs at definition. The callback factories, activation and queue handoff run fork code.

| Fork method | JVM descriptor |
|---|---|
| `initialize` | `()Ldata/kaysaar/aotd/tot/compat/SchedulerBridge$State;` |
| `activateFromPrepatcher` | `(J)Ldata/kaysaar/aotd/tot/compat/SchedulerBridge$State;` |
| `deliverySignalConsumer` | `()Ljava/util/function/Consumer;` |
| `economyRestoreCompleteSignal` | `()Ljava/lang/Runnable;` |
| `getDeliveredMarketGeneration`, `getLastMarketDeliverySequence`, `getMarketStructuralGeneration` | `(Ljava/lang/Object;)J` |
| `getLastMarketDeliveredAmount` | `(Ljava/lang/Object;)F` |
| `beforeMarketMutation` | `(Ljava/lang/Object;I)J` |
| `afterMarketMutation` | `(JLjava/lang/Object;IJ)V` |
| `acceptMarketMutation` | `(Ljava/lang/Object;IJJ)V` |
| `publishRuntimeEpoch`, `afterGlobalBoundary` | `(JJ)V` |
| `getRuntimeCapabilities` | `()J` |
| `beforeGlobalBoundary` | `(IZ)J` |
| `setCommodityTemporalWorkActive` | `(Ljava/lang/Object;Z)V` |

The generated `initialize` passes mod ID, fork version, declared mask, delivery consumer and restore
runnable in that order to `com.fs.starfarer.api.StarsectorPrepatcherAotdContract.registerAoTDForkContract`
with descriptor `(Ljava/lang/String;Ljava/lang/String;JLjava/util/function/Consumer;Ljava/lang/Runnable;)J`.
Registration checks the mod ID, declared mask and availability of every required capability.
Both callbacks must be non-null and defined by the same non-bootstrap fork loader. A second
registration from another loader is rejected. Failed registration logs the reason and returns zero.
The generated notification forwards directly to `com.fs.starfarer.api.StarsectorPrepatcherRuntimeBridge.setCommodityTemporalWorkActive(Object, boolean)`
with the same descriptor as the fork stub. The exact `data.kaysaar.aotd.tot.scripts.commoditydata.AoTDAvailableStat`
implements `java.util.function.BooleanSupplier`, exposing public instance `boolean getAsBoolean()`,
descriptor `()Z`. Its result and the boolean pushed to the stub have the same meaning.
See [commodity temporal behavior](PATCHES.md#commodity-temporal-work).

[UI dispatch](PATCHES.md#explicit-aotd-ui-economy-dispatch) belongs to the child mod loader that
registered both callbacks. A parent runtime loader or a second loader with identically named
classes cannot claim ownership. See [market mutation guards](#ui-market-mutation-refresh)
for the commit and fallback rules. The legacy AoTD core-JAR replacement remains incompatible.

Construction-boundary ownership is proved before mutation, not inferred from a matching method
body or the diagnostic mods-directory scan. The defining loader must see the runtime loader in
its parent chain. Construction, bridge, bridge State and contract resources must resolve from
the construction class's own CodeSource (JAR or classes directory); mixed upstream/fork JARs,
parent-resource shadowing and absent provenance cannot authorize the patch. The byte-only check
requires the V11 fields and methods listed above. It does not load/initialize mod classes, cache loaders or depend on handshake order.
File locations are compared as normalized filesystem paths. The legacy FR file-URL JAR root
`file:/.../mod.jar!/` denotes the same archive as its ordinary file URL; only the terminal
archive-root separator is removed for a JAR comparison. Literal URL spaces are percent-encoded
before URI parsing, preserving existing escapes and literal plus signs. A JAR entry URL or a
different archive cannot supply ownership, even if it contains identical fork contract bytes.
Missing ownership reports `NOT_APPLICABLE_UNOWNED` without changing upstream ToT. Runtime
activation still requires the existing callback handshake; this resource proof does not activate
capabilities. A malformed resource or changed construction body remains a diagnostic rejection.

Reflective eligibility probes for market-share aggregation, dormant BaseIndustry callbacks and
entity identity membership also treat `LinkageError` as an unproven class shape. Java reflection
can resolve an unrelated optional type in a mod method signature while inspecting another method.
These probes retain their existing conservative outcomes: original market-share/industry paths
and normal collection equality, respectively. They do not suppress errors from actual mod gameplay.

The owned fork is validated from its real `AoTDToolboxTheory.jar`. Its scheduler bridge and the
exact `AoTDConstructionSite.setAssignedWonder(String)` construction-start surface are transformed
directly. The validation also proves the public final dispatcher signature and implementation,
unconditional global semantics of all standard AoTD/Reach step methods, absence of legacy UI-context
consumers from those methods, and a future-override negative fixture. Market-share and economy-group optimizations are inherited only while their audited
vanilla-owned read surfaces remain compatible. The exact supplied `AoTDReachEconomy.addMarket`
delegation is also checked by the real-JAR gate; if a future body bypasses `super`, source
identity/size validation and the bounded ordered audit recover the index, but immediate mutation-
epoch invalidation is no longer claimed until that fork revision is reviewed. Local Resources
cold-state handling uses the fork's already-published supply/demand data and exact
conversion script without invoking its lazy materializer. Future critical overrides fail closed for
that concrete runtime class instead of silently receiving inherited semantics.

The audit also confirms inherited `Economy.advance`, commodity temporal and temp-mod paths, and
records `AoTDCommodityOnMarket.reapplyEventMod()` as an intentional no-op for which the vanilla
removal cache is unnecessary. Core-worlds, strategic-jump, hyperspace, map/Intel, startup/save,
combat and presentation families have no fork descendant on their transformation surfaces.

## Optional Nexerelin market-share target

`patch.nexPunitivePlayerShareLocalCache` независимо от vanilla-флага распознаёт
`exerelin.campaign.intel.Nex_PunitiveExpeditionManager` по локальной структуре фактического
classfile. Оба caller-флага включены по умолчанию; отключение Nex-флага не влияет на
`patch.punitivePlayerShareLocalCache` и vanilla manager. Nexerelin не является обязательной зависимостью: имя optional target хранится как строка,
а helper внедряется в mod-owned class без system-loader registry или reflection cache.
Поддерживаемая приложенная версия содержит один per-faction call и два player-share call sites.
Другая версия с изменённым data flow получает локальный `SKIPPED_STRUCTURAL`; core aggregation,
no-op write suppression и vanilla player-share cache продолжают применяться независимо.

## Optional Nexerelin market-defenses target

`patch.marketDefensesNoGlobalEconomyStep` also recognizes the exact
`com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_MarketCMD.showDefenses(Z)V` shipped by
Nexerelin 0.12.1d. This is a separate transformation surface from vanilla `MarketCMD`: the matcher
requires the exact superclass, the one class-local `EconomyAPI.tripleStep()` receiver chain, the
market-null branch/join, and owner-local interaction/station/state calls before the step. Only the
three stack-neutral call instructions are removed; Nex invasion, responder and dialog code remains
unchanged.

The agent sees this class in Nexerelin's child mod loader. The emitted class adds only a constant
ownership marker and no bridge call, static loader field or registry, so no parent/child linkage is
required and no mod loader is retained. The real `ExerelinCore.jar` is tested directly. A bootstrap
or unrelated-loader copy, changed superclass, changed control flow or future method shape is rejected
locally; the JAR on disk is never rewritten.

## Выбор компонентов RC10

На RC10 профиль запрашивает компоненты. Агент проверяет их зависимости до начала общей
транзакции и применяет выбранные компоненты в установленном порядке.

1. Из запроса профиля исключить компоненты без однозначной привязки или без доказанной
   локальной структуры на текущем входе. Исключить их обязательных потребителей до устойчивого
   состава. Учитывать все независимые компоненты, даже если они используют тот же класс.
   Например, при потере метода проверки попадания сохраняется отдельно найденный вызов Intel.
   При потере самого класса недоступны обе правки.
2. Для оставшейся маски доказать общие условия и отсутствие чужих или частично установленных
   правок. От исключённого участка требуется доказательство невмешательства. Не требуется,
   чтобы его можно было пропатчить. Пустая маска сохраняет вход без добавления маркера.
3. Собрать выбранный план на изолированной копии текущего входа в указанном порядке.
   Каждый следующий компонент проверяет результат предыдущего. Зафиксировать общий маркер,
   фактическую маску в поле `private static final` и все правки вместе после проверки общих
   постусловий и прежних правок. Старые раздельные маркеры не дают права на объединённый план.
   При повторе `ALREADY_APPLIED` требует ту же доказанную маску и полный результат.
4. Указать в журнале причину каждого исключения. При фиксации плана публиковать маски
   `starsector.prepatcher.patchMask.<класс>.<план>.requested` и `.selected`.
   Откат не публикует маски отменённых изменений. Изменение
   порядка, повредившее применимый компонент, остаётся ошибкой композиции. Неоднозначное
   владение, повреждённая маска, ошибка мутации или итоговой проверки откатывают транзакцию
   в её прежних границах. Перебор меньших масок после такой ошибки не допускается.

В таблице числа обозначают биты локальной маски. Последовательность слева направо задаёт
порядок применения. При наличии всех зависимостей любая комбинация запрошенных битов
допустима, кроме явно указанных ограничений.

| План | Компоненты по порядку | Граница независимости |
|---|---|---|
| `mapInteractionPlan` | 1 Intel, 2 проверка попадания | Каждый метод допускает отдельную правку при сохранном составе методов и доказанном владении обёрткой. |
| `campaignListenerPlan` | 1 восстановление индекса, 2 ограничение обхода | Обоим нужен вызов восстановления слушателей. Ошибка в частном методе перестроения индекса снимает только 1. |
| `strategicJumpDestinationPlan` | 1 отбор назначения, 2 индекс | Для 2 требуется 1. Обе части индекса, обслуживание и все уведомления топологии обязательны для его работы. |
| `economyAdvancePlan` | 1 снимки, 2 кэш расположения, 4 источник шагов | Без 1 кэш использует обычный путь. Для 4 обязателен доказанный источник вызова с исходными получателем и временем. |
| `marketAdvancePlan` | 1 снимки, 2 временные изменения товаров, 4 наблюдение входа, 8 граница планировщика, 16 обходы коллекций | Для 16 нужны 1 и все четыре участка обхода после установки снимков. Потеря наблюдения сама по себе не отменяет 8. Для 2 сохраняются требования к привязке характеристик и доставке времени. |
| `saveMethodPlan` | 1 обслуживание кэша, 2 погашение долга | Нужен однозначный метод сохранения. Для 2 обязательны регистрация и вызов перед сериализацией, первым либо сразу после 1. Оптимизация выходного буфера идёт отдельно. |
| Presentation | Маска конкретного класса | Всем нужен протокол внешнего кадра. Каждый выбранный компонент требует всех своих вызовов. Следующий structural-проход проверяет фактическую маску и точный набор хуков. |

Выбор действует в пределах существующих компонентов. Например, три участка `mapRenderStuff`
с общей областью временных коллекций и пара проверок границ `BaseTiledTerrain` неделимы.
Независимые потребители одной настройки проверяются на своих участках.

Готовность функции на нескольких классах проверяется отдельно. Отложенная обработка рынков
требует [всех регистраций планировщика](#контракт-единого-market-scheduler), включая 4 у
`Economy`, 8 у `Market` и 2 у сохранения. Без любой из них шаги остаются синхронными.
Уже загруженные классы не переписываются задним числом. Отсутствие общей привязки метода
сохранения затрагивает и оптимизацию его буфера, а отказ только этой оптимизации не влияет
на погашение долга.

В `CampaignGameManager` порядок фиксирован — `saveMethodPlan`, `saveOutputBufferDedup`,
затем [сжатие кампании](PATCHES.md#сжатие-кампании). Все три требуют `save.serialize`.
Проверка сжатия охватывает участок регистрации потока и границы XStream. Повторная
проверка подтверждает локальные переменные, хуки и их количество, а также условия
предыдущих преобразований. При неоднозначном участке запись Zstandard не устанавливается.
Отключение записи сохраняет совместимость чтения.

Агент содержит zstd-jni 1.5.7-4 для Windows и Linux x64. JNI загружается при первом
обращении к Zstandard. Ошибка инициализации прерывает операцию с указанием причины.
Если игра ещё не зарегистрировала выходной поток, его закрывает агент. Ошибки кодека
и контрольной суммы проходят через штатную обработку ошибок игры. Запись завершается
до замены существующего сохранения, переключения формата при ошибке нет.

## Campaign agent

[Ускорения владельца кампании](PATCHES.md#campaign-agent) проходят обычную структурную
проверку и итоговую проверку композиции Prepatcher. При несовпадении формы участка
сохраняются ранее принятые изменения. Загрузчик Nexerelin или AoTD должен видеть те
же классы игрового API и соответствующие обработчики, что и загрузчик игры.

* Для AoTD нужен контракт Scheduler Fork. Владелец и члены классов шаблона проверяются
  до изменения события. В `getCandidates` сверяются порог экономической единицы,
  исключения по ID и тегу, чтение `additionalDemand.getSources` и объединение с ключами
  заказов в том же `LinkedHashSet`. Лишнее обращение к набору запретов до фильтрации
  исключает замену. Проверяются переходы к следующему товару, сложение весов и возврат
  списка после обхода. Условия выбора настроенной цели, ветвления по области и удаления
  занятых источников сверяются с двумя проверочными методами шаблона, включая тела
  предикатов. Слоты локальных переменных сопоставляются по их роли. Внедряемые
  методы читают `singleMarket` и `sectorWide` с тем же приоритетом, что и исходные
  фильтры. У `AoTDEconomy` требуется унаследованный от экономики RC10
  `getAllCommodityIds`. Быстрый поиск обслуживает обычные и контрабандные заказы.
  Наследник `Market` допускается, когда обход товаров, получение товара по ID, чтение ID
  рынка, фракции, видимости и владения игроком унаследованы от RC10. Для прочих
  реализаций рынка, события или данных расчёт возвращается к методу мода.
  Для совместного обхода проверяются происхождение события из форка, доступность
  обработчика в загрузчике AshLib, итератор снимка списка, возвращение к следующему
  элементу и отсутствие вызовов и записей в промежуточных геттерах. Доступ к данным
  соседа действует только внутри вызова `canEvenFireEvent` текущего элемента и снимается
  в `finally`. При нестандартном менеджере, реестре, карте заказов или наборе исключений
  (`excludedCommodities` должен быть обычным `LinkedHashSet`), а также без перехвата цикла
  возможен только независимый поиск. Взвешенный выбор всегда проверяет все рынки.
* Для репутации проверяются оба обхода, включая участок выдачи награды и все входы и
  выходы цикла фракций. Группы освобождаются и при исключении. На наследнике рынка
  должны сохраниться `getSubmarketsCopy` и `getFaction` RC10. У плагинов подрынка
  распознаются константные методы `isParticipatesInEconomy` и `isBlackMarket`
  (`ICONST_0` или `ICONST_1`, затем `IRETURN`) в определяющем загрузчике. Для
  `BaseSubmarketPlugin.isBlackMarket` также распознаётся штатная проверка враждебности
  фракций рынка и подрынка. Наблюдатель регистрируется после `premain` всех агентов.
  Для штатных плагинов и скриптов нужна фактически увиденная реализация. При запросе
  переопределения класса группировка перестаёт опираться на его методы, включая
  унаследованные другими плагинами. Методы с синхронизацией или произвольным
  кодом требуют полного обхода там, где они могут изменить состояние. Если внешний
  агент регистрирует трансформер ещё позже и меняет константу прямо при первой
  загрузке класса, отключить `patch.tradeReputationMarkets`.
* Изменения сетки применяются на текущем состоянии класса после переиспользования
  буферов автомата, а на классе местности после внутренних чтений и поправки глубины
  Бездны. При неизвестной форме массива или переопределённом поведении
  исходный цикл продолжает с первой необработанной колонки.
* Для гиперпотоков проверяются вычисления между нормализацией направления
  и записью координат текстуры двух кромок. Патч презентации и геометрия
  проверяются совместно. Для `BoundingBox` сверяются построение оболочки,
  `rotate`, `getBoundingBox` и порядок их вызовов в `computeBox`.
  Сортировка вставками используется при первом расчёте для обычного `ArrayList`
  из 3–64 точек `Vector2f` с конечными координатами без отрицательного нуля
  и без повторной ссылки на опорную точку. Для других входов сохраняется сортировка
  игры. Быстрый поиск границ требует обычного списка векторов и конечного угла.
  Оба пути для оболочки и границ рассчитаны на сам `BoundingBox` без наследников.

Для сетки и гиперпотоков отсутствие ожидаемого участка уже на входе допускает
`SKIPPED_STRUCTURAL` с сохранением предыдущих изменений. Если совпадение потеряно
после более ранней правки, повреждён маркер или не выполнено постусловие,
проверка композиции отклоняет весь результат для этого класса.
