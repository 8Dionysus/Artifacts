# Artifacts 0.3 — проверка нового 3D viewer

31 декабря 2026. Отдельный, заново созданный Android 35 x86_64 AVD, GLES3 ANGLE/SwiftShader, 1800 MiB/2 CPU, 1000×2200. Использованы исключительно синтетические собственные материалы. Физический Xiaomi не использовался.

## Сборка

- ARM64 release minified + lintRelease: SUCCESS (0 ошибок, 9 предупреждений). Unsigned 2 316 339 B, SHA-256 `de2ee86d5f8b97e6c055241edcd535b7df7c8f6a405899622081f3651f24dfcd`.
- Локальный подписанный кандидат: 2 321 543 B, SHA-256 `07813f728f010583c65c25d94b0dc27d86eb42c79ee04eb605eec03c819775fa`, package/versionCode 3/ARM64/SDK34+/SHA-256 сертификата прежней preview-подписи проверены; нет INTERNET и широких storage permissions. На 13 392 B больше подписанного 0.2. Build-скрипт не публиковал.
- Точные GLES vertex/fragment shaders скомпилированы и слинкованы через glslangValidator.
- Отдельная debug x86_64 сборка с QA harness; debug-тесты и fixtures не входят в release APK.

## Android harness: PASS

- Неизменный пакет читается без чтения содержимого; ручной SHA обнаруживает изменение при совпадающих метаданных.
- Неудачный источник, прерывание, потеря зависимости и изменение ID сохраняют старую ревизию; проверены восстановление, orphan recovery, отсутствие выдуманной версии.
- Внешние / data URI / GLB bufferView текстуры, UV/normal; смена только текстуры создаёт новую ревизию и не меняет пиксели старой. Повреждённое изображение/буфер отклоняется.
- Нормализованный альтернативный UV и COLOR_0, reflected transform и normal, MASK cutoff.
- Standalone GLB unchanged, потоковый HTML 87 MiB.

## Реальный UI / SAF-provider: PASS

- Импорт выбранной SAF-папки через системный DocumentsUI и открытие нативной 3D-сцены: 186 768 red / 137 654 blue pixels в центральной области.
- После изменения только текстуры и ручной проверки, до явного открытия новой копии: ровно те же счётчики.
- После нажатия «Открыть»: 324 422 green pixels, 0 red/blue. Фактический рендер вложенной GLB bufferView texture также подтверждён: 186 768 red / 137 654 blue pixels.
- Реальная HTML SAF-папка: при изменении app.js и возвращении из Home предложена новая копия; старый JS результат сохранён до явного открытия, затем новый результат.
- Реальный отдельный SAF HTML: интерактивный Phase 1 сохранён при ручном refresh, обновлённый HTML открыт явно; после удаления источника старая копия осталась, перепривязка к Moved.html успешно отобразила Moved source. Полный runner завершился status 0; остановлен только созданный им AVD.
- Локальные синтетические снимки: `texture-initial.png` SHA-256 `57d8fe3c6295514ba85e458a503b13e330bff5af07b0d5b5f202a627bfb1af5e`, `texture-old-revision.png` `432fcca077fe249ff68034a2ff18c5879986e3ff10807571a980b3a57f07da70`, `texture-new-revision.png` `d284371e3784457af290088c82408376945655a98194127b5aa0df65d8b686c1`. Raw screenshots/logs ignored by Git.

## Ограничения проверки

Android x86_64 debug runtime не заменяет физический ARM64 телефон. Базовая цветовая текстура и approximation lighting не означают полный PBR. Дополнительные текстурные карты, анимация, skinning и morph targets не реализованы.
