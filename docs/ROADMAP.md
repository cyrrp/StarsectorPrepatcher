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

- [ ] **Пользовательские GLSL-эффекты.** В HSI отсутствуют соты щита при попадании,
  в SWP Omega Drive — шум поверх изображения, у Plasma Burn — контур, в демонстрации
  BoxUtil — шейдерное свечение. Сравнить стоимость и охват отдельных реализаций
  в Vulkan с общим способом переноса шейдерных проходов. Сохранить отрисовку
  обычных спрайтов и независимую проверку волн GraphicsLib.

- [ ] **Galactic Constellate.** При генерации сектора на полном пакете
  `gr_TagshipSpawner.spawnHyades_Outframe` в одном запуске больше семи минут
  повторял выбор системы с чёрной дырой и точки `NEAR_STAR`. Сравнить с RC10
  на том же seed и проверить, есть ли подходящая орбита.
- [ ] **What we left behind.** При F9 в секторе `AN-7497696206982390803`
  `niko_MPC_hyperMagneticField.addTerrain` добавляет местность из
  `PlanetConditionMarket.readResolve` до инициализации слоёв планеты.
  Проверить чтение того же слота в графической RC10 и порядок загрузки условий.
- [ ] **Ashes of the Domain — Vaults of Knowledge.** При генерации сектора
  `AN-3015394057426479320` метод `AoTDDataInserter.getFallbackSystem` запрашивает
  отсутствующую спецификацию звезды `Helia`. Проверить выбор запасной системы
  и наличие спецификации в графической RC10 с тем же набором модов.
- [ ] **Hazard Mining Incorporated 0.5.0e.** В секторе `AN-3015389915958620859`
  `HMIThemeGenerator.setUpMansaSystem` создаёт кольцо «Khalifa Remnant» с нулевыми
  радиусом и периодом. В RC10 угол становится `NaN` и `RingBand.writeReplace`
  прерывает сохранение. Проверить выбор орбиты в следующей версии мода.
- [ ] **Quality Missions 1.0.1.** В секторе `AN-3015388778116079487` при повторе
  `QM_PersonBountyManager.createEvent` выбрал другой момент создания задания через
  `Math.random()`. После этого различаются ID и группы рынков. Проверить жизненный
  цикл заданий и остальные источники расхождения до снятия ограничения на повтор.
- [ ] **Orders Button Patch (AshLib UI only).** В сочетании с Ashes of the Domain
  при закрытии Command кнопка Orders остаётся привязана к удалённой Colonies.
  RC10 останавливается с ошибкой расположения виджетов. Проверить порядок замены
  вкладки на Domain и перепривязку Orders в графической игре.
- [ ] **BoxUtil.** При уменьшении окна с 1920×1080 до 1024×768 открытая
  `BoxConfigGUI` выходит за край. Проверить позицию панели и доступность
  настроек при смене размера окна.
- [ ] **Witch Citadel.** При связывании статей кодекса `WthC_SERD_Generator.applyVisuals`
  получает пустую спецификацию планеты. Сравнить подготовку кодекса и оформление
  планеты с RC10 на том же составе модов.
- [ ] **Combat Chatter.** В Titanomachy `ChatterLine.getSubstitutedLine` обращается
  к отсутствующей фракции. Проверить подстановки реплик для кораблей миссии
  в RC10 и локальном окне.
