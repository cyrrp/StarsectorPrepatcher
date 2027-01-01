> Project home:
> [StarsectorPrepatcher — overview, installation and downloads](https://github.com/kirpoly/StarsectorPrepatcher)

---

# Незавершённые работы

## P0

- [ ] **Structural discovery.** Измерить холодный запуск и попадание в кэш штатного агента
  на полной референсной установке
  ([решение](../decisions/D-STRUCTURAL-DISCOVERY.md)). Бюджет на референсной
  установке (~6400 class-файлов, ~14 МБ): не более 128 кандидатов на полный разбор, p95 до 1 с
  warm и 2 с cold, retained менее 2 МБ.
- [ ] **Linux Tier 1.** `install-agent.sh` и `uninstall-agent.sh`, adapters для официального
  `starsector.sh` и пользовательских `jvm_args`, startup smoke как blocking gate.
- [ ] **Полный structural gate на реальной игре.** Self-hosted Windows и Linux runners;
  проприетарные JAR не попадают в артефакты и cache.

## P1

- [ ] **Разделение `inspect` / `apply` / `verify`.** Matcher доказывает контракт целиком до того,
  как mutator меняет `ClassNode`; `PrepatcherTransformer` остаётся без реализаций патчей.
- [ ] **Единый каталог целей.** `TARGET_CLASSES`, dispatch-switch, config-switch и отдельный
  hyperspace-список сводятся в один источник.
- [ ] **Hyperspace на общем patch API.** Второй вариант API и дублирующие ASM helpers убираются.
- [ ] **Публичный CI без игровых JAR.** Formatter, line endings, synthetic discovery, installer
  fixtures.
- [ ] **Воспроизводимый релизный артефакт.** Manifest, фиксированный порядок entries,
  `SOURCE_DATE_EPOCH`, покрытие `SHA256SUMS.txt`.

## P3

- [ ] **macOS.** Synthetic-проверки и ручная инструкция по установке. Выпуск не блокирует.

## Отложенные конфликты локального клиента

- [ ] **Galactic Constellate.** При генерации сектора на полном пакете
  `gr_TagshipSpawner.spawnHyades_Outframe` в одном запуске больше семи минут
  повторял выбор системы с чёрной дырой и точки `NEAR_STAR`. Сравнить с RC10
  на том же seed и проверить, есть ли подходящая орбита.
- [ ] **BoxUtil.** В главном меню `BoxConfigGUI` получает изображение кнопки
  `BUtil_ConfigButton.png` через `CommonUtil.getRawPixels` в обход каталога текстур
  RC10. В `--game` кнопка открывает настройки, но остаётся без значка. При разборе
  текстур панелей проверить также `BUtil_FeaturesIcon.png` и расположение открытой
  панели после уменьшения окна с 1920×1080 до 1024×768.
- [ ] **Witch Citadel.** При связывании статей кодекса `WthC_SERD_Generator.applyVisuals`
  получает пустую спецификацию планеты. Сравнить подготовку кодекса и оформление
  планеты с RC10 на том же составе модов.
- [ ] **Combat Chatter.** В Titanomachy `ChatterLine.getSubstitutedLine` обращается
  к отсутствующей фракции. Проверить подстановки реплик для кораблей миссии
  в RC10 и локальном окне.
