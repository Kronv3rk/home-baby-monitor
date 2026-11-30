# Подпись и выпуск APK

Идентификатор приложения: `com.homebabymonitor`. Постоянная подпись применяется начиная с версии 0.4.2.

SHA-256 сертификата:

```text
f0fcd91e6307440ec04200480fb3f48491627e4fd3f70fa93069037274c43a9c
```

Android принимает обновление при неизменных идентификаторе и сертификате и увеличенном versionCode. Для перехода с debug-сборки требуется один раз удалить её.

## Публикация

[Android CI](.github/workflows/android.yml) собирает неподписанный APK. [Publish signed APK](.github/workflows/publish-release.yml) запускается при обновлении файла .github/release-notes.md в main или вручную, повторяет проверки, подписывает APK постоянным сертификатом и публикует его вместе с SHA256SUMS.txt. Существующие файлы релизов не перезаписываются.

Ветка main защищена обязательными pull request и CI. Подписывание использует защищённое окружение release-signing с секретами HBM_RELEASE_KEYSTORE_BASE64 и HBM_RELEASE_KEYSTORE_PASSWORD. Приватный ключ и пароль не должны попадать в git, логи и артефакты. Резервную копию ключа храните офлайн отдельно от пароля.

## Проверка скачанного APK

```bash
sha256sum -c SHA256SUMS.txt
apksigner verify --verbose --print-certs HomeBabyMonitor-v0.7.1-release.apk
```

Сравните отпечаток сертификата с указанным выше. Подписанные APK доступны в [GitHub Releases](https://github.com/Kronv3rk/home-baby-monitor/releases).
