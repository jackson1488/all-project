use anixart_parsers::{ParsedVideo, VideoSource};

#[tokio::test]
async fn test_empty_parsed_video_should_error() {
    // Создаём пустой ParsedVideo
    let mut video = ParsedVideo::new(VideoSource::Direct);

    println!("=== Проверка пустого ParsedVideo ===");
    println!("Qualities: {:?}", video.qualities);
    println!("Best URL: {:?}", video.best_url());

    // Проверка: если качества пустые - best_url() вернёт None
    assert!(video.qualities.is_empty(), "Qualities должно быть пустым");
    assert!(video.best_url().is_none(), "Best URL для пустого ParsedVideo должен быть None");

    println!("✅ Проверка пройдена: пустой ParsedVideo не может запустить плеер");
}

#[test]
fn test_normal_parsed_video_should_work() {
    // Создаём нормальный ParsedVideo
    let mut video = ParsedVideo::new(VideoSource::Kodik)
        .with_quality("1080p", "https://example.com/1080.mp4")
        .with_quality("720p", "https://example.com/720.mp4")
        .with_header("Referer", "https://kodik.info/");

    println!("\\n=== Проверка нормального ParsedVideo ===");
    println!("Qualities: {:?}", video.qualities);
    println!("Best URL: {:?}", video.best_url());
    println!("Headers: {:?}", video.headers);

    // Проверка: если есть качества - best_url() вернёт URL
    assert!(!video.qualities.is_empty(), "Qualities не должно быть пустым");
    assert_eq!(video.best_url(), Some("https://example.com/1080.mp4"), "Должно вернуть лучшее качество (1080p)");
    assert_eq!(video.qualities.get("1080p"), Some(&"https://example.com/1080.mp4".to_string()), "Качество 1080p должно быть установлено");
    assert_eq!(video.qualities.get("720p"), Some(&"https://example.com/720.mp4".to_string()), "Качество 720p должно быть установлено");

    println!("✅ Проверка пройдена: нормальный ParsedVideo может запустить плеер");
}

#[test]
fn test_quality_priority() {
    let video = ParsedVideo::new(VideoSource::Rutube)
        .with_quality("480p", "url_480")
        .with_quality("1080p", "url_1080")
        .with_quality("720p", "url_720");

    println!("\\n=== Проверка приоритета качеств ===");
    println!("Qualities: {:?}", video.qualities);
    println!("Best URL: {:?}", video.best_url());

    assert_eq!(video.best_url(), Some("url_1080"), "Приоритет 1080p");
    assert_eq!(video.qualities.get("1080p"), Some(&"url_1080".to_string()));
    assert_eq!(video.qualities.get("720p"), Some(&"url_720".to_string()));
    assert_eq!(video.qualities.get("480p"), Some(&"url_480".to_string()));

    println!("✅ Приоритет: 1080p > 720p > 480p");
}