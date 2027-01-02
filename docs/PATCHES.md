> Project home:
> [StarsectorPrepatcher — overview, installation and downloads](https://github.com/kirpoly/StarsectorPrepatcher)

---

# Карта патчей

## Модель применения

Основной agent выполняет независимое structural matching фактически загружаемого bytecode. Каждый
блок имеет ownership marker, postcondition, ASM verification и fail-open fallback.
Имена внутренних классов и дескрипторов ниже соответствуют исходникам патчей. При запуске агент
находит их аналоги в установленной игре по [правилам привязки](COMPATIBILITY.md#native-game-namespaces).

Hyperspace-патчи проходят тот же независимый structural pipeline единого agent: каждый патч
проверяет target-класс, метод и descriptor, локальный bytecode-контракт, точное число точек
внедрения, ownership marker, postcondition и результат ASM verification. Allowlist полных SHA-256
не используется, поэтому оригинальный и переводной JAR принимаются автоматически, пока структура
конкретного изменяемого участка совместима; изменения строк и constant pool этому не мешают. При
неизвестном или неоднозначном участке только соответствующий патч остаётся vanilla со статусом
`SKIPPED_STRUCTURAL`, а остальные патчи рассматриваются независимо.

FastForward Presentation Patch также использует class-level structural plans. Все включённые
presentation-компоненты одного target применяются одной транзакцией, а совместимость определяется
локальными method/call-site contracts, owner, feature mask и combined postcondition. SHA-256
classfile или JAR не участвует в решении.

## Разбор JSON при запуске

`patch.startupJsonDocuments` включён в основном, отладочном и агрессивном профилях.
В безопасном профиле он выключен. Ключ управляет и временем жизни данных, и разбором.

В `com/fs/starfarer/loading/ResourceLoaderState` область работы открывается в начале
`init(Ljava/util/Map;)V` базовой игры. У Faster Rendering она начинается в
`initMain(Ljava/util/Map;)V` сразу после успешного `initFileLoaders()V`.
Рабочие потоки используют одну таблицу. На обычном выходе и при исключении ссылка на неё
сбрасывается. Патч не пишет файлов и не хранит данные между запусками.

В `com/fs/starfarer/loading/LoadingUtils.Ö00000(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONObject;`
ключом служит полный текст второго аргумента. Движок уже выбрал источник и прочёл его.
При первом разборе остаются штатная обработка комментариев и переводов строк и штатный
парсер `org.json`. На месте конструктора `JSONObject(String)` записывается последовательность
ключей и значений, которую парсер получает через `JSONTokener.nextValue()`. Публикация
происходит только после успешного разбора. Параллельные первые обращения могут выполнить
разбор независимо. Ошибки сохраняют контекст текущего пути.

При совпадении текста перед обработкой комментариев строится новое дерево. Общими остаются
только неизменяемые значения. Сохраняются порядок вставки, числовые типы, пропуски в массивах
и отличие пропуска от JSON `null`. Каждый слой и каждый вызов получает собственные изменяемые
объекты. Фильтры модов, порядок источников, полные замены, слияние и вызовы плагинов остаются
у движка. За пределами загрузки каждый вызов снова разбирает текст обычным конструктором.

## Диагностика строк CSV

`patch.csvRowDiagnostic` включён в основном, отладочном и агрессивном профилях,
выключен в безопасном. В `com/fs/starfarer/loading/G.o00000` на Linux и
`com/fs/starfarer/loading/void.super` на Windows с дескриптором
`(Ljava/lang/String;)Lorg/json/JSONArray;` после добавления каждой строки в массив
движок заранее форматирует её для возможной ошибки. Патч переносит вызов
`JSONObject.toString(2)` в ветку создания `JSONException` с текстом
`last added row`. Помощник `StarsectorPrepatcherHooks.csvLastRow` читает последнюю
завершённую строку из массива и возвращает Java `null`, если строк ещё нет.
Разбор ячеек, содержимое и порядок строк, текст диагностики и тип исключения
сохраняются. Дополнительного хранилища CSV нет.

Если Fast Rendering уже формирует строку только на пути ошибки, проверка возвращает
`NOT_NEEDED` и оставляет его реализацию без изменений. Выключение ключа отключает
только обработку Prepatcher. Поведение собственного парсера FR сохраняется.

## Поиск при сборке данных

Следующие пять ключей включены в основном, отладочном и агрессивном профилях
и выключены в безопасном. Каждый индекс принадлежит одному вызову загрузчика.
После возврата или исключения его не удерживают ни поля игры, ни агент.
Поиск по справочнику предполагает, что за один проход моды не меняют на месте
состав справочника и связь его элементов с ключами поиска.

### Правила диалога

`patch.ruleIdIndex` меняет проверку дубликатов в
`com/fs/starfarer/campaign/rules/Rules.o00000(Ljava/lang/String;Lcom/fs/starfarer/loading/ResourceLoaderState;)V`.
Для каждого конкретного `LinkedHashSet` загруженных правил индекс хранит занятые
идентификаторы. Отсутствие нового идентификатора в индексе позволяет пропустить
перебор перед штатным `add`. При совпадении сравнение и исключение остаются у игры.
Разные триггеры могут использовать один идентификатор. Публикация правила не заменяется.
После неё индекс запоминает итератор для обнаружения изменений коллекции между вставками.
При изменении набора он строится заново. Для нестандартной коллекции, постороннего
элемента, пропущенного или повторяющегося идентификатора остаётся проход движка.

### Состав фракций

`patch.factionTagIndex` работает в
`com/fs/starfarer/loading/SpecStore.oo0000(Lcom/fs/starfarer/loading/ResourceLoaderState;)V`.
Восемь вызовов для полей `shipsWhenImporting`, `knownShips`, `priorityShips`,
`knownFighters`, `priorityFighters`, `knownWeapons`, `priorityWeapons`, `knownHullMods`
используют закрытую копию
`o00000(Lorg/json/JSONObject;Ljava/lang/String;Ljava/lang/String;ZLcom/fs/starfarer/loading/SpecStore$Oo;)V`
с дополнительным аргументом. В ней меняется только набор кандидатов при выборе по тегам.
Записи по идентификатору и штатные проверки каждого кандидата сохраняются. Девятое место
сужает перебор корпусов для расчёта частот тегов в том же проходе.

Для каждого вида объектов позиции одинаково помеченных элементов хранятся в `BitSet`.
Объединение позиций сохраняет исходный порядок и повторы. Для непустого запроса
учитываются и всегда доступные модификации корпуса. Изменение состава или порядка
списка идентификаторов вызывает перестроение. Добавленный во время прохода тег при
неизменном списке может не попасть в выборку.

### Варианты кораблей

`patch.ashLibShipVariants` меняет вызов `populateShip` внутри
`ashlib/data/plugins/repositories/ShipRenderInfoRepo.populateRenderInfoRepo()V`.
В закрытой копии `populateShip(Lcom/fs/starfarer/api/combat/ShipHullSpecAPI;)V`
три обращения к `ashlib/data/plugins/misc/AshMisc.getVaraint` делят один поиск.
Индекс постепенно читает варианты и запоминает первый вариант с путём к файлу
для каждого точного идентификатора корпуса. Только после исчерпания списка учитывается
первое совпадение с суффиксом `_Hull` без учёта регистра. При смене `SettingsAPI`
или ошибке поиск следующего корпуса начинается заново. При пустой ссылке на корпус
работает сам `getVaraint`. Прямые вызовы обоих исходных методов не меняются.

`patch.aotdProductionVariants` меняет получение списка вариантов в
`data/kaysaar/aotd/tot/produciton/specs/AoTDProductionSpecManager.generateSpecsForAllStuff()V`
только после промаха `getHullIdToVariantListMap`. Для каждого экземпляра `SettingsAPI`
список индексируется по хешам троек соседних символов идентификатора. Исходный
`String.contains` проверяет кандидатов из самого короткого подходящего списка в прежнем
порядке. Коллизии могут лишь добавить проверки. Для короткого запроса или отсутствующего
идентификатора остаётся полный список.

### Пакеты чертежей

`patch.blueprintPackageFiltering` действует и при подготовке Кодекса, и в кампании.
В `com/fs/starfarer/api/campaign/impl/items/MultiBlueprintItemPlugin` изменены
`getWeaponIds`, `getShipIds` и `getWingIds` с дескриптором
`(Ljava/util/Set;)Ljava/util/List;`. При непустом фильтре найденные объекты собираются
в новый список вместо поочерёдного удаления неподходящих из списка API.
Условия фильтрации, обработка исключающих тегов, пустого запроса, сортировка и выдача
идентификаторов остаются у игры. Каждый запрос читает актуальные данные.

## Карты нормалей GraphicsLib

`patch.graphicsLibPerSpriteNormalCache` включён по умолчанию. При смене списка модов
GraphicsLib может загрузить готовые карты неизменившихся спрайтов. При изменении исходника
проверка срабатывает и без смены версии мода. Готовые карты, поставленные авторами модов,
остаются в ведении GraphicsLib.

[Область загрузки](#разбор-json-при-запуске) открывается и при выключенном кэше JSON.
До начала обхода нормалей она сопоставляет объекту текстуры размеры и SHA-256 исходных
пикселей RGBA. Отступы текстуры не учитываются, у RGB альфа равна 255. Номер GL, путь,
время изменения и поставщик спрайта сами по себе не влияют на совпадение. Предполагается,
что моды до обхода не переписывают эти пиксели на GPU в обход загрузчика текстур.

- В `com/fs/graphics/TextureLoader` читается буфер, переданный в GL, до его очистки в
  `o00000(Lcom/fs/graphics/Texture;Ljava/lang/String;IIIIZ)Lcom/fs/graphics/Texture;`.
  В Faster Rendering (FR) связаны буфер RGB или RGBA в
  `commitTexture(Ljava/lang/String;Ljava/lang/String;Lcom/genir/renderer/overrides/loading/textures/TextureData;Z)Lcom/fs/graphics/Texture;`
  и возвращаемый объект в
  `newVanillaTextureHandler(Ljava/lang/String;Ljava/lang/String;Lcom/genir/renderer/overrides/loading/textures/TextureData;I)Lcom/fs/graphics/Texture;`.
  Ключ соединения для RGB и RGBA — сам экземпляр данных FR. Для DDS в этой же точке
  публикации запоминается связь объекта текстуры с конкретной отложенной загрузкой FR.
  Один объект данных FR может обслуживать несколько текстур. Вне области загрузки
  таблицы недоступны.
- У `com/genir/renderer/overrides/loading/FileLoaderFast` в `<init>(Ljava/util/List;)V`
  создаётся список новых имён для данного каталога. В конце
  `loadInputStreams(Ljava/lang/String;)Ljava/util/List;` при пустом ответе каталога
  и classpath допускается добавить текущий файл из каталога GraphicsLib. Допускаются
  только подтверждённые записи вида `cache/<имя>_normal.png` от пакетного обхода
  или отдельного запроса. До `initGameplay` новый файл виден тому же экземпляру
  загрузчика, в том числе после завершения `initMain`. Штатные фильтры применяются
  и к этой записи. Если мод запрашивает карту оружия в этот промежуток, GraphicsLib
  может впервые получить спрайт, загрузить текстуру в видеопамять и зарегистрировать
  готовую карту вместо запоминания пустой записи.

В `org/dark/shaders/util/TextureData` сохраняются оба обхода, выбор спрайтов, ручные карты,
алиасы, вычисление общего хеша и запись `shaderlib_cache_hash.data`.

- В `autoGenMissingNormalMaps()V` на время вызова `autoGenMissingNormalMapsInner(Z)V`
  с аргументом `true` закрывается приём новых исходных текстур и открывается пакетная
  запись индекса. В самом внутреннем обходе поиск крыльев по корпусу использует список
  кандидатов в исходном порядке. В `readTextureDataCSVInner(Ljava/lang/String;Z)V`
  и в обходе доступ к крыльям и ракетам внутри `isAlwaysPreload(Ljava/lang/String;Ljava/lang/String;)Z`
  использует такие же списки. При смене поставщика они сбрасываются. Связи с корпусами
  должны оставаться постоянными в пределах прохода. Теги и решение о предзагрузке
  проверяет GraphicsLib.
- В `mapSpriteToMNSWithAutoGen(Ljava/lang/String;Ljava/lang/String;Lorg/dark/shaders/util/TextureData$ObjectType;IZZ)V`
  для одного вызова генератора передаётся локальная запись о проверке и публикации карты.
  Для нерезидентной карты при `preloadAllMaps=false` на потоке пакетного обхода
  можно пропустить временную загрузку и удаление как готового, так и нового PNG.
  Проверяются единственный поставщик файла, его содержимое, исходная текстура, размеры
  и геометрия. Сохраняются флаг mipmap, размер записи, привязки и состояние выгруженной
  карты. Принудительная предзагрузка и первое использование выбирают готовый PNG.
  Для его передачи в видеопамять FR может использовать сжатую копию.
  Для готовой карты первая проверка читает весь PNG и сверяет запись индекса.
  После запроса mipmap [при штатных условиях](COMPATIBILITY.md#карты-нормалей-graphicslib)
  достаточно повторно проверить поставщика, исходную текстуру, запись индекса и
  атрибуты файла. Эти атрибуты действуют только внутри одного вызова.
  Если требуется перечитать PNG, его байты сравниваются с результатом первого чтения
  или с байтами, подготовленными кодировщиком. Для первого чтения на поток обхода
  выделяется один повторно используемый буфер до 4 МиБ. Вложенное чтение может
  занять этот буфер. При отсутствии полных исходных байтов остаётся потоковая
  проверка SHA-256. Буфер освобождается при завершении обхода или выходе из области загрузки.
- В `autoGenNormalMap(Ljava/lang/String;Ljava/lang/String;Lorg/dark/shaders/util/TextureData$ObjectType;I)Lcom/fs/starfarer/api/graphics/SpriteAPI;`
  вместо общего флага после `filePathForCache` проверяется конкретная карта.
  Отпечаток декодера или ранее подтверждённая связь DDS с пикселями используется
  только внутри пакетного обхода на его потоке. Если подтверждения нет, а также
  во всех прямых вызовах для сравнения нужен штатный `glGetTexImage`.
  Это дополнительное чтение при попадании в кэш позволяет заметить
  изменение пикселей без смены объекта или номера текстуры. Неудачная загрузка
  готовой карты ведёт к генерации без повторной попытки получить ту же карту.
  Вычисление от чтения высоты до `heightMapToNormalMap([[D[B)V` и сборки изображения
  выполняется по строкам с сохранением формулы, порядка операций и обработки краёв.
  Вызов штатного PNG-кодировщика получает выходной поток с подсчётом SHA-256.
  Только после успешной записи сверяются байты на диске и заголовок PNG RGBA8.

Если индекс отсутствует и доступен каталог FR, перед вызовом
`autoGenMissingNormalMapsInner(false)` начинается запись порядка имён исходников.
Имя берётся в `mapSpriteToMNSWithAutoGen` после проверки ручных карт и алиасов.
Успешная запись первой карты в проходе с `true` определяет кодировщик. До шести потоков
повторно читают PNG, рассчитывают изображение и готовят сжатые байты в памяти. В очереди
не более 20 запросов и 4,5 млн пикселей. Один запрос ограничен 1,5 млн пикселей,
8 млн байт исходного файла и стороной 4096. Уже выполняющиеся отменённые задачи могут
временно удерживать дополнительные данные до фактического завершения.

Последовательность имён служит только для выбора работы. Рабочие потоки не используют
контекст GL и не пишут файлы. Поток GraphicsLib получает пиксели из GL на прежнем месте.
Готовое изображение можно использовать только при совпадении размеров, всех байтов RGBA,
типа вектора и коэффициентов. Для готовых байтов PNG дополнительно требуются тот же
кодировщик и провайдер JDK. При несовпадении, ошибке, неподдерживаемом формате или ожидании
свыше двух секунд расчёт выполняется на потоке GraphicsLib. Запись результатов, проверка файла
и публикация выполняются в штатном порядке. Список имён и очередь закрываются по завершении
обхода или при выходе из области загрузки.

В `cache/prepatcher-normal-content.bin` на запись отведено 64 байта. Для готовой карты
ключом служит SHA-256 относительного пути выходного PNG. Значение связывает его байты с отпечатком пикселей,
версией алгоритма, версиями игры и GraphicsLib, типом объекта, кадром, ядром размытия,
`normalFlatness` и `optimizeNormals`. Старый индекс по файлам исходников не читается.
При переходе со старого файлового индекса автоматические карты рассчитываются заново.

Для отложенных текстур Fast Rendering тот же индекс дополнительно хранит соответствие
содержимого DDS пикселям RGBA, полученным при штатном чтении GraphicsLib. Ключ SHA-256
включает метку формата, версии FR и Vram Optimizer, производителя и модель GPU,
строку версии OpenGL с драйвером и SHA-256 размеров изображения и текстуры, числа
мип-уровней и всех байтов DDS. Значение — отпечаток пикселей RGBA с размерами.
В одном проходе FR запрашивает три строки OpenGL один раз. Для записи соответствия
используются байты, принятые загрузчиком видеокарты, и подтверждение чтения той же
текстуры. При повторном запуске читается файл, выбранный отложенной загрузкой FR.
По его отпечатку можно получить прежний отпечаток RGBA. Условия проверки самой карты
и её поставщика сохраняются. При попадании спрайт до первого обращения остаётся в FR
без загрузки пикселей на GPU.

Индекс с записями готовых PNG сохраняется при добавлении поддержки DDS. Первый проход
дополняет его во время штатного чтения. При изменении окружения это чтение может
понадобиться снова. Предполагается, что файлы спрайтов стабильны от проверки до
первого использования в рамках одного запуска. Изменения между запусками учитываются
даже при неизменных размере и времени записи.

Индекс открывается при первом запросе. После пакетного обхода изменённый индекс заменяется
атомарно до записи общего хеша. В конце области загрузки отпечатки исходников и рабочий
индекс освобождаются. При последующем прямом вызове индекс можно открыть снова, успешная
запись добавляется в конец файла. Список имён FR принадлежит экземпляру загрузчика.
Он не содержит изображений, ссылок на спрайты или список данных игры.

Удаление каталога `cache` перед запуском вызывает полную генерацию. При
`patch.graphicsLibPerSpriteNormalCache=false` GraphicsLib использует только свой общий хеш.
После повторного включения проверяется и содержимое PNG, записанных без агента.
[Условия применения](COMPATIBILITY.md#карты-нормалей-graphicslib).

### Сжатые копии автоматических нормалей

Параметр `graphicsLib.normalMapBC7=true` включён во всех профилях. Он управляет
подготовкой и чтением копий в рамках `patch.graphicsLibPerSpriteNormalCache`.
Отключение любого из этих параметров сохраняет файлы на диске. Ручные карты модов
и спрайты Vram Optimizer остаются в прежних форматах.

Во время обхода с аргументом `true` Prepatcher получает SHA-256 проверенного или
только что записанного PNG. Одинаковые файлы используют одну копию
`cache/bc7/<SHA-256 PNG>.dds` в GraphicsLib. В ключ входят все байты PNG. Дата, путь,
профиль, версии модов, драйвер и настройки генерации могут повлиять на проверку
исходной карты, но сами по себе не требуют нового BC7. При возврате прежних байтов
снова подходит прежняя копия. Автоматической очистки старых вариантов нет.

Для отсутствующей копии рабочие потоки читают и проверяют PNG. Если проверенные байты
доступны, задание получает собственную копию и сравнивает с ней весь файл. Для ремонта
используются уже проверенные байты `.next`. Когда известен только отпечаток, рабочий
поток сверяет SHA-256. FR готовит пиксели
и мип-уровни вплоть до 1×1, обращаясь к GL только на потоке рендеринга. Кодировщик
записывает BC7 UNORM с альфа-каналом в файл рядом с целевым и публикует его атомарно.
В конце обхода очередь завершается. При аварийном выходе из области загрузки
Prepatcher останавливает рабочих и освобождает очередь. Сжатие с потерями может
слегка изменить освещение. Уже загруженные текстуры сохраняют свой формат.

Наличие DDS при обходе позволяет пропустить кодирование. При загрузке самой карты
Prepatcher сверяет файл с выбранной PNG, проверяет заголовок, размеры, длину
и целостность всей цепочки мип-уровней. Три значения цвета FR (среднее,
средневзвешенное и медиана) вычислены по исходной PNG при кодировании. В служебных
полях заголовка DDS хранятся эти значения и SHA-256 от отпечатка PNG, цветов
и сжатых уровней. При совпадении FR может загрузить карту без распаковки PNG.
При промахе используется PNG. Для новой
карты после обхода или для ремонта копии сохраняются байты PNG в
`cache/bc7/<SHA-256 PNG>.next`. Следующий запуск проверяет отложенные данные
и удаляет запись после успешной подготовки или при несовпадении хеша.
Во время игры кодирование не запускается. Последующая загрузка готового DDS
не требует наличия кодировщика.

## Смена устройства вывода

`patch.followDefaultAudioDevice` включён по умолчанию на Windows x64. Игра следует за
системным устройством воспроизведения мультимедиа, в том числе при переподключении Bluetooth.
Смена выхода может ненадолго прервать звук.
Выбор устройства остаётся в Windows. Патч не меняет настройки Windows, файлы игры, сохранения,
громкость или логику воспроизведения музыки в игре.

При открытии и смене стереовыхода библиотека мода выбирает обычное стерео, в том числе
для наушников и гарнитур. Явный запрос приложения или настройка `stereo-encoding` в OpenAL Soft
сохраняет приоритет. Например, `stereo-encoding=hrtf` включает пространственную обработку.
По умолчанию используется линейная интерполяция. Явно выбранный ресемплер сохраняется.

В обычном стерео для прямого звука точечных моноисточников без явного панорамирования
применяется распределение между каналами из игровой OpenAL Soft 1.15.1 с направлениями
±90°. При линейной интерполяции в этом режиме дробная часть шага чтения и для локальных,
и для позиционных источников усекается до 14 бит, как в игре. Остальные ресемплеры
сохраняют точность OpenAL Soft 1.25.2. Эти правила действуют и на звуки модов.

Единый план для `org/lwjgl/openal/AL` добавляет три вызова. В
`create(Ljava/lang/String;IIZZ)V` после `LWJGLUtil.getLibraryPaths` он ставит библиотеку мода
первой в списке кандидатов OpenAL, а перед единственным нормальным возвратом запускает наблюдение.
В начале `destroy()V` он останавливает наблюдение до освобождения контекста.

При уведомлении о новом выходе или потере связи с текущим фоновый поток вызывает
`alcReopenDeviceSOFT` для того же устройства OpenAL с системным выходом по умолчанию.
Контекст, источники и буферы остаются у игры. При поддержке `AL_SOFTX_hold_on_disconnect`
отключение устройства не останавливает источники. Проверка выполняется каждые 500 мс вне
игрового цикла. [Условия подключения и отказа](COMPATIBILITY.md#звук-на-windows).

## Main agent

| Config | Target/область | Изменение | Основной compatibility-инвариант |
|---|---|---|---|
| `patch.mapRenderStuff` | map `coreui.oOOO.H.renderStuff` | atomic linear reconciliation plus reusable entity/class collections under one scratch scope | all three semantic sites, ownership marker, non-escape contracts and scope must match together; `LinkedHashMap` order and equality-aware fallback remain |
| `patch.labelSpatialCandidates` | map labels | spatial candidate buckets | resolves the unique inherited or declared non-static zero-argument accessor returning `SectorEntityToken`; original exact overlap checks остаются |
| `patch.intelCallbackCache` | `EventsPanel` Intel map locations | short TTL для `getMapLocation` | miss/error вызывает callback; class-A instance belongs to `mapInteractionPlan` |
| `patch.intelEntityIndex` | Intel synthetic entities | identity index | generation/TTL/fallback |
| `patch.intelReconciliation` | `EventsPanel.addMissingIconsAndRows` | atomic missing-plugin hash membership plus direct existing-icon candidates under one scratch scope | both semantic sites, scope and ownership marker must match together; vanilla equality and full-scan fallback remain |
| `patch.intelCallbackCache` + `patch.mapHitTest` | `A.o00000(Lcom/fs/starfarer/util/oOOO/new;)V` и `A.for(FFF)Lcom/fs/starfarer/api/campaign/SectorEntityToken;` | Первый патч кратковременно кэширует ответ Intel `getMapLocation`. Второй переиспользует локальные `ArrayList(Collection)` и `Vector2f(float, float)` в одной области scratch. | `mapInteractionPlan` выбирает компоненты независимо и применяет их атомарно. Каждый вызов `for` выполняет исходный поиск по текущему состоянию карты со всеми тремя аргументами. Результат, включая `null`, не сохраняется. |
| `patch.systemNebulaCache` | map construction | immutable system metadata cache | synthetic entities создаются заново |
| `patch.sampleCacheClearThrottle` | map construction | suppress rapid repeated clear | configurable interval |
| `patch.gridLineCap` | huge sector map | dynamic grid spacing | визуальный LOD only |
| `patch.intelArrowRendering` | `Z.o00000(FF)` Intel arrows | atomic `getArrowData` TTL cache plus two reusable internal vectors under one scratch scope | callback, both non-escaping allocations, scope and ownership marker must match together; miss/error calls plugin |
| internal lifecycle | `CampaignEngine.set/resetInstance`, `CampaignEngine.advance`, save boundary | generation reset plus throttled UI-cache/scratch maintenance | two-phase generation boundary; maintenance runs only on campaign thread and forced save sweep still honors idle/grace thresholds |
| `patch.entityLookupIndexRepair` + `patch.campaignListenerThrottle` | `CampaignEngine.advance` listener-restoration boundary | one atomic listener plan: rebuild the vanilla transient entity-id map once after the boundary, plus skip unchanged internal repository listener sweep | both keys form a feature mask; either member may run alone; private transient readiness bit; exact vanilla rebuild; no steady full scan; public method untouched, periodic audit |
| `patch.fleetSensorSelection` | `CampaignFleet.updateCounts()V` | завершает выбор порога после первого разбиения однородного массива | оба вызова селектора и порядок суммирования сохраняются |
| `patch.fleetEncounterGeometry` | `BaseLocation.advance` | отсеивает пары без боя и взаимной цели до расчёта расстояния и радиусов | порядок пар, допуск к бою и поддержка станций сохраняются |
| `patch.hyperspacePointGroups` | две копии списка сущностей в `BaseLocation` и уведомления об изменениях | обходит активные объекты в прежнем порядке, обновляет спящие проекции группами | общедоступный список полон, возврат к работе без накопления времени |
| `patch.hyperspaceCursorRadar` | `campaign.F.o00000` и `coreui.oOOO.H.renderStuff` | общая выборка для курсора и радара | действующие значки сохраняются, большая карта получает все объекты |
| `patch.remoteAsteroidSleep` | `BaseLocation.advance` | пропускает визуальную работу у обычных астероидов удалённых систем | память, вращение, орбита и движение сохраняются |
| `patch.systemAnchorMotion` | цикл токенов `BaseLocation.advance` | убирает временный нулевой вектор и повторные записи неподвижных координат | якорь обновляется каждый шаг, нестандартные орбиты вызываются |
| `patch.marketIteration` | четыре обхода `Market.advance` | обходит снимки условий и отраслей по индексу, отделяет обходы людей и подрынков | сохранены исходные порядок, время и итераторы изменяемых коллекций |
| `patch.abyssLayerDepth` | `HyperspaceTerrainPlugin.render` и `renderQuad` | повторно использует глубину Бездны игрока в пределах слоя | виртуальный вызов, отдельные вложенные проходы и очистка при исключении |
| `patch.orbitProjectionCache` | `StarSystem$UpdateFromSystemLocationOrbit.getUpdatedLoc()` | повторно использует угол и направление орбитальной проекции | центр, радиус и коэффициенты пересчитываются по текущим данным |
| `patch.distantOrbitCadence` | `StarSystem$UpdateFromSystemLocationOrbit.advance` | пересчитывает дальние орбиты раз в 16 шагов | при приближении сразу обновляет координаты |
| `patch.distantPointUpdates` | `BaseLocation.advanceEvenIfPaused` | сокращает повторное освещение, обновление индикаторов и пустые вызовы вне паузы | сохраняет паузу, восстановление локации и обработку рельефа |
| `patch.distantPointSleep` | `BaseLocation.advance` | пропускает обновления дальних точек без активных задач за пределами камеры | движение и орбита сохраняются, пропущенное время не накапливается |
| `patch.contrailVectorReuse` | `campaign.fleet.ContrailEngineV2.render` | четыре временных вектора на вызов отрисовки | независимые вложенные вызовы, прежние координаты и порядок рисования |
| `patch.distantIdleContacts` | `BaseCampaignEntity.advance` | пропускает визуальный блок далёкого установившегося контакта | оба таймера продолжают идти |
| `patch.tooltipDistanceCull` | `campaign.F.o00000` | исключает далёкие объекты до проверки видимости для подсказки | сохраняет геометрию выбора и порядок при равенстве |
| `patch.staticSensorContacts` | `SensorContactIndicatorManager.advance` | сокращает проверку видимости обычных точек прыжка и колодцев | сохраняет таймеры, проявление и обработку открытий |
| `patch.fractureJumpAvailability` | `FractureJumpAbility.isUsable()Z` | останавливает проверку доступности Transverse Jump на первом подходящем колодце | активация и подсказка по-прежнему используют ближайший колодец |
| `patch.tacticalJumpCandidates` | `TacticalModule.computeJumpPlanTo` | читает флаги точки при первом подходящем направлении | полный поиск в текущем вызове, исходные правила ничьей и короны |
| `patch.marketShareAdjustment` | `CommodityMarketData$1` и `$2` | сравнивает остатки долей напрямую | две стабильные сортировки, порядок геттеров и округление сохраняются |
| `patch.campaignSnapshotReuse` | `BaseLocation` | reusable eager snapshots | point-in-time order/mutation isolation |
| `patch.entityScriptSnapshotReuse` | entity scripts | inline empty fast return; non-empty fresh vanilla snapshot | no scratch scope for empty lists; mutation isolation unchanged |
| `patch.emptyMemoryAdvanceFastPath` | `Memory.advance(F)V`, post-pause/pre-clock empty path | inline return when expire+require are empty | restoration/pause and non-empty loops, including deferred require removals, remain vanilla |
| `patch.coreWorldsExtentCache` | `CoreScript.advance(F)V`, `CampaignEngine.create/removeStarSystem`, `BaseLocation.add/remove/clearTags` | one campaign snapshot, weak system/core index, O(C+B) steady validation, unchanged-write suppression and optional fast-forward skip | all three structural surfaces must apply; missing mutation hook fails closed to vanilla; bounded audit covers direct live-tag additions |
| `patch.routeJumpPointIndex` | route widget | ordered jump/system candidates | original filter/distance/tie loop |
| `patch.strategicJumpDestinationFirst` + `patch.strategicJumpDestinationIndex` | `StrategicModule.findNearestSafeJumpPoint`, expired `JumpPlan`, jump/location topology mutators | one atomic destination plan: lazy hostile-market score plus budgeted ordered index keyed by destination `LocationAPI` identity | both keys form a feature mask; index requires first and index-only normalizes to disabled; no location type/size admission rule; cold/dirty work is deferred under one global frame budget |
| `patch.economyLocationCache` | `Economy.advance` | omit only redundant automatic dirty write | explicit mod dirty state authoritative |
| `patch.marketScheduler` | `Economy.advance`, `BaseCampaignEntity.advance`, pre-save boundary | one stable-phase scheduler for all transformed engine-owned market updates with exact accumulated amount | one identity state and policy; direct mod calls immediate; hot markets full-rate; callback cadence intentionally changes |
| `patch.aotdEconomyRestoreCoordination` | exact `CoreLifecyclePluginImpl.econPostSaveRestore()V` successful tail | publishes one O(1) loader-neutral completion signal after all industry restore and market reapply work | exact public-static method, unique calls/order, sole successful `RETURN`, loader visibility and verified V11 callback; structural mismatch keeps bit 10 unavailable, ordinary callback failures are contained and retryable with sampled logging, and only `LinkageError` removes bit 10 after negotiation |
| `patch.campaignCargoNoGlobalEconomyStep` | exact detached campaign-Cargo `fake_market` constructor branch | exact vanilla `Economy + ReachEconomy` skips the unrelated three-step refresh; owned AoTD receives an explicit synthetic-Cargo dispatch | structural anchors, `CARGO` mode, null outpost/other-cargo and final `Economy.tripleStep/getEconomy` contract; rejected/failed dispatch, subclasses and replacement economies execute the original global call |
| `patch.lootTransferNoGlobalEconomyStep` | exact generated-loot `fake_market` constructor branch | exact vanilla skips the unrelated three-step refresh; owned AoTD receives the same explicit synthetic-Cargo dispatch after loot generation | structural anchors, `LOOT` mode, null outpost and real `CargoData`; unknown modes/economies preserve the original global call |
| `patch.planetConditionMarketOpenNoGlobalEconomyStep` | `CampaignEngine.reportPlayerOpenedMarket` for non-economy condition-only markets | skip only the initial all-market `Economy.nextStep`; keep ability/listener callbacks and `currentlyOpenMarket` publication | exact vanilla `Economy + ReachEconomy` identity scan or accepted owned-AoTD market-open dispatch; live/unknown markets fall back |
| `patch.vanillaMarketOpenLocalization` | `CampaignEngine.reportPlayerOpenedMarket` plus the immediate live-market Cargo constructor | exact vanilla uses a synchronous one-market refresh and consumes the following duplicate `tripleStep`; owned AoTD receives explicit market-open/Cargo intents | final vanilla `Economy`/`ReachEconomy` contracts, exact class/loader/economy membership, scheduler debt barrier and one-shot vanilla coalescing token; any failed guard or dispatcher executes the original global call |
| `patch.uiMarketMutationRefresh` | exact vanilla market-overview policy mutations and shared helper; trade `confirmTransaction()V`; three eligible actions and two global shutdown branches in the industry dialog plus `IndustryListPanel`; final vanilla `CommodityMarketData`; AoTD Scheduler Bridge V11 | one atomic mutation feature: setter/helper paths use an internal one-shot context, while trade uses a boolean guard around the preserved original `doubleStep()`; vanilla refreshes locally and owned AoTD receives one explicit dispatch; affected IDs rebuild only their global/econ-group records | each independent bytecode surface fails closed locally; every preparation, snapshot, proof and publication read is best-effort; the industry dialog/panel pair activates only after both postconditions hold; changed inventory, non-stock economy, poisoned/stale context, `GLOBAL_TOPOLOGY`, missing barrier/capability, admin, construction queue, custom providers and unknown helpers execute the original global step |
| `patch.commandTabNoGlobalEconomyStep` | `com.fs.starfarer.campaign.command.F.<init>` | opening Command/Colonies consumes the last committed economy state without a terminal sector-wide `tripleStep()` | exact public constructor descriptor, one class-local `tripleStep`, exact `Global.getSector → getEconomy` chain and terminal `RETURN`; any changed shape remains vanilla |
| `patch.commodityDetailNoGlobalEconomyStep` | current `CommodityDetailDialogV2` and dormant legacy `CommodityDetailDialog` constructors | commodity producer/consumer/import/export details use already-published `CommodityMarketData` without three synchronous global passes | each class is matched independently by exact constructor descriptor, unique call chain and post-step `CommodityOnMarket.getMarket()` anchor; one mismatch does not disable the other |
| `patch.marketDefensesNoGlobalEconomyStep` | vanilla `MarketCMD.showDefenses(boolean)` and optional Nexerelin `Nex_MarketCMD.showDefenses(boolean)` | removes each owner-local guarded global `tripleStep()` after interaction fleet, station fleet and station state have already been captured | exact protected method, owner/superclass, market-null guard/join and ordering proof; changed military/UI flow preserves that class's original call |
| `patch.directMarketObservation` | mod call sites + known engine origins + concrete `Market.advance` entry | synchronous wrappers, eager call-site manifest, sampled timing and interval-bounded stack attribution | direct mod calls are never delayed/merged/suppressed; known planet path is classified separately |
| `patch.economyPersistentSnapshots` | Economy/Market | owner-local copy-on-write snapshots + structure epochs | API mutators invalidate immediately; direct live-list edits bounded by audit |
| `patch.localResourcesNoColdMarketData` | `LocalResourcesSubmarketPlugin.getStockpileLimit/shouldHaveCommodity` | removes accidental cold global `CommodityMarketData` materialization; exact AoTD cold state uses its committed supply/demand model | both method surfaces apply atomically; unknown/future commodity classes retain the raw getter path |
| `patch.localResourcesTooltipSnapshot` | `LocalResourcesSubmarketPlugin.createTooltipAfterDescription` plus owned AoTD overrides | one stockpile-limit snapshot per commodity; sort compares saved integers only | exact vanilla/Nex classes or fork-owned helper only; unknown subclasses execute preserved raw tooltip; no persistent cache |
| `patch.economyGroupIndex` | `ReachEconomy.getMarketsInGroup`, market/group mutators | owner-local ordered `econGroup` index; each caller still receives a fresh mutable list | exact vanilla and verified `AoTDReachEconomy`; mutation epoch, source identity/size and bounded ordered audit prevent stale publication |
| `patch.commodityEventModDirtyCache` | `CommodityOnMarket.reapplyEventMod` | skip repeated removal after zero quantity proved private `eMod` absent | first zero call/load and the complete nonzero remove/calculate/add path stay vanilla; direct external mutation of the private key is unsupported |
| `patch.commodityTemporalFastPath` | `Market.advance` + `MutableStat` | ordered active set: stable commodity skips 4 temp-stat advances and event-mod reapply | API mutations wake immediately; unknown subclasses/shared stats fall back; direct live-map edits bounded by audit |

### Read-only UI economy-step removals

The read-only UI transformer owns four vanilla classes plus the reviewed Nexerelin override and
removes only the exact stack-neutral
`Global.getSector() → SectorAPI.getEconomy() → EconomyAPI.tripleStep()` sequence. It adds no runtime
hook, cache, listener, market reference or serialized state. Each class carries a private synthetic
ownership marker, is re-read after emission, and every concrete method passes ASM `BasicVerifier`.

- Command/Colonies: the call is the terminal action of the exact public constructor, so removal does
  not reorder any UI initialization.
- Commodity detail V2 and legacy: the next semantic instructions still initialize the dialog from
  the supplied `CommodityOnMarket`; the two classes have independent compatibility results.
- Market defenses: vanilla `MarketCMD` and the real Nexerelin 0.12.1d `Nex_MarketCMD` independently
  execute `getInteractionTargetForFIDPI()`, `getStationFleet()` and `getStationState()` before their
  guarded global step. Consequently that step cannot change the already captured fleet/station
  inputs used by the current dialog. The patch removes no Nex invasion/responder option or local
  defense calculation, and never modifies `ExerelinCore.jar` on disk.

The maintained AoTD fork has no descendants or overrides of the four vanilla surfaces. Its real-JAR
gate continues to reject a future fork override. The optional Nex target is instead transformed
directly in its child mod loader, adds no cross-loader reference, and is gated against the real
`ExerelinCore.jar`; a changed superclass or method shape remains raw. Safe profile disables all
three switches; default/aggressive/debug enable them. A structural mismatch is local and
fail-closed: original bytes, including `tripleStep()`, are returned unchanged.

### Explicit AoTD UI economy dispatch

The [registered Scheduler Fork](COMPATIBILITY.md#aotd-scheduler-fork) keeps standard economy steps global.
`AoTDEconomy.nextStep(EconWorkParams)`, `doubleStep()`, `tripleStep()` and
`AoTDReachEconomy.nextStep(EconWorkParams)` always run the full all-market pipeline. They do not
inspect `currentlyOpenMarket`, infer UI intent from a null payload or consume a Prepatcher context;
`doubleStep()` and `tripleStep()` retain vanilla two/three-step multiplicity.

Prepatcher classifies only structurally proven UI call sites and invokes the fork's single public
final `dispatchPrepatcherUiEconomyStep(int, MarketAPI, long, String[])` entry point. Market-open,
Cargo and trade transformations are boolean guards around the existing virtual
`nextStep`/`tripleStep`/`doubleStep` invocation; they no longer wrap the enclosing method or publish
a fork context. Before semantic commit, every proof and diagnostic read is inside the fail-open
boundary: `false` or an escaped failure leaves the original call in bytecode to execute once outside
the helper, including when registration or a required capability is missing or a debt barrier cannot prove
the local cut safe. A successful dispatcher/local refresh is the boolean commit point. Fork and
Prepatcher diagnostics after that point are contained and cannot turn the committed `true` back into
`false` or select a duplicate global fallback. The exact fork loader is derived from the two
callbacks registered by verified Scheduler Bridge V11, so the
real parent-runtime/child-mod topology is accepted while an equal-name economy from another loader
is not eligible.

On a live vanilla market, the Cargo guard checks the one-shot token and its thread, economy and
market identities before scanning commodities. The fingerprint observes the identity of already
published global data without creating it. Only an unchanged fingerprint skips the duplicate step.

Both shutdown branches in `marketinfo.b.dialogDismissed(Lcom/fs/starfarer/ui/public;I)V` keep the
global `EconomyAPI.tripleStep()V` in `IndustryListPanel.recreateOverview()V`. Removing a producer
can leave published supply and demand unchanged until the global refresh. Before and after
`MarketAPI.removeIndustry(String, MarketInteractionMode, boolean)`, the wrapper clears the pending
mutation context, trade preparation and vanilla Cargo token, including on exceptional exit.
It publishes no local result. Start upgrading, downgrade and cancel upgrade remain eligible.

Eligible non-trade market mutation keeps one internal weak, same-thread, epoch-bound context only between an
exact vanilla setter/industry wrapper and its shared helper. Original setters and industry mutators
execute exactly once outside instrumentation catches. Preparation, before/after snapshots, context
publication, exact-class/membership proofs and pre-commit diagnostics are fail-open. A failed read
poisons the current setter batch monotonically, so a later successful record cannot erase
uncertainty before the helper consumes it. The helper then executes the preserved global step.
Post-commit counters and logging are best-effort and cannot revoke successful local work. Trade
instead collects its immutable transaction IDs directly inside its guard and uses no record/consume
round trip. No
static `Class`, `Method`, `ClassLoader`, campaign object or mod instance is cached for dispatch.

При подтверждении торговли агент проверяет, что сделка и пересчёт цен используют один рынок,
а обработчик получает тот же объект сделки, который передаётся в уведомление игры.
В market overview проверяется поле `ooøO00`.

### AoTD economy-restore coordination

The exact current-game `CoreLifecyclePluginImpl.econPostSaveRestore()V` first invokes
`Industry.doPostSaveRestore()` for every industry and only then performs the separate market pass
containing `reapplyConditions()` and `reapplyIndustries()`. The transformer requires those unique
calls in that order, the proven final iterator tail and one successful `RETURN`. It inserts
`publishAoTDEconomyRestoreComplete()` immediately before that return. The runtime bridge performs no
market scan or calculation; it reads one negotiated loader-local `Runnable` and invokes it in O(1).

The fork's population-industry restore path is structural-only: it may create or convert commodity
objects but never snapshots another industry's partially restored supply/demand maps. After the
completion signal, affected markets receive one coalesced dirty generation and the normal scheduler
publishes one atomic market-wide revision. A temporarily unavailable
`industry.getDemand()/getSupply()/getQuantity()` snapshot returns `NOT_READY`, preserves the previous
committed revision and does not log, commit, fail or quarantine. Calculation scripts run only after
the complete snapshot and their exceptions remain visible failures. Derived per-industry
supply/demand cache contents and references are absent from newly written saves and are rebuilt
behind this barrier.

Structural mismatch or disabled config prevents restore-capability admission, while a missing V11
listener rejects the whole required handshake with mask `0`; Starsector's save/load restoration
continues in both cases. After a successful negotiation only callback `LinkageError` removes
`ECONOMY_RESTORE_COORDINATION`. Other callback exceptions remain retryable, are contained and are
sampled in diagnostics. The hook retains no market or campaign object and owns no serialization
state; listener lifetime follows the negotiated contract and a linkage downgrade clears it.

`economyAdvancePlan` объединяет в `Economy.advance(F)V` снимки
(`patch.economyPersistentSnapshots`), кэш расположения (`patch.economyLocationCache`)
и источник шагов (`patch.marketScheduler`). В одну транзакцию входят поля, методы доступа,
уведомления об изменениях, обработка паузы и регистрация планировщика. Кэш выбирает вариант
для постоянных снимков только при наличии соответствующего состояния.

`marketAdvancePlan` объединяет в `Market.advance(F)V` пять компонентов. Это снимки
(`patch.economyPersistentSnapshots`), цикл товаров (`patch.commodityTemporalFastPath`),
наблюдение входа (`patch.directMarketObservation`), граница планировщика
(`patch.marketScheduler`) и обходы коллекций (`patch.marketIteration`). Последний компонент
требует постоянных снимков. Он обходит снимки условий и отраслей по индексу в пределах
исходного размера и завершает начатый обход при вложенном обновлении. Подрынки и люди
обходятся в отдельных коротких методах через итераторы исходных коллекций. Порядок
вызовов плагинов, шаг времени, реакция на изменения и исключения остаются прежними.
В обоих планах поля и методы фиксируются вместе.
Оба плана используют [правила выбора компонентов](COMPATIBILITY.md#выбор-компонентов-rc10).

| Config | Target/область | Изменение | Основной compatibility-инвариант |
|---|---|---|---|
| `patch.tempModExpiryScheduler` | `MutableStatWithTempMods.advance` | direct float countdown ближайшего expiry; one-pass map scan только у deadline/synchronization | sync before mutation/read/save; live-map exposure, subclasses и anomalies используют retained vanilla path |
| `patch.marketNoOpCallbacks` | inherited `BaseIndustry.advance` | after a full dormant proof, skip disruption/build checks until wake or bounded audit | custom `advance/isDisrupted/getDisruptedKey` stay vanilla; direct disruption-memory edits may wait for audit |
| `patch.commRelaySystemIndex` | `IntelManager.findNearestCommRelayToReceive` | пространственный индекс систем и список ретрансляторов гиперпространства | исходный порядок, актуальная проверка дальности и работоспособности |
| `patch.shipAdvanceScratch` | `Ship.advance` | reuse 3 lists + command snapshot + 2 sets | fresh listener snapshot, no API objects pooled |
| `patch.particleCleanup` | `DynamicParticleGroup.advance(F)V` | reuse expiry list + stable linear removal; `NOT_NEEDED` for proven allocation-free array compaction | vanilla keeps advance-before-removal; the already optimized input is preserved byte-for-byte |
| `patch.loadingTextReader` | static `LoadingUtils` reader from `InputStream` to `String` with a 1 MiB scratch array and leading BOM removal | streaming UTF-8 normalization; remove one leading BOM | **known-disabled in profiles:** mission startup regression requires separate fix |
| `patch.startupLogAggregation` | loaders/specs/rules/sound | remove/aggregate high-volume INFO | **known-disabled in shipped profiles:** mission startup regression requires separate fix |
| `patch.rulesLiteralParser` | `Rules` loader body, `(String,ResourceLoaderState)V` | the same nine literal fixed-delimiter operations in the unique parsing body | randomized differential semantics; orchestration wrapper untouched |
| `patch.saveLoadProgressThrottle` | progress streams | redraw ceiling | final forced updates retained |
| `patch.saveOutputBufferDedup` | save output chain | remove one duplicate outer buffer | save bytes/format/close chain unchanged |

У `CampaignGameManager` метод роли `save.serialize` имеет дескриптор
`(Lcom/fs/starfarer/campaign/CampaignEngine$o;JZ)Ljava/lang/String;`.
В Windows RC10 он называется `o00000`, в Linux RC10 и в пространстве имён агента — `super`.
План `saveMethodPlan` отвечает за
действия до сохранения. Обслуживание кэша запрашивается при активном жизненном цикле кэшей
кампании, включая очистку временных коллекций. Включение `patch.marketScheduler` запрашивает
и обслуживание, и погашение долга. Обслуживание предшествует погашению долга.

`patch.saveOutputBufferDedup` теперь является отдельным ordered structural patch с собственным
ownership marker. Он применяется после `saveMethodPlan`, а общий composition pipeline повторно
проверяет postcondition уже установленного barrier после успешного output-chain rewrite. Если
1 MiB allocation pattern изменён или неоднозначен, только dedup получает `SKIPPED_STRUCTURAL`:
maintenance hook, scheduler flush, component registration и scheduler capability остаются активны.
Таким образом, необязательная allocation-оптимизация больше не влияет на correctness/readiness
планировщика.

### Сжатие кампании

Во всех профилях значение `patch.zstdSaveCompression` по умолчанию равно `true`. В методе `save.serialize`
агент оборачивает выходной поток перед `List.add(Object)` только на участке регистрации
потока для `XStream.toXML(Object,OutputStream)` с `CampaignEngine.getInstance()`.
Игра получает тот же объект в списке очистки и в локальной переменной для записи,
сброса и закрытия. Обычный XML записывается в `campaign.xml` как кадр Zstandard уровня 1
с контрольной суммой. При `false` запись полностью остаётся за игрой.

Чтение остаётся активным в обоих режимах. В методе загрузки `CampaignGameManager`
`(Ljava/lang/String;Lcom/fs/starfarer/campaign/G;Lcom/fs/starfarer/campaign/CampaignEngine$o;ZZ)Ljava/lang/String;`
на обеих платформах RC10 агент находит единственный `XStream.fromXML(InputStream)` с приведением
к `CampaignEngine`. Перед вызовом он проверяет сигнатуру `28 B5 2F FD`, возвращает
прочитанные байты в поток и распаковывает только Zstandard. Локальная переменная для
закрытия получает тот же поток. После вызова агент дочитывает кадр до конца для проверки
контрольной суммы до передачи кампании игре.

При `compressSaveGameData=true` игра пишет свой ZIP. Оба ZIP-потока передаются без изменений.
Файлы описания, флаг ZIP, порядок замены файлов и создания резервных копий остаются за игрой.
Слоты и резервные копии преобразуются только при перезаписи соответствующего файла.

### Расчёты в больших секторах

Независимые ключи из этой секции включены в основном профиле, `aggressive` и `debug`.
В `safe` и при отсутствии соответствующего ключа каждый из них выключен.

- `patch.fleetSensorSelection` меняет только аргумент ранга в двух вызовах
  `Utils` с дескриптором `([FI)F` из `CampaignFleet.updateCounts()V`. Если значения побитно одинаковы,
  перестановки не меняют массив и первый элемент даёт тот же порог. Для положительного
  допустимого ранга передаётся ноль. NaN, разные биты, риск переполнения индекса и
  недопустимый ранг сохраняют штатный выбор. Смешанные массивы требуют проверки до первого отличия.
- `patch.fleetEncounterGeometry` работает во внутреннем цикле пар
  `BaseLocation.advance(FLcom/fs/starfarer/util/oOOO/new;)V` после обоих `canBeEngaged()`.
  У штатных флотов и движка, при наличии координат, отсутствии боя у обоих и отсутствии цели
  друг на друга выполняется тот же переход к следующей паре. Для остальных пар остаётся
  исходная геометрия, включая поправку быстрого хода и проверки присоединения станции.
  Количество рассмотренных пар по-прежнему квадратично.
- `patch.orbitProjectionCache` меняет вычисление направления в закрытом методе
  `StarSystem$UpdateFromSystemLocationOrbit.getUpdatedLoc()Lorg/lwjgl/util/vector/Vector2f;`.
  При побитовом совпадении исходных координат используется прежний результат табличного
  поиска угла. При побитовом совпадении угла в радианах повторно используются синус
  и косинус. Коэффициенты преобразования, центр и радиус читаются при каждом вызове.
  Результат возвращается в новом векторе. Частота обновления и интерполяция не меняются.
  Каждая орбита хранит один снимок из шести чисел в поле `transient volatile`.
  Снимок заменяется при изменении направления и не сохраняется в игре. Изменения
  содержимого приватной таблицы игры через рефлексию не отслеживаются.
- `patch.tooltipDistanceCull` меняет цикл выбора объекта под курсором в
  `com/fs/starfarer/campaign/F.o00000(FLcom/fs/starfarer/util/oOOO/new;)V`.
  Сразу после исключения флота игрока расстояние сравнивается с общей верхней границей
  обеих ветвей выбора. Требуется строгое `d < 150f * viewMult * scale`, где для
  `JumpPointAPI` масштаб равен `0.67f`, для остальных объектов — единице.
  Равенство и NaN исключают кандидата. Для далёких объектов пропускаются проверки
  видимости, скрытия, тегов и радиуса. При стабильных данных сохраняются обе ветви
  выбора и порядок при равенстве. Если геттеры мода меняют состояние, возможны другая
  подсказка, отложенная инициализация сенсоров или изменение порядка исключений.
- `patch.staticSensorContacts` меняет ветвь `sensorInds == null` после обновления обоих
  таймеров в `SensorContactIndicatorManager.advance(F)V`. Для точных классов `JumpPoint`
  и `NascentGravityWell` проверяются отсутствие предыдущего уровня контакта, сенсорного
  профиля и возможности открытия, наличие флота игрока и совпадение локаций.
  При выполнении всех условий последовательно вызываются `fadeIn()` для контакта и
  самого объекта, чтобы сохранить проявление в Бездне. Остальные объекты, подклассы
  и существующие контакты проходят исходную обработку, включая открытия и начисление XP.
  Моды, меняющие методы этих классов, могут заметить пропуск запросов видимости, цвета,
  кругового индикатора, состояния затухания и текущей локации. На исходном пути возможны
  дополнительные чтения свойств при проверке условий. Решение принимается при каждом вызове.
- В гиперпространстве игрока четыре независимых ключа сокращают работу для точных классов
  `JumpPoint` и `NascentGravityWell` дальше 6000 единиц от флота. Подклассы, облака
  и прочий рельеф не входят в область этих оптимизаций.
  Эти правила действуют для объектов рабочего списка. Дополнительный отбор через
  `patch.hyperspacePointGroups` описан ниже.
  - `patch.distantOrbitCadence` добавляет проверку в начало
    `StarSystem$UpdateFromSystemLocationOrbit.advance(F)V`. Для уже инициализированной
    собственной орбиты точки с центром `BaseLocation$LocationToken` на расстоянии
    больше `6001 + abs(orbitRadius)` первый пересчёт распределяется по координатам,
    последующие выполняются раз в 16 положительных конечных шагов. Время накапливается.
    При пересчёте и первом выходе из этих условий обе границы интерполяции и координаты
    сразу получают текущую проекцию, интервалы обнуляются. Счётчик временный.
    Навигация, скрипты и сохранение могут видеть позицию с отставанием до 15 шагов.
  - `patch.distantPointUpdates` в `BaseLocation.advanceEvenIfPaused(FLcom/fs/starfarer/util/oOOO/new;)V`
    при снятой паузе фиксирует позицию игрока и отмечает дальние элементы локально
    для двух проходов одного снимка. В первом проходе пропускается обновление индикатора
    только при бездействии обоих фейдеров. Во втором для отмеченных элементов пропускается
    освещение. Если точка по-прежнему в этой локации и штатный движок текущего сектора
    всё ещё обновляет её вне паузы, пропускаются повторное назначение локации и пустой
    вызов `advanceEvenIfPaused`. Моды, внедряющие в эти вызовы действия, могут их потерять.
    Новая команда индикатора, цвет или ленивое создание памяти могут запоздать.
    Вложенные проходы используют отдельные `BitSet`. На поток остаётся один очищенный
    буфер ёмкостью до 65 536 бит. При исключении захваченный буфер не возвращается.
  - `patch.distantPointSleep` в `BaseLocation.advance(FLcom/fs/starfarer/util/oOOO/new;)V`
    при положительном конечном шаге вне паузы пропускает освещение, `advance(float)`
    объекта и обновление индикатора за пределами камеры с запасом на размер эффекта.
    Проверки повторяются при каждом обходе объекта. Нужны восстановленная штатная память без
    сроков и зависимостей, полностью проявившиеся сенсорные фейдеры, отсутствие контактов,
    предыдущего уровня видимости, сенсорного профиля и силы сенсоров, возможности открытия,
    скриптов, рынка и всплывающего текста. Точка прыжка должна завершить переход и быть
    закрытой либо открытой дольше пяти секунд. Движение и вызов орбиты сохраняются.
    Возврат в кадр, приближение или появление работы возвращает обычный шаг без компенсации.
    Пока объект спит, фаза анимации, освещение, цвет, выделение и внутренние часы могут
    отставать, в том числе в сохраняемых полях. Дополнительные действия модов внутри
    пропущенных вызовов не выполняются. Новых полей сохранения нет.
  - `patch.distantIdleContacts` охватывает четыре последовательных вызова в
    `BaseCampaignEntity.advance(F)V` для менеджера контакта, выделения и двух фейдеров.
    Требуются штатный менеджер этого объекта без активных контактов и предыдущего уровня,
    отсутствие сенсорного профиля и возможности открытия, неактивное выделение и полностью
    проявившиеся фейдеры без обратного хода. Вместо блока увеличиваются оба таймера пингов.
    Память, скрипты и рынок продолжают обновляться. Моды могут заметить отсутствие
    промежуточного состояния проявления или пропущенные вызовы визуальных методов.
- `patch.hyperspacePointGroups` использует `patch.campaignSnapshotReuse`,
  `patch.distantPointUpdates`, `patch.distantPointSleep` и `patch.distantOrbitCadence`.
  Только первые снимки сущностей `BaseLocation.advance` и `advanceEvenIfPaused` получают
  сокращённый источник. Последующие снимки токенов и скриптов остаются полными.
  Условие — текущее неприостановленное гиперпространство, список с произвольным доступом
  от 1024 элементов и положительный конечный шаг. Оба прохода сверяют размер, порядок
  и идентичность элементов, включая замену через `set`. Изменения перестраивают группы.
  - К условиям сна точки добавляются неподвижность, расстояние больше 8000, выход за границу
    камеры с запасом в пять радиусов плюс 2400 и инициализированная собственная орбита
    `UpdateFromSystemLocationOrbit` со штатным якорем системы. Перед каждым засыпанием,
    в том числе после пересборки, пересчитываются проекция и обе границы интерполяции.
    Вне рабочего списка пропускается весь шаг точки. Для каждого якоря выполняется
    своя проверка и пересчёт на одном из 16 основных шагов. Сдвиг якоря обнаруживается
    при каждом проходе, перемещение игрока или камеры более чем на 1000 и смена видимой
    ширины вызывают внеочередную проверку. Пауза возвращает полный источник.
  - Уведомления срабатывают на входе в методы `BaseCampaignEntity` для скриптов
    (`addScript`, `getScripts`), видимости и сенсоров (`setDiscoverable`, `setSensorProfile`,
    `setSensorStrength`), состояния (`setExpired`, `setLocation`, `setMemory`, `setMarket`,
    `setOrbit`) и обе перегрузки `addFloatingText`. Методы `JumpPoint.open/close`,
    `Memory.expire/addRequired` и `BaseLocation$LocationToken.setLocation` также отмечают
    затронутую группу в потоке кампании. Замена памяти или орбиты точки требует
    заново связать группы с текущими объектами в следующем снимке.
    Перемещение источника проекции запрашивает её пересчёт. Уведомление во время обхода
    учитывается в следующем снимке. Изменения через ранее сохранённую ссылку на список
    скриптов или вектор могут ждать до 15 шагов. Это может задержать модовое событие,
    сместить далёкую цель маршрута и её сохранённые координаты. Пропущенное время
    не переносится на новый скрипт или флаг.
- `patch.hyperspaceCursorRadar` ограничивает источник перед циклом `patch.tooltipDistanceCull`
  и копированием списка `patch.mapRenderStuff` в `renderStuff(FZ)V`. Достаточно одного
  из этих патчей. В текущем гиперпространстве вне паузы для штатного `ArrayList` от 512
  элементов исключаются только далёкие штатные точки прыжка и колодцы. Радар учитывает
  радиус объекта, полтора радиуса радара и запасы на движение. Для курсора учитываются
  масштаб и положение указателя, в том числе при смещении камеры. Список сохраняет порядок,
  повторы и существующие значки. Замена и перестановка элементов, сдвиг игрока более чем
  на 1500, выход курсора из области и новые значки вне выборки требуют пересмотра.
  Через 12 запросов выборка строится заново. При телепортации точки модом возможны до
  11 пропущенных проверок подсказки или значка, включая чтение `getMousedOverEntity`.
  Поиск при клике и полная карта не меняются.
- `patch.remoteAsteroidSleep` использует тот же переход к движению, что и сон точек.
  У штатного `CampaignAsteroid` на точной `CircularOrbit` вне текущей звёздной системы
  без скриптов, открытия, рынка и всплывающего текста сохраняются шаг памяти и поворот.
  Освещение, обычный вызов объекта и индикатор пропускаются. При входе астероид может
  появиться сразу вместо плавного проявления. Моды могут прочитать старое освещение.
- `patch.systemAnchorMotion` в том же методе специализирует только проход
  `BaseLocation$LocationToken`. У точного класса скорость нулевая. Для собственного
  `UpdateFromHyperspaceLocation` с обычной системой читаются живые координаты на каждом
  шаге. Для других орбит сохранён их вызов. Подклассы продолжают штатный путь.
  Риск касается модов, меняющих реализацию скорости самого токена или орбиты.
- `patch.abyssLayerDepth` выделяет область одного
  `HyperspaceTerrainPlugin.render(CampaignEngineLayers,ViewportAPI)V`. Первый запрос
  `getAbyssalDepth(SectorEntityToken)F` для игрока в `renderQuad(IIFFFFFFFFF)V` остаётся
  виртуальным. Результат используется до смены игрока или конца слоя. Вложенный вызов
  восстанавливает внешний контекст и при исключении. Поля временные. Изменение глубины
  модом внутри отрисовки может изменить оттенок облаков до следующего слоя.
- `patch.contrailVectorReuse` в `ContrailEngineV2.render(F)V` переносит создание четырёх
  векторов за цикл. Восемь исходных мест создания векторов заполняют локальные переменные
  текущего вызова. Сохраняются расчёт пересечений, затухание и порядок рисования.
- `patch.commRelaySystemIndex` в `IntelManager.findNearestCommRelayToReceive(SectorEntityToken)SectorEntityToken`
  сокращает перебор систем и повторный поиск `Hyperspace.getEntitiesWithTag("comm_relay")`.
  При положительном `commRelay.indexTtlMs` это значение задаёт период проверки координат
  систем. Список совпадений гиперпространства хранится отдельно до 250 мс реального времени.
  Смена локации, списка, размера, объекта в сохранённой позиции или потеря тега вызывают
  повторный поиск. Добавленный тег либо замена с сохранением размера вне известных
  совпадений могут задержать получение сведений до 250 мс. Сокращается число вызовов
  `hasTag`. Координаты ретрансляторов, доступность и дальность проверяются при обращении,
  порядок обхода и разрешение ничьих сохранены. Нулевой интервал отключает оба кэша.
- `patch.fractureJumpAvailability` меняет только проверку результата
  `getNearestWell(float)NascentGravityWellAPI` на `null` в `isUsable()Z`.
  Штатная способность обходит колодцы по текущим координатам. Для заведомо далёких
  объектов пропускается квадратный корень. У оставшихся сохраняются оба радиуса,
  округление и исходные проверки расстояния. После первого совпадения пропускаются
  дальнейшие обращения к итератору и геттерам, включая их возможные исключения.
  Для любого подкласса вызывается исходный виртуальный метод. Результат не кэшируется.
- `patch.tacticalJumpCandidates` в
  `TacticalModule.computeJumpPlanTo(LocationAPI)CampaignFleetAI$JumpPlan` оставляет
  `isStarAnchor()` на месте. После совпадения локации по идентичности, включая разрешённый
  выход в гиперпространство, проверяет `$unstable`, затем флаг червоточины до сравнения расстояний.
  Флаги читаются максимум один раз на точку. Индекс StrategicModule не используется.
  Для неподходящих точек пропускаются создание Memory и преобразование флагов. У нестабильных
  точек и червоточин теперь читаются направления. Нестандартные геттеры с побочными эффектами
  и повреждённые записи могут проявиться иначе.
- `patch.marketShareAdjustment` заменяет только хвост типизированных компараторов
  `(MarketShareDataAPI, MarketShareDataAPI)int` в `CommodityMarketData.adjustMarketShare(List)V`.
  Два строгих сравнения возвращают знак разности уже вычисленных остатков. Равенство, разные
  знаки нуля и неупорядоченная пара с NaN дают ноль. Состав и мутабельность списков,
  вызовы `getExportMarketShare()` и `getMarketValueFraction()` сохраняются.

### Unified strategic jump destination plan

`StrategicModule.findNearestSafeJumpPoint(CampaignFleetAPI, LocationAPI)` и expired-plan ветвь
`updateJumpPlanTo` имеют одного structural-владельца `strategicJumpDestinationPlan`. Публичные
переключатели `patch.strategicJumpDestinationFirst` и `patch.strategicJumpDestinationIndex` образуют
feature mask: первый включает lazy hostile-market score, второй — budgeted destination index.
Index-компонент определён только над post-state destination-first, поэтому конфигурация
`index=true, first=false` нормализуется в disabled с warning. План сначала применяет отбор назначения, затем индекс.
Изменения выбранных компонентов фиксируются одной транзакцией с маркером
`smo$patched$strategicJumpDestinationPlan` и общей маской.

Destination-first компонент изменяет только локальный порядок вычислений в
`StrategicModule.findNearestSafeJumpPoint(CampaignFleetAPI, LocationAPI)`. Vanilla сначала для
каждого допустимого `JumpPoint` вызывает `Misc.getNumHostileMarkets(..., 4000f)`, а уже затем
проверяет его `JumpDestination`. Патч записывает sentinel в исходный `int` local и переносит
единственный hostile-market вызов в ветвь, где исходный identity-предикат уже принял exact target
или штатный fallback в hyperspace. При нескольких подходящих destinations одного jump point score
вычисляется один раз. Фильтры star anchor/unstable/wormhole, `getNumUnsafeFleetsAround`, candidate
allocation, insertion order, comparator, `Collections.sort` и ранний return `< 2000` не меняются.

Transformation surface этого компонента ограничена одним методом и прямым value-flow hostile-market
score → candidate unsafe field. Matcher требует точные descriptors, общий continue для
трёх reject-ветвей, схождение exact/fallback ветвей, radius `4000f`, multiplier `2`, unsafe-fleet
arguments `fleet/jumpPoint/750f` и последующее `IADD`. Owned post-state требует sentinel, один
`IF_ICMPNE` guard и один hostile-market call; похожий foreign lazy-state без unified marker получает
`SKIPPED_STRUCTURAL`.

Index-компонент атомарно меняет две части `StrategicModule` внутри того же candidate: источник
внешнего цикла `findNearestSafeJumpPoint` и ветвь истечения существующего `JumpPlan` в
`updateJumpPlanTo`. Runtime не классифицирует current location как
hyperspace/system и не использует размер списка как admission-эвристику. Hyperspace остаётся только
частью исходного vanilla-предиката exact-target/fallback, который патч не изменяет.

Первый lookup не строит индекс и не читает destinations: он лишь принимает bounded state для
`LocationAPI`. `campaignCacheMaintenanceTick()` продвигает все `BUILDING`, `REFRESHING`, retry и
audit-задачи под одним process-wide token bucket. За каждые 16,67 мс допускается не более
`strategicJump.indexBudgetMicros` полной wall-clock стоимости и не более
`strategicJump.indexMaxWorkUnits` элементарных операций. В wall-clock accounting входят ожидание
общего lock, выбор задачи, retry heap, work/audit queues, LRU, idle cleanup и сама неделимая unit.
Deadline проверяется до выбора следующей unit, поэтому один вызов может выйти за него не более чем
на стоимость одной уже начатой unit и постоянного финального accounting. Дополнительные simulation
substeps при fast-forward не умножают допустимую работу. `indexMaxWorkUnits` остаётся вторичным
ограничителем для очень дешёвых units; штатное значение 512 не увеличивает frame budget в 250 мкс.
Полное построение по-прежнему требует просмотра всех `J` jump points и `D` relations, но эта стоимость
распределяется между кадрами; READY lookup читает только ordered candidates для exact target и
vanilla fallback. Проверенный miss является пустым cache hit и не возвращает полный список.

Due retries выбираются indexed min-heap без полного прохода LRU. READY states находятся в отдельной
intrusive round-robin audit queue; audit получает не более одной шестнадцатой work-unit ceiling за
maintenance-вызов и не сжигает весь budget в спокойном steady state. Эти структуры ограничены числом
активных location states и очищаются при campaign-generation reset.

Пока точный snapshot не READY, hook возвращает immutable empty source, поэтому исходный полный
`Θ(J + D)` цикл не возникает в том же кадре. Во время `BUILDING`/`REFRESHING` уже существующий
`JumpPlan` временно сохраняется; флот без плана повторяет запрос в последующих advances. В
`FAILED_COOLDOWN` старый план очищается, чтобы постоянная ошибка не удерживала stale route. Это намеренное изменение
только момента route rebuild: после READY vanilla destination/safety/distance/candidate/sort/early-return
логика получает тот же identity-ordered subset.

Обычные topology-события обслуживаются дельтами: `JumpPoint.addDestination`, `clearDestinations` и
`removeDestination`, `JumpDestination.setDestination`, а также добавление/удаление `JumpPoint` через
`BaseLocation` получают отдельные hooks. Изменение destinations одного point пересчитывает только его
relations; изменение source membership запускает replacement build, также ограниченный общим бюджетом.
Прямые изменения mutable lists обнаруживаются непрерывным budgeted audit. Ошибка build/refresh переводит
только эту location в `FAILED_COOLDOWN` с ограниченным exponential retry и не запускает новый полный
проход на каждом lookup.

State хранится в identity LRU с жёстким `strategicJump.indexMaxLocations`, idle TTL и полным reset при
смене campaign generation. Capacity eviction допускает только `READY` и `FAILED_COOLDOWN` states;
`BUILDING`/`REFRESHING` не теряют уже выполненную работу. Если все слоты заняты незавершёнными
индексами, новый admission быстро откладывается до появления безопасной жертвы, а не запускает LRU
thrashing. Длительно неиспользуемый state всё ещё может быть удалён idle TTL под тем же maintenance
budget. Accelerator `JumpDestination -> PointRecord` является фиксированным set-associative
weak-identity cache; он не растёт вместе с числом когда-либо увиденных relations, а его miss
исправляется audit-ом. Candidate union имеет фиксированный малый cache и не удерживает
неограниченное число requested locations.

Периодическая статистика публикует полную/максимальную длительность maintenance, максимальный
budget overrun, размеры work/audit/retry queues, phase gauges, deferred-plan count, oldest pending/
deferred ages и максимальную latency до READY. Это позволяет отделить устранённый CPU hotpath от
возможного gameplay latency debt после загрузки.

Structural capability считается READY только при наличии owned unified destination-plan state,
maintenance hook и всех topology hooks. Combined postcondition повторно проверяет lazy
hostile-market guard после source rewrite и требует точную expired-plan deferral; mixed/foreign
state получает fail-open `SKIPPED_STRUCTURAL` без частичного изменения класса.

### Campaign cache maintenance and scratch retention

`StarsectorPrepatcherCampaignCaches` owns the generation boundary, transition token and maintenance
schedule. It closes the generation before calling component-owned `campaignLifecycleReset` methods,
outside the lifecycle monitor. Intel, Map, CampaignListeners, RouteIndex, EconomyRuntime, Scheduler
and Scratch detach their own roots; the coordinator never replaces another component's maps or
thread-local state. Detachment does not acquire cache/state monitors or clear objects still used by
an interrupted callback. Completion keeps the existing identity/token checks before activating the
new generation. Scratch alone preserves open-lease depth in its replacement container so generated
finally hooks can drain it without clearing the interrupted method's collections.

The scheduler owns its market/queue maps, pending debt, campaign tick/batch counters and replay
contexts together. Campaign reset detaches those roots and removes the current thread's tick, batch,
replay-stack and invocation contexts. Capability registration, the delivery sequence, construction
reflection metadata and diagnostic observation context retain their process lifetime. Other
threads' scheduler tick/batch contexts remain guarded by the existing generation checks.

`StarsectorPrepatcherMarketDiagnostics` owns reporting, sampling and observer aggregates. It consumes
immutable construction-probe and market-state snapshots and scalar direct-call observations; it
never receives a mutable scheduler state or a campaign object. Baseline capture copies each market
under its state monitor, without flushing debt, then releases the monitor before formatting or file
I/O. A snapshot is a detached observation, not a globally atomic view of every market. Scheduler
callback execution, debt ordering and reentrant origin/depth restoration remain in the scheduler.
Intel, Map and Scratch likewise publish numeric gauge snapshots to Metrics instead of exposing their
mutable cache roots. Cache maintenance stays with the owner; the shared LRU helper consumes only a
read-only last-access/active-user contract.

`campaignCacheMaintenanceTick()` выполняется на campaign thread из `CampaignEngine.advance()` и
внутренне ограничивается `cache.maintenanceIntervalMs`. Перед сериализацией pre-save barrier вызывает
`runCacheMaintenance(true)` до market-debt flush; forced sweep игнорирует только throttle, но сохраняет
owner idle TTL и scratch grace period.

Только `LABEL_INDEXES` и `INTEL_ENTITY_INDEXES` удаляют записи по времени простоя владельцев.
Срок актуальности содержимого независим от срока простоя. Каждая запись хранит `lastAccessNanos`.
При вставке сначала удаляются простаивающие записи. Если достигнут лимит в 32 владельца на индекс,
линейный поиск выбирает свободную запись с минимальным timestamp, сохраняя сравнение по identity.

Reusable `ScratchFrame` и starfield `ListPool` не получают owner TTL. В `patch.mapRenderStuff`
вызов `borrowRenderEntityList(Collection)List` копирует точный `ArrayList` в изменяемый
снимок с собственным массивом через `toArray(Object[])`. Порядок и повторы сохраняются.
Другие коллекции и старый `borrowEntityList` сохраняют путь с `ArrayList`. Буфер карты
учитывается по ёмкости и очищается при выходе из области. Остальные временные списки
и множества сохраняют конкретные типы `ArrayList`/`HashSet`. Их пиковые размеры учитываются
в проверенных местах `add`/`addAll`. Поэтому peak не теряется, даже если caller вызвал
`clear()` до выхода из scope. Clock читается один раз при полном закрытии root scope: тогда
фиксируется oversized timestamp, но активные и вложенные frames никогда не заменяются. После
`scratch.trimGraceMs` oversized свободный frame заменяется, а хвост после патологической
реентерабельности сокращается до четырёх обычных retained frames. Gauges суммируют high-water
каждой retained list/set отдельно и сбрасываются в EMPTY snapshot при смене campaign generation.

Starfield `PooledList.add/addAll` также обновляет только integer high-water без `nanoTime()`;
единственный clock read выполняется при release lease. Oversized free lists удаляются после
`starfield.pool.oversizedGraceMs`. Каждый borrow фиксирует campaign generation. При lifecycle reset
свободные lists текущего campaign thread очищаются и `ThreadLocal` отсоединяется немедленно; list,
borrowed до reset, при позднем release очищается и отбрасывается по stale generation, поэтому старый
большой backing array не может повторно попасть в pool новой кампании. Другие thread-local pools
очищаются лениво при следующем обращении по тому же generation contract, без process-lifetime
реестра `Thread`/`ListPool`. Отдельного executor, daemon maintenance thread или `System.gc()` нет.

### Commodity temporal active set

`patch.commodityTemporalFastPath` заменяет только фиксированный commodity-maintenance loop внутри
точного vanilla `Market.advance()`. Каждый market хранит private transient entries в исходном порядке
live commodity list и отдельный ordered active list. Commodity без temporary modifiers, pending dirty
signal и audit work не вызывает:

```text
4 × MutableStatWithTempMods.advance(days)
1 × CommodityOnMarket.reapplyEventMod()
```

В точном vanilla `MutableStat` synthetic owner/role fields связывают stat с единственным commodity.
Четырнадцать штатных mutation methods имеют null-guard notification: `setBaseValue`, `modify*`,
`unmodify*` и temporary-mod operations будят entry до следующего `Market.advance()`. Internal source
`eMod` игнорируется как self-write `reapplyEventMod()`. Shared stats, unrecognized subclasses и foreign shape
получают полный vanilla loop.

`commodity.temporalAuditFrames` ограничивает задержку для прямых изменений backing maps/lists в
обход mutators. На audit active set проверяет identity/order commodity list, будит все entries и
вызывает private bridge direct temp-mod scheduler, чтобы materialize/rebuild nearest deadline.
Первый audit deadline разнесён между markets по identity/generation. High-volume counters
`Markets/Entries/Active/InactiveSkips` sampled раз в 64 market calls; transition/fallback counters
остаются точными.
Public `getMods()` по-прежнему переводит конкретный stat на retained vanilla scheduler; если мод
позднее изменит сохранённую live map, market audit снова обнаружит непустой stat и вернёт commodity
в active list. Same-size mutation посреди deferred interval имеет неизвестный точный момент и потому
может получить aggregate elapsed attribution — это намеренный aggressive-profile компромисс.

State и binding fields private/transient/synthetic, в save не попадают. Ошибка helper-а, lifecycle
not-ready или structural ambiguity выполняет исходный commodity loop. Порядок обработанных
commodities не меняется, а никакие condition/industry/submarket callbacks этим патчем не
throttling'уются. Dirty mutation другого inactive commodity из callback может перенести его работу
на следующий market tick; это документированная aggressive-семантика. Active set автоматически
устанавливает direct temp-mod scheduler, от которого зависит его membership logic.

### Commodity temporal work

For the registered V11 fork, bind the exact `AoTDCommodityOnMarket` and its same-loader
`AoTDAvailableStat`. Each successful bind, including a rebuild after load, queries the stat once
for outstanding `AoTDAdditionalProdData` work. A market first seen before the handshake runs the
original commodity loop for that entry and rebinds on the first delivery after registration. AoTD owns the authoritative state, including
reconstruction from a save. On the campaign thread it publishes each aggregate empty/nonempty
transition after committing it, passing the same available stat and the new boolean. An unbound
notification needs no storage because the next bind reads current state.

The market entry keeps one transient boolean. A transition dirties the available role. Additional
work keeps the original virtual `available.advance(days)` in the availability group, once per
delivered market step even when excess, deficit or base temporary modifiers also need it. Clearing
work during delivery takes effect in the same post-delivery mask refresh. Once all roles are idle,
sleeping frames and periodic base-map audits make zero AoTD work queries or advance calls.
The fork's callback and descriptors are specified in [compatibility](COMPATIBILITY.md#aotd-scheduler-fork).

RC9 delivers industry deficits through `BaseIndustry.getMaxDeficit(String...)` and
`ListenerUtil.modifyIndustryMaxDeficit` to the fork's registered `AoTDEconomyDeficitListener`.
Prepatcher's BaseIndustry patches operate on other methods.

### Expiry-aware temporary stats

`patch.tempModExpiryScheduler` сохраняет исходные тела `advance`, `getMods`, private `getMod`,
`removeTemporaryMod`, `hasMod` и `writeReplace` как private synthetic fallback. В exact vanilla owner
шесть private transient scalar fields находятся прямо в `MutableStatWithTempMods`: отдельный helper
object и reflection отсутствуют на hot path. Ближайший deadline обновляется тем же покадровым
`float countdown -= days`, что и vanilla `timeRemaining -= days`; aggregate `deferred >= minimum` не
используется, поскольку сложение и последовательное вычитание округляются по-разному.

До deadline `advance()` выполняет O(1). У ближайшего expiry либо перед mutation/read/save один проход
по `LinkedHashMap` одновременно материализует deferred time, удаляет истёкшие entries через original
`Iterator.remove()`, вызывает `unmodify(source)` в исходном порядке и строит следующий schedule.
Счётчик tied minima позволяет обновлять schedule после refresh/remove без лишнего полного прохода.
`hasMod()` использует уже актуальное membership и не запускает materialization sweep.

Публичный `getMods()` сначала синхронизирует значения и затем навсегда переводит конкретный stat на
retained vanilla per-frame path, поскольку мод может сохранить mutable live map. Подклассы,
необычный backing-map, неожиданная прямая мутация размера и runtime anomaly также fail-open остаются
vanilla. State transient; `writeReplace()` материализует значения, поэтому scheduler не попадает в
save. Reflection-чтение package-private `timeRemaining` без `getMods()` между sync points может
увидеть последнее материализованное значение. Для далёких survivors aggregate materialization может
отличаться на несколько ULP от покадрового vanilla subtraction; exact nearest countdown и порядок
удаления сохраняются без хранения всей истории `days`.

### Dormant inherited BaseIndustry callbacks

Transformer `patch.marketNoOpCallbacks` сохраняет полное исходное `BaseIndustry.advance(float)` как private synthetic raw method
и устанавливает прямой wrapper с двумя `private transient synthetic int` fields. После одного полного
vanilla-вызова exact inherited implementation считается dormant, если `building=false` и
`wasDisrupted=false`. Следующие вызовы выполняют только два field checks и countdown decrement.

Full raw call выполняется немедленно, когда:

- `building` или `wasDisrupted` становятся true;
- вызван штатный `BaseIndustry.setDisrupted(float, boolean)` — transformer добавляет wake-prologue;
- истёк `market.noOpIndustryAuditFrames`;
- runtime class переопределяет `advance(float)`, `isDisrupted()` или `getDisruptedKey()`;
- structural matcher или helper classification не подтвердили точный контракт.

Параллельная версия также классифицировала пустой inherited
`BaseMarketConditionPlugin.advance()`, но такой helper-call оказался дороже самого пустого virtual
callback. Поэтому condition callbacks вообще не перехватываются. Для industries нет глобальной
`IdentityHashMap`, reflection или helper на steady-state hot path: class eligibility вычисляется
`ClassValue` только после первого полного вызова конкретного экземпляра.

Патч намеренно меняет callback count только у exact inherited dormant `BaseIndustry`. Модовые
`advance()` overrides продолжают работать каждый market frame. Мод, который меняет disruption
через private market memory в обход `setDisrupted()`, может быть замечен только следующим bounded
audit. Safe profile выключает блок; default/aggressive включают его как performance-first
компромисс. Synthetic state не сериализуется.

Оба startup-патча остаются в коде и structural/runtime suites, но все поставляемые профили держат
их выключенными. Они не возвращаются ни в один поставляемый профиль, включая debug, до изолированного исправления и
успешного startup/mission прогона каждого переключателя по отдельности.

### Единый market scheduler

`patch.marketScheduler` агрегирует periodic `Market.advance(float)` по render batch, но сохраняет
точную RLE-историю исходных simulation-step `amount`. Полный runtime-контракт описан в
[MARKET_SCHEDULER.md](architecture/MARKET_SCHEDULER.md).

Для поиска по слабым ключам планировщик повторно использует временный ключ под блокировкой
таблицы. Он сравнивает объекты по идентичности и освобождает ссылку при выходе, в том числе
при исключении. В таблицу попадают только слабые ключи. Счётчик глубины вызова рынка
сохраняется на потоке при обычном выходе с нулевой глубиной. Сброс кампании и выход без
соответствующего входа удаляют счётчик.

Основные поверхности:

- `CampaignState` подтверждает fast-forward batch protocol;
- `CampaignEngine` задаёт simulation tick/render batch и lifecycle;
- `economyAdvancePlan` устанавливает Economy source;
- `BaseCampaignEntity` устанавливает planet-condition source;
- `saveMethodPlan` выполняет forced cache maintenance и market flush;
- `marketAdvancePlan` оборачивает конкретный `Market.advance` invocation context и construction
  mutation barriers;
- `MilitaryBase`, `LionsGuardHQ`, `RecentUnrest` получают local single-step replay wrappers;
- `BaseIndustry` и `ConstructionQueue` получают exact construction mutation barriers.

```properties
patch.marketScheduler=true
market.scheduler.batches=4
market.scheduler.hiddenBatches=8
market.scheduler.hot.currentLocation=true
market.scheduler.hot.playerOwned=true
market.scheduler.hot.interaction=true
market.scheduler.policyAuditBatches=300
market.remote.constructionAuditBatches=180
market.scheduler.perSimulationTickMemoryKey=$starsectorPrepatcher_perSimulationTickMarket
market.remote.maxPendingRuns=32
market.remote.exactReplayBeforeSave=false
observer.marketAdvanceSemanticRisks=false
observer.marketConstructionDiagnostics=false
observer.marketConstructionDiagnosticsMaxSamplesPerReason=32
```

`pendingAmount`, `pendingSteps` и `pendingRuns` сохраняют сумму, число и порядок исходных float.
Соседние raw-bit-identical значения объединяются в run. При превышении `maxPendingRuns` текущая
история выполняется с batch context; усреднение не используется.

Обычный рынок получает один coalesced callback, а `MilitaryBase`, `LionsGuardHQ` и `RecentUnrest`
внутри него воспроизводят исходные шаги только для собственного `advance()`. `RecentUnrest`
останавливается после удаления condition. Наличие военной базы не переводит весь рынок в full-rate.

Непустая construction queue, effective building или uncertain probe state временно переводят весь
рынок в full-rate. Для наследников `BaseIndustry` effective building читается из raw-поля `building`;
virtual `Industry.isBuilding()` используется как fallback только для других реализаций.
`Industry.isUpgrading()` и virtual-building при raw=false остаются reason/gauge для диагностики, но не
включают full-rate. Старая history exact-replay’ится до текущего шага.
Подтверждённые mutators `Market`, `BaseIndustry`
и `ConstructionQueue` flush’ят pending history до изменения структуры. Owned
`AoTDConstructionSite.setAssignedWonder(String)` является отдельной fork-owned surface: exact
structural transformer сохраняет исходное тело как private synthetic raw method и ставит
`SchedulerBridge.beforeMarketMutation/afterMarketMutation` в `try/finally`. Тем самым переход
`building=false -> true` сначала доставляет накопленное время старому состоянию, затем немедленно
публикует structure/industry/derived-economy dirty mask. Transformer включён тем же
`patch.marketScheduler`, не создаёт cache/listener/state и отклоняет future implementation, если
изменились write/call/return invariants. До изменения проверяется принадлежность форку:
ресурсы construction class, `SchedulerBridge`, его `State` и `PrepatcherContract` должны
разрешаться загрузчиком из того же CodeSource; V11 ABI и текущий контракт проверяются по байтам.
Обычный ToT без этого доказательства получает `NOT_APPLICABLE_UNOWNED` и остаётся нетронутым.

После завершения строительства рынок автоматически возвращается к coalescing. Полный detector scan
выполняется после mutation epoch и при safety audit. Сроки периодических проверок construction,
memory opt-out и кэшированной policy condition-only рынков распределены по стабильным фазам рынков.

Периодическая строка stats всегда содержит причины и стоимость detector scan: queue/effective-
building/upgrading/reported-without-raw gauges, dirty/safety/forced scans, cached decisions,
state/reason transitions, неизвестные queue/industry containers и probe failures. При включённом
`observer.marketConstructionDiagnostics` bounded CSV записывается в
`logs/market-construction-diagnostics/session-*/samples.csv`. Лимит применяется отдельно к каждой
reason/transition bucket; строки содержат только identity hash, id/name, reported/effective building,
раздельные effective-building/upgrading/reported-without-raw industries, transition mask и скалярный
снимок queue/BaseIndustry полей, не удерживая
`MarketAPI`, `Industry` или queue objects. Этот observer не влияет на policy result.

Direct/event/fail-open barrier сначала доставляет старую history, затем выполняет текущий amount
отдельно. Save и AoTD hard boundary обходят только рынки с долгом в порядке первого накопленного
шага. По умолчанию свежий construction audit для такого рынка определяет способ доставки:
exact replay при активном строительстве, иначе coalesced с batch context.
`market.remote.exactReplayBeforeSave=true` выбирает exact replay без этого audit.

`observer.marketSchedulerFlushSnapshots=false` во всех профилях и при отсутствии ключа.
При `true` каждый сброс накопленных шагов перед сохранением или по запросу AoTD записывает
CSV и JSON до и после доставки в `logs/market-scheduler-baseline/`. Эти файлы накапливаются
между запусками. При выключенной опции планировщик пропускает сбор данных для обоих снимков.
Явный вызов `dumpMarketSchedulerBaseline(reason)` по-прежнему создаёт разовый снимок.

`observer.marketAdvanceSemanticRisks` создаёт статический CSV-отчёт по mod component `advance(F)V`
(`INTERVAL_SINGLE_ELAPSE`, random, single-threshold и market-structure mutation). Observer-only
режим не меняет bytes даже у класса с прямым `Market.advance()` call site; runtime instrumentation
требует отдельного `patch.directMarketObservation` или `patch.marketScheduler`.

Scheduler readiness требует одиннадцать registration bits: пять core surfaces, semantic boundary
`Market.advancePlan`, три local replay wrapper и две construction-barrier группы. Отсутствующий или
повреждённый wrapper/barrier оставляет scheduler в synchronous fail-open.

Локальный replay доказывает последовательность шагов внутри каждого целевого компонента, но не
восстанавливает глобальное межкомпонентное чередование и общий RNG order. Полная vanilla-
эквивалентность этих аспектов требует campaign-level differential tests и пока не заявляется.

Дополнительные metrics: pending steps/runs и high-water, overflow flushes, coalesced amount/context,
три local replay counters, construction mode/boundary counters и save coalesced/exact duration.
Coverage test продолжает требовать два periodic и шесть synchronized vanilla core call sites.

### Level 1: observation и синхронизация прямых mod-вызовов Market.advance

Отдельный transformer рассматривает mod bytecode и заменяет только прямые вызовы:

```text
invokeinterface MarketAPI.advance(F)V
invokevirtual   Market.advance(F)V
```

на typed synchronous wrapper. Он устанавливается, когда включён либо
`patch.directMarketObservation`, либо `patch.marketScheduler`:

- при одном observer wrapper сохраняет исходный `amount`, cadence, multiplicity, thread и exception;
- при scheduler без observer wrapper не создаёт telemetry session, но если у рынка есть pending debt,
  один callback получает `pending + direct amount`, после чего debt обнуляется;
- если debt отсутствует, direct call получает исходный float без изменения.

При активном observer transformer заранее регистрирует manifest call site после успешной bytecode
verification, поэтому `call-sites.csv` содержит найденные sites даже до первого исполнения. Wrapper
записывает site ID/counters, опционально измеряет inclusive время и stack, затем синхронно вызывает
`market.advance(effectiveAmount)` в том же потоке и сохраняет exception propagation.

Concrete vanilla `Market.advance(float)` дополнительно имеет дешёвый entry probe. Calls от двух
источников единого scheduler-а, его fail-open/save-flush путей и instrumented mod sites помечаются
через `ThreadLocal` origin. Поэтому массовый известный vanilla
`planetConditionMarketOnly` путь больше не загрязняет `UNKNOWN_DIRECT`. Непомеченный вход получает
ограниченное число stack samples **на каждый отчётный интервал**, что сохраняет шанс обнаружить
поздние reflection/MethodHandle и нестандартные loader paths.

Настройки `profiles/debug.properties`:

```properties
patch.directMarketObservation=true
directMarket.timingSampleEvery=128
directMarket.stackSampleEvery=2048
directMarket.maxStacksPerSite=8
directMarket.reportIntervalSeconds=15
directMarket.maxSites=4096
directMarket.unknownStackSamples=32
```

`session.json` использует schema 3 и содержит `sessionOrigin`. Обычный запуск имеет значение
`game`; startup/FR validation smoke получает отдельное значение и заметный префикс каталога, чтобы
короткую тестовую JVM нельзя было принять за игровую телеметрию.

Каждый запуск создаёт отдельную session-директорию:

```text
logs/direct-market-observe/session-[<origin>-]<UTC>-pid<PID>/
```

`call-sites.csv` и `observations.csv` записывают `mod_id`, `mod_name`, `mod_directory` и `jar_name`
отдельными колонками. Значения извлекаются из `mod_info.json` владельца code source; directory name
используется только как fallback. Точный `source` path сохраняется отдельной колонкой и не требуется
для ручного определения мода.

Для анализа нужны все файлы session вместе с `logs/prepatcher.log`. Observer не удерживает
`MarketAPI` references, не пишет данные в save, работает только на daemon reporter thread и
fail-open при любой telemetry/file ошибке. Ненулевой диагностический overhead принят только в
`profiles/debug.properties`; этот профиль наследует все значения aggressive и добавляет только
утверждённые диагностические опции. Default, safe и aggressive profiles держат observer выключенным.

### Persistent economy snapshots

`patch.economyPersistentSnapshots` — единственный economy snapshot optimizer. Он заменяет горячие
defensive copies для списка markets в `Economy` и списков conditions/industries в `Market` на
owner-local copy-on-write snapshots. Отдельной scratch-стратегии и runtime hooks для неё больше нет.
Внутренний condition snapshot в `Economy.advanceMarketConditionsWhenPaused()` намеренно остаётся
vanilla fresh `ArrayList(Collection)`, поскольку его owner-local состояние принадлежит отдельным
`Market`, а не `Economy`.

Каждый transformed owner хранит private transient copy-on-write state:

- Economy: market snapshot, structure epoch и ReachEconomy location fingerprint;
- Market: отдельные condition и industry snapshots.

Owner-local fields убирают глобальный `IdentityHashMap` lookup из каждого `Market.advance()`.
Конструкторы, `readResolve()` и `Market.clone()` создают независимые states. Published snapshot
никогда не очищается после публикации: nested/reentrant callback может создать и опубликовать новый
`ArrayList`, не изменяя список, который уже итерирует внешний callback.

Обычные `Economy.add/removeMarket`, `Market.add/removeCondition` и
`Market.add/removeIndustry` paths повышают structure epoch и перестраивают snapshot на следующем
borrow. Замена самого backing list обнаруживается немедленно по reference identity и также повышает
epoch. Прямые изменения identity/order элементов существующего live list обнаруживаются bounded
audit:

- Economy market list и market/location/id fingerprint: `economy.structureAuditMs`;
- Market conditions и industries: `market.structureAuditFrames`.

`RandomAccess` lists проверяются индексированным identity scan без iterator allocations; остальные
collections используют iterator fallback. Missing/foreign state и helper error возвращают свежий
vanilla-style `ArrayList`.

В persistent режиме ReachEconomy fingerprint хранится в том же Economy state, поэтому steady-state
location path не выполняет synchronized lookup глобальной weak map. Оригинальный
`ReachEconomy.updateLocationMap()` всё равно вызывается каждый frame: explicit dirty flag мода
остаётся authoritative. Unchanged periodic audit лишь переносит deadline и не создаёт новый
fingerprint.

### Incremental core-worlds extent index

`patch.coreWorldsExtentCache` is one fail-closed contract across three vanilla classes:

1. `CoreScript.advance(F)V` replaces the single terminal `Misc.computeCoreWorldsExtent()` after
   `RouteManager.advance(F)V` with `StarsectorPrepatcherCoreWorldsRuntime.update(SectorAPI)`;
2. `CampaignEngine.createStarSystem(String)` and `removeStarSystem(StarSystemAPI)` publish the two
   authoritative system-list mutations after the original mutation succeeds;
3. `BaseLocation.addTag(String)`, `removeTag(String)` and `clearTags()` publish all normal tag API
   exits so changes of `theme_core` update membership immediately.

Every matcher proves the local mutation/data-flow shape, exact hook multiplicity, owner marker,
idempotent postcondition and ASM verification without a class/JAR digest or fixed local slot. The
runtime enables the incremental path only after both mutation-hook class statuses are `APPLIED` or
`ALREADY_APPLIED`. A missing, partial or structurally changed surface therefore does not produce a
partially coherent cache: `CoreScript` calls the preserved vanilla computation until the complete
capability is available, and a terminal structural failure leaves it on that fallback.

The first update for a campaign identity obtains one defensive `SectorAPI.getStarSystems()` snapshot
and builds two process-local indexes: all systems and the subset currently tagged `theme_core`.
Entries hold only `WeakReference<StarSystemAPI>`. Normal create/remove/tag events update the indexes
incrementally. Since `StarSystemAPI.getLocation()` exposes a mutable `Vector2f`, each validated frame
still reads every known core-system coordinate; this is required to preserve direct coordinate
mutation semantics. Direct removal of `theme_core` from the live `getTags()` set is detected in that
same O(C) pass. Direct addition through the live set bypasses every setter, so a rotating audit checks
at most `coreWorlds.auditSystemsPerFrame` entries per validated outer frame (default `64`).

With `S` total systems, `C` core systems and audit budget `B`, the old implementation performed
Θ(S) traversal plus a fresh Θ(S)-reference `ArrayList` allocation every invocation. The incremental
runtime performs Θ(S) work/allocation once at campaign initialization or explicit anomaly recovery,
then Θ(C+B) work and no full-list allocation in steady state. At `S=2559`, `B=64`, a direct unhooked
core-tag addition is discovered within at most `ceil(S/B)` validated outer frames (about 40 with the
shipped values); API mutations are immediate. Rare create/remove/tag event lookup is O(S), but it is
outside the per-frame hot path and never materializes `SectorAPI.getStarSystems()`.

Vanilla origin-inclusive `+0.0f` min/max arithmetic and publication order for `$coreWorldsMin`,
`$coreWorldsMax`, and `$coreWorldsCenter` are preserved. Raw float-bit comparison suppresses the three
`Vector2f` allocations and `MemoryAPI.set` calls when bounds are unchanged. Deletion, replacement or
mutation of published vectors and optional timed expiry are repaired. `coreWorlds.validationFrames`
defaults to `1`; larger values intentionally allow bounded coordinate/membership staleness.
`coreWorlds.skipFastForwardIterations=true` skips intact extra fast-forward substeps, while safe mode
keeps O(C) coordinate validation on every substep without returning to an O(S) sector scan.

Lifecycle reset replaces both index containers at campaign boundaries, releasing their
backing-array high-water marks. Static state contains weak sector, system and published-vector
references only; there is no static game-object map, `ThreadLocal`,
game-instance field or serialized state. Runtime failures clear the index, execute the vanilla
calculation for the current call and rebuild from one authoritative snapshot on the next call.

The [validation matrix](VALIDATION.md) covers index invalidation and fallback.

## Fast-forward presentation coalescing

| Config | Target/область | Изменение | Профиль и основной риск |
|---|---|---|---|
| `patch.fastForwardPresentation` | весь presentation-блок | master switch structural class-plan transformer/runtime | safe/default/aggressive/debug; выключение оставляет весь блок vanilla |
| `patch.fastForwardFrameMarker` | `CampaignState.advance` | отмечает outer frame, номер и число simulation substeps | обязателен для всех групп; mismatch fast-forward flag немедленно прекращает дальнейшее coalescing в этом frame |
| `patch.fastForwardActionIndicators` | `CampaignEngine` action indicators | один visual `advance` на последнем substep | safe/default/aggressive/debug; меняется только presentation cadence |
| `patch.fastForwardLocationVisuals` | `BaseLocation` light fader, background/stars, particle group | visual refresh один раз за outer frame | safe/default/aggressive/debug; визуальные lifetime/скорость следуют выбранному visual time |
| `patch.fastForwardFloatingText` | entity floating text, включая paused path | один visual `advance` на последнем substep | safe/default/aggressive/debug; текст не ускоряется вместе с simulation при `realtime` |
| `patch.fastForwardFleetView` | `CampaignFleetView.advance` | один view refresh за outer frame | safe/default/aggressive/debug; промежуточные substep states не рисуются |
| `patch.fastForwardFleetPresentation` | fleet layers/view clear/sensor range/pulse fader | объединяет fleet-only presentation work | safe/default/aggressive/debug; видимым остаётся финальное состояние outer frame |
| `patch.fastForwardSensorIndicators` | selection/contact indicators | один indicator refresh на последнем substep | safe/default/aggressive/debug; selection bridge fail-open при marker mismatch |
| `patch.fastForwardCelestialVisuals` | planets, jump-point rings/corona | объединяет графические animation calls | safe/default/aggressive/debug; nonlinear animation может отличаться при `simulation` visual time |
| `patch.fastForwardAuroraAnimation` | terrain `AuroraRenderer` | один aurora refresh за outer frame | safe/default/aggressive/debug; промежуточная визуальная анимация пропускается |
| `patch.fastForwardContinuousSound` | terrain, abilities, slipstream и gate loops/filters/music suppression | повторные audio refresh calls выполняются на финальном substep | safe/default/aggressive/debug; transient промежуточные audio parameters не подаются mixer'у |
| `patch.fastForwardGateJitter` | gate faders/warp/jitter seed | объединяет gate-only visual updates | safe/default/aggressive/debug; jitter RNG обновляется один раз только в подтверждённом N-step frame |
| `patch.fastForwardGlobalAnimations` | global `AnimationManager.advanceAll` | объединяет все global animation callbacks | **default/aggressive/debug; false в safe:** широкая callback/lifetime-семантика, возможны скачки и изменённая cadence |
| `patch.fastForwardSensorFaders` | entity sensor faders | один fader update за outer frame | **default/aggressive/debug; false в safe:** может менять visibility/despawn timing |
| `patch.fastForwardSlipstreamParticles` | slipstream particle add/advance | emission и particle advance только на финальном substep | **default/aggressive/debug; false в safe:** меняются density, lifetime, RNG и emission cadence |
| `patch.fastForwardParticleEmitters` | gate/mote/coronal/Zig emitter intervals | interval advances только на финальном substep | **default/aggressive/debug; false в safe:** меняются spawn count/timing и RNG sequence |

Simulation logic по-прежнему выполняется на каждом substep. Runtime coalescing действует только
внутри подтверждённого multi-step outer frame и выполняет целевой presentation-call на последнем
substep. Если frame marker, число шагов или `CampaignEngine.isFastForwardIteration()` расходятся с
ожидаемой формой, runtime фиксирует mismatch до конца frame и с момента обнаружения выполняет
последующие wrappers с vanilla cadence. Уже пропущенные calls ранних substeps намеренно не
проигрываются задним числом; следующий `beginOuterFrame` полностью сбрасывает это состояние.

Каждый из 24 target-классов имеет локальный class-level structural plan. Inspection проверяет
исходные и уже преобразованные call sites, data-flow receiver/arguments, control-flow anchors,
ownership field, feature mask и combined postcondition. Решение не зависит от SHA-256 classfile или
содержащего JAR. Изменения других методов, constant pool, debug metadata и необязательных class
attributes не блокируют патч, пока принадлежащая плану semantic surface остаётся совместимой.

Успешно преобразованный класс получает private synthetic constants
`smo$patched$fastForwardPresentation` и `smo$fastForwardPresentationMask`. В маску входят
[выбранные компоненты класса](COMPATIBILITY.md#выбор-компонентов-rc10).
Недоступный метод индикатора выделения у `BaseCampaignEntity` не затрагивает
`SensorContactIndicatorManager`. Без метода индикатора дальности у `CampaignFleet`
отключается весь компонент `fastForwardFleetPresentation`, а `fastForwardFleetView`
остаётся независимым.

`fastForward.visualTime=realtime` передаёт при финальном вызове полученный `amount` без
изменений. Анимации и звук идут в реальном времени при ускоренной симуляции. В режиме
`simulation` этот аргумент умножается на число шагов за кадр. Так сохраняется суммарное
время при одинаковых шагах, но возможны заметные скачки и нелинейные отличия.
Для [индикатора сенсорного контакта](COMPATIBILITY.md#presentation-и-structural-patches)
оба режима используют значение, которое передала игра или другой мод. Если мод постоянно
передаёт ноль, знак вопроса может перестать затухать.

`fastForward.verbose` управляет подробными сообщениями об успешном
применении; structural/loader/error skips всегда остаются видимыми. `fastForward.metrics` включает
накопительные frame/substep/skip counters. Оба диагностических переключателя включены только в
`profiles/debug.properties`.

Safe profile включает master/frame marker и консервативные группы до gate jitter включительно;
четыре bold-marked группы остаются `false`. Default profile машинно проверяемо совпадает с aggressive
и включает все группы, но не меняет `visualTime=realtime`. Название safe означает более узкую область риска, а не
byte-for-byte visual parity: сама цель блока — намеренно убрать повторные presentation callbacks.

Интеграция не устанавливает второй agent. Structural presentation transformer регистрируется внутри того же
`StarsectorPrepatcherAgent.jar` перед structural transformer, а
`StarsectorPrepatcherPresentationHooks` входит в общий target/game-loader runtime payload. Поэтому
для vanilla и Faster Rendering сохраняется одно loader-identity правило и одна `-javaagent` запись;
исходный отдельный FastForward Presentation Patch agent одновременно устанавливать не нужно.

Порядок `presentation → structural` является частью runtime-контракта, а не только порядком строк
регистрации. На общих target-классах presentation pass добавляет private synthetic
`smo$patched$fastForwardPresentation` и `smo$fastForwardPresentationMask`. Structural transformer до
анализа принимает только полностью vanilla presentation-state либо owner/mask с точным набором
`StarsectorPrepatcherPresentationHooks`; после каждого structural commit и в финале этот набор
перепроверяется. Marker без hooks, hooks без marker, неверная mask или повреждение одного wrapper
дают `SKIPPED_COMPOSITION` и оставляют входные bytes активными. Поддерживаемый runtime-порядок
остаётся `presentation → structural`; offline reverse-order проверка либо структурно доказывает
локальную surface, либо локально возвращает `SKIPPED_STRUCTURAL`.

Ранняя загрузка presentation-only target не является причиной отменять прежний structural-блок:
этот target получает `SKIPPED_ALREADY_LOADED` и остаётся vanilla, а остальные targets продолжают
загружаться через оба transformer'а. Если уже загружен обязательный `CampaignState` frame marker,
отключается только presentation transformer; structural patches всё равно устанавливаются.

Faster Rendering может изменить target до вызова Instrumentation. Нерелевантная для presentation
surface модификация больше не блокирует patch plan. Если FR изменил сам owned call site, receiver,
arguments или control-flow anchor, соответствующий класс получает `SKIPPED_STRUCTURAL`, тогда как
его независимые structural patches продолжают применяться.


## Hyperspace

| Config | Target | Изменение | Принятое поведение/риск |
|---|---|---|---|
| `patch.hyperspaceViewportBounds` | `BaseTiledTerrain.render/isTileVisible`, vertical range and yEnd clamp | viewport height, inner dimension in both clamp comparison and assignment | both methods must already use viewport height and the inner dimension for the assignment; only the comparison changes; complete postcondition covers range, comparison and assignment; affects every subclass by design |
| `patch.skipNoOpTerrainLayer` | `HyperspaceTerrainPlugin.getActiveLayers` | removes `TERRAIN_9` from backing set | also skips that layer's `preRender` sequence by design |
| `patch.terrainRandomReuse` | tiled/hyperspace terrain | seeded `Random` ring + batched diagnostics | same seed/draw sequence; cumulative approximate counter; no per-tile `LongAdder`/clock call |
| `patch.automatonBufferReuse` | automaton + terrain internal reads | owner-local spare `int[][]`; confirmed exact-owner internal reads bypass public escape mark | public/mod/subclass/unconfirmed paths use virtual getter; escaped aliases are never reused; transient state, zero-init |
| `patch.starfieldCleanupBuffers` | parallax renderer used by `BackgroundAndStars.renderStarfield(float,float)`; scratch list consumed by `removeAll` | reuse the list of stale particles | two-phase cleanup retained |
| `patch.starfieldLinearRemoval` | same | thresholded stable iterator removal | order retained; equality-aware fallback |



## Local Resources и economy-group hot paths

### `patch.localResourcesNoColdMarketData`

Target surfaces are the exact vanilla methods
`LocalResourcesSubmarketPlugin.getStockpileLimit(CommodityOnMarketAPI)` and
`shouldHaveCommodity(CommodityOnMarketAPI)`. They form one atomic capability: if either bytecode
surface changes, both remain raw.

`getStockpileLimit()` no longer reaches an instance through
`CommodityOnMarket.getCommodityMarketData()` merely to call `getMaxShipping()`. The latter is a
stateless forwarding method, so the transformed site calls the same static
`CommodityMarketData.getShippingCapacity(market, false)` calculation directly. Warm results are
unchanged, while a Local Resources frame can no longer construct a global commodity model through
that call site.

For illegal commodities, `shouldHaveCommodity()` first peeks the already-published transient
market-data reference. An exact warm object uses the original `MarketShareData.sourceIsIllegal`
semantics. An exact cold vanilla commodity uses its last committed legal supply/demand snapshot.
The maintained AoTD fork is handled separately: a loader-local `ClassValue` verifies the exact
`AoTDCommodityOnMarket`/`AoTDAvailableStat`/`AoTDSupplyDemandData`/calculation-script surface, peeks
only previously published supply/demand data, and runs the same
`convertRawUnitsToSupply/Demand()` methods used by the fork. It does not invoke AoTD's lazy getter,
refresh industries, or materialize `AoTDCommodityMarketData`. Missing committed data, a repairable
wrong market-data type, linkage failure, another subclass, or a future changed fork surface calls
the preserved raw getter instead of guessing.

The runtime stores only core `VarHandle` metadata, primitive counters and unload-safe `ClassValue`
accessors. It does not keep a static `MarketAPI`, commodity, optional `Class`, `Method`,
`ClassLoader`, or mod instance.

### `patch.localResourcesTooltipSnapshot`

Transformation surface: exact vanilla class
`com/fs/starfarer/api/impl/campaign/submarkets/LocalResourcesSubmarketPlugin`, method
`createTooltipAfterDescription(Lcom/fs/starfarer/api/ui/TooltipMakerAPI;Z)V`, specifically its
wrapper boundary, snapshot-hook branch and preserved raw fallback. The original body is retained as
private `spp$rawCreateTooltipAfterDescription`; exact vanilla and maintained AoTD paths calculate
each stockpile limit once, while an unknown subclass calls the raw method.

The branch to the raw fallback begins with an explicit `FrameNode(F_SAME)`. Locals and operand
stack are unchanged at that point. This is part of the existing tooltip-snapshot postcondition,
not a separate transformer or switch. Serialization remains `COMPUTE_MAXS`; global
`COMPUTE_FRAMES` is deliberately not used because it would resolve game/mod hierarchy through the
agent loader. The cold-data and tooltip surfaces are committed through the same structural class
plan; a mismatch leaves the input class unchanged, and reprocessing requires the exact wrapper,
raw method, hook count and `F_SAME` frame.

### `patch.economyGroupIndex`

`ReachEconomy.getMarketsInGroup(String)` is wrapped around a private retained raw method. The index
state is a private transient synthetic field of the owning `ReachEconomy`; it contains one ordered
market array plus primitive bucket indices. Every successful lookup creates a new mutable
`ArrayList`, preserving caller mutation freedom and source order. Unknown group names return a new
empty list and are not inserted into the index.

`ReachEconomy.addMarket/removeMarket` and `Market.setEconGroup` advance a primitive structure epoch.
Each borrow additionally checks active campaign generation, owner identity, source-list identity
and size; a timed ordered identity/group audit covers direct list or reflective mutation. Rebuild
replaces exact-sized arrays and removal clears the previous owner-local arrays immediately. Thus the
cycle `ReachEconomy -> index -> markets -> ReachEconomy` has no static root and is collected with the
campaign.

The exact maintained `AoTDReachEconomy` uses the indexed inherited path only while
`getMarketsInGroup`, `getMarkets`, `isInGroup` and `removeMarket` remain vanilla-owned. The
real-fork build gate additionally verifies that the currently supplied fork-owned `addMarket`
delegates exactly once to `ReachEconomy.addMarket`. A future critical read override is rejected for
that concrete runtime class. If a future `addMarket` body stops delegating, immediate epoch
invalidation is no longer guaranteed, but source-list identity/size checks and the bounded ordered
audit still detect the mutation and rebuild the owner-local index; the exact-JAR compatibility gate
must then be updated before claiming the same immediate-invalidation performance contract. The
shipped profiles explicitly enable the feature; an old/custom config missing the key remains
fail-closed.

## Market share и punitive expeditions

### `patch.marketShareLinearAggregation`

Target: vanilla `com.fs.starfarer.campaign.econ.reach.CommodityMarketData`; его wrapper также
обслуживает owned AoTD Scheduler Fork
`data.kaysaar.aotd.tot.scripts.commoditydata.AoTDCommodityMarketData`.

Исходный `getMarketSharePercentPerFaction()` для каждого впервые встреченного faction key
повторно вызывает `getMarketSharePercent(faction)`, а тот снова материализует список рынков и
обходит всю economy group. Wrapper сохраняет исходный метод как private synthetic raw fallback и
выполняет один snapshot/проход для exact vanilla и подтверждённого AoTD-класса.

AoTD eligibility вычисляется один раз на runtime class через loader-local `ClassValue<Boolean>`.
Fork допускается только пока `getMarketSharePercentPerFaction`, `getMarketSharePercent`,
`getMarkets`, `getExportMarketSharePercent` и `getMarketShareData` разрешаются непосредственно в
vanilla `CommodityMarketData`. Любой будущий override, ошибка reflection или другой subclass
автоматически выбирает raw fallback. ClassValue не хранит strong map по `Class`/`ClassLoader` и не
мешает сборке optional mod loader.

Сохраняются новый mutable `LinkedHashMap` на каждый вызов, порядок первого ключа, zero-share
entries, `FactionAPI.equals()` для состава ключей, identity для ownership contribution,
player-owned union, `int` overflow и существующее округление внутри
`getExportMarketSharePercent()`.

Все дополнительные `FactionAPI[]`, `IdentityHashMap` и accumulator arrays локальны одному вызову.
Static/instance campaign cache, `ThreadLocal`, ссылки на sector/economy и изменения save schema
отсутствуют.

### `patch.marketShareDataPutElision`

Target: concrete `CommodityMarketData.getMarketShareData(MarketAPI)`.

Патч перемещает уже существующий `LinkedHashMap.put()` внутрь ветви `data == null`. Он не меняет
key set, insertion order или identity возвращаемого `MarketShareData`; для существующей записи
устраняется только лишний hash-table update. Патч имеет отдельный owner marker и после применения
повторно проверяет postcondition линейного wrapper того же класса.

### `patch.punitivePlayerShareLocalCache` и `patch.nexPunitivePlayerShareLocalCache`

Первый флаг управляет только vanilla `PunitiveExpeditionManager`, второй — только
optional `exerelin.campaign.intel.Nex_PunitiveExpeditionManager`. Оба включены по
умолчанию. Трансформация и её fail-closed postcondition у targets одинаковы, но
решение о попытке патча принимается независимо для каждого класса.

В `getExpeditionReasons()` создаётся один method-local `IdentityHashMap`. Competitive branch
извлекает player value из уже построенной per-faction map только при identity-совпадении ключа;
при отсутствии ключа выполняется исходный single-faction getter. Free-port call site использует
тот же local cache, поэтому повторные loop iterations для одного `CommodityMarketData` выполняют
исходный getter один раз. Exact vanilla и структурно совместимый owned AoTD
`AoTDCommodityMarketData` используют cache; неизвестная API-реализация, другой subclass или
будущая AoTD-версия с critical override остаются на прямом пути и сохраняют исходную кратность
вызовов.

Optional Nex class не добавляется в обязательный core target inventory и не хранится как
`Class<?>`, `Method`, `ClassLoader` или runtime object. Helper внедряется private static synthetic
непосредственно в target class; cache живёт только до возврата метода. Если точная data-flow
структура двух call sites не доказана, весь Nex player-share target получает `SKIPPED_STRUCTURAL` без частичной
модификации.

## Намеренно не реализовано

- storm/automaton update throttling;
- dropped simulation debt;
- неявные callback-frequency changes вне явно документированных `patch.marketScheduler` и exact dormant-наследников `BaseIndustry`;
- public combat-grid reuse;
- generic particle object pooling;
- fleet-pair broadphase без runtime parity harness;
- GL batching/FBO/VBO;
- inter-frame terrain geometry cache;
- изменения формата сохранений Starsector со стороны Prepatcher; owned fork отдельно исключает
  содержимое и ссылки только собственных derived caches из новых saves по schema V11 contract.

## Campaign agent

Эти ключи относятся к `CampaignAgent.jar` [локального клиента](architecture/HEADLESS.md#автономный-запуск-сектора).
В пакете для Linux и Windows они включены в `Headless/StarsectorPrepatcher/prepatcher.properties`.
Каждый отключается независимо значением `false` до запуска процесса. В релизном
агенте мода этих патчей нет. [Условия применения](COMPATIBILITY.md#campaign-agent)
ограничивают их известными реализациями RC10 и модов.

* `patch.aotdTradeDemand` в `AoTDTradeDemandEvent` меняет три места вызова
  `getCandidates(I)Ljava/util/List;`. В `canEvenFireEvent()Z` и
  `canFireAfterConfiguration()Z` достаточно найти допустимую цель и проверить
  запреты до конца списка, включая скрытые рынки. В `configureEventBeforeFiringUp()V`
  остаётся полный выбор с весами. Каждый поиск один раз читает реестр товаров.
  Для каждого рынка он получает все товары в исходном порядке до проверки первого,
  пропускает товары без данных спроса и сохраняет порядок суммирования спроса и
  предложения. В набор исключений после ключей заказов добавляются источники
  дополнительного спроса (`additionalDemand.getSources()`). Розыгрыш и RNG
  остаются в моде. Список товаров между поисками не хранится.
  В `AshlibBaseEventManager.collectValidEvents(Ljava/lang/Boolean;Ljava/lang/String;)Ljava/util/List;`
  агент оборачивает итератор событий и вызов `canEvenFireEvent()Z`. Для двух соседних
  проверок доступности отсутствие источника в полном наборе запретов первой проверки
  позволяет принять допустимую цель второй, если её не запрещают и собственные заказы.
  Наличие источника в наборе требует обычного обхода. Набор не переносится через
  пропущенное или постороннее событие, настройку цели или новый проход менеджера.
* `patch.tradeReputationMarkets` группирует рынки по фракциям в рамках одного
  `RepTrackerEvent.advance(F)V` или `NexRepTrackerEvent.advance(F)V` до начисления
  опыта. В `checkForTradeReputationChanges(FactionAPI)` и варианте Nexerelin
  `(FactionAPI, boolean)` изменены первый обход рынков и подрынков и начало выплаты.
  Первая проверка сохраняет порядок открытия счетов. Вложенный расчёт и выплата
  сбрасывают группы. Если мод возвращает константу участия подрынка в экономике или
  признака чёрного рынка, агент узнаёт её из определения класса, в том числе у скриптов
  RC10 без файла на диске. Списание объёма и выдачу репутации выполняет игра или Nexerelin.
* `patch.hyperspaceGridSteps` обрабатывает удалённые столбцы в начале цикла
  `HyperspaceTerrainPlugin.clearCellsNotNearPlayer(HyperspaceTerrainPlugin)` блоками.
  Очистка ограничена пересечением исходной области с сеткой, включая края больших карт.
  В `HyperspaceAutomaton.advance(F)V` блоками копируются столбцы. В цикле
  `updateCells(F)V` сумма соседей используется повторно по строкам одного столбца.
  Сохраняются частота шага, границы обрабатываемой области и случайное заселение.
* `patch.slipstreamGeometry` ускоряет пересчёт гиперпотоков. В
  `SlipstreamTerrainPlugin2.recompute()V` нормали внутренних сегментов и длины
  двух кромок вычисляются без промежуточных векторов. В
  `BoundingBox.computeConvexHull(Ljava/util/List;)V` для коротких списков точек
  используется устойчивая сортировка углов в массиве. В `BoundingBox.computeBox()V`
  один проход по вершинам совмещает поворот с поиском границ. Игра по-прежнему
  выбирает угол прямоугольника, обновляет участки и определяет попадание в поток.
  Частота пересчёта и данные сохранения не меняются.
