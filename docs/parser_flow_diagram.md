# 🔄 Как работает парсинг видео - Диаграмма процесса

## 📊 Визуальная диаграмма

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                          Пользователь выбирает серию                          │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │
                                ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│  app.rs: request_episode()                                                  │
│  → net::resolve(url) → PlaybackResolved                                      │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │
                                ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│  parsers/src/lib.rs: resolve_with_client()                                  │
│                                                                              │
│  match detect_source(url) {                                                  │
│    Direct => {                                                               │
│      ✅ lib.rs:118 — добавляет "Default" качество                            │
│      return Ok(parsed)                                                       │
│    }                                                                         │
│    Kodik => { kodik::resolve(...).await }                                   │
│    Sibnet => { sibnet::resolve(...).await }                                  │
│    Vk => { vk::resolve(...).await }                                          │
│    Rutube => { rutube::resolve(...).await }                                  │
│    Anilibria => { anilibria::resolve(...).await }                            │
│  }                                                                           │
└─────┬─────────┬──────────┬──────────┬──────────┬──────────┬─────────────────┘
      │         │          │          │          │
      ▼         ▼          ▼          ▼          ▼
┌─────────┐ ┌───────┐ ┌───────┐ ┌───────┐ ┌───────┐
│ Kodik   │ │ Sibnet│ │  VK   │ │Rutube │ │Anil.  │
│ Parser  │ │ Parser│ │ Parser│ │ Parser│ │ Parser│
└────┬────┘ └───┬───┘ └───┬───┘ └───┬───┘ └───┬───┘
     │          │          │          │
     ▼          ▼          ▼          ▼
┌─────────┐ ┌─────────┐ ┌─────────┐ ┌─────────┐
│ /ftor   │ │ HTML    │ │ API     │ │ M3U8    │
│ → JSON  │ │ → URL   │ │ → files │ │ → variants│
└────┬────┘ └────┬────┘ └────┬────┘ └────┬────┘
     │          │          │          │
     ▼          ▼          ▼          ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│  ❌ ПРОВЕРКА Качеств                                                          │
│                                                                              │
│  if qualities.is_empty() {                                                   │
│    return Err(ParserError::NoQualitiesFound("..."))                          │
│  }                                                                           │
│                                                                              │
│  parsed.qualities = qualities;  // Заполняем                                  │
│  Ok(parsed)  // Возвращаем OK с качествами                                   │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │
                                ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│  app.rs: PlaybackResolved(Ok(video))                                         │
│                                                                              │
│  ❌ ДВОЙНАЯ ПРОВЕРКА                                                        │
│  if video.qualities.is_empty() {                                            │
│    self.error = Some("❌ Видео не найдено...")                               │
│    return Task::none()                                                      │
│  }                                                                           │
│                                                                              │
│  self.player.start(video, ...) → spawn_mpv()                                │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │
                                ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│  player.rs: spawn_mpv()                                                      │
│                                                                              │
│  ❌ ТРЕТЬЯ ПРОВЕРКА                                                        │
│  eprintln!("[DEBUG] Video qualities: {:?}", video.qualities);               │
│  eprintln!("[DEBUG] Best URL: {:?}", video.best_url());                     │
│                                                                              │
│  if video.qualities.is_empty() {                                            │
│    return Err("❌ Видео не найдено...");                                     │
│  }                                                                           │
│                                                                              │
│  let arguments = mpv_arguments(video, ...);                                  │
│  command.spawn() → запускает mpv                                             │
└───────────────────────────────┬─────────────────────────────────────────────┘
                                │
                                ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│  ✅ MPV плеер запущен! 🎉                                                    │
│  Видео играет в окне приложения                                              │
└─────────────────────────────────────────────────────────────────────────────┘
```

## 📍 Проверяемые строки

### 1. **parsers/src/lib.rs:118** ✅
```rust
Direct => {
    let mut parsed = ParsedVideo::new(VideoSource::Direct);
    parsed.qualities.insert("Default".into(), url.to_string());  // Всегда заполняет
    Ok(parsed)
}
```

### 2. **parsers/src/kodik.rs:256** ✅
```rust
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(...));  // Проверка перед возвратом
}
let mut parsed = ParsedVideo::new(VideoSource::Kodik);
parsed.qualities = qualities;
Ok(parsed)
```

### 3. **parsers/src/kodik.rs:288** ✅
```rust
let raw_qualities = parse_video_links_json(&resp)?;
let mut qualities = HashMap::new();
for (k, v) in raw_qualities {
    if let Ok(decoded) = decode_kodik_src(&v) {
        qualities.insert(k, decoded);
    }
}
// ❌ ПРОВЕРКА: После декодирования всех ссылок
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(...));
}
let mut parsed = ParsedVideo::new(VideoSource::Kodik);
parsed.qualities = qualities;
Ok(parsed)
```

### 4. **parsers/src/vk.rs:274** ✅
```rust
let qualities = parse_video_get_response(&get_resp)?;
// ❌ ПРОВЕРКА: После парсинга ответа API
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(...));
}
let mut parsed = ParsedVideo::new(VideoSource::Vk);
parsed.qualities = qualities;
Ok(parsed)
```

### 5. **parsers/src/sibnet.rs:53** ✅
```rust
let final_url = clean_stream_url(resp.url().as_str());
let mut parsed = ParsedVideo::new(VideoSource::Sibnet);
parsed.qualities.insert("Default".into(), final_url);  // Всегда заполняет
Ok(parsed)
```

### 6. **parsers/src/rutube.rs:216** ✅
```rust
let qualities = parse_m3u8_variants(&m3u8_url, &m3u8_content)?;
// ❌ ПРОВЕРКА: После M3U8 парсинга
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(...));
}
let mut parsed = ParsedVideo::new(VideoSource::Rutube);
parsed.qualities = qualities;
Ok(parsed)
```

## 🛡️ Защиты (3 уровня)

### Уровень 1: В парсерах
- Kodik, VK, Rutube проверяют `if qualities.is_empty()`
- Вернут `Err`, если нет качеств

### Уровень 2: В приложении (app.rs:1077)
```rust
if video.qualities.is_empty() {
    self.error = Some("❌ Видео не найдено...");
    return Task::none();
}
```

### Уровень 3: В плеере (player.rs:266-283)
```rust
eprintln!("[DEBUG] Video qualities: {:?}", video.qualities);
if video.qualities.is_empty() {
    return Err("❌ Видео не найдено...");
}
```

## 🎯 Результат

- ✅ Все парсеры валидируют `ParsedVideo`
- ✅ Ошибка информативная
- ✅ Приложение не падает
- ✅ Пользователь видит понятное сообщение

---

**Файл:** `docs/parser_flow_diagram.md`
**Статус:** Все проверки добавлены ✅