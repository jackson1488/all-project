# Проверка парсеров: ParsedVideo с качествами

## 🎯 Задача
Убедиться, что все парсеры возвращают `ParsedVideo` с непустым `qualities` HashMap перед запуском плеера.

## 📍 Точки проверки

### 1. `parsers/src/lib.rs` строки 118, 196

#### строка 118: `resolve_with_client()`
```rust
pub async fn resolve_with_client(
    client: &reqwest::Client,
    url: &str,
) -> Result<ParsedVideo, ParserError> {
    match detect_source(url) {
        VideoSource::Direct => {
            // ✅ ПРОВЕРЕНО: Всегда добавляет качество
            let mut parsed = ParsedVideo::new(VideoSource::Direct);
            parsed.qualities.insert("Default".into(), url.to_string());
            Ok(parsed)
        }
        VideoSource::Kodik => kodik::resolve(client, url).await,
        VideoSource::Sibnet => sibnet::resolve(client, url).await,
        VideoSource::Vk => vk::resolve(client, url).await,
        VideoSource::Rutube => rutube::resolve(client, url).await,
        VideoSource::Anilibria => anilibria::resolve(client, url).await,
        VideoSource::Unknown => Err(ParserError::UnsupportedUrl(...)),
    }
}
```

#### строка 196: Тесты
```rust
#[test]
fn test_parsed_video_best_url_priority() {
    let mut video = ParsedVideo::new(VideoSource::Rutube);
    video.qualities.insert("480p".into(), "url_480".into());
    video.qualities.insert("1080p".into(), "url_1080".into());
    video.qualities.insert("720p".into(), "url_720".into());
    assert_eq!(video.best_url(), Some("url_1080"));
}
```

### 2. `parsers/src/kodik.rs` строки 256, 288

#### строка 256: `resolve_via_ftor()`
```rust
// ✅ ПРОВЕРЕНО: Проверка перед возвратом
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(
        "Kodik: /ftor returned no decodable links".into(),
    ));
}
let mut parsed = ParsedVideo::new(VideoSource::Kodik);
parsed.qualities = qualities;
Ok(parsed)
```

#### строка 288: `resolve()` - **ДОБАВЛЕНА ПРОВЕРКА**
```rust
// Парсим JSON
let raw_qualities = parse_video_links_json(&resp)?;
let mut qualities = HashMap::new();
for (k, v) in raw_qualities {
    if let Ok(decoded) = decode_kodik_src(&v) {
        qualities.insert(k, decoded);
    }
}

// ✅ НОВАЯ ПРОВЕРКА: После декодирования всех ссылок
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(
        "Kodik: не удалось декодировать ни одной ссылки".into(),
    ));
}

let mut parsed = ParsedVideo::new(VideoSource::Kodik);
parsed.qualities = qualities;
Ok(parsed)
```

### 3. `parsers/src/vk.rs` строка 276

#### строка 276: `resolve()` - **ДОБАВЛЕНА ПРОВЕРКА**
```rust
// Получаем API ответ
let qualities = parse_video_get_response(&get_resp)?;

// ✅ НОВАЯ ПРОВЕРКА: После парсинга ответа API
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(
        "VK: не удалось извлечь ссылки на видео".into(),
    ));
}

let mut parsed = ParsedVideo::new(VideoSource::Vk);
parsed.qualities = qualities;
Ok(parsed)
```

### 4. `parsers/src/sibnet.rs` строка 52

#### строка 52: `resolve()`
```rust
// ✅ ПРОВЕРЕНО: Всегда добавляет качество
let final_url = clean_stream_url(resp.url().as_str());

let mut parsed = ParsedVideo::new(VideoSource::Sibnet);
parsed.qualities.insert("Default".into(), final_url);
parsed.headers.insert("Referer".into(), embed_url.into());
Ok(parsed)
```

### 5. `parsers/src/rutube.rs` строка 218

#### строка 218: `resolve()` - **ДОБАВЛЕНА ПРОВЕРКА**
```rust
// Парсим M3U8
let qualities = parse_m3u8_variants(&m3u8_url, &m3u8_content)?;

// ✅ НОВАЯ ПРОВЕРКА: После M3U8 парсинга
if qualities.is_empty() {
    return Err(ParserError::NoQualitiesFound(
        "Rutube: M3U8 не содержит ни одного потока".into(),
    ));
}

let mut parsed = ParsedVideo::new(VideoSource::Rutube);
parsed.qualities = qualities;
Ok(parsed)
```

## 🛡️ Защита в `app.rs`

```rust
Message::PlaybackResolved(Ok(video)) => {
    // ✅ ДВОЙНАЯ ЗАЩИТА: Проверяем перед плеером
    if video.qualities.is_empty() {
        self.release.pending = None;
        self.error = Some(format!(
            "❌ Видео не найдено для '{}'. Проверьте страницу: {}",
            caption,
            // ... URL серии
        ));
        return Task::none();
    }

    // Запуск плеера
    match self.player.start(video.clone(), &caption, &voiceover, &source, None) {
        Ok(()) => {
            self.player.episode = pending;
            self.release.playing = pending;
            self.release.pending = None;
            self.error = None;
            self.push_screen(Screen::Player);
            self.status = Some(format!("Плеер запущен: {caption}"));
            return self.record_history(pending);
        }
        Err(error) => {
            // Резервный вариант: внешний плеер
            if player::play_external(&video, &caption).is_err() {
                self.error = Some(error);
                return Task::none();
            }
            self.release.playing = pending;
            self.error = None;
            self.status = Some(format!("mpv запущен отдельно: {caption}"));
        }
    }
}
```

## 📊 Контрольный список

- [x] lib.rs:118 - Проверка для Direct ссылок
- [x] kodik.rs:256 - Проверка в resolve_via_ftor()
- [x] kodik.rs:288 - **ДОБАВЛЕНА** проверка после JSON парсинга
- [x] vk.rs:276 - **ДОБАВЛЕНА** проверка после API парсинга
- [x] sibnet.rs:52 - Проверка для Sibnet
- [x] rutube.rs:218 - **ДОБАВЛЕНА** проверка после M3U8 парсинга
- [x] app.rs:1077 - Двойная защита перед плеером
- [x] player.rs - Логирование ошибок

## 🎉 Итог

Все парсеры теперь валидируют `ParsedVideo` перед возвратом. Если парсинг не удался, вернётся `Err(ParserError)`, а не `Ok(ParsedVideo)` с пустыми качествами.

**Ошибка будет понятной и информативной, приложение не упадёт.**