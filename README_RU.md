# StarsectorPrepatcher

[English](README.md) | [Русский](README_RU.md)

Текущая версия: **0.24.3** для **Starsector 0.98.5a-RC10** (Windows/Linux).

Если играете с **AoTD — Theory of Toolbox** на RC10, до запуска установите и включите [Scheduler Fork `2.0.2-spp3`](https://github.com/cyrrp/AoTD-ToolboxTheory-Scheduler-Fork). В Prepatcher 0.24.3 этот форк нужен для оптимизации рынков AoTD.

Если используете Faster Rendering, установите v1.0.8 с объединённым `fr.jar`. После обновления заново создайте конфигурацию Mikohime.

## Сохранения и удаление

На Windows и Linux x64 агент по умолчанию сжимает `campaign.xml` алгоритмом Zstandard. Старые XML и ZIP загружаются как обычно. При `compressSaveGameData=true` игра продолжает использовать свой ZIP.

**Перед удалением агента или откатом версии** укажите `patch.zstdSaveCompression=false` в `prepatcher.properties`. Для обычного XML оставьте в настройках игры `compressSaveGameData=false`. Перезапустите игру с агентом и пересохраните каждую нужную кампанию. Самому AoTD Scheduler Fork для запуска требуется активный Prepatcher даже при сохранениях в XML. Другие слоты и резервные копии останутся в прежнем формате. Для чтения Zstandard нужен агент, в том числе у получателя сохранения.

## Установка в Windows

1. Закройте Starsector.
2. Распакуйте мод как `<Starsector>\mods\StarsectorPrepatcher`.
3. Установите javaagent. Для ваниллы добавьте следующее в `<Starsector>\vmparams` в существующую строку аргументов, после остальных `-javaagent` и перед `-classpath`:

   ```text
   -javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar
   ```

   **ИЛИ**

   Запустите входящий в поставку `StarsectorPrepatcher.bat`, выберите **Install javaagent** и укажите используемые пути запуска. Он автоматически правит ваниллу, отдельный лаунчер [Faster Rendering](https://github.com/Halke1986/starsector-render) (`fr.vmparams`) и оригинальный Mikohime, создавая резервные копии с меткой времени. Оригинальный Mikohime перед установкой агента нужно один раз настроить.

   В [модульном конфигураторе Mikohime v0.8.3 от Gaius](https://github.com/GaiusCassiusL/Starsector_Mikohime-Unofficial-Java28-Configurator) поддержка Prepatcher уже встроена: включите там **StarsectorPrepatcher**, создайте конфигурацию и запускайте игру через `Miko_Rouge.bat` или `Miko_Silent.bat`, если он доступен. Наш установщик распознаёт эту интеграцию и показывает инструкцию без правки её файлов. Если Faster Rendering запускается через Mikohime, достаточно выбрать **Mikohime**; отдельная цель **FasterRendering** для этого пути не нужна.
4. Включите **StarsectorPrepatcher** в лаунчере (рекомендуется для вывода статуса патчей в журнал игры) и запустите игру.

Для удаления: в Mikohime от Gaius со встроенной интеграцией отключите **StarsectorPrepatcher** через `Configure_Me.cmd` и пересоздайте конфигурацию перед удалением папки мода. Для остальных путей запуска используйте `StarsectorPrepatcher.bat` → **Remove javaagent** (он создаёт резервную копию каждого изменяемого файла с меткой времени), либо удалите запись `-javaagent` вручную.

На Windows x64 игра следует за выбранным в системе устройством вывода. Для наушников
по умолчанию используется обычное стерео. При обновлении скопируйте всю папку `lib/windows`.
В ней находятся изменённая библиотека OpenAL Soft, её лицензия и архив исходников.
Библиотеки игры и Mikohime оставьте на месте.

Если вы отключали переключение устройств из-за изменения звука, укажите
`patch.followDefaultAudioDevice=true` в `prepatcher.properties` и перезапустите игру.
Для другого звукового патча или выбора библиотеки самим лаунчером поставьте `false`
и перезапустите игру.

## Установка в Linux

1. Закройте Starsector.
2. Распакуйте релизный ZIP как `<Starsector>/mods/StarsectorPrepatcher`.
3. Выберите способ запуска по тому скрипту, которым вы запускаете игру (требуется Java 17+):

   - **Ванилла (`starsector.sh`) или отдельный shell-лаунчер Faster Rendering:** сделайте резервную копию этого скрипта, откройте его в текстовом редакторе и добавьте эту строку внутрь существующей команды `java`, после остальных `-javaagent` и перед `-classpath` (сохраните завершающий `\`):

     ```sh
     -javaagent:./mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar \
     ```

     Затем запускайте Starsector этим скриптом в терминале из каталога `<Starsector>` (для ваниллы — `./starsector.sh`).

   - **Mikohime (`Miko_Simple.txt`, с Faster Rendering или без него):** **не** редактируйте `Miko_Simple.txt`, `starsector.sh` или `StarsectorPrepatcher.sh`. Вместо этого откройте терминал в каталоге `<Starsector>` и запускайте игру скриптом из этого мода (`mods/StarsectorPrepatcher/StarsectorPrepatcher.sh`) — он сам прочитает `Miko_Simple.txt` и подключит Prepatcher. (Если Mikohime использует другой файл вместо `Miko_Simple.txt`, добавьте `PREPATCHER_ARGS="/path/to/file"` перед `bash`.)

     Укажите в `JAVA_HOME` папку Java, которую использует ваш лаунчер Mikohime — каталог с `bin/java` внутри, а не сам файл `java` (путь можно посмотреть, например, в вашем скрипте запуска Mikohime вроде `Miko_Rouge.sh`):

     ```sh
     JAVA_HOME="/path/to/java-folder" bash ./mods/StarsectorPrepatcher/StarsectorPrepatcher.sh
     ```

     Если команда `java -version` в терминале уже показывает эту же версию Java, можно запускать без указания папки:

     ```sh
     env -u JAVA_HOME bash ./mods/StarsectorPrepatcher/StarsectorPrepatcher.sh
     ```

4. В окне лаунчера Starsector включите **StarsectorPrepatcher** в списке модов (рекомендуется — отображает статус патчей в логе игры), а также **Scheduler Fork**, если используете AoTD, и запустите игру.

Для удаления: уберите добавленную строку `-javaagent` из `starsector.sh` (или вашего скрипта запуска Faster Rendering) либо вернитесь к запуску игры через обычный скрипт Mikohime.

StarsectorPrepatcher распространяется на условиях, указанных в [`LICENSE`](LICENSE).
