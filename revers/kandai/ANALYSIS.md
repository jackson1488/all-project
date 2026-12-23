# Kandai (adamtech.kandai.kg) 1.2.11 (102) — есть ли реальное end-to-end шифрование?

## Вердикт

**Да, в приложении реально реализовано E2E-шифрование на стороне клиента**, а не просто надпись/заглушка:

- чаты/файлы/реакции/метаданные — **MLS 1.0 (RFC 9420)** через Rust-библиотеку **OpenMLS 0.9.2** (`libkandai_mls.so`);
  - конкретная постквантовая ciphersuite — **`MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519` (ID `0x004F` = 79)**: гибрид **ML-KEM-768 + X25519 (XWing)**, AES-128-GCM, SHA-256, Ed25519;
  - **но PQ включается условно**: только если все устройства-участники чата поддерживают `0x004F` (и для нового чата, и при join). Если хотя бы одно устройство/участник не поддерживает — fallback на классический MLS/DH (X25519/P-256). Детали и доказательства: `PQ_VERIFICATION.md`;
- звонки — **WebRTC + LiveKit E2EE**: FrameCryptor / KeyProvider / DataPacketCryptor (шифрование RTP и data-пакетов поверх DTLS-SRTP);
- бэкапы — зашифрованный E2E-бэкап (`kandai backup e2e v1`, `/v1/backup/e2e`, ключ `backup_e2e_key`);
- ключи MLS хранятся в локальной SQLite-БД (`openmls_sqlite_storage`), а не на сервере;
- есть проверка ключей/безопасных кодов пользователями («Verify security code», «Security code changed: new device or key. Verify»).

**Но есть важные оговорки** (см. ниже): E2EE включено не для всех сценариев — перевод/AI-функции осознанно отправляют текст в открытом виде, шифрование можно отключить в чате, плюс сам сервер раздаёт key packages (нужна сверка security code, чтобы исключить MITM).

---

## Что за файлы

| Файл | Что внутри |
|---|---|
| `base.apk` | Flutter-приложение, dex (Java/Kotlin), ресурсы, AndroidManifest |
| `split_config.arm64_v8a.apk` | Нативные библиотеки arm64-v8a (включая `libapp.so` — Dart AOT и `libkandai_mls.so`) |
| `split_config.ru.apk`, `split_config.xxhdpi.apk` | локализация и ресурсы |
| `info.json` | `adamtech.kandai.kg`, Kandai, versionCode 102, versionName 1.2.11, minSdk 32, targetSdk 36 |

APK защищён Google PairIP (`com.pairip.application.Application`, `licensecheck`) — анти-репак/лицензионная проверка. Транспорт: HTTPS (`api.kandai.app`, `edge-sos.kandai.app`, `edge-sos-media.kandai.app`, `*.livekit.cloud`), `wss` `.../v1/ws`; `usesCleartextTraffic` не задан, `networkSecurityConfig` отсутствует, targetSdk 36 → cleartext по умолчанию запрещён.

---

## Доказательства E2EE

### 1. Чаты/файлы: OpenMLS 1.0 в `libkandai_mls.so` (4.39 MB, Rust)

Символы/строки библиотеки:

- `openmls-0.9.2`, `openmls_sqlite_storage-0.3.0`, `hpke-rs-0.7.0`, `rusqlite-0.37.0`, `curve25519-dalek-4.1.3/5.0.0`, `aes-gcm`, `chacha20poly1305`;
- `frbgen_messenger_rust_arc_...RustOpaqueInnerMlsDevice` — `flutter_rust_bridge`-обёртка над Rust-крейтом `messenger_rust` с типом `MlsDevice`;
- таблицы локального хранилища MLS: `openmls_group_data`, `openmls_key_packages`, `openmls_own_leaf_nodes`, `openmls_proposals`, `openmls_psks`, `openmls_signature_keys`, `openmls_epoch_keys_pairs`, `openmls_encryption_keys`;
- `MLS 1.0 external init secret`, `ContentType::Application`, `KeyPackageTBS`, `GroupInfoTBS`, `Welcome`, `Commit`, `Proposal`, `SecretTree`, `AEAD`, `HPKE-V1`;
- список ciphersuite'ов MLS: `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`, `MLS_128_DHKEMX25519_CHACHA20POLY1305_SHA256_Ed25519`, `MLS_128_DHKEMP256_AES128GCM_SHA256_P256`, `MLS_256_DHKEMP384_AES256GCM_SHA384_P384` и **PQ**: `MLS_128_MLKEM768X25519_AES256GCM_SHA384_Ed25519`, `MLS_256_MLKEM1024_AES256GCM_SHA384_MLDSA87`, `MLS_256_XWING_CHACHA20POLY1305_SHA256_Ed25519` и др.;
- `kandai call v1`, `kandai call sender v1`, `kandai call code v1`, `kandai call code commit v1`, `call secret` — выделение ключей/секретов звонков через MLS;
- `backup format`, `backup wrong key`, `kandai backup v1 file`, `kandai backup key id`.

Dart-слой (`libapp.so`) содержит рабочие строки/логику E2EE:

- `e2e: encrypt`, `e2e: open message`, `e2e: key packages:`, `e2e: publish:`, `e2e: welcome`, `e2e: claim`, `e2e: commit`, `e2e: heal`, `e2e: reset`, `e2e: backfill from:`, `encrypted right here, before sending`;
- статусы: `e2e_verified:`, `e2e_unsure:`, `e2e_pending`, `e2e_required`, `e2e_reset`, `e2e_pq:`, `e2e_reactions`, `e2e_files`, `e2e_calls`, `e2e_location`, `e2e_phone`;
- `Chat encryption upgraded: it's now post-quantum`, `welcome is not post-quantum`;
- `End-to-end encryption: keys exist only on participants' devices. The server delivers messages but **can't read them**.`
- `Files are encrypted too:`;
- `CONTENT_TYPE_MLS`, `CONTENT_TYPE_MLS_COMMIT`.

