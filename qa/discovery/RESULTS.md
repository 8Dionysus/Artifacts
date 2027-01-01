# 0.4 — focused discovery smoke

Android 35 x86_64, отдельный новый disposable AVD, 31 декабря 2026. Синтетические файлы Download: HTML (40 B), GLB (1344 B), скрытый .html. Физическое устройство не использовалось.

- До разрешения: доступ к загрузкам не заявлен; экран показывает запрос доступа, найденных файлов нет.
- Через кнопку приложения открыт реальный Android Settings, переключатель all-files включён действием в UI (не выдачей appops). Read-only проверка appops подтвердила системное разрешение.
- Без ручного импорта автоматически показаны оба файла из Download; скрытый .html не показан.
- Нажатие на HTML открывает изолированный viewer, изменение файла и прежняя проверка содержимого сохраняют v1 до явного открытия v2. GLB открывается из списка, видны 2 треугольника.
- Runner status 0, остановлен только собственный AVD. Снимки/fixtures локальны и исключены из Git.

ARM64 minified release + lintRelease PASS (0 errors, 11 warnings). Unsigned 2 349 143 B SHA-256 `0ad2527449c12bfbbdc56ca00432dd2f74a0e67f8ce44bacc29c49676a07522a`; local signed candidate 2 354 311 B SHA-256 `9670f18af5c6c1255b1797f43136876a1030e8b16b904e64a45521f63c2e7b7c`, прежний preview certificate. Verify APK: ARM64, versionCode 4, SDK34+, optional MANAGE_EXTERNAL_STORAGE present, INTERNET/legacy READ/WRITE_EXTERNAL_STORAGE absent. Сценарий SAF-дерева и MediaStore без широкого разрешения не прогонялся отдельно; каталог, доступ, прямое открытие и refresh подтверждены основным сценарием.
