# Kandai — проверка первичного анализа: ML-KEM / постквантовое шифрование

## Короткий ответ

Первичный вывод «в APK есть OpenMLS с постквантовыми suite'ами» **подтверждается, но требует уточнения**:

- приложение **реально использует ML-KEM**, а не только содержит его в enum OpenMLS;
- используется конкретная гибридная ciphersuite **`0x004F` (79) = `MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519`**:
  - KEM: **ML-KEM-768 + X25519 (XWing)**
  - AEAD: **AES-128-GCM**
  - Hash: **SHA-256**
  - подпись: **Ed25519**
  - кодовая точка provisional из `draft-ietf-mls-pq-ciphersuites` (в OpenMLS 0.9.2 / openmls_traits 0.6.0 TBD1);
- **PQ включается не всегда**: клиент выбирает PQ-suite только если **все устройства-участники** чата поддерживают `0x004F`; иначе группа создаётся/присоединяется с классическим MLS-DH. Поэтому в вашем тесте могло быть видно только обычный DH (X25519/P-256) — это штатный fallback для смешанного/необновлённого состава.

---

## Откуда взяты доказательства (файл за файлом)

### 1. `split_config.arm64_v8a.apk` → `lib/arm64-v8a/libkandai_mls.so` (Rust/OpenMLS, 4.39 МБ)

- слинкованы реальные PQ-крейты и реализации (видны по путям cargo-реестра и строкам):
  - `openmls-0.9.2`
  - `openmls_sqlite_storage-0.3.0`
  - `ml-kem-0.3.2`
  - `ml-dsa-0.1.1`
  - `module-lattice-0.2.3`
  - `libcrux-sha3-0.0.10`
  - `hpke-rs-0.7.0`, `curve25519-dalek-4.1.3/5.0.0`, `aes-0.8.4`, `ecdsa-0.16.9`, `ed25519` и т.д.
- строки ciphersuite'ов включают `MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519` и другие PQ-варианты (XWing, MLKEM768/1024, MLDSA44/65/87);
- в коде есть немедленные значения `0x4F` (например, `movz w1,#0x4f` — 10 вхождений; `movz w2,#0x4f` — 1) — ciphersuite передаётся аргументом, что согласуется с условным выбором;
- также есть строки `MLS 1.0 external init secret`, `ContentType::Application`, `kandai call v1` и т.д.

> Важно: наличие строк в enum OpenMLS само по себе не доказывает использование — поэтому ниже проверена логика выбора на уровне клиентского кода.

### 2. `base.apk` → `lib/arm64-v8a/libapp.so` (Dart AOT, Flutter)

Строки, совпадающие с PQ-логикой веб-клиента:

- `e2e_pq:` (лог поля состояния)
- `Chat encryption upgraded: it's now post-quantum`
- `welcome is not post-quantum`
- `cipher_suites`, `cipher_suite`
- `e2e_required`, `e2e_verified`, `mls_stale`, `mls.db`
- `CONTENT_TYPE_MLS`, `CONTENT_TYPE_MLS_COMMIT`

### 3. Веб-клиент `web.kandai.app` (JS + WASM) — читаемая реализация того же `kandai_mls`

Проверено на актуальной прод-сборке: `https://web.kandai.app/` → `assets/index-B803r247.js` (совпадает с `/tmp/kandai.js`), lazy-чанк `ThemeSwitch-OqIBRCXb.js`, WASM `assets/kandai_mls_bg-CFyrU--L.wasm` (1 380 319 байт, отдаётся с `application/wasm`).

- В WASM экспортирована функция `pqCipherSuite()`; её тело: `00 41 cf 00 0b` = `i32.const 79` (signed LEB128: `cf 00` = `0x4F` = 79).
- В JS:
  - `publishOnce()` вызывает `/v1/mls/device` с `signature_key` и запрашивает информацию по `cipher_suite = this.mls.pqCipherSuite()` (79); сервер возвращает `suites`, клиент считает `have` (классические) и `pq` (для 79), затем генерирует и публикует **оба** набора key packages:
    - `keyPackages(n, false)` / `lastResortKeyPackage(false)` — классические;
    - `keyPackages(n, true)` / `lastResortKeyPackage(true)` — PQ (`0x4F`).
  - условие выбора PQ для чата:
    ```js
    pq(chat, members) {
      const r = this.mls.pqCipherSuite();               // 79 = 0x4F
      return chat.cipherSuites.includes(r) &&
             members.every(s => s.cipherSuites.includes(r));
    }
    ```
  - `create(chat, devices, usePq)`:
    ```js
    const claim = await claimKeys(chatId, deviceIds, usePq ? 0x4F : undefined);
    // POST /v1/chats/:id/mls/claim  { device_ids, cipher_suite?: 0x4F }
    // createGroup(chatId, usePq)  — в WASM: webdevice_createGroup(..., bool use_pq)
    ```
    если `usePq == false`, `cipher_suite` в claim не передаётся → сервер выдаёт классические key packages → группа на классическом DH.
  - `markJoined(chatId)`: если `groupCipherSuite(chatId) === 79`, чат помечается в локальной IndexedDB как `pq:<chatId>`.
  - `acceptWelcome()`: если чат уже помечен PQ, но после join `groupCipherSuite != 79` → группа удаляется, выбрасывается ошибка **`welcome is not post-quantum`** (и идёт повторная попытка).
  - external join: аналогично при даунгрейде — `"not post-quantum — refused"`.
  - история сообщений v2 (`historySeal` / `historyOpen`): если часть истории имеет PQ-формат и нет `pq.secret` → ошибка `post-quantum history part, but no post-quantum key`; при наличии ключа расшифровка идёт через `historyOpen`.
  - событие `e2e_reset` со значением `pq` показывает системное сообщение **`Chat encryption upgraded: it's now post-quantum`** — т.е. предусмотрен апгрейд существующего чата на PQ.
  - флаг сервера `/v1/app/update` → `e2e_required`: при `required=true` fallback на «plain» запрещён (`cannot create the group yet`).

