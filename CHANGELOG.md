# MD Notes Widget 3.4.1

- **Текст больше не обрезается снизу.** Оба виджета показывают только целые строки. Если заметка не помещается, последняя строка заканчивается многоточием. При изменении размера виджет пересчитывает доступное место.
- **Новый значок закрепления.** Обновили контурную и залитую булавки. Контрастная подсветка по-прежнему показывает, что заметка закреплена.

**Android 12+.** Скачайте `MDNotesWidget-3.4.1-debug.apk` в разделе **Assets**. APK подписан тем же ключом, что 3.4.0, и устанавливается поверх неё.

[Все изменения с версии 3.4.0](https://github.com/SlamTGK/MDNotesWidget/compare/v3.4.0...v3.4.1)

## English

- **No more clipped lines.** Both widgets display only lines that fit, ending the preview with an ellipsis when needed. The preview adjusts when you resize the widget.
- **Updated pin icon.** The outline and filled pins have a new design. The contrasting highlight still shows when a note is pinned.

**Android 12+.** Download `MDNotesWidget-3.4.1-debug.apk` under **Assets**. It uses the same signing certificate as 3.4.0 and can be installed as an in-place update.

# MD Notes Widget 3.4.0

Быстрее открываются заметки и подборки, настройки легче найти, а виджеты можно точнее настроить под рабочий стол.

## Что нового

- **Быстрее работа с папками.** Один каталог для чтения, фильтров, поиска и виджетов. Повторная индексация перечитывает изменённые файлы и файлы без надёжных метаданных. Смена темы виджета не запускает обход хранилища.
- **Удобнее чтение.** Приложение открывается сразу на заметках после настройки папки. Поиск сначала показывает совпадения по имени, а затем — фрагменты текста. Кнопка «Назад» возвращает к предыдущей заметке после перехода по ссылке.
- **Настройки по разделам.** Текущие значения видны на главном экране настроек. Фильтры можно проверить до нажатия «Применить».
- **Живой предпросмотр обоих виджетов.** Новые цветовые темы, прозрачность, размеры текста, отступы, скругления и выбор элементов. В подписи показываются теги самой заметки.
- **Закрепление работает и заметно.** Булавка получает контрастную подложку. Ручное обновление не снимает закрепление, а сохранённые правки появляются на виджете.
- **Надёжнее редактирование.** Редактор показывает состояние автосохранения. Черновик сохраняется при конфликте, а после обнаруженной прерванной записи доступно явное восстановление. Корзина может вернуть заметку в исходную подпапку.

## Установка

**Android 12 и новее.** В разделе **Assets** скачайте `MDNotesWidget-3.4.0-debug.apk`. Он подписан тем же ключом, что опубликованный APK 3.3.0, и проверен при установке поверх него. Файл `.sha256` позволяет сверить контрольную сумму APK.

[Все изменения с версии 3.3.0](https://github.com/SlamTGK/MDNotesWidget/compare/v3.3.0...v3.4.0)

## English — 3.4.0

**Faster browsing, clearer settings, and more control over both home-screen widgets.**

- A shared catalog powers filters, search, and widget updates. Changing appearance does not rescan the vault.
- The app opens directly to notes after first-time setup. Search shows filename matches first, then excerpts from note contents. Back returns to the previous note after opening a link.
- Grouped settings show current values. Both widgets support live previews, new color presets, opacity, text sizing, spacing, corners, and optional controls.
- Pinning works in both widgets and is marked by a contrasting circle. Manual refresh keeps the pinned note, and saved edits appear on the widget.
- The editor shows save status and can recover from detected interrupted writes. Trash can restore notes to their original subfolder.

**Android 12+.** Download `MDNotesWidget-3.4.0-debug.apk` under **Assets**. It uses the same signing certificate as the published 3.3.0 APK and was tested as an in-place update.
