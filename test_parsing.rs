// Тестовый пример использования ParsedVideo
use anixart_parsers::ParsedVideo;

fn main() {
    // Создаём тестовый ParsedVideo с видео
    let mut video = ParsedVideo::new("Test".to_string());
    video = video.with_quality("1080p", "https://example.com/video_1080p.mp4");
    video = video.with_quality("720p", "https://example.com/video_720p.mp4");
    video = video.with_header("Referer", "https://example.com");

    println!("=== Тест ParsedVideo ===");
    println!("Qualities: {:?}", video.qualities);
    println!("Best URL: {:?}", video.best_url());
    println!("Headers: {:?}", video.headers);

    // Тест с пустыми качествами
    let empty = ParsedVideo::new("Test".to_string());
    println!("\n=== Тест с пустыми качествами ===");
    println!("Qualities: {:?}", empty.qualities);
    println!("Best URL: {:?}", empty.best_url());
}