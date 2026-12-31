# QA · Артефакты 0.1

31.12.2026 · Android 35 x86_64, отдельный emulator-5578, GLES3 (SwiftShader/Swangle), minified release; тесты на физическом телефоне не выполнялись.

## Доказательства

- Сборка ARM64 debug + minified release: SUCCESS, APK release **2 226 231 байт**. Подпись v2 verified, Android 14+, ABI arm64-v8a. SHA-256 см. SHA256SUMS.arm64. В манифесте нет INTERNET и MANAGE_EXTERNAL_STORAGE.
- Эквивалент x86_64 minified release **2 226 380 байт**; classes.dex побайтно совпадает с ARM64, SHA-256 `1a0c8b80c2c632a12c98a4e2cb7c5c9c45800f1422b2df5b814f9917fc4a80f9`.
- Холодный запуск Activity (am start -W): 502 мс TotalTime, один прогон. Это эмулятор, не измерение телефона.
- SAF: импорт отдельных HTML и GLB; импорт папки glTF + наружный mesh.bin.
- HTML JS/Canvas: нажали кнопку, значение Phase 0 → Phase 1 и Canvas изменился, бейдж v2 прочитан из явного meta.
- GLB: 12 треугольников, 246 488 видимых цветных пикселей геометрии; свайп изменил 172 034 пикселей в области модели; кнопка масштабирования также изменила рендер.
- glTF: внешний mesh.bin прочитан, видна геометрия, заявленный PNG preview виден (33 013 golden-пикселей), версия v3.1; у GLB без версии бейдж не показан.
- Канонический abyss.provenance/1.0: подтверждено совпадение SHA-256 главного файла; подпись не подтверждается, что явно обозначено.
- После HTML/GLB/glTF, при открытом окне происхождения: PSS 102 230 КиБ (99,8 МиБ), RSS 244 336 КиБ. Один снимок процесса в эмуляторе, не измерение RAM в покое или телефона.
- `qa/ui-test.py` завершился кодом 0; лог не содержит FATAL EXCEPTION.
- Снимки хранятся локально в `qa/evidence/`: 00-gallery, 01-imported, 02-html-interactive, 03-3d-initial, 04-3d-rotated, 05-3d-zoom, 06-gallery-preview, 06-gltf-package, 07-provenance.

Исходный код Android-сборки: commit `8a92db3`; позднейшие коммиты добавляют QA/документацию и контрольные суммы.
