> Project home:
> [StarsectorPrepatcher — overview, installation and downloads](https://github.com/kirpoly/StarsectorPrepatcher)

---

# Решения

В `D-<SLUG>.md` фиксируем выбор между обоснованными альтернативами, отклонение от поведения
игры или принятый риск. Детали реализации согласованного подхода отдельной записи не требуют.

| Файл | Вопрос | Статус |
| --- | --- | --- |
| [D-FAIL-OPEN.md](D-FAIL-OPEN.md) | Что происходит, когда патч не может примениться | ACTIVE |
| [D-OWNED-FORK-FIRST-CLASS.md](D-OWNED-FORK-FIRST-CLASS.md) | Как относиться к собственному форку AoTD | ACTIVE |
| [D-STRUCTURAL-DISCOVERY.md](D-STRUCTURAL-DISCOVERY.md) | Как находить цели на установленной игре и повторно использовать привязки | Принято для RC10, проверено на части целей |
| [D-TEMPMOD-AGGRESSIVE-SEMANTICS.md](D-TEMPMOD-AGGRESSIVE-SEMANTICS.md) | Допустимое расхождение с vanilla в expiry scheduler | ACTIVE |
| [D-PATCH-SHAPE.md](D-PATCH-SHAPE.md) | Как проверить применимость патча до изменения класса | ACTIVE |
| [D-PRESENTATION-ENVELOPE.md](D-PRESENTATION-ENVELOPE.md) | Отдельная оболочка presentation-трансформера | ACTIVE |
| [D-MERGE-ORDERED-GROUPS.md](D-MERGE-ORDERED-GROUPS.md) | Когда нескольким патчам нужен общий план | ACTIVE |

Для каждого решения указываем статус, дату или релиз, вопрос, обоснование выбора, отвергнутые
варианты, последствия, границы и способ проверки. В `Governs` даём ссылки на разделы с правилами.
При изменении этих разделов в той же правке пересматриваем решение и обновляем его либо
помечаем `SUPERSEDED` со ссылкой на замену.
