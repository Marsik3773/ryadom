# Рядом

Android-приложение для общих будильников и заметок в небольшой группе.

## Установка

Откройте раздел [Releases](../../releases) и скачайте APK из блока **Assets** нужной версии. Для просмотра релизов требуется доступ к репозиторию.

## Сборка

Сборки Android для установки поверх предыдущих версий используют один сертификат. Для локальной сборки укажите полный путь к исходному файлу через переменную окружения `RYADOM_KEYSTORE_PATH` или положите его в `~/.config/ryadom/Ryadom-debug.keystore` в домашнем каталоге. Gradle проверяет отпечаток сертификата до подписания debug и release. Не добавляйте ключ в Git и не создавайте ему замену для выпуска обновления.

Используйте JDK 21 и Android SDK 36. Запустите `gradlew.bat :app:testDebugUnitTest :app:assembleRelease` на Windows или `./gradlew :app:testDebugUnitTest :app:assembleRelease` на Linux и macOS. Подписанный файл появится в `app/build/outputs/apk/release/app-release.apk`. Для запуска одних модульных тестов ключ не нужен.

### Сборка в GitHub Actions

Владелец репозитория один раз настраивает секрет `RYADOM_KEYSTORE_BASE64`. В PowerShell из папки с исходным ключом выполните команду с [GitHub CLI](https://cli.github.com/) после входа через `gh auth login`.

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path .\Ryadom-debug.keystore).Path)) | gh secret set RYADOM_KEYSTORE_BASE64 --repo Marsik3773/ryadom
```

Команда передаёт ключ напрямую в GitHub CLI. Не публикуйте строку Base64. Сохраните резервную копию файла отдельно.

В **Actions → Signed Android APK → Run workflow** выберите `main`. По умолчанию результат доступен в артефакте `signed-apk`. Для публикации новой версии увеличьте `versionCode` и `versionName` и установите флажок создания релиза. Запускайте сборку только с проверенными изменениями.

Проект использует Firebase Authentication и Cloud Firestore. Правила Firestore находятся в `firestore.rules`.

## Веб-версия

`cd web && npm ci && npm test && npm run build` создаёт статический сайт в `web/dist`. Workflow GitHub Pages собирает и разворачивает его после изменений в `main`. В **Settings → Pages** источником должен быть выбран **GitHub Actions**.

### Настройка Firebase для публикации

1. В проекте `together-alarm-261117` включите Google в Authentication → Sign-in method и добавьте хост `marsik3773.github.io` в Authentication → Settings → Authorized domains.
2. Зарегистрируйте Web app в Project settings и обновите публичный клиентский объект в `web/public/firebase-config.js`. Для браузера используйте конфигурацию Web app.
3. Добавьте SHA-1 сертификата APK `C6:23:83:AD:6D:E8:23:62:16:87:D6:04:40:0A:38:00:D1:60:D7:F3` для Android app `dev.ryadom.app`. Скачайте обновлённый `app/google-services.json` с OAuth client Web и соберите Android-релиз с прежним ключом подписи.
4. Примените текущий `firestore.rules` в том же проекте через `firebase deploy --only firestore:rules --project together-alarm-261117`. Запрос групп ограничен теми документами, где UID входит в список участников.

### Подключение имеющихся аккаунтов

Каждому действующему участнику нужно обновить Android-приложение поверх установленной версии и нажать **Настройки → Привязать Google** на том телефоне, где открывается его нынешний профиль. Firebase добавит Google к текущему UID. Профиль, членство, заметки и будильники остаются в своих документах. Затем войдите с той же почтой на сайте или новом устройстве. Если почта уже связана с другим UID, сохраните старый сеанс и выберите другой аккаунт Google.

Сайт показывает уведомления, пока страница открыта и браузер разрешает их. На iPhone для этого может понадобиться добавить сайт на экран «Домой». Хостинг статических файлов не планирует доставку при закрытой странице. Будильники, созданные на сайте, также появляются в Android-приложении через Firestore.
