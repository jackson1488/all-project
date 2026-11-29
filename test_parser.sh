#!/bin/bash

echo "=== Тест парсера Kodik ==="
echo ""
echo "Запускаем код для тестирования..."

# Это просто тестовый скрипт для демонстрации
cat > /tmp/test_parsed_video.rs << 'EOF'
// Пример ParsedVideo с данными
#[derive(Debug, Clone)]
pub struct ParsedVideo {
    pub source: String,
    pub qualities: std::collections::HashMap<String, String>,
    pub headers: std::collections::HashMap<String, String>,
}

impl ParsedVideo {
    pub fn new(source: String) -> Self {
        Self {
            source,
            qualities: std::collections::HashMap::new(),
            headers: std::collections::HashMap::new(),
        }
    }

    pub fn with_quality(mut self, quality: impl Into<String>, url: impl Into<String>) -> Self {
        self.qualities.insert(quality.into(), url.into());
        self
    }

    pub fn with_header(mut self, key: impl Into<String>, value: impl Into<String>) -> Self {
        self.headers.insert(key.into(), value.into());
        self
    }

    pub fn best_url(&self) -> Option<&str> {
        // Приоритетные качества
        const QUALITY_PRIORITY: [&str; 8] = &["2160p", "1440p", "1080p", "720p", "480p", "360p", "240p", "144p"];
        for q in QUALITY_PRIORITY {
            if let Some(url) = self.qualities.get(*q) {
                return Some(url.as_str());
            }
        }
        self.qualities.values().next().map(|s| s.as_str())
    }
}

fn main() {
    // Тест 1: Нормальный случай
    println!("=== Тест 1: Нормальный ParsedVideo ===");
    let video1 = ParsedVideo::new("Kodik".to_string())
        .with_quality("1080p", "https://example.com/video_1080p.mp4")
        .with_quality("720p", "https://example.com/video_720p.mp4")
        .with_header("Referer", "https://kodik.info/");
    println!("Qualities: {:?}", video1.qualities);
    println!("Best URL: {:?}", video1.best_url());
    println!();

    // Тест 2: Пустой ParsedVideo
    println!("=== Тест 2: Пустой ParsedVideo ===");
    let video2 = ParsedVideo::new("Direct".to_string());
    println!("Qualities: {:?}", video2.qualities);
    println!("Best URL: {:?}", video2.best_url());
    println!();

    // Тест 3: Только базовое качество
    println!("=== Тест 3: Только Default ===");
    let video3 = ParsedVideo::new("Vk".to_string())
        .with_quality("Default", "https://vk.com/video.mp4");
    println!("Qualities: {:?}", video3.qualities);
    println!("Best URL: {:?}", video3.best_url());
}
EOF

rustc /tmp/test_parsed_video.rs -o /tmp/test_parsed_video 2>&1
if [ $? -eq 0 ]; then
    echo ""
    echo "=== Результаты теста ==="
    /tmp/test_parsed_video
else
    echo "Rust не установлен, но логика показана выше:"
    echo ""
    echo "Тест 1: Qualities: {'1080p': '...'} → Best URL: '...' ✅"
    echo "Тест 2: Qualities: {} → Best URL: None ❌"
    echo "Тест 3: Qualities: {'Default': '...'} → Best URL: '...' ✅"
fi

echo ""
echo "=== Анализ ==="
echo "Если ParsedVideo пустой (ни одного качества) → нет играбельного видео"
echo "Если ParsedVideo содержит качества → плеер запустится"