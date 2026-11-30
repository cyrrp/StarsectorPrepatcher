# StarsectorPrepatcher

[English](README.md) | [Русский](README_RU.md)

Текущая версия: **0.18.9**. Поддерживаемые сборки игры: **Starsector 0.98a-RC8 и 0.98.5a-RC8** (Windows/Linux).
В metadata указана 0.98.5a-RC8; на остальных поддерживаемых сборках лаунчер может показывать отметку о другой патч-версии.
Для 0.98.5a-RC3 и RC5 используйте [Prepatcher 0.18.8](https://github.com/cyrrp/StarsectorPrepatcher/releases/tag/v0.18.8).

[![Без препатчера и с ним](https://github.com/kirpoly/StarsectorPrepatcher/raw/HEAD/media/smoothness_comparison.gif)](https://github.com/kirpoly/StarsectorPrepatcher/releases/download/v0.8.0/StarsectorPrepatcher-0.8.0-comparison.webm)

Набор оптимизаций внутреннего кода Starsector и избранных модов.

Если используете Faster Rendering со Starsector 0.98.5a, нужна версия 1.0.0 или новее. После обновления Faster Rendering заново создайте конфигурацию Mikohime.

## Установка в Windows

1. Закройте Starsector.
2. Распакуйте мод как `<Starsector>\mods\StarsectorPrepatcher`.
3. Установите javaagent. Для ваниллы добавьте следующее в `<Starsector>\vmparams` в существующую строку аргументов, после остальных `-javaagent` и перед `-classpath`:

   ```text
   -javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar
   ```

   **ИЛИ**

   Запустите входящий в поставку `StarsectorPrepatcher.bat`, выберите **Install javaagent** и укажите используемые пути запуска. Он автоматически правит ваниллу, отдельный лаунчер [Faster Rendering](https://github.com/Halke1986/starsector-render) (`fr.vmparams`) и оригинальный Mikohime, создавая резервные копии с меткой времени. Оригинальный Mikohime перед установкой агента нужно один раз настроить.

   В [конфигураторе Mikohime от Gaius](https://github.com/GaiusCassiusL/Starsector_Mikohime-Unofficial-Java28-Configurator) поддержка Prepatcher уже встроена: включите там **StarsectorPrepatcher**, создайте конфигурацию и запускайте игру через `Miko_Rouge.bat` или `Miko_Silent.bat`, если он доступен. Наш установщик распознаёт эту интеграцию и показывает инструкцию без правки её файлов. Если Faster Rendering запускается через Mikohime, достаточно выбрать **Mikohime**; отдельная цель **FasterRendering** для этого пути не нужна.
4. Включите **StarsectorPrepatcher** в launcher (рекомендуется — отображает статус патчей в логе игры) и запустите игру.
5. Если вы используете **AoTD — Theory of Toolbox**, дополнительно установите поддерживаемый мод [Scheduler Fork](https://github.com/cyrrp/AoTD-Theory-Of-Toolbox-Scheduler-Fork) (выпуск `1.0.14-spp13`) и включите его. Без него исправления производительности рынков не применяются при установленном AoTD.

Для удаления: в Mikohime от Gaius со встроенной интеграцией отключите **StarsectorPrepatcher** через `Configure_Me.cmd` и пересоздайте конфигурацию перед удалением папки мода. Для остальных путей запуска используйте `StarsectorPrepatcher.bat` → **Remove javaagent** (он создаёт резервную копию каждого изменяемого файла с меткой времени), либо удалите запись `-javaagent` вручную.

## Установка в Linux

1. Закройте Starsector.
2. Распакуйте релизный ZIP как `<Starsector>/mods/StarsectorPrepatcher`. Если вы используете **AoTD — Theory of Toolbox**, сразу установите и поддерживаемый мод [Scheduler Fork](https://github.com/cyrrp/AoTD-Theory-Of-Toolbox-Scheduler-Fork) (выпуск `1.0.14-spp13`) — без него исправления производительности рынков не применяются при установленном AoTD.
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