Сетевые пути, характерные для MLS-доставки (сервер как relay + каталог key packages):

```
/v1/mls/device
/v1/mls/key-packages
/v1/mls/groups
/v1/mls/claim
/v1/mls/commit
/v1/mls/group-info
/v1/mls/reset
/v1/mls/welcomes
/v1/backup/e2e
/v1/backup/key
/encryption/:chatId
```

### 2. Звонки: LiveKit E2EE (WebRTC FrameCryptor)

В `libjingle_peerconnection_so.so` экспортированы нативные функции FrameCryptor/KeyProvider:

```
Java_org_webrtc_FrameCryptorFactory_nativeCreateFrameCryptorForRtpReceiver
Java_org_webrtc_FrameCryptorFactory_nativeCreateFrameCryptorForRtpSender
Java_org_webrtc_FrameCryptorFactory_nativeCreateFrameCryptorKeyProvider
Java_org_webrtc_FrameCryptorKeyProvider_nativeSetKey / nativeSetSharedKey / nativeRatchetKey / nativeExportKey ...
```

Dart/dex-строки: `livekit_client`, `FrameCryptorState*` (`EncryptionFailed`, `DecryptionFailed`, `KeyRatcheted`), `encryptDataPacket`, `dataPacketCryptorEncrypt`, `requireFrameEncryption`, `Call encryption key`, `call e2ee`, `e2e: call secret`, `CallE2eRefused`, `Received encrypted packet but E2EE not set up`. Плюс базовый транспорт — DTLS-SRTP (`DTLS-SRTP enabled`, `Failed to create SRTP session`).

### 3. Проверка ключей и бэкапы

- Verify: `Security code`, `Verify security code`, `Security code changed: new device or key. Verify`, `Security code changed: new device or key. Verify`, `fingerprint:%s %s`, `^fingerprint:(\S*) (\S*)` — сверка отпечатков ключей между устройствами.
- Бэкап: `kandai backup e2e v1`, `backup_e2e_key`, `backup e2e: state:`, `This backup can't be opened with the account key: it was made before the account was deleted or is protected by a code.`, загрузка на Google Drive (`www.googleapis.com/upload/drive/v3/files`).
- Ключи на устройстве: `flutter_secure_storage`, `EncryptedSharedPreferences`/Tink (`__androidx_security_crypto_encrypted_prefs_key_keyset__`), локальная SQLite для MLS-состояния.

---

## Оговорки и что НЕ доказано статикой

1. **E2EE не всегда включено.** В коде есть `chat is not encrypted`, `Encryption can only be turned off on a device signed in more than three days ago`, `Encryption isn't working in this chat`, `e2e: unsure load failed`, `e2e_required`. То есть бывают незашифрованные/неподтверждённые чаты (например, legacy, боты/AI, или пользователь отключил). Для новых чатов логика MLS присутствует, но дефолт без динамического теста не гарантирован.
2. **AI/перевод отправляют открытый текст.** Прямо в строках: `You are sending this message unencrypted. It will be passed to a translation service.` и `You are sending this idea unencrypted. It will be passed to a translation service.` — это осознанный обход E2EE для фич `/v1/ai/chat`, `/v1/ai/media`.
3. **Распространение ключей через сервер.** Сервер отдаёт key packages (`/v1/mls/key-packages`), welcomes и commits. Клиент умеет показывать/сверять security code, но защита от вредоносного сервера, подменяющего key package, зависит от того, сверяют ли пользователи коды (TOFU по умолчанию — типично для таких мессенджеров). Сквозной криптографии без доверия к серверу требует верификации.
4. **Только статический анализ APK.** Я не запускал приложение на устройстве и не снимал реальный трафик, поэтому не могу утверждать, что серверная часть не логирует метаданные/контент в обходных сценариях. Но клиентский код содержит полноценный MLS/OpenMLS и LiveKit E2EE, а не фиктивные вызовы.
5. **Метаданные.** E2EE защищает содержимое, но не факт общения, время, размеры и т.п. Это нормально для E2EE-мессенджеров.
6. **PairIP.** APK обёрнут в Google PairIP (`com.pairip.application.Application`) — модификация/репак затруднены, но на криптографию не влияет.

---

## Как проверялось (артефакты в `/tmp/kandai_extract`, воспроизводимо)

```bash
unzip -q base.apk -d base
unzip -q split_config.arm64_v8a.apk -d arm64
strings -n 4 arm64/lib/arm64-v8a/libapp.so | grep -iE 'e2e|mls|livekit'
strings -n 6 arm64/lib/arm64-v8a/libkandai_mls.so | grep -iE 'openmls|MLS_|hpke'
nm -D --defined-only arm64/lib/arm64-v8a/libkandai_mls.so
nm -D --defined-only arm64/lib/arm64-v8a/libjingle_peerconnection_so.so | grep FrameCryptor
python3 -c "from pyaxmlparser import APK; a=APK('base.apk'); print(a.package, a.version_name)"
```

Итог: **E2E-шифрование в Kandai настоящее** (MLS 1.0 + постквантовые наборы, звонки LiveKit FrameCryptor, E2E-бэкапы), с оговорками про отключаемость в отдельных чатах и открытый текст в AI/переводе.
