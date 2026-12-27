> Project home:
> [StarsectorPrepatcher — overview, installation and downloads](https://github.com/kirpoly/StarsectorPrepatcher)

---

# Проверка патчей

## Player archive gate

- `release.sh --dry-run` проверяет `SHA256SUMS.txt` и собирает ZIP локально. Оба сборщика и тест
  документации исключают из исходных данных архивы `StarsectorPrepatcher-*.zip` в корне репозитория
  и их файлы `.zip.sha256`.
- В ZIP входят два JAR, метаданные, настройки, профили, лицензия, оба README, инструкция в logs,
  скрипты установки и запуска с общей библиотекой. Манифест архива покрывает все файлы, кроме себя.
  В `lib/windows` входят обе звуковые DLL, лицензии и исходники OpenAL Soft.
  Меню Windows предлагает установку, удаление и справку. Исходники мода, тесты, инструменты разработки,
  их зависимости, внутренние документы и демонстрационные материалы остаются в репозитории.
- `bash scripts/test-release.sh` проверяет состав, контрольные суммы распакованных файлов и отказ
  при изменении файла после хеширования. Его также запускает `bash scripts/test-shell.sh`.
- При жалобе на антивирус сохраните оригинал и хеши, сравните результаты для ZIP и отдельных
  файлов, проверьте итоговый архив. В отчёте выпуска укажите даты, набор движков и пробелы
  в данных Defender.

## Проверка карт нормалей GraphicsLib

- Для `patch.graphicsLibPerSpriteNormalCache` задайте `GRAPHICSLIB_JAR` и при наличии второй
  поставки `GRAPHICSLIB_ALT_JAR`. Без первого пути `tools/Verify.java` ищет
  `mods/GraphicsLib/jars/Graphics.jar`. На каждой копии проверить применение, верификацию
  класса, повтор, отключение, изоляцию загрузчиков, чужой маркер и повреждения плана.
- В изолированной JVM с реальным `TextureData` считать вызовы чтения пикселей. Начать с трёх
  спрайтов, добавить мод и четвёртый спрайт, затем заменить байты второго при прежних длине
  и времени записи. Ожидается генерация трёх, только четвёртого и только второго соответственно.
  У остальных PNG должны совпадать байты и время записи.
- Проверить пропажу отдельного PNG, замену источника другим модом, изменение настроек,
  удаление кэша и отключение. С выключенным ключом смена списка модов должна снова вызвать
  полную генерацию. После включения исключить повторное использование устаревших PNG.

## Проверка смены устройства вывода

- При изменении микшера сравнить кнопку меню и выстрелы по центру и сбоку с игровой DLL
  на стереовыходе. Выбрать одинаковые частоту, громкость и позиции источников. Проверить
  тембр кнопки и разницу уровней каналов у выстрела. При открытии и повторном выборе
  наушников без внешнего INI ожидается обычное стерео. Отдельно проверить явный выбор HRTF.
  В архиве исходников проверить наличие применённых изменений и сценария сборки DLL.
- Для `patch.followDefaultAudioDevice` тест `FollowDefaultAudioDeviceTest` в `tools/Verify.java`
  проверяет LWJGL игры и при наличии Mikohime, повторное применение, повреждённые внедрения,
  чужой загрузчик и отключение. На Linux проверить неизменность класса.
- В x64 Developer PowerShell с JDK в `JAVA_HOME` запустить
  `source/native/windows/build.ps1 -Test` перед сборкой агента. На машине с двумя выходами
  требовать фактического перехода на второй и возврата по тестовому событию, тот же контекст,
  источник в состоянии воспроизведения и тот же буфер. Имитировать успешное открытие
  без подключения и отказ следующей попытки. В обоих случаях ждать повтора, затем проверить
  восстановление без нового события. При отсутствии второго выхода тест завершается кодом 2.
- В отдельной копии на Java 17, Java 27 и с Faster Rendering проверить два цикла создания
  и уничтожения звука без оставшихся потоков. Отключить ключ, затем отдельно убрать DLL мода
  до запуска и проверить штатный звук. При отключённом звуке в лаунчере монитор не нужен.
- В игре на Windows менять вывод во время музыки и боя, отключить и вернуть Bluetooth,
  временно оставить систему без выхода. Проверить продолжение музыки, эффекты и регулировку
  громкости после возврата устройства, перезагрузки сохранения и выхода в меню.

## Windows installer gate

Запустите `powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/test-installers.ps1`.
Параметр `GaiusConfigurator` принимает массив путей к скачанным `Configure_Me.cmd`.
Тесты работают на копиях, без запуска Java и внешних генераторов.

| Конфигурация | Что проверить |
|---|---|
| Оригинальный Mikohime | Установка, повтор, удаление, резервные копии, три варианта кавычек. После генерации сохраняются память, чужие агенты и выбор FR. Если FR включён, единственный объединённый `fr.jar` предшествует Prepatcher. Неизвестная или неполная раскладка прерывает операцию до первой записи. |
| Gaius v0.8.3 | Установка и удаление дают инструкцию, файлы Mikohime и резервные копии остаются нетронутыми. Проверить оригинальный генератор, отсутствие вывода, оба состояния агентов, чужую папку мода и устаревший `DefaultVM`. |
| Несколько целей и `All` | Vanilla и FasterRendering обрабатываются независимо, чужие агенты сохраняются. |

## Проверка сжатия кампании

- На копии слота пройти XML → Zstandard → Zstandard → XML и загрузить XML без распаковщика Zstandard.
  Если установлен AoTD Scheduler Fork, для последней загрузки использовать совместимый агент 0.21.0.
  Сверить сигнатуры, флаг ZIP, состав сектора и контрольные суммы пары файлов в `.bak`.
  Повторить запись и загрузку со штатным ZIP.
- Проверить оба режима записи с барьером и без него, с удалением буфера и без него,
  повторное применение, повреждённый хук, оборванный кадр, ошибку контрольной суммы
  и недоступность JNI. При отказе записи исходные файлы должны остаться на месте.
- Сравнить байты и время кодирования и декодирования одного XML отдельно от полного
  цикла игры. Указать число доступных процессоров и условия замера.

## Linux native gate

После сборки обоих JAR выполните `java tools/Verify.java` из репозитория. Повторите на чистых
Windows и Linux JAR игры. `STARSECTOR_ROOT` указывает на корень установки Windows или плоский каталог
Linux, `REFERENCE_JAVA` выбирает Java 17, `COMPATIBILITY_JAVA` — Java 27+. Другие параметры доступны
через `java tools/Verify.java --help`. Результаты находятся в `.build/reports`.

1. Сверьте результаты поиска сборщика и агента, проверьте отсутствующие и неоднозначные
   привязки и запуск JVM без игры. В поставляемом агенте не должно быть готовых таблиц.
   [Требования к привязкам](COMPATIBILITY.md#native-game-namespaces).
2. Выполните полный комплект тестов, включая отрицательные мутации. На оригинальных JAR запустите `NativeNamespaceCompatibilityTest`
   и `NativeRuntimeLinkageSmokeTest` с настоящим агентом. Исключите из classpath копии игры
   с заменёнными именами и тестовые классы AoTD.
3. Проверьте все цели, порядок преобразований, равенство ASM-текста после обратного перевода,
   нативные имена, ASM-верификацию, идемпотентность, атомарный откат и обязательное исправление
   имён. На Java 17 сохраните и исходные имена с точками, и исправления предыдущего агента.
   Сравните все вызовы в `Ship.initSlotCovers` после `shipAdvanceScratch`.
4. Разрешите дескрипторы всех целей и внедрённых классов, включая рефлексию. Повторите с Java 28
   и FR. Проверьте DOM, SAX, XML transformer, импорт, экспорт и flush Preferences без ошибок
   конвейера. Классы bootstrap, platform и самого агента исключаются до разбора и диагностики,
   даже с повреждёнными байтами. Для агента учитываются одновременно загрузчик и CodeSource.
   Чужой или неизвестный источник в том же загрузчике проходит дальше.
5. С реальным форком AoTD проверьте структуру, поведение, регистрацию из дочернего загрузчика
   (`0x7ff`) и единственную доставку события восстановления. Для строительства проверьте
   кодированные URL и старые корневые URL FR с пробелами, плюсами и Unicode. Исключите чужие
   архивы и URL записей JAR. Отсутствующий форк отметьте как непроверенный.
6. Проверьте shell-скрипты на обеих раскладках, пути с пробелами, LF, очистку сборки, перенос
   ASM Commons, отсутствие таблиц привязок в архиве, разбор аргументов Java, порядок агентов и неизменность
   настроек Mikohime. На Linux используйте установленный файл аргументов Mikohime/FR и Java 27+.
7. В тестовой кампании с активным AoTD проверьте новую игру, загрузку, ход экономики, рынки,
   торговлю, строительство, сохранение, повторную загрузку и возврат через меню.

### Регрессии при обновлении игры

- `GameUpdateBehaviorTest` сравнивает оригинал и патч `Memory.advance` на пустом состоянии,
  данных без таймеров, истечении, зависимостях и паузе. В `BaseTiledTerrain.render/isTileVisible`
  проверьте высоту и обе границы на квадратных, широких и высоких массивах, малом и чрезмерном
  окне. Подменяется только графический вызов.
- Загрузка и сохранение покрывают одиночный, повторный и внутренний BOM, штатное удаление
  одного начального BOM, нормализацию CR, закрытие потока и ошибки чтения. В Rules нужны все
  девять мест разбора.
- `ParticleArrayCleanupCompatibilityTest` проверяет байты и счётчики, повтор, изменения инкремента,
  статического поля, вызовов и владельца, повторную проверку отсутствия после следующей правки.
  С настоящим переопределением FR агент должен сообщить `NOT_NEEDED` без отката.

## Optional-mod linkage regression gate

`AoTDForkCompatibilityTransformerTest` must test a real maintained fork and an upstream-shaped
construction method with no bridge: both successful construction and its original exceptional
path must execute without resolving `SchedulerBridge`. Require byte-for-byte preservation
(null transform) for missing bridge/State/contract, mismatched contract/schema, missing CodeSource,
mixed upstream/fork JARs and parent-loader shadowing. Ownership inspection must not load optional
classes. Keep exact-body, idempotence, altered-body rejection and ASM verification checks.

`OptionalModLinkageAudit` compares symbolic type references before/after core structural and
native Linux ordered-pipeline transformations, including descriptors, handles and type instructions.
New direct references to AoTD/data, Nexerelin, Ashlib, LazyLib, MagicLib or Faster Rendering packages
fail the gate. String-based runtime probes require separate guarded-behavior tests; this gate is
not a claim of full gameplay compatibility with every mod.

`OptionalModProbeLinkageTest` supplies real classfiles with an unresolved, unrelated method return
type. Verify that reflection really raises `NoClassDefFoundError`, then that all three eligibility
probes select their conservative outcome without propagating it. Run on Windows and Linux gates.

## Уровни доказательств

- **S — structural:** semantic site однозначно найден; postconditions, API surface и весь класс
  проходят `BasicVerifier`.
- **N — negative:** отсутствие, дублирование или конфликт site приводит к локальному
  `SKIPPED_STRUCTURAL`; несвязанные изменения не мешают патчу.
- **R — runtime:** на реальной modded-сборке есть `APPLIED`/`ALREADY_APPLIED`, нет
  `SKIPPED_ERROR`, optimizer exception или падения игры.
- **A — activity:** счётчик или отдельный лог подтверждает выполнение оптимизированного пути.
- **B — behavior** оценивается по согласованному поведению патча в [каталоге](PATCHES.md).
  Проверьте игровой результат и видимые эффекты в целевом сценарии. Для каждого одобренного
  отличия от ваниллы воспроизведите условие, при котором оно проявляется, и проверьте границы
  изменения. Отдельно проверьте сохраняемые гарантии, включая вызовы модов и работу fallback.
  Непредусмотренное расхождение требует разбора и решения владельца до принятия патча.
- **P — performance:** записана A/B-телеметрия на одном сохранении, сцене, масштабе и настройках;
  сравниваются frame time, allocations и call counts, а не только субъективный FPS.

Заявление «патч совместим» требует как минимум S+R. Заявление «патч корректен» требует S+N+R+B.
Заявление о приросте производительности требует также A+P. Общий smoke test не заменяет
изолированный B/P-прогон патча.

При рефакторинге равенство status lines с причинами — свидетельство одинаковых решений на
выполненных входах, но не доказательство одинакового байткода или поведения. Сохраняются как
множество различных строк, так и их количества; extraction не исключает `_` и `$` в именах.
Более сильная проверка трансформаций сравнивает возвращённые bytes на одинаковом корпусе и
конфигурациях (либо инструкции, handlers, descriptors и metadata при допустимой смене кодировки).
Изменения runtime hooks дополнительно требуют поведенческих differential fixtures.

`UiMutationRepairedNamePipelineTest` запускает `OrderedTransformerPipelineTest`: повторный отказ
без очистки properties, вложенные и управляемо-параллельные трансформации, отложенная публикация
статусов/успехов и очистка контекста после исключения обязательны. Проверяется и реальная
Trade/Cargo поздняя ошибка: оба повтора возвращают исправленный Java-27 вход без Trade marker и
без сообщения `APPLIED` для отменённой правки.

## Воспроизводимый полёт в гиперпространстве на RC10

[run.py](../tools/benchmark/run.py) запускает Windows-стенд с Miko, Faster Rendering,
Prepatcher и форком AoTD. Нужны Python 3.10+, JDK 17 в `jre` игры, сохранение внутри
звёздной системы и `campaignSpeedupMult=2`. Пример для PowerShell из корня репозитория

```powershell
python tools/benchmark/run.py --game $game --save $saveFolderName --release $releaseJar --order ABBA --profile
```

`--release` задаёт JAR AoTD для A. Для B берётся установленный JAR либо `--candidate`.
Для проверки ключа Prepatcher передайте один JAR обоим вариантам и задайте два полных
файла через `--settings-a` и `--settings-b`. Меняйте один фактор за серию. Временные
копии игры, модов и сохранения удаляются после теста. Результаты, логи и варианты
JAR AoTD остаются в `.build/benchmark/<серия>/`.

Для оценки запаса производительности `--ceiling` заменяет ограничение 60 FPS на 240
и отключает VSync только во временной копии игры. Оба варианта получают одни настройки.
Сверяйте `ceiling` и хеш `game_settings` в `inputs.json`. Отдельно повторите тест
с обычным лимитом. При разной частоте кадров сравнивайте выделенные байты за кадр
и за секунду, время CPU и число долгих кадров.

Параметр `--agent` подменяет JAR Prepatcher во всех временных копиях серии.
Для сопоставления двух сборок задайте вторую через `--agent-b` и передайте соответствующие
профили через `--settings-a` и `--settings-b`. Проводите независимые запуски в порядке
`--order ABBA`. Сверяйте хеши JAR и профилей, статусы применения, пройденный путь и игровые
дни. Вариант `--agent-b` несовместим с `--paired` и `--fixed-arms`.
Для запуска локальной сборки укажите также её полный профиль. Например, для проверки
двух прототипов по отдельности на одном профиле используйте следующую команду.

```powershell
python -B tools/benchmark/run.py --game $game --save $saveFolderName --release $releaseJar --agent agent/StarsectorPrepatcherAgent.jar --settings-b prepatcher.properties --affinity $mask --paired 1 --stages --probe-b "first=$firstJar" --probe-b "second=$secondJar"
```

Для проверки изолированного прототипа укажите установленный JAR AoTD в `--release`
и передайте `--probe-b orbit=путь_к_агенту.jar`. Только в B тестовая JVM загрузит
копию агента после Prepatcher перед измерителем. Каждый агент должен вывести в stdout
ровно одну строку вида `BENCH_APPLIED orbit` после успешной трансформации. Проверяйте
состав и SHA-256 в `inputs.json`. Для проверки совместного эффекта нескольких
прототипов повторите параметр в нужном порядке. Самостоятельный эффект каждого
сначала измеряйте отдельно. Включайте только проверенные локальные агенты.

Для дополнительной проверки на одном маршруте используйте `--order B` и один
экспериментальный агент с двумя реализациями. В `premain` агент
указывает в системном свойстве `bench.crossover` бинарное имя класса с полем
`public static volatile boolean benchUseCandidate`. При `false` выполняется исходный
расчёт, при `true` экспериментальный. Цена проверки поля присутствует в обеих ветках.
Если вариант меняет состояние симуляции или переносит работу в следующий интервал,
сравнивайте его в отдельных запусках с одним исходным сохранением. Чередование внутри
полёта в этом случае смешивает эффекты двух вариантов.

Для такого сравнения укажите `--fixed-arms --order ABBA` и один `--probe-b`
с переключателем. В каждом новом процессе загружается тот же прототип, JAR AoTD
из `--release` и профиль из `--settings-b` либо установленный профиль. Перед
вылетом из системы агент один раз задаёт вариант из `fixed_arm` в `inputs.json`.
Весь путь проходит в одном режиме, включая разогрев. Сравнивайте `summary.csv`
и `comparison.csv`. Загрузка сохранения предшествует установке переключателя.

За 60 секунд тест чередует реализации каждые две секунды. Первые 12 секунд
прогревают обе ветки, далее трижды повторяется `ABBABAAB`. В `crossover.csv`
помечены кадры для сравнения. Отбрасываются прогрев, первые 250 мс каждого
интервала и кадры, пересекающие границу. В `paired.csv` приведены средние значения
за кадр для каждой пары соседних интервалов и среднее по 12 парам с равными весами.
Для изменений в отрисовке проверяйте полный кадр и `outside_advance_ns`, разность
между временем кадра и обновлением кампании. Она также включает ожидания и ввод.
В `summary.csv` строка с `crossover=1` описывает смешанный прогон. Не включайте её
в сравнение отдельных JVM. Подтверждайте результат в независимых запусках ABBA.

В режиме `--paired N` используется одинаковый JAR AoTD из `--release` и один профиль
из `--settings-b` либо установленный профиль. Сначала выполняется контроль A/A без
прототипов. Расписание только размечает кадры этого полёта. Оно показывает влияние
маршрута и шума, но не измеряет цену самого переключателя или изменения компиляции JIT.
Затем каждый из N циклов запускает по одному прототипу в указанном порядке, после чего
повторяет их в обратном порядке в новых JVM с инверсией A и B. Каждый полёт длится 60 с.
Сверьте состав прогона и `invert` в `inputs.json`, дождитесь всех повторов.

В `effects-<имя>.csv` отрицательная разность B − A означает уменьшение метрики.
Контроль, отдельные полёты и объединённые результаты прототипа (`treatment`) приводятся
раздельно. Сводка обновляется только после завершения обоих направлений для прототипа.
Проверяются инверсия и совпадение входов, включая хеш прототипа. Для интервала 95%
4000 раз выбираются с возвращением целые пары внутри одного полёта. Он характеризует
разброс пар этого полёта. У объединённого среднего интервал не указывается.
Соседние интервалы могут быть зависимы. Учитывайте разброс между загрузками, результат
контроля и согласованность направления эффекта при инверсии. Не суммируйте экономию
отдельных прототипов. Проверяйте общий вариант отдельным запуском.
Автономные проверки расчётов запускаются командой `python -B tools/benchmark/test_run.py`.

Оставьте окно игры активным, без ввода. Разрешение задаёт `--resolution` (2560x1440
по умолчанию), ограничитель FPS и VSync остаются из настроек игры.

Для процессоров с разными группами ядер повторите сравнение на каждой группе.
`--affinity` принимает маску логических процессоров Windows, например `0xffff`
для CPU 0–15. Сверьте нумерацию и топологию кэшей на конкретной машине.
Маску наследует вся JVM при запуске. Число доступных процессоров может повлиять
на выбор числа потоков GC и JIT. Без параметра сохраняется маска запускающего процесса.

Отдельный тестовый агент в каждом новом процессе подставляет копию слота для команды
«Продолжить». На Ares Vega он закрывает предупреждение Wide Horizons кнопкой OK
и отключает обучающие подсказки на время прогона. Флот на ×2 летит к ближайшей точке
выхода из системы, переходит через `doHyperspaceTransition` и летит вверх на ×2.
По умолчанию тестовый агент вызывает `setNoEngaging` у флота игрока перед вылетом
и повторно после перехода, который может заменить таймер. Это действует только
на временную копию. Параметр `--allow-encounters` сохраняет обычные встречи.
Сравнивайте только прогоны с одинаковым `no_engaging` в `inputs.json`.
В старых записях без этого поля встречи разрешены.
Измеряется полёт в гиперпространстве в течение `--seconds` секунд реального времени
(60 по умолчанию). `--warm` добавляет предварительный полёт перед замером. Пауза,
диалог в полёте, потеря фокуса или смена масштаба во время измерения прерывают серию.

Сверяйте `inputs.json`, `scene.txt`, продвижение игровых дней и смещение на север.
Погода, события и координаты выхода могут различаться между загрузками.
`summary.csv` содержит средний FPS, время кадра, перцентили, число кадров длиннее
1/30 с, среднюю длительность `advance` с обоими шагами симуляции, CPU и выделенные
байты игрового потока за кадр. Сверяйте также `thread_mb_per_second`, объём выделений
этого потока в миллионах байтов за реальную секунду. При росте FPS он может вырасти
даже при снижении затрат на один кадр. Это не объём живой памяти и не время пауз GC.
`picks` и `pick_ms` показывают число завершённых
вызовов `pickDestMarket` и их суммарное время за весь интервал. В `comparison.csv`
приведены средние по прогонам, границы разброса и разность B − A. Нулевой счётчик
исключает вывод о скорости выбора рынка за этот интервал. В `frames.csv` интервалы
между началами отрисовки включают ожидание синхронизации, времена указаны в наносекундах.
Координаты `x,y` в конце интервала позволяют отдельно сравнивать общие участки маршрута
при разной скорости движения флота. В `segments.csv` сравнивайте полные полосы по
3000 единиц к северу от начала замера с близкими диапазонами X. Для отдельных запусков
A и B в `segment-comparison.csv` остаются только полные полосы, общие для всех запусков.
Каждый полёт имеет одинаковый вес. Положительный `x_gap` показывает разрыв между
диапазонами X. Нулевой разрыв означает лишь наличие пересечения. Даже на общем
участке погода и активность флотов могут отличаться.

В `activity.json` и `summary.csv` значения `gc_collections` и `gc_ms` показывают
прирост числа сборок и суммарного времени работы сборщиков JVM за замер. Счётчики
читаются только на границах полёта. Время работы сборщиков может включать одновременную
с игрой работу. Для анализа пауз используйте события `jdk.GCPhasePause` в JFR
или запустите стенд с `--gc-log` на G1 без обязательной записи JFR. Во втором случае
стенд сопоставляет время завершения каждой паузы из `gc.log` с границами замера в
`uptime.txt` по часам JVM с точностью до миллисекунды. В `summary.csv` попадают
число пауз `gc_pauses`, их сумма `gc_pause_sum_ms` и максимум `gc_pause_max_ms`.
Учитываются паузы, завершившиеся после начала замера и до его конца включительно.
Для сравнения сборок мусора используйте отдельные запуски с фиксированным вариантом.
Внутри одного полёта сборки нельзя приписывать конкретному варианту оптимизации.

Для отдельного опыта `--stationary` удерживает флот у выхода из прыжка, обнуляя
скорость и возвращая его в исходную точку каждый кадр. Симуляция идёт с ускорением ×2.
Проверяйте продвижение игровых дней, постоянство координат и отсутствие переходов.
Такой опыт проверяет нагрузку в одной точке. Сравнивайте его с тем же сценарием.

Дополнительные измерения включаются независимо.

- `--stages` записывает в `stages.csv` время в наносекундах, число вызовов и объём
  выделенной памяти в байтах за кадр на основном потоке. Счётчик JVM читается на границах
  каждого участка. Отдельно измеряются симуляция (`campaign_step`) и отрисовка (`render`).
  В `stage-means.csv` приведены средние значения. В текущем гиперпространстве
  отдельно измеряются участки `BaseLocation.advance` от начала обхода сущностей до
  служебных точек, от них до добавлений и удалений, а также оставшиеся участки
  (`hyper_other`, время двух участков и один вызов на шаг). Весь `BaseLocation.advanceEvenIfPaused`,
  поиск реле и обновление подсказок измеряются каждый своим таймером. Вложенные участки
  уже учтены в общих показателях времени и памяти. Для проверки влияния инструментирования повторите
  маршрут без таймеров.
- `--census` делает снимки объектов гиперпространства до и после замера. В `census.csv`
  классы разделены по расстоянию до игрока (дальше 6000 единиц либо ближе, включая
  границу). Сравниваются объекты по идентичности. Проверяйте движение, изменение
  видимости, доступности открытия и яркости, появление и удаление. Поле `in_view`
  проверяет радиус объекта, а `terrain_in_render_range` для ландшафта использует
  дальность отрисовки его плагина, как в `CampaignTerrain.render`. У сетки облаков
  радиус объекта может быть нулевым. Попадание в дальность отрисовки не гарантирует
  наличие видимых тайлов. Видимость для сенсоров учитывается отдельно. Снимки пропускают
  промежуточные события. Диагностика удерживает ссылки и может инициализировать
  состояние через геттеры.
- `--counts` считает на основном потоке обращения к тегам и памяти, вызовы менеджера
  контактов, уведомления об обнаружении и вызовы обработчика открытия из этого
  менеджера. В `BaseCampaignEntity.advance` отдельно считаются фактические вызовы
  обновления рынка после обеих проверок, включая подмножества для точных классов
  `JumpPoint` и `NascentGravityWell`. Счётчик охватывает исходный вызов и замену
  планировщиком. В `counts.csv` записаны кадры, в `count-means.csv` итоги. Эти счётчики
  меняют горячий код. Проверяйте производительность отдельно без них. Отсутствие
  событий открытия на маршруте не подтверждает корректность начисления XP.

`--profile` пишет `profile.jfr` и `hotspots.csv` для каждого прогона. В сводке JFR
выборки Java и native игрового потока разделены, веса аллокаций оценочные, паузы GC
относятся ко всей JVM. Исключается вес самого раннего по времени события выделения
памяти игрового потока, поскольку он захватывает загрузку сохранения до начала записи.
Порядок событий в файле может отличаться от хронологического. Сверяйте сумму оценок
с суммой `thread_bytes` по кадрам. Строки `phase` относят каждый сэмпл одной метрики к
одной группе по стеку. Доля сэмплов не равна времени, которое можно сэкономить.
Строки `inclusive` пересекаются, а `caller` показывает
первого вызывающего за пределами пакетов `java.*` и `jdk.*`. Строки `site` разбивают
стек игры по методу, дескриптору и смещению байткода. Повтор одного места вызова
в рекурсивном стеке учитывается один раз на сэмпл. Учитывайте инлайнинг JIT
и смещение инструкций после трансформаций при интерпретации. Для вывода о конкретной
ветке внутри заинлайненного метода нужны отдельные счётчики или контрольный опыт.
Например, перед оптимизацией коллизий проверьте наличие деревьев в таблицах,
которым JFR приписывает время в `HashMap.TreeNode`. Проверяйте влияние профилировщика
отдельной серией без `--profile`. При сравнении учитывайте разброс повторов каждого варианта.

## Сначала зафиксировать время жизни и ownership

Для каждой новой структуры нужно письменно указать:

- кто владеет ключом и значением;
- допустимое время жизни: вызов, frame, location, campaign или весь JVM process;
- какие campaign/entity/plugin/location объекты достижимы из ключа **и из значения**;
- событие invalidation и поведение до/во время/после reset;
- может ли ссылка уйти наружу через return, callback, public getter или сохранённый аргумент.

Javaagent-классы и их `static`/`ThreadLocal` живут до завершения JVM. Поэтому любая достижимая из
них campaign-ссылка считается process root, пока обратное не доказано GC-тестом.

Runtime ownership changes require more than patch-status equality. Run `LifecycleGcRegressionTest`
for two-phase identity/token transitions, weak reachability, reentrant scratch detach/drain and reset
while another thread holds the old cache monitors. Run `CacheMaintenanceRuntimeTest` for owner TTL,
LRU/active-user protection, stale-generation maintenance, scratch gauge/grace behavior and stale
starfield leases. Run `MarketSchedulerRuntimeTest` for exact delivery/RLE, nested invocation, save
failure and construction transitions, plus immutable snapshots across flush/reset, private owner
root/context detachment and preservation of process-lifetime registration/delivery sequence.
With thousands of idle markets, exercise both the V11 hard boundary and save. Check that delivery
avoids enumerating the full registry, preserves first-debt order after drain and reacquisition, and
rejects nested save during a detached delivery. Verify GC of a pending market and its cached location.
Observe actual memory, condition-policy and construction probes over multiple audit periods,
including the batches after a simultaneous forced construction scan.
Exercise a ready scheduler with pending market steps. With the flush-snapshot key absent, require
delivery and no snapshot directory. With the key enabled, check both CSV/JSON pairs and their
pending-step counts across delivery. Exercise explicit one-shot capture with automatic snapshots off.
`DirectMarketObservationRuntimeTest` must cover observer report-interval handoff, caller-stack
filtering and nested exceptions followed by a non-recursive successful call. Keep these checks in
the existing gate entries; changing the owning class must not silently drop their execution.

## UI economy end-to-end matrix

The scenario matrix covers condition-only, Survey, salvage LOOT, detached Cargo, live-market,
policy mutation, affected-commodity and colonization contracts. The release gate uses real game
JARs for ordering checks and a real javaagent process for final transformer-status checks.

## Startup non-retransformable target coverage

`StartupAuditCoverageTest` derives the transformer inventory from `PrepatcherAgent.premain`
bytecode instead of maintaining a duplicate list of Cargo or market-open cases. Every exact-target
transformer must expose `TARGET`, `TARGET_CLASSES` and, where applicable,
`OPTIONAL_TARGET_CLASSES`; its complete target universe must equal the inventory consumed by the
startup loaded-class audit. LWJGL audio, presentation targets and the open-ended mod call-site observer require
explicit special policies. The test defines one already-loaded synthetic class for every declared
target and verifies rejection in the runtime loader, non-rejection when the feature target is absent,
and non-rejection of an unrelated-loader copy. Adding a transformer without an audit entry or an
explicit special policy must fail this gate.

## Java 17/27 и Faster Rendering

Run the structural suite on Java 17 and the compatibility subprocesses on an installed Java 27+ runtime. Use `COMPATIBILITY_JAVA` to select the executable and `FR_JAR` to supply the real merged Faster Rendering v1.0.8 JAR. Run both vanilla and FR-before-Prepatcher configurations.

Проверяются выбранный профиль, порядок единого pipeline, все presentation/structural targets,
отсутствие нелегальных method names, загрузка `CampaignState` и полная verification-загрузка
Local Resources.

Require `JAVA27_STANDARD` in the vanilla subprocess and `FR_AGENT_CHAIN` with the merged JAR. Check manifest-based FR detection, duplicate Prepatcher, a later agent and an orphaned FR classpath entry. Verify vanilla constant-pool repair on real and synthetic classes, including declaration/reference agreement and idempotence.

Exercise the real trade and market overview classes on Java 17, vanilla Java 27 and FR-repaired input. Check field identity and descriptor, idempotence, ASM verification and rollback after damage to the later Cargo stage.

Negative subprocesses cover a configured no-op agent, wrong order, a declaration-only repair and a corrupted method body. Require startup failure before game targets load.

Для `localResourcesTooltipSnapshot` gate требует ровно один `F_SAME` сразу после fallback label,
неизменённые locals/stack, совместные postconditions обоих Local Resources patches, idempotent
reprocessing, atomic rollback при несовпадении и успешную JVM load с `-Xverify:all` на Java 27.
Package gate дважды собирает JAR каждым build script и сравнивает hashes; внутри agent должны быть
private ASM, `META-INF/LICENSES/ASM.txt`, и не должно быть `jdk/internal/org/objectweb/asm`,
`org/objectweb/asm`, `module-info.class`, чужих manifests или signatures.

Miko install/reinstall/uninstall тестируется без FR и с объединённым `fr.jar`. Проверяются backups, rollback
при ошибке, завершающие переводы строк, отсутствие duplicate agents и legacy `AppClassLoader`,
порядок остальные agents → FR → Prepatcher → classpath и сохранение реального `%ERRORLEVEL%` в
`Miko_Rouge.bat`. Финальный игровой запуск не завершается автоматизацией: она только читает log,
а процесс завершает пользователь либо он заканчивается сам.

## Каталог повторяющихся регрессий

| Регрессия | Типичная причина | Обязательное доказательство |
|---|---|---|
| Lifecycle root | `static`, singleton, executor task или `ThreadLocal` хранит entity/plugin/location/engine | lifecycle reset очищает все значения; старое поколение собирается через `WeakReference` + `ReferenceQueue` |
| Weak-key/value cycle | `WeakHashMap<K,V>`, но `V → ... → K` или значение держит тот же campaign graph | тест хранит только map, отпускает key и требует его GC без дополнительного cache access |
| Reentrant reset | reset удаляет `ThreadLocal`, пока старый patched frame ещё исполняется и может создать новый frame | reset вызывается внутри вложенного scope; normal и exceptional unwind оставляют scratch пустым и detached |
| UI owner idle/LRU maintenance | synthetic monotonic clock, `< TTL`, `= TTL`, `> TTL`, owner touch перед limit insertion | удаляются только idle/LRU owners; identity iterator order не влияет; текущая локальная value остаётся usable; generation reset изолирует старые maps |
| Scratch/starfield high-water trimming | retained list/set растёт выше threshold и очищается caller-ом до scope exit; 64-level reentrancy; nested/exceptional scopes; synthetic grace/clock counter; campaign reset с free oversized list и in-flight old-generation lease | mutation-site hooks сохраняют peak при последующем `clear()`; concrete `ArrayList`/`HashSet` types не меняются; до grace capacity сохраняется; active frame не заменяется; после grace oversized storage заменяется, trailing inactive frames сокращаются до 4; starfield делает 0 clock reads на `add` и 1 на release; pool limit сохраняется; reset обнуляет gauges/очищает old pool, stale lease не возвращается в новое поколение; synthetic engine удерживается сильной test fixture до `reachabilityFence` |
| Scratch retained-capacity gauges | одновременно увеличить `entityList`, `hitList`, `labelCandidates`, pooled lists и retained sets; затем reset generation | list/set gauges равны сумме per-collection high-water, а не одному максимуму; `clearCampaignCaches()` немедленно публикует `ScratchGaugeSnapshot.EMPTY` |
| Forced pre-save maintenance | молодой и idle owner, незакрытый maintenance throttle | forced sweep обходит throttle, но не удаляет owner моложе TTL и не нарушает scratch grace; выполняется до market debt flush |
| Public alias semantics | pool/double buffer повторно мутирует массив, коллекцию или vector, ранее возвращённые vanilla-кодом | consumer удерживает старый return/argument; последующие frames не меняют его, если vanilla не меняла |
| Неполная idempotency | первый найденный hook даёт `ALREADY_APPLIED`, поздние sites уже не проверяются | mutation test повреждает **последний** site при сохранённом marker и требует `SKIPPED_STRUCTURAL` |
| Неверный inline fast path | guard найден по похожим `isEmpty()`/field calls, но стоит до стороннего пролога, читает другой field или обходит часть vanilla checks | data-flow связывает guard и исходную работу с теми же `this` fields; branch входит в исходную первую инструкцию или в точно заданную post-check boundary; negative tests меняют receiver, placement и порядок |
| Ложная несовместимость локализованного JAR | whole-class hash реагирует на нерелевантные строки/constant pool | все patches, включая presentation, используют локальные structural contracts; нерелевантные field/method/debug/attribute изменения не блокируют совместимую semantic surface |
| False-green verifier | успех определяется как `patched > 0`, а `UNCHANGED`/missing target допустим | exit `0` только при точном числе targets и sites; missing/unchanged/duplicate/failed дают non-zero |
| TTL correctness | до истечения TTL не проверяется дешёвый mutable input: position, order, identity, tag | мутация сразу после build сравнивается с vanilla; явно доказано допустимое окно stale-данных либо есть live validation |
| Failed-cache storm | failed build не memoize-ится и повторяет allocation/full scan каждый вызов | malformed/custom объект многократно вызывает path; build выполняется ограниченно, fallback остаётся полным |
| Encoding/platform drift | `javac` использует системную code page; PowerShell содержит bash syntax; проверка шла на другой JDK | explicit UTF-8, parser/syntax check для каждого script, полный прогон на целевом JDK 17 и ОС |
| Loader constraint violation | typed hook и target определены sibling/child classloader'ами и имеют разные копии `com.fs.*` | payload определяется через game-loader lookup; hooks, API и targets имеют identity-equal loader; wrong-loader target получает `SKIPPED_LOADER` без изменения bytes |

## Обязательные review gates

Review не считается завершённым без следующих артефактов:

1. **Root graph:** короткая схема всех долгоживущих ссылок от agent `static`/`ThreadLocal` до игровых
   объектов. Weak key не засчитывается без анализа value graph.
2. **Generation contract:** указаны begin/reset/complete boundaries, поведение старого frame после
   смены поколения и fail-closed путь до готовности новой campaign.
3. **Alias contract:** для каждого pooled mutable объекта доказано отсутствие escape. Если объект
   возвращается public API или передаётся неизвестному callback, reuse запрещён без копии/ownership API.
4. **Whole-patch postcondition:** проверяются все sites, descriptors, counts, scope hooks и marker.
   `ALREADY_APPLIED` допустим только после полной проверки сериализованного класса.
5. **Guard contract:** перечислены все runtime inputs и причина каждого structural pattern check. Disabled
   status должен быть заметен пользователю, а не только присутствовать в отдельном debug log.
6. **Fallback contract.** На некорректных входах, пользовательских реализациях и исключениях
   проверяются результат, порядок, идентичность объектов и момент исключения. Эталон для каждого
   свойства — ванилла либо явно одобренное и описанное отличие. Частые ошибки не должны вызывать
   непрерывные перестроения.
7. **Freshness contract:** для TTL указаны mutable inputs, максимальная допустимая задержка и дешёвые
   same-frame invalidators. Производительность не оправдывает незаявленное изменение семантики.
8. **Toolchain contract:** команды воспроизводимы из clean checkout, используют Java 17 и explicit
   UTF-8; Windows и POSIX entrypoints передают одинаковые arguments и exit codes.
9. **Loader contract:** перечислены loader control plane, payload, API и каждого target. До
   регистрации transformer весь payload определён loader'ом target; несовпадение identity даёт
   локальный `SKIPPED_LOADER`, а не потенциальный поздний `LinkageError`.
10. **Parent-loader exceptions:** target, который не видит game-loader runtime, не получает typed
    helper call. Для `sound.Sound` разрешена только structurally-verified inline-трансформация без
    runtime descriptor; новые исключения должны быть перечислены отдельно.

## Обязательные test gates

До merge должны пройти:

- positive structural transform и `BasicVerifier` для каждого target class;
- для presentation targets: positive transform по локальной semantic surface, owner/mask и точному
  hook inventory; unrelated class mutations продолжают применяться, relevant call/receiver/control-
  flow damage исключает повреждённую правку согласно [правилам выбора](COMPATIBILITY.md#выбор-компонентов-rc10);
- для structural patches: повторный transform с точным `ALREADY_APPLIED` без изменений bytes и без
  structural skip; для presentation plans повторный transform проверяет owner/mask/combined
  postcondition, не добавляет hooks и возвращает `null` как `ALREADY_APPLIED`;
- mutation tests: missing, duplicate, foreign marker, broken first site и broken last site; для
  inline guards отдельно меняются receiver, entry prologue, branch target и порядок исходных
  checks при сохранённом marker;
- `ScratchReceiverApplicabilityTest` запускается из `StructuralCompatibilityTest`: в
  `DynamicParticleGroup.advance(F)V` receiver единственного `List.add` заменяется с `ALOAD`
  на `ACONST_NULL`; в `Ship.advance(F)V` аналогично меняется receiver `Set.add`. Оба candidate
  должны пройти `BasicVerifier`, получить точный structural refusal из `match` и сохранить
  serialized bytes. Positive controls подтверждают read-only match исходного класса, успешные
  mutate/verify и полный already-applied state. Эти проверки обязательны под `java tools/Verify.java`.
- exact-count verifier: один missing/unchanged/duplicate target обязан завершать процесс ненулевым кодом;
- lifecycle GC: несколько load/reset generations, reentrant reset, normal/exceptional unwind и GC без
  «лечащего» обращения к cache;
- поведенческие тесты по критерию B для identity/order/duplicates/custom equality/callback exception/public
  aliases. Для одобренного отличия тест проверяет новый ожидаемый результат и сохраняет сравнение
  с ваниллой за пределами согласованного изменения.
- TTL tests с mutation непосредственно после build и на boundary истечения;
- repeated malformed/failure test, подтверждающий bounded rebuild/allocation rate;
- documentation consistency: строгий `X.Y.Z` совпадает в `mod_info.json`, agent sources и
  manifests; changelog упорядочен, текущий выпуск ссылается на свой отчёт, относительные ссылки целы,
  а `SHA256SUMS.txt` полностью покрывает поставляемое дерево и совпадает с его содержимым;
- agent JAR содержит все top-level/nested entries `com/fs/starfarer/api/StarsectorPrepatcher*`, а
  control plane не имеет typed-ссылок, которые заставят agent loader определить payload;
- проверки vanilla и объединённого FR подтверждают общий defining loader для payload, API и targets. Отдельная проверка с несовместимым loader
  оставляет bytes без изменений и публикует `SKIPPED_LOADER`;
- packaged startup использует один `StarsectorPrepatcherAgent.jar`: presentation transformer
  зарегистрирован перед structural transformer, presentation hooks входят в тот же game-loader
  payload, отдельной FFP `-javaagent` записи или второго runtime нет;
- structural test `sound.Sound` подтверждает exact inline suppression, отсутствие helper
  `INVOKESTATIC` и полную postcondition/idempotency marker;
- полный `java tools/Verify.java` на целевой Java 17; PowerShell parser check и POSIX shell syntax check;
- startup/activity smoke на чистых игровых JAR целевой платформы и поддерживаемом Java/FR-маршруте.

Численное performance-заявление делается только после этих gates и одинакового A/B-прогона. Если
какой-либо gate временно неприменим, патч остаётся experimental/disabled by default. Исключение
допустимо только по явному решению владельца релиза, при наличии отдельного kill switch и записи
причины/остаточного риска в отчёте соответствующего выпуска из [отчётов о выпусках](releases/0.19.1.md).

## Матрица запуска vanilla и Faster Rendering

После автоматической проверки с объединённым `fr.jar` перед merge/release нужно
проверить одну и ту же mod-сборку и порядок agents как минимум в двух режимах:

1. Vanilla: root `vmparams`, запуск обычного launcher.
2. Faster Rendering: `starsector-core/fr.vmparams`, запуск `starsector-core/fr.bat`.

В обоих режимах выполняются cold startup, создание новой кампании до первого campaign frame,
загрузка существующего save, открытие sector/system/Intel map, переход через hyperspace и один бой.
При включённой telemetry порядок должен быть `Telemetry` → `Prepatcher`; его можно восстановить
идемпотентным вызовом `StarsectorPrepatcher.bat install Vanilla` или
`StarsectorPrepatcher.bat install FasterRendering`.

Обязательные loader assertions для FR:

```text
StarsectorPrepatcherHooks.class.getClassLoader()
    == StarsectorPrepatcherPresentationHooks.class.getClassLoader()
    == CampaignEngine.class.getClassLoader()
    == ClassLoader.getSystemClassLoader()
```

В `prepatcher.log` должны быть успешная установка target-loader runtime и ожидаемые patch statuses.
Smoke фиксирует `APPLIED` для structural targets из обоих containers (`CampaignEngine`, `BaseTerrain`) и
`APPLIED` для нерелевантно изменённого FR target либо `SKIPPED_STRUCTURAL` при изменении owned site; его structural
statuses при этом остаются `APPLIED`. Любой `LinkageError`, `NoClassDefFoundError` payload/agent
types, `SKIPPED_LOADER`, неожиданный structural status, определение payload через agent loader
или иное незаявленное расхождение результатов vanilla/FR блокирует merge. Отдельно
сохраняются startup/mission logs: успешный главный экран не покрывает deferred hook linkage,
которое впервые происходит при генерации кампании или первом frame.

## Временно отключённые startup-патчи

`patch.loadingTextReader` и `patch.startupLogAggregation` имеют подтверждённую регрессию запуска
миссий в текущей modded-сборке. Оба переключателя установлены в `false` во всех
поставляемых профилях: default, safe, aggressive и debug. Их реализация и тестовые сценарии сохранены для
отдельной диагностики, но повторное включение в поставляемом профиле запрещено до изоляции причины,
исправления и нового startup/mission B-прогона каждого патча по отдельности.

## Structural plans для fast-forward presentation

Все 24 presentation target-класса проверяются по локальной структуре owned methods и call sites.
SHA-256 класса и содержащего JAR не участвуют в compatibility decision. Для каждого класса
фиксируются method descriptors, original/wrapper semantic sites, receiver/argument dataflow,
ожидаемые counts после validator, общий owner, global feature mask и combined postcondition.

Допустим исходный класс или полный результат ожидаемой маски. Посторонние изменения
private-методов, полей или отладочных атрибутов не мешают применению. При потере вызова,
дубликате, перемещении или нарушении требований к источнику аргумента проверить отказ
затронутого компонента. Для RC10 дополнительно проверить [сохранение независимых компонентов](#проверка-состава-планов-rc10).
Смешанное состояние, чужие хуки и ошибочная маска отклоняются целиком.

Для [обновления сенсорного контакта](COMPATIBILITY.md#presentation-и-structural-patches)
в `SensorContactIndicatorManager.advance(F)V` проверить передачу того же индикатора
и значения времени в обёртку при `amount * 2f` и при `0f`. Обе формы должны пройти
первичное и повторное распознавание. Для остальных вызовов сохраняются требования
к исходным аргументам.

`CampaignState.advance(...)` доказывает протокол `false → advance/true loop → false` через CFG и
`SourceValue`; номера JVM locals не являются контрактом. `CampaignFleet` выбирает pulse fader по
semantic region относительно sensor-range presentation, а не по порядковому номеру Fader-вызова.
Safe baseline остаётся `20` классов/`59` wrapper sites, aggressive — `24`/`71`.

### Incremental core-worlds extent index

Для `patch.coreWorldsExtentCache` обязательны:

1. structural transform фактических `CoreScript`, `CampaignEngine` и `BaseLocation` без hash
   allowlist; все три класса публикуют один patch ID, но коммитятся независимо и проверяются
   runtime capability gate;
2. idempotent second pass с owner marker и полной postcondition на каждом классе;
3. в `CoreScript`: unique `Global.getSector()` → `ASTORE` data-local proof без фиксированного slot,
   единственный terminal `Misc.computeCoreWorldsExtent()` после `RouteManager.advance(F)V`;
4. в `CampaignEngine`: source-proven `StarSystem` local, добавленный в внутренний `List`, и exact
   argument, удаляемый из внутреннего `List`; hooks стоят на единственных normal return boundaries;
5. в `BaseLocation`: exact `HashSet.add/remove/clear` над tag field и hooks на всех normal returns;
   duplicate, partial, foreign или изменённая mutation shape обязана дать fail-open;
6. runtime regression: ровно один full snapshot в steady state, O(C+B) operation bound,
   create/remove/tag events, direct mutable coordinate, direct live-tag add/remove, memory identity/
   mutation/expiry repair, fast-forward, one-shot anomaly rebuild и совпадение vanilla bounds;
7. fail-closed capability test при отсутствии одного mutation-hook status, actual-agent загрузка всех
   трёх targets и payload/FR loader inventory с `StarsectorPrepatcherCoreWorldsRuntime`;
8. weak-reachability proof для sector, memory, system list, core system и опубликованных vectors;
   lifecycle reset заменяет обе wrapper-list containers, а runtime/game classes не получают
   persistent instance fields или save schema.

## Матрица целевых сценариев

| Патч | Сценарий для A/B | Activity signal | Обязательная проверка поведения |
|---|---|---|---|
| `patch.mapRenderStuff` | `MapRenderEntityListTest`, global/system map с тысячами entities/icons и длительный render | `retainCalls`, `avoidedContainsUpperBound`, `retainKeysScanned/Removed`, `retainEqualityFallbacks`; allocation profile/GC | тот же набор и порядок иконок; custom keys сохраняют `equals/hashCode`; один scope очищает обе reusable collections на normal/exceptional exit; missing/ambiguous reconciliation или allocation site отменяет всю группу |
| `patch.labelSpatialCandidates` | global map на нескольких zoom и плотных кластерах | `labelCandidates=candidates/total` | те же решения о размещении/скрытии подписей на границах bucket и после TTL rebuild |
| `patch.mapHitTest` | Быстрые переходы между двумя целями и пустой точкой внутри квадрата 3×3 пикселя, дальний переход, перемещение цели под неподвижный курсор, изменение третьего аргумента, вложенный вызов и исключение. Проверить отдельно и вместе с `patch.intelCallbackCache`. | `MapHitTestParityTest` сравнивает исходный и изменённый байткод на модели карты. В игре проверить карту системы и гиперпространства, профиль аллокаций и GC. | На каждый вызов приходится один поиск с тем же результатом по identity, `null` или исключением, что и у игры. Список и точка изолированы по глубине и освобождаются при любом выходе. Повреждение scope или одной из замен нарушает постусловие плана. |
| `patch.intelCallbackCache` | Intel map locations и plugins разных модов | `mapLocationHits/Misses` | callback return/`null`/exception fallback; допустима только заявленная TTL-видимость изменений |
| `patch.intelEntityIndex` | многократное обновление Intel icons | `intelIndexHits`, `intelIndexBuilds` | identity, а не `equals`; удаление/замена plugin становится видимой после rebuild |
| `patch.intelReconciliation` | добавление, обновление и удаление Intel rows/icons при большом missing-list | dedicated counters или CPU profile EventsPanel | direct candidate lookup совпадает с vanilla scan; custom equality/duplicates сохраняют тот же missing set; повреждение любого site/scope отменяет всю группу |
| `patch.intelArrowRendering` | Intel map с большим числом стрелок и plugins разных модов | `arrowHits/Misses`; allocation profile `Vector2f` | callback return/`null`/exception fallback; координаты/углы совпадают; vectors не утекают; повреждение callback/allocation/scope отменяет всю группу |
| `patch.systemNebulaCache` | повторно открыть system/global map, затем сменить систему | `nebulaHits`, `nebulaMisses` | synthetic entities каждый раз новые; metadata актуальны после invalidation |
| `patch.sampleCacheClearThrottle` | быстро закрывать/открывать hyperspace map | `sampleClearSkips` | после фактического clear и истечения interval terrain samples корректны |
| `patch.gridLineCap` | огромный сектор на min/max zoom | `Map grid LOD: ... spacing=...` | координаты и hit tests неизменны; меняется только плотность grid, без gaps/мерцания |
| internal `campaignCacheLifecycle` | load → map/Intel/route → reload/reset, несколько поколений | `campaignCacheResets`; GC harness/heap roots | после reset caches пусты, старые engine собираются; до lifecycle-ready используется vanilla fallback |
| `patch.campaignListenerThrottle` | закрытая карта, создание/удаление системы и custom list mutation | `campaignListenerRuns`, `campaignListenerSkips` | repositories получают listener сразу при обычном изменении и не позже audit при прямой мутации |
| `patch.entityLookupIndexRepair` | load where a mod calls `getEntityById()` before XStream attaches star systems; repeated campaign advances; second loaded engine | patch status; exact ASM control-flow and field postconditions; idempotency and partial-state rejection | the first post-load listener restoration is followed by exactly one vanilla map rebuild; later ticks do not rebuild; the transient bit re-arms on the next load; listener-throttle enabled/disabled compositions both verify |
| `patch.fleetSensorSelection` | одинаковые и смешанные сенсоры, ±0, NaN, граничные ранги, маски presentation | время двух выборок и биты сумм | совпадают обе суммы, повторная трансформация сохраняет оба вызова |
| `patch.fleetEncounterGeometry` | пары без цели, цель в обе стороны, бой, станция, переопределённый геттер, обычный и быстрый ход | вызовы геометрии, события у границы дистанции | совпадают порядок и результат событий, сохраняются снимки и presentation |
| `patch.orbitProjectionCache` | неподвижный и движущийся объект, новый центр и радиус, смена коэффициентов, повторный вход, загрузка сохранения | координаты, вызовы геттеров, время кадра и аллокации в гиперпространстве | проекция и интерполяция сохраняются, кэш не попадает в сохранение, после загрузки первый расчёт корректен |
| `patch.tooltipDistanceCull` | игрок, точки прыжка, скрытые и далёкие объекты, обе ветви выбора, равенство и NaN | победитель и порядок обращений к объектам, время поиска | при стабильных геттерах выбор сохранён, дальние объекты пропускают дорогие проверки |
| `patch.staticSensorContacts` | все сочетания с `patch.fastForwardSensorIndicators`, подклассы, смена локации и профиля, открытие, последний контакт, Бездна | таймеры, обе команды проявления, события открытия и XP, видимость и время кадра | сокращение только для подходящих объектов, исходная обработка открытий и контактов, индикаторы проявляются |
| `patch.distantIdleContacts` | `DistantIdleContactsTest`, с обёртками презентации и без них, выбор, открытие, активный контакт, обратный ход, дистанция 6000 | оба таймера, видимость, выделение, обновление памяти и скриптов | пропуск только при полном проявлении и бездействии выделения, сохранён вход в блок памяти |
| `patch.distantPointUpdates` | `DistantPointUpdatesTest`, оба режима снимка, пауза и смена локации внутри прохода, пересечение порога, облака, вложенные вызовы | индикаторы, освещение, восстановление локации, очистка и предел ёмкости буфера | активные индикаторы, паузные вызовы и рельеф обновляются, метки не переходят в следующий снимок |
| `patch.hyperspacePointGroups` | переход с паузой, смена состава без изменения размера, движение источника и якоря, камера, новая задача, срок памяти, загрузка | оба снимка, положение выхода, доступность перехода, частота проекций | перестройка сразу обновляет координаты, видимая точка просыпается, новая работа не получает долг, состояние уходит со сменой кампании |
| `patch.hyperspaceCursorRadar` | выбор цели и значки при движении, масштабировании, телепортации точки, замене элемента и открытии карты | выбор курсора, сохранённые ключи, порядок, число запросов до обновления | стабильный результат в пределах выборки, полная карта без фильтра, при телепортации максимум 11 пропущенных проверок |
| `patch.remoteAsteroidSleep` | удалённая система, прибытие игрока, скрипт, подкласс, смена орбиты, истечение памяти | поворот, движение, сроки, индикатор до и после входа | в удалённой системе допускается пропуск визуальной части, активные задачи и память работают, текущая система не меняется |
| `patch.systemAnchorMotion` | `SystemAnchorMotionTest`, перенос системы, чужая цель орбиты, подкласс токена, движение, исключение | координаты и вызовы орбиты по шагам | штатный якорь следует за системой без задержки, пользовательская орбита сохраняет вызов |
| `patch.marketIteration` | `MarketIterationTest`, повторный вход, изменение коллекции, исключения плагина, восемь планов с обходами | маска, порядок, время и получатель четырёх обходов | условия и отрасли завершают свой снимок, живые итераторы сохраняют реакцию на изменения, без снимков компонент выключен |
| `patch.abyssLayerDepth` | `AbyssLayerDepthTest`, слои, вложенное рисование, смена игрока, исключение, модовый расчёт глубины | вызовы расчёта и цвет тайлов | первая выборка каждого слоя и игрока вызывает виртуальный метод, после исключения внешний контекст восстановлен |
| `patch.distantPointSleep` | `DistantPointSleepTest`, камера, приближение, открытие, новые скрипты, сроки памяти, сохранение и загрузка | вызовы движения, орбиты, освещения, индикаторов, шаг после пробуждения | пропуск только для дальних точек без работы вне кадра, без переноса времени на новые задачи |
| `patch.contrailVectorReuse` | `ContrailVectorReuseTest`, пустые и длинные следы, вложенная отрисовка, повторная трансформация | аргументы рисования, затухание, выделения на вызов | независимые векторы, те же вершины и порядок, отказ при изменении потребителя |
| `patch.distantOrbitCadence` | `DistantOrbitCadenceTest`, все сочетания с кэшем, подвижный центр, границы радиуса, приближение, сохранение и загрузка | шаги и время между пересчётами, ошибка координат, поведение навигации | до 15 пропущенных шагов, первая ближняя позиция совпадает с текущей проекцией, счётчик не сериализуется |
| `patch.fractureJumpAvailability` | пустая область, раннее и позднее совпадение, подвижные колодцы, порог, NaN, подкласс | результат `isUsable()`, чтения геттеров, время полного промаха и плотного случая | тот же признак доступности, нет чтений после первого совпадения у штатной способности, сохранён виртуальный вызов у подкласса |
| `patch.tacticalJumpCandidates` | прямое изменение направлений, равные расстояния, NaN, запрет прыжка, корона | порядок флагов, выбранные объекты и команды ИИ | идентичный выбор в текущем вызове, без ожидания индекса |
| `patch.marketShareAdjustment` | равные остатки, NaN и меняющиеся геттеры, базовая экономика и наследник AoTD | трасса чтений, порядок обоих списков, биты долей | совпадают значения и исключения, повреждённые компараторы отклоняются |
| `patch.campaignSnapshotReuse` | campaign advance в hyperspace/системах, paused/reentrant/throwing callbacks | JFR allocation stacks; counts пяти snapshot hooks | тот же point-in-time набор и порядок; no escape; все exits обнуляют campaign refs |
| `patch.entityScriptSnapshotReuse` | scripts добавляют/удаляют scripts и бросают exception | JFR allocation stacks; отсутствие scratch hooks на empty path | guard читает ровно `this.scripts` и входит перед исходным snapshot без обхода стороннего пролога; non-empty snapshot/order/call count остаются vanilla |
| `patch.coreWorldsExtentCache` | 2500+ systems, few core systems; create/remove, API/direct tag edits, mutable coordinates, 1×/fast-forward, memory mutation/expiry, campaign reload | `coreWorldsSystemScans/SystemsVisited/CoreSystemChecks/MembershipAuditChecks/Sweeps/MembershipChanges/SystemAddEvents/SystemRemoveEvents/TagEvents/RebuildRequests/CapabilityFallbacks/FastForwardSkips/UnchangedSkips/Publishes/IntegrityRepairs/EventFailures/Fallbacks`; JFR path + weak-reachability | после первого/recovery snapshot нет повторного `getStarSystems()` в steady state; работа ≤ O(C+B), bounds/order совпадают с vanilla; API events immediate, direct addition bounded by audit, direct removal/location immediate on validation; incomplete hooks fail closed; static state не удерживает campaign objects |
| `patch.emptyMemoryAdvanceFastPath` | тысячи пустых `Memory` плюс expire/require entries | CPU/allocation stacks; отсутствие двух retired iterator hooks | guard после restoration/pause читает `this.expire` + `this.require`; conversion, expiration/require cleanup/order на непустом пути совпадают с vanilla |
| `patch.routeJumpPointIndex` | маршруты внутри/между системами, wormholes и одинаковые anchors | route index hits/builds/fallbacks | destination, distance и tie-break совпадают; malformed/custom getter использует полный список |
| `patch.strategicJumpDestinationFirst` | system→hyperspace, hyperspace→system, system A→B, null target; 0/1/multiple accepted destinations | hostile-market call location/count and campaign frame tails | выбранный candidate и early-return совпадают; 0 scans для rejected jump points и ровно 1 для accepted jump point |
| `patch.strategicJumpDestinationIndex` | cold lookup в arbitrary small/large location; exact target+fallback union; negative miss; point add/clear/remove, retarget, source add/remove, direct mutable edit, malformed getter, generation reset, capacity pressure и missing capability surface | `strategicJumpIndex*` admissions/deferred/deferred-plan/build/work/audit/retry-heap/queue/phase/oldest-age/full-maintenance/overrun/failure/eviction counters; ASM source+expiry+four topology surfaces; JFR post-load frame tails | lookup не читает destinations и не строит index; один maintenance ≤ `indexMaxWorkUnits`, полный lock+selection+queue+LRU+cleanup time вычитается из wall-clock bucket, overrun ограничен одной неделимой unit; retry/audit selection не сканирует LRU; `BUILDING`/`REFRESHING` не вытесняются capacity pressure; нет location type/size admission branch; non-READY не возвращает full list и сохраняет expired plan; READY subset сохраняет outer identity order/dedup; miss пустой; point delta не запускает full build; failures имеют один heap entry и cooldown; destination-first postcondition остаётся валидной |
| `patch.economyLocationCache` | ускорение времени в секторе с большим числом markets | `economyLocationChecks/Dirty/Skips` + JFR | explicit dirty rebuild same-frame; add/remove/reorder/move/id сразу меняет fingerprint; reset очищает state |
| `patch.marketScheduler` | ×1/×4/×10/×100 constant-step batches; mixed raw-float RLE runs; run-limit overflow; nested market context; all [scheduler registration bits](PATCHES.md#единый-market-scheduler) and missing-registration negatives; MilitaryBase/LionsGuardHQ/RecentUnrest wrappers; JAR-wide construction-mutator inventory; exact real-fork `AoTDConstructionSite.setAssignedWonder` wrapper plus future changed fixture; dirty/safety/forced construction scans; queue/building/upgrading/multiple/probe-failure reasons; bounded per-reason diagnostic CSV; coalesced/exact save and callback-failure policy; two periodic + six core event sources; observer-only class containing direct Market.advance | tick/batch/source counters; pending steps/runs gauges and high-water; capability mask; coalesced/context/replay counters; construction reason gauges, scan/transition/cost counters, `logs/market-construction-diagnostics/session-*/samples.csv`; CSV risk report; ASM/actual-agent | `MarketSchedulerRuntimeTest` verifies identity lookups, weak-key cleanup, nested depth reuse and reset on underflow. The scheduler remains synchronous if any semantic wrapper/barrier is absent; exact step order is available inside local wrappers; no averaging at run limit; steady state does not scan all industries per input; reasons distinguish queue/building/upgrading/uncertain states; diagnostic cap applies independently per category and retains no game objects; time does not cross mutation boundary; begun failing save callbacks are not replayed; observer-only mode returns original bytes; global intercomponent/RNG equivalence remains explicitly unproven |
| `patch.aotdEconomyRestoreCoordination` | real RC9 `CoreLifecyclePluginImpl.econPostSaveRestore()V`; altered call count/order/tail/exception-region fixtures; repeated transform; disabled switch; missing, throwing and linkage-failing V11 listener | patch status; unique hook immediately before sole `RETURN`; restore signal/completion/failure counters; negotiated bit 10; ASM/actual-agent | hook occurs after all restore/reapply calls, performs no market scan, and never lets callback failure escape; structural or linkage failure removes only restore coordination |
| `patch.campaignCargoNoGlobalEconomyStep` | detached Cargo in hyperspace/system under exact vanilla, economy subclasses and registered AoTD; real station/planet Cargo; unrelated `tripleStep`; changed cargo/Economy bytecode; dispatcher accept/reject/throw and missing capability | cargo transformer status; final `Economy.tripleStep/getEconomy` contract; vanilla skip, AoTD explicit-dispatch and original-call fallback counters; JFR absence of global work only on accepted paths | only the proven `fake_market` CARGO branch is eligible; exact vanilla skips all three steps and the registered fork dispatches a synthetic intent; no wrapper context exists; rejection/error/subclass/replacement retains the original virtual global call |
| `patch.lootTransferNoGlobalEconomyStep` | vanilla/AoTD ruins and generic salvage `showLoot`; exact `LOOT` mode with generated `CargoData`; altered mode/cargo-type fixtures; dispatcher accept/reject/throw; unknown synthetic modes and replacement economies | `lootTransferVanillaStepsSkipped`, AoTD explicit-dispatch and global-fallback counters; original virtual call inventory; JFR absence of all-market work only after accepted dispatch | only the proven `fake_market + LOOT + CargoData` branch is eligible and loot is generated first; exact vanilla skips, the registered fork dispatches, and every rejected/unknown path executes the original global call without a ThreadLocal handoff |
| `patch.planetConditionMarketOpenNoGlobalEconomyStep` | open/reopen an uninhabited condition-only planet in exact vanilla and registered AoTD; live colony/station; accidental economy member; economy subclasses; dispatcher failure; survey and real colonization | market-open transformer status; vanilla/AoTD accepted/fallback counters; original `nextStep` inventory; JFR absence of global work only on accepted paths | only the initial step for a non-economy `planetConditionMarketOnly` market is skipped; ability/listener callbacks and `currentlyOpenMarket` publication remain; live/unknown/rejected paths fall back; `addMarket + tripleStep` during colonization is untouched |
| `patch.vanillaMarketOpenLocalization` | open/reopen a live colony/station under exact vanilla and registered AoTD; immediately enter Cargo with no token, a mismatched token, cold data or replaced warm data; dirty local scheduler debt; intervening mutation; class/loader drift; dispatcher false/error | vanilla Economy/Reach contract properties; call-site guard and original-call inventory; vanilla token plus AoTD dispatcher/localized/fallback counters; ASM/actual-agent smoke; JFR | exact vanilla uses the proven local path and coalesces only an unchanged immediate Cargo call, reads no commodities on token miss and leaves cold market data uninitialized; the registered fork receives classified market-open/Cargo intents; every barrier/capability/identity/dispatch failure executes the original virtual global step |
| `patch.uiMarketMutationRefresh` | exact policy setter/helper, trade, free-port and five industry branches including shutdown with stale and reentrant state; retarget a verifiable trade guard past the price update; partial dialog/panel application; changed/missing/duplicate fixtures; commodity-constructor drift; same/different market/thread/epochs; AoTD dispatch accept/reject/throw; `GLOBAL_TOPOLOGY` and missing barrier/capability; throwing transaction `getMarket/getBought/getSold`, Cargo `getStacksCopy`, stack getters, pre/post snapshots and pre/post-commit diagnostic faults | per-surface inventory; trade guard plus preserved original `doubleStep`; Throwable-region coverage of all proof reads; internal one-shot reason/scope/affected-ID context and sticky batch poison; sorted/deduplicated IDs; original mutation/step call counts and exception identity; industry atomic readiness; vanilla filtered rebuild counters; AoTD dispatcher/global-fallback paths; committed-boolean probes; real-fork/future-override gates | both shutdown paths keep one global tripleStep without local dispatch, even with unchanged maxima; trade and composed Cargo reject continuation drift; only proven mutations localize and only changed IDs rebuild; the guard never owns fallback; every pre-commit read/diagnostic/dispatcher failure returns `false` and executes the original virtual global call exactly once, while fork or Prepatcher diagnostic failure after semantic commit is contained and leaves the boolean `true` with zero original calls; original setters/mutators execute once outside instrumentation catches; a failed pre/post read cannot be erased by a later successful mutation in the batch; the registered fork consumes/clears context once and subclass fallback cannot retain it; global topology, failed preparation, partial group, admin/queue/custom callers, incompatible bridge and structural drift preserve the original path |
| `patch.commandTabNoGlobalEconomyStep` | load exact Command/Colonies constructor; open the tab repeatedly; mutate terminal call/descriptor/return anchor fixtures; process already-patched bytes | per-class status property, raw/patched `tripleStep` count, ownership marker, ASM verifier and actual-javaagent class-load smoke | exact constructor loses only its unique terminal global chain; all other instructions remain ordered; disabled/mismatched/already-owned cases are isolated and deterministic |
| `patch.commodityDetailNoGlobalEconomyStep` | open current commodity detail for legal/illegal commodities; structurally test V2 and legacy independently; mutate first post-step local/load anchor; repeated transform | separate V2/legacy status properties, raw/patched call inventory, marker/idempotency and ASM verifier | both exact constructors retain market/faction initialization and lose only the global chain; a changed/dormant legacy class cannot suppress the current V2 patch, and vice versa |
| `patch.marketDefensesNoGlobalEconomyStep` | vanilla market plus real Nexerelin 0.12.1d `ExerelinCore.jar`; market with/without station, interaction fleet and disrupted defenses; child mod loader plus bootstrap/unrelated-loader rejection; mutate market-null branch/join, captured-state ordering and future Nex superclass; repeated transform | separate vanilla/Nex status properties, call-order indices for interaction/station/state versus `tripleStep`, raw/patched call inventory, marker/idempotency, ASM verifier and actual-javaagent child-loader load | each owner-local global call is removed only when all defense inputs are proven captured before it; local option/fleet/station and Nex invasion/responder logic remains byte-for-byte; absent Nex, changed shape or loader mismatch retains the original call without modifying `ExerelinCore.jar` |
| `patch.directMarketObservation` | mod classes в system/child loaders: real temporary `mod_info.json`, observation enabled and scheduler-sync-only, executed and never-executed call sites, ARG/CONST/derived amount, exception, reflection/MethodHandle, known planet engine path, two report intervals и validation smoke | `call-sites.csv`, `observations.csv`, `stacks.csv`, `unknown-stacks.csv`, `summary.csv`, `session.json`, `prepatcher.log`; explicit `mod_id`, `mod_name`, `mod_directory`, `jar_name`, `source`; JFR overhead A/B | wrapper installs whenever observation or scheduler requires it; call multiplicity/thread/exception сохраняются; without debt amount is exact, with scheduler debt callback gets `pending + direct`; manifest exists before first execution when observer is active; mod identity comes from owning `mod_info.json` rather than manual source-path parsing; metadata v1 remains readable; unknown budget renews per interval; observer failure does not suppress original call |
| internal `economyAdvancePlan` | все 7 непустых комбинаций persistent/location/scheduler; повреждённый location region; unowned split state; damaged scheduler hook; повторная обработка и mask mismatch | patch status `economyAdvancePlan`, ownership marker, private feature-mask field, exact persistent/location/scheduler hook counts, scheduler registration, ASM verifier | один commit и один marker; location hook согласован с наличием persistent state; disabled components остаются vanilla; отказ одного компонента не оставляет другие; legacy split markers не принимаются; полный candidate idempotent только при той же mask |
| internal `marketAdvancePlan` | все 23 допустимых непустых сочетания снимков, товаров, наблюдения, планировщика и обходов, повреждённый цикл товаров, чужое состояние, отсутствие регистрации, повреждение хука, смена маски | статус, маркер, маска, число вызовов компонентов, ASM | повреждение общей структуры отклоняет весь план, недоступные обходы не мешают снимкам, старые отдельные маркеры отклоняются, повтор разрешён при той же маске |
| internal `saveMethodPlan` + ordered `saveOutputBufferDedup` | шесть сочетаний (без обоих патчей, buffer-only, maintenance-only, maintenance+buffer, scheduler+maintenance, all) с записью Zstandard и без неё, barrier masks `1`/`3`; повреждённая 1 MiB allocation; malformed maintenance prefix; unowned barrier/dedup states; damaged flush hook; повторная обработка и barrier-mask mismatch | отдельные patch statuses/ownership markers; `smo$saveMethodPlanMask`; exact maintenance/flush/registration/buffer counts; ASM verifier и earlier-postcondition revalidation | maintenance+flush коммитятся одним correctness-critical barrier; scheduler barrier остаётся первой save-инструкцией; dedup применяется после barrier; несовместимый buffer pattern пропускает только `saveOutputBufferDedup` и не удаляет scheduler capability; malformed barrier не регистрирует capability, но не блокирует независимый dedup; legacy scheduler markers не принимаются |
| `patch.economyPersistentSnapshots` | 1000+ markets, неизменные структуры, nested callbacks, backing-list replacement и прямые live-list edits | aggregate `economyPersistent*`; split `economyMarketPersistent*`, `marketConditionPersistent*`, `marketIndustryPersistent*`; `economyLocationEpochHits/Audits/SequenceMismatches` + JFR | API mutator и source replacement инвалидируют немедленно; unchanged owner-local audit не перепубликует fingerprint и не использует global map; direct edit виден не позже audit; RandomAccess/iterator identity order совпадает; старый snapshot не мутируется; load/clone/reset не сохраняют state; removed scratch hooks отсутствуют, paused-condition copy остаётся vanilla |
| `patch.localResourcesNoColdMarketData` | warm/cold vanilla; exact AoTD committed raw units around conversion threshold; illegal demand/supply matrix; wrong AoTD market-data type; foreign/future subclasses; repeated tooltip/paused economy | `localResourcesColdAvoided/AoTDColdAvoided/WarmReads/PeekFallbacks`; constructor/materialization probes; exact real-fork and future-contract fixtures; ASM/actual-class-load verifier | warm result equals raw; cold call performs no `CommodityMarketData`/AoTD supply-demand materialization; AoTD uses its exact conversion script, including positive raw -> zero converted edge; unavailable/changed contract calls preserved raw path; the getter pair applies atomically; no optional loader root |
| `patch.localResourcesTooltipSnapshot` | vanilla, exact Nex, AoTD and AoTD×Nex tooltips; equal limits; meta/non-econ/illegal/zero rows; 50/100/300 commodities; unknown subclass | per-commodity virtual-call counter, comparator getter counter, golden row order/text, allocation profile and weak-reference release | one limit calculation per commodity, zero economic getter calls from comparator, stable raw-limit order and identical display multiplier/filtering; unknown subclass raw fallback; no retained market/commodity roots |
| `patch.economyGroupIndex` | exact vanilla and `AoTDReachEconomy`; order/mutable-copy/unknown key; add/remove/set-group; source replacement/size change; direct group/list mutation and timed audit; campaign reset/owner GC; current exact-JAR one-super-call `addMarket` audit | `economyGroupIndexBuilds/Hits/Fallbacks/Audits/AuditMismatches`; real-fork bytecode contract; actual-agent inherited-wrapper/remove-release smoke; weak-reference and bounded-cardinality tests | lookup returns fresh ordered list; steady request O(group size), rebuild O(markets); unknown keys do not grow state; incomplete two-class capability or future critical AoTD read override fails raw; changed/bypassed mutator is detected by source validation or bounded audit rather than assumed to invalidate immediately; remove/rebuild clears arrays; transient owner-local cycle and `ClassValue` do not retain campaign or mod loader |
| `patch.commodityEventModDirtyCache` | 1000+ markets в обычной кампании, затем торговое событие и истечение trade mod | JFR `reapplyEventMod`/`HashMap.remove`; structural field/control-flow checks | первый zero-вызов после load удаляет `eMod`, следующие zero-вызовы пропускают remove; nonzero сохраняет порядок remove -> calculate -> add, transient flag очищается до него; моды не должны напрямую использовать private key `eMod` |
| `patch.commodityTemporalFastPath` | 1000+ markets: stable commodities, API mutations, temporary expiry, retained `getMods()` map, reorder/add/remove commodity и shared/subclass stats | sampled `commodityTemporalMarkets/Entries/Active/InactiveSkips`; exact dirty/exposure/audit/rebuild/fallback counters; JFR `Market.advance`; actual-javaagent smoke | stable entry покидает active list; API mutation будит к следующему market tick; порядок live list сохраняется; expiry/reapply выполняются; shared/subclass/foreign state идёт vanilla; direct mutation обнаруживается не позже audit; owner/role/state не входят в save |
| `patch.tempModExpiryScheduler` | 1000+ markets, tied/nearby/ULP durations, add/refresh/remove/has/getMods/save, live-map mutation и subclass owner | `tempModInitialSweeps/ExpirySweeps/SyncSweeps/ScheduleRebuilds/ModsScanned/ExternalExposures/SubclassFallbacks/FailureFallbacks` + JFR + child-JVM actual-agent/XStream smoke | current minimum использует repeated float countdown; нет aggregate deadline comparison; one-pass materialize/removal/rebuild; add/remove/getMods/save синхронизируют; `hasMod` не sweep; exposure/subclass/anomaly идут retained vanilla; transient fields не входят в save |
| `patch.marketNoOpCallbacks` | тысячи inherited vanilla/BaseIndustry subclasses: dormant, building, disrupted, direct disruption-memory edit и custom overrides | JFR `BaseIndustry.advance`; structural retained-body/wake checks; isolated actual-agent audit=2 smoke; callback counters в fixture | dormant inherited call skips between audits; building/setDisrupted wake same call; custom `advance/isDisrupted/getDisruptedKey` full cadence; condition callbacks untouched; state transient |
| `patch.commRelaySystemIndex` | `CommRelaySystemIndexTest`, 1000+ систем, работающие и отключённые ретрансляторы, замена списка, слота, тега и кампании, нулевой TTL | попадания, перестроения, число проверенных систем, повторные сканирования тегов, дальность и ничьи | размер и крайние системы проверяются каждый запрос, остальные координаты и идентичность систем по TTL, новые совпадения в гиперпространстве видны максимум через 250 мс, потеря тега видна сразу, порядок и RNG сохранены |
| `patch.shipAdvanceScratch` | бой 100–300 ships/fighters с modded listeners/commands | scratch counts + allocation profile | listener snapshot fresh; order, multiplicity, callback count и nested reentrancy совпадают |
| `patch.particleCleanup` | particle-heavy эффект с массовым expiry | group/expiry/linear-removal counts or proven `NOT_NEEDED` | vanilla keeps advance-before-cleanup and stable survivors; an already optimized FR body and its native ordering remain unchanged |
| `patch.loadingTextReader` | **known-disabled:** изолированный startup/mission прогон больших JSON/CSV с CRLF, UTF-8 boundary и ошибками чтения | allocation profile + loading/save runtime suite + mission smoke | текст, normalization, close и exception timing совпадают с vanilla; до доказательства переключатель остаётся `false` во всех профилях |
| `patch.startupLogAggregation` | **known-disabled:** изолированный cold startup/mission прогон большой mod-сборки | число INFO/WARN/ERROR до и после + mission smoke | уменьшаются только целевые repetitive INFO; работа loaders и WARN/ERROR сохраняются; до доказательства переключатель остаётся `false` во всех профилях |
| `patch.rulesLiteralParser` | загрузка большого rules.csv и randomized differential corpus | parser call/CPU profile + differential suite | split/replace semantics совпадают для delimiters, пустых fields и Unicode |
| `patch.saveLoadProgressThrottle` | сохранение и загрузка большого save | progress redraw count/interval | первый, финальный и forced update сохраняются; progress монотонен |
| `patch.saveOutputBufferDedup` | повторное save/load одного состояния; altered/absent 1 MiB outer allocation при включённом scheduler barrier | allocation profile output buffers; отдельные `saveMethodPlan`/`saveOutputBufferDedup` statuses | байты save, close/flush chain и exception behavior не меняются; structural skip dedup не откатывает maintenance/flush/registration |
| `patch.fastForwardPresentation` | structural target inventory, fast-forward off/on, master switch off | per-target `APPLIED`/`ALREADY_APPLIED` и structural/loader statuses; owner/mask gauges | full simulation выполняется на каждом substep; master off не меняет ни один target; unrelated class changes применяются, relevant surface damage fail-open |
| `patch.fastForwardFrameMarker` | outer frames с 1/N steps, ранний/поздний flag/step mismatch и exceptional exit | `frames`, `substeps`, `flagMismatches` + hook harness | final-only cadence только при согласованном marker; mismatch прекращает дальнейшее coalescing без state leak в следующий frame; ранние пропуски не replay'ятся |
| `patch.fastForwardActionIndicators` | action indicators при 1× и fast-forward N× | `skippedAction` + target call counter | safe/default/aggressive/debug: один финальный visual call вместо N; disabled даёт N; ранний/поздний mismatch проверяет documented latch; realtime/simulation amount проверяется отдельно |
| `patch.fastForwardLocationVisuals` | system/hyperspace background, light fader и particle group | `skippedLocation` + visual capture/call counters | safe/default/aggressive/debug: final state без пропажи объектов; 1× parity, marker fallback и оба visual-time режима |
| `patch.fastForwardFloatingText` | floating text в normal и paused entity paths | `skippedText` + lifetime/position capture | safe/default/aggressive/debug: один финальный update; текст, появившийся/удалённый на boundary, корректен; disabled/mismatch сохраняет vanilla cadence |
| `patch.fastForwardFleetView` | несколько fleets, zoom/selection и fast-forward transition | `skippedFleet` + `CampaignFleetView.advance` counter | safe/default/aggressive/debug: финальный view совпадает, промежуточный state не протекает; 1× и fallback полностью vanilla |
| `patch.fastForwardFleetPresentation` | ability layers, view clear, sensor range и pulse fader | `skippedFleet` + отдельные call-site counters | safe/default/aggressive/debug: каждый exact site вызывается один раз на финальном step; selection/ability state не stale после окончания fast-forward |
| `patch.fastForwardSensorIndicators` | selection и contact indicators, включая lazy obfuscated bridge | `skippedEntityUi`, `skippedSensor` + bridge resolution smoke | safe/default/aggressive/debug: final indicator state совпадает; bridge/linkage работает в vanilla/FR game loader; после mismatch original calls больше не подавляются |
| `patch.fastForwardCelestialVisuals` | planets и jump-point ring/corona animations | `skippedCelestial` + capture/call counters | safe/default/aggressive/debug: geometry/final state корректны; nonlinear difference режима `simulation` зафиксирована и не влияет на campaign state |
| `patch.fastForwardAuroraAnimation` | corona/magnetic/anomaly terrain aurora при N substeps | `skippedAurora` + renderer counter/capture | safe/default/aggressive/debug: один финальный renderer update; terrain mechanics продолжают каждый substep; повреждённая local semantic surface остаётся vanilla |
| `patch.fastForwardContinuousSound` | terrain/ability/slipstream/gate loops, filters и music suppression | `skippedSound` + audio API call counters | safe/default/aggressive/debug: финальный loop/filter state слышим без dropout; 1×/disabled сохраняют multiplicity; mismatch прекращает дальнейшее подавление и сохраняет exception behavior |
| `patch.fastForwardGateJitter` | active/dormant gates, fader/warp/jitter transitions | `skippedGate`, `skippedJitter` + visual capture | safe/default/aggressive/debug: gate final state корректен; jitter seed меняется один раз только в подтверждённом N-step frame |
| `patch.fastForwardGlobalAnimations` | broad global animations в длительном fast-forward | `skippedAnimations` + animation callback/lifetime counters | **default/aggressive/debug; false в safe:** записать изменённую callback cadence и исключить зависимость mechanics/mod callbacks; проверить jumps в обоих visual-time режимах |
| `patch.fastForwardSensorFaders` | sensor visibility/fade-in/fade-out/despawn boundaries | `skippedSensor` + frame-by-frame capture | **default/aggressive/debug; false в safe:** visibility и despawn timing приемлемы; нет исчезновения/зависания; disabled возвращает exact vanilla cadence |
| `patch.fastForwardSlipstreamParticles` | вход/выход из slipstream и длительный fast-forward | `skippedSlipstream` + particle counts/lifetime/RNG capture | **default/aggressive/debug; false в safe:** документируются density/lifetime/RNG differences; mechanics/sound независимы; no orphan/stale particles после transition |
| `patch.fastForwardParticleEmitters` | gate, mote, coronal tap и Zig emitters на разных N | `skippedEmitters` + spawn/interval/RNG counters | **default/aggressive/debug; false в safe:** emission count/timing и RNG difference визуально приняты; interval не теряет state, disabled полностью vanilla, mismatch прекращает дальнейшее подавление |
| `patch.hyperspaceViewportBounds` | hyperspace на широком/высоком viewport, нескольких zoom и non-square terrain grids | atomic offline site count, partial-state rejection + visual/boundary capture | `xEnd` использует width, `yEnd` height и inner dimension; при несовпадении любого coupled site не меняется ни один |
| `patch.skipNoOpTerrainLayer` | полёт через обычный hyperspace и storms | target status + render/GPU profile | пропускается только `TERRAIN_9`; отсутствие его `preRender`/GL sequence визуально принято |
| `patch.terrainRandomReuse` | длительный terrain render с фиксированным состоянием | JFR allocations `Random`; отсутствие `LongAdder`/clock в tile stack; накопительный `pooledRandomApprox`; exact site counts | seed/draw sequence и итоговая геометрия совпадают; counter монотонен, включает live pending tails и остаётся approximate только из-за concurrent snapshot/weak pool lifecycle |
| `patch.automatonBufferReuse` | несколько rollover, два engine-internal reads, удержание public `getCells()`, unpatched owner и subclass owner | накопительные `automatonAlloc`, `automatonReuse`, `automatonInternalReads` + automaton regression | direct internal read разрешён только exact vanilla owner с подтверждённым reuse patch; public/subclass/unconfirmed fallback вызывает virtual getter; retained alias не меняется; reused buffer zeroed |
| `patch.starfieldCleanupBuffers` | длительный hyperspace flight с массовым parallax expiry | cleanup-list allocations | двухфазный cleanup, survivor set/order и exceptional behavior совпадают |
| `patch.starfieldLinearRemoval` | starfield выше/ниже removal threshold, duplicates/custom equality | removal CPU/counts | stable order и equality-aware fallback совпадают с исходным `removeAll` |


| `patch.marketShareLinearAggregation` | large economy, many owner factions, player-owned markets under foreign factions, equal-but-not-identical faction keys; real AoTD fork class; synthetic future critical override | target method CPU/allocation profile; `getMarkets()`/export-share operation counts; AoTD eligibility declaration audit; disposable child-loader GC; punitive/economy-tick frame tail | result values, identity/equality behavior, insertion order, zero entries, mutability and fresh-map behavior match raw vanilla; exact vanilla and current owned AoTD fork are linear; unknown/overriding subclass uses preserved raw body; ClassValue does not retain mod loader or campaign roots |
| `patch.marketShareDataPutElision` | repeated `getMarketShareData()` for new and existing markets | `LinkedHashMap.put` count and target status | first miss creates/inserts once; later hits return the same value without put; map contents/order unchanged; composition with linear wrapper remains valid |
| `patch.punitivePlayerShareLocalCache` | vanilla/AoTD competitive/free-port checks, repeated loop iterations, absent player owner key, custom API implementation, future AoTD critical override | helper/direct-call counts, one local `IdentityHashMap` allocation, runtime eligibility result, target status, allocated bytes | reasons/weights/order unchanged; identity lookup avoids equal-key aliasing; current owned AoTD fork and vanilla coalesce; custom/overriding implementation keeps original call multiplicity; no fields/static maps/ThreadLocal retention; disabled vanilla flag does not affect Nex target |
| `patch.nexPunitivePlayerShareLocalCache` | supported Nex competitive/free-port checks, changed/partial Nex bytecode, independent switch combinations | helper/direct-call counts, optional-target status, switch-isolation assertions, child-loader retention | same semantic conditions as vanilla; changed Nex shape fails atomically; disabled Nex flag leaves the vanilla player-share cache active; default is enabled; no classloader retention |

Комбинированный scheduler-аудит измеряется в доставленных callback attempts. При совместном прогоне
нужно отдельно подтвердить, что `commodity.temporalAuditFrames`/`market.structureAuditFrames`
увеличиваются только на фактическом `Market.advance()`, а `market.noOpIndustryAuditFrames` — на
попытке inherited industry callback. Для scheduled/hidden cadence `4`/`8` допустимое wall-frame окно
приблизительно умножается на этот cadence; hot/safety/save paths должны сокращать его.

## Presentation/structural composition

Проверяйте все классы, которые меняют оба этапа.
[FastForwardPresentationCompatibilityTest](../source/test/com/starsector/prepatcher/agent/FastForwardPresentationCompatibilityTest.java)
вычисляет пересечение целей и сверяет его со списком ожидаемых изменений и контрактом
совместного применения. Для каждого общего класса обязательны следующие проверки.

- exact application order `presentation → structural`;
- owner/mask и точный hook inventory presentation pass;
- сохранение presentation postcondition после каждого structural patch и в финальном class bytes;
- idempotent structural reprocessing уже составленного класса;
- отказ structural pass при ownerless hooks, partial owner/mask и повреждённом wrapper;
- reverse-order offline test: локально доказанная surface применяется, несовместимая получает `SKIPPED_STRUCTURAL`;
- actual-javaagent status `presentationStructuralComposition=PASSED`.

## AoTD production profile

Required gates:

- repeat-transform idempotence;
- vary only the fork version label on a valid [V11 bridge](COMPATIBILITY.md#aotd-scheduler-fork).
  Registration and repeat registration must still return `0x5ff` in safe and `0x7ff` with mutation
  refresh enabled. Verify the reported label;
- verify zero capabilities and a specific reason for wrong mod ID or declared mask, missing
  callbacks, incompatible loaders or an unavailable required capability;
- reject V10, V12 and malformed V11 bridges before rewriting, including missing or incorrectly
  typed `FORK_VERSION` fields. A familiar version label must never bypass structural checks;
- exact detached-Cargo/LOOT call-site guards, final vanilla `Economy.tripleStep/getEconomy` contract, exact-vanilla skip, explicit dispatch to the registered fork, subclass/rejection/error fallback, idempotence and changed-body fail-closed fixtures;
- exact RC9 `econPostSaveRestore()V` order/tail proof, idempotency, changed-shape negatives and
  fail-open listener/linkage behavior with no core market scan;
- real-fork structural proof that supply/demand preparation retains one ordered industry snapshot
  and does not re-resolve every entry through `Market.getIndustry(id)`;
- actual-fork XStream 1.4.10 round-trip of `AoTDSupplyDemandData` proving that
  derived per-industry cache contents/references are omitted while aggregates and persistent
  gameplay modifiers survive;
- manual real-campaign save/load smoke with population industry first and a later unavailable
  industry; it must confirm structural-only restore, one coalesced scheduler revision, `NOT_READY`
  generation invariants, visible calculation-script failures, and successful/failed-save recovery;
- real-fork proof that `AoTDEconomy.nextStep/doubleStep/tripleStep` and `AoTDReachEconomy.nextStep` are always global, `doubleStep`/`tripleStep` retain two/three-step multiplicity, and the single dispatcher is public/final and accepts only classified intents;
- negative fixtures for incompatible bridge methods and unreviewed overrides that must retain the global step;
- Local Resources one-call snapshot, read-only AoTD peek and unknown-subclass raw fallback;
- exercise the V11 commodity ABI through the actual agent with an empty base stat. Check zero
  deliveries across idle frames and audit boundaries, one bind query, one delivery per active
  frame with exact days, clear during delivery and external clear, base modifier expiry alongside
  additional work, and fresh state after late registration or rebind;
- pure-price и global-phase regressions;
- ASM verification and runtime payload inventory.


## AoTD runtime epoch и live capability profile

Required gates:

- verify the [production profile](#aotd-production-profile) before exercising live capability changes;
- no static strong `Class`, `Method`, `ClassLoader`, campaign-object or mod-instance dispatch cache;
- direct `publishRuntimeEpoch(JJ)` transformation;
- loader-neutral market-state reset on epoch publication;
- stale global-boundary callback rejection;
- domain-specific revision masks без ложного structural generation;
- live capability downgrade и однократная generation resynchronization;
- AoTD worker restart and executor recreation;
- stale price/trade ticket rejection with identical market identity;
- pre-epoch serialized task safe drop;
- save-failure barrier release.

## Проверка состава планов RC10

Для [подготавливаемого выбора](COMPATIBILITY.md#выбор-компонентов-rc10) повторить проверки
с холодным и прогретым кэшем, включая смену профиля и изменение байткода до входа в агент.
На неизменённых совместимых JAR сохранить полное покрытие профиля. Уменьшение маски на
таком входе считается дефектом. Отдельно воспроизвести на изменённых входах следующие случаи.

| Вход | Ожидаемый результат |
|---|---|
| Карта, запрос 3. По очереди отсутствуют или неоднозначны вызов Intel, проверка попадания, общий класс | Маски 2, 1, 0 соответственно. Во всех случаях отдельно проверяется `EventsPanel`. |
| Слушатели, запрос 3. Повреждён метод перестроения индекса либо общая граница восстановления | В первом случае 2, во втором 0. Независимые правки `CampaignEngine` сохраняются. |
| Прыжки, запрос 3. Изменена только ветвь истечения плана либо утрачен отбор назначения | Маски 1 и 0. При потере отдельного уведомления топологии индекс не становится готовым. Запрос 2 не включает отбор автоматически. |
| `Economy`, запрос 7. По одному недоступны снимки, кэш расположения или источник шагов | При независимом доказательстве остальных участков получаются 6, 5, 3. При 6 проверить обычный вариант кэша. |
| `Market`, запрос 15. По одному недоступны снимки, цикл товаров, наблюдение или граница планировщика | При сохранных остальных контрактах получаются 14, 13, 11, 7. Отдельно прогнать все запросы 1–15 для `Market` и 1–7 для `Economy`. |
| Сохранение, запрос 3. Недоступно только обслуживание, только регистрация погашения долга либо весь метод | Маски 2, 1, 0. В первом случае погашение выполняется первым. Отдельно испортить только выделение выходного буфера и получить оба барьера. |
| Presentation, недоступен один вызов индикатора выбора при сохранных остальных компонентах класса | Исключён компонент индикатора. Последующий structural-проход принимает точные оставшиеся хуки. Без общего протокола кадра объединение вызовов не работает. |

Для каждой недостающей [регистрации планировщика](COMPATIBILITY.md#контракт-единого-market-scheduler)
проверить синхронное выполнение без накопления долга. При полной регистрации проверить доставку
до сериализации. Отдельно подтвердить, что потеря наблюдения сама по себе не отключает планировщик.

Сверить запрос, причины исключений, фактическую маску, точные вызовы и постусловия после
сериализации. Повторный проход не меняет байты. При пустом составе нет нового маркера.
Повредить маску, оставить чужой хук, нарушить итоговое постусловие и воспроизвести конфликт
порядка. Ни один случай не должен превращаться в успех с уменьшенной маской.