### 4. Подтверждение трактовки `0x004F`

Из исходников `openmls_traits 0.6.0` (зависимость `openmls 0.9.2`, feature `draft-ietf-mls-pq-ciphersuites`):

```rust
/// ML-KEM768 + X25519 (XWing) | AES-GCM128 | SHA2-256 | Ed25519
/// [draft-ietf-mls-pq-ciphersuites] TBD1 (provisional code point)
MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519 = 0x004F,
```

Для этой suite в `hpke_kem_algorithm()` используется `HpkeKemType::XWingKemDraft6` (гибрид ML-KEM-768 + X25519), AEAD — `AesGcm128`, хэш — SHA-256, подпись — Ed25519.

---

## Почему в вашем наблюдении был только обычный Diffie-Hellman без ML-KEM

1. **Условие `pq()` требует поддержки `0x4F` у всех**: и у чата (`chat.cipherSuites`), и у каждого устройства-участника (`members.every(...)`). Если хотя бы одно устройство старой версии / без PQ-key-package, выбирается классический путь.
2. **Классический fallback**: `claim` без `cipher_suite` и `createGroup(..., false)` → группа MLS на классической ciphersuite (обычные DH-варианты вроде X25519 `0x0001`, P-256 `0x0002` и т.д.).
3. **Апгрейд существующих чатов**: PQ включается событием `e2e_reset` со значением `pq`, а до этого чат может быть классическим; клиент сохраняет признак `pq:<chatId>` локально.
4. **Смешанный состав**: один участник без поддержки `0x4F` (или у него не загружены PQ key packages) удерживает весь чат на классическом suite — MLS использует одну ciphersuite на группу.

То есть **ML-KEM в Kandai реально присутствует и используется**, но не безусловно: это гибридный PQ-режим для чатов, где все устройства поддерживают `0x4F`, с прозрачным откатом на классический DH в остальных случаях.

---

## Чем реально шифруются данные (AEAD), а не только обмен ключами

ML-KEM/X25519 **не шифрует сообщения напрямую** — это KEM для HPKE/выработки групповых ключей MLS. Симметричное шифрование контента:

| Что | Алгоритм | Где видно |
|---|---|---|
| Сообщения/файлы/реакции в MLS-чате (PQ suite `0x004F`) | **AES-128-GCM** (AEAD), ключи из MLS key schedule + per-sender ratchet `SecretTree`; hash SHA-256, подпись Ed25519 | `openmls_traits 0.6.0`: для `0x004F` `HpkeAeadType::AesGcm128`, `HashType::Sha2_256`, `SignatureScheme::ED25519` |
| Медиа/вложения (web-клиент) | **AES-256-GCM**: 32-байтный `mediaKey`, чанки 64 КиБ (`V=65536`), 16-байтный тег, 12-байтный IV (счётчик + флаг последнего чанка) | JS: `mediaKey must be 32 bytes`, `crypto.subtle.importKey("raw", ..., "AES-GCM", ...)`, `crypto.subtle.encrypt({name:"AES-GCM", iv: ...})` |
| Звонки | WebRTC **DTLS-SRTP** + LiveKit **FrameCryptor** на **AES-GCM** (`AES/GCM/NoPadding`) для RTP-кадров; `DataPacketCryptor` для data-пакетов | `classes.dex`: `AES/GCM/NoPadding`, `FrameCryptorFactory`, `DataPacketCryptor`; `libjingle_peerconnection_so.so`: `AEAD_AES_128_GCM`, `AEAD_AES_256_GCM`, `SRTP_AEAD_AES_128_GCM`, `SRTP_AEAD_AES_256_GCM` |

**ChaCha20-Poly1305**: в OpenMLS он есть как альтернатива (`MLS_128_DHKEMX25519_CHACHA20POLY1305_SHA256_Ed25519` = `0x0003`, `MLS_128_MLKEM768X25519_CHACHA20POLY1305_SHA384_MLDSA44` = `0x0052`), но выбранная Kandai PQ-suite `0x004F` использует именно **AES-128-GCM**, а не ChaCha20. В `libjingle_peerconnection_so.so` ChaCha20 тоже есть только как часть BoringSSL/TLS-стека, не как выбранный шифр FrameCryptor.

---

## Практическая проверка в рантайме (если нужно подтвердить на своём чате)

- посмотреть `cipher_suites` устройств и группы: `GET /v1/chats/:id/mls` (в ответе `cipher_suites`, `members[].cipher_suites`, `missing[]`);
- проверить, помечен ли чат как PQ (в веб-клиенте — meta `pq:<chatId>`, в мобильном аналоге — признак `e2e_pq`);
- если группа создана до массового обновления или в ней есть участник без `0x4F`, она останется на классическом DH, пока не произойдёт `e2e_reset -> pq` / пересоздание с PQ.

## Итог

- **Первичный анализ верен в части наличия ML-KEM**: в мобильной `libkandai_mls.so` слинкованы `ml-kem-0.3.2`, `ml-dsa-0.1.1`, `module-lattice-0.2.3`, `libcrux-sha3-0.0.10` и OpenMLS 0.9.2 с feature `draft-ietf-mls-pq-ciphersuites`.
- **Уточнение**: используется конкретный гибрид **`0x004F` (ML-KEM-768+X25519/XWing, AES-128-GCM, SHA-256, Ed25519)**, но только при поддержке всеми устройствами; иначе — обычный DH. Это объясняет, почему при первичном наблюдении мог быть виден только классический Diffie-Hellman.
