# Рядом

Android-приложение для общих будильников и заметок в небольшой группе.

## Установка

Откройте раздел [Releases](../../releases) и скачайте APK из блока **Assets** нужной версии. Для просмотра релизов требуется доступ к репозиторию.

## Сборка

Используйте Android Studio или Gradle Wrapper с Android SDK 36. Из корня проекта запустите `gradlew.bat :app:assembleDebug` на Windows или `./gradlew :app:assembleDebug` на Linux и macOS. APK появится в `app/build/outputs/apk/debug/`.

Проект использует Firebase Authentication и Cloud Firestore. Правила Firestore находятся в `firestore.rules`.
