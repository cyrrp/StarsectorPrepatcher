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

- [ ] **BoxUtil.** В главном меню `BoxConfigGUI` получает изображение кнопки
  `BUtil_ConfigButton.png` через `CommonUtil.getRawPixels` в обход каталога текстур
  RC10. В `--refit` кнопка открывает настройки, но остаётся без значка. При разборе
  текстур панелей проверить также `BUtil_FeaturesIcon.png` и расположение открытой
  панели после уменьшения окна с 1920×1080 до 1024×768.

- [ ] **Hydrofoil 1.24 и Combat Background Enhanced.** При активном
  `foilerTerrain` с `terrainHijackCBEAsteroids` метод
  `CombatLogicScript.buildAsteroidSwapMap` перезаписывает через `glTexImage2D`
  уже переданные текстуры астероидов. После A Fistful of Credits переход к
  следующей миссии останавливает [проверка материалов](architecture/HEADLESS.md).
  До разбора обновлений текстур проверять эту связку отдельно, в частном
  списке остальных модов пропускать `CombatBackgroundEnhanced`.
