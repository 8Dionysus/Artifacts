# Android release workflow

Requirement: JDK 21, Gradle 9.9.4, Android SDK platform 37.2 + build-tools 37.0.0. Set JAVA_HOME, ANDROID_HOME, optional GRADLE_BIN and GRADLE_USER_HOME. Use OFFLINE=1 only after dependencies are available.

- scripts/build.sh: unsigned ARM64 build + lint, under dist/.
- scripts/verify-apk.sh <APK> --unsigned: package, version, SDK, ABI and sensitive-permission checks.
- scripts/release.sh: same build, local-only signing, APK verification against the existing 0.1/0.2 pinned signer; produces signed APK and SHA256SUMS. Supply ARTIFACTS_SIGNING_KEYSTORE, ARTIFACTS_SIGNING_ALIAS, ARTIFACTS_STORE_PASS and ARTIFACTS_KEY_PASS through a private environment source; do not put secrets in the repo, terminal history or workflow. No automatic creation of a new key.
- Update Android versionCode/versionName and short RELEASE-NOTES.md for each release. The GitHub release should reference the tested commit and signed artifacts with checksums. This script itself never uploads anything.

The existing 0.1/0.2 APKs use the local Android Debug certificate pinned in verify-apk.sh. This is a preview distribution only. A separate long-term production signing plan is still required; abruptly changing keys breaks Android in-place updates. Never commit or upload the key to GitHub Actions.

The exported source is from Artifacts 0.2 (production 50996c7; documentation and QA HEAD 9c98062); only packaging and release scripts change. Historical emulator tests were recorded in qa/RESULTS.md and qa/refresh/RESULTS.md; raw local evidence is not included. The prior workstation-specific wrappers are intentionally not exported. Build verification is separate from functional/emulator evidence.

Optional emulator regression: scripts/qa-refresh.sh needs platform-tools, emulator, avdmanager and Android 35 x86_64 system image. If installed separately from the compile SDK, supply QA_ANDROID_HOME. It creates and checks a disposable emulator before running QA; never points at a physical device. The previous QA runs used the original workstation wrapper, so the new portable wrapper is shell-validated but its end-to-end emulator run remains to be repeated.

For offline local SDKs with a working emulator but no registered emulator package XML, the QA runner has a limited fallback creating a fresh default Android 35 x86_64 config. It does not copy another AVD or edit the SDK; before fixture/device commands the console identity must match the exact newly created AVD. The boot wait tolerates console availability and CRLF. Set TMPDIR to disk-backed storage when /tmp is tmpfs. The 0.3 results are in [qa/refresh/RESULTS-0.3.md](../qa/refresh/RESULTS-0.3.md). Run `python3 qa/validate-shaders.py` with glslangValidator installed to compile/link the native shaders without starting an emulator.

Для 0.4 отдельный быстрый сценарий: `ARTIFACTS_DISCOVERY_ONLY=1 scripts/qa-refresh.sh`. Только на новом disposable AVD: Android special access из UI, автоматический каталог синтетических Download HTML/GLB, открытие и refresh. Проверка APK ожидает опциональный MANAGE_EXTERNAL_STORAGE, при этом INTERNET и старые широкие READ/WRITE разрешения остаются запрещены.

Для 0.5 `ARTIFACTS_PASSPORT_ONLY=1 scripts/qa-refresh.sh` запускает один focused сценарий с оригинальным синтетическим паспортом, подписанным shared Rust core. Проверяются подпись/хеш/бэйдж и изменение содержимого или наблюдения, в том числе точный HTML-carrier. В репозитории только синтетические данные, публичный ключ и подпись; приватный тестовый ключ не сохраняется.
