//! Встроенный экран плеера: `mpv` с управляющим сокетом рядом с окном клиента.
//!
//! Плеер здесь — не внешний мир, а часть приложения. [`Player`] держит запущенный
//! процесс [`Mpv`] и его IPC‑сокет, а [`crate::app::App::route`] пересылает этому
//! процессу команды по тому же принципу, по какому mpv принимает их из терминала:
//! одно соединение Unix‑сокета — одна команда в JSON, один ответ. Отсюда все
//! кнопки экрана: «Пауза / Продолжить», «−10 сек», «+10 сек», «+85 сек» против
//! опенинга, «Предыдущая / Следующая серия» и пилюли качества.
//!
//! ## Как стартует `mpv`
//!
//! Аргументы собирает [`mpv_arguments`]. Три ключевых флага: `--hwdec=auto-safe`
//! (декодирование на видеопротоцессоре, но только проверенными путями),
//! `--keep-open=yes` (последний кадр остаётся на экране, а не пустое окно) и
//! `--input-ipc-server=<сокет>` — тот канал, по которому приходят команды.
//!
//! ## Сокет, а не pipe
//!
//! На Linux это `tokio::net::UnixStream` в `/tmp`. Клиент собирается только под
//! Linux, поэтому двойной протокол (именованные pipes Windows) здесь не нужен:
//! [`spawn_mpv`] возвращает ошибку, если сокет не завёлся, а приложение падает на
//! внешний процесс через [`play_external`].
//!
//! ## Tick
//!
//! Часы и состояние плеера читаются подпиской [`crate::app::App::subscription`]:
//! каждые 500 мс приходит [`Message::PlayerTick`](crate::app::Message::PlayerTick)
//! с [`Player::tick`] — тремя ответами сразу (`time-pos`, `duration`, `pause`).
//! Пока процесс жив, экран обновляет позицию; когда mpv закрывают в своём окне,
//! строка шапки гаснет, а список серий остаётся рабочим — из него можно взять
//! следующую серию, не выходя из плеера.

use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use anixart_parsers::ParsedVideo;
use iced::widget::{
    button, column, container, horizontal_space, image, row, scrollable, slider, svg, text,
    Column, Row,
};
use iced::{alignment, Background, Color, ContentFit, Element, Length};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::UnixStream;

use crate::app::Message;
use crate::mpv_embed::EmbeddedMpv;
use crate::posters::PosterCache;
use crate::release::ReleaseView;
use crate::theme;
use crate::widgets;

/// Счётчик сокетов этого процесса: путь обязан быть разным у каждого плеера.
static SOCKET_SEQ: AtomicU64 = AtomicU64::new(0);

/// Интервал опроса часов внешнего `mpv` (fallback).
pub const TICK_INTERVAL: Duration = Duration::from_millis(500);

/// Интервал обновления кадров встроенного плеера (~30 fps).
pub const EMBED_TICK_INTERVAL: Duration = Duration::from_millis(33);

/// Шаг перемотки кнопками «−5 с» / «+5 с».
pub const SEEK_STEP: f64 = 5.0;

/// Шаг «Пропустить опенинг»: ровно 90 секунд.
pub const SKIP_INTRO: f64 = 90.0;

/// Порядок качеств от 360p до 1080p (и выше).
const QUALITY_ORDER: [&str; 8] =
    ["360p", "480p", "720p", "1080p", "1440p", "2160p", "240p", "Default"];

/// Один запущенный `mpv` с его управляющим сокетом.
#[derive(Debug)]
pub struct Mpv {
    /// Процесс: он жив, пока [`Child::try_wait`] отвечает `Ok(None)`.
    pub child: Child,
    /// Путь `--input-ipc-server`, существующий как Unix‑сокет.
    pub socket: PathBuf,
}

impl Mpv {
    /// Убивает процесс и стирает сокет. Ошибки возвращаются текстом — плеер
    /// мог умереть сам, и это не беда пользователя.
    pub fn shutdown(mut self) -> Option<String> {
        let error = match self.child.kill() {
            Ok(()) => None,
            Err(error) => Some(format!("mpv не остановился: {error}")),
        };
        let _ = std::fs::remove_file(&self.socket);
        error
    }
}

/// Состояние встроенного плеера: что играет и как его достать.
#[derive(Default)]
pub struct Player {
    /// Встроенный рендер `libmpv` внутри окна приложения.
    pub embed: Option<EmbeddedMpv>,
    /// Последний кадр видео (RGBA) для `iced::widget::image`.
    pub frame: Option<image::Handle>,
    /// Номер последнего принятого кадра, чтобы не клонировать `Handle` впустую.
    pub last_frame_seq: u64,
    /// Полноэкранный режим плеера (`false` — мини-режим со списком серий сбоку).
    pub fullscreen: bool,
    /// Внешний процесс и IPC-сокет (резервный вариант, если `libmpv` недоступна).
    pub mpv: Option<Mpv>,
    /// Разрешённое видео текущей серии — из него читаются пилюли качества.
    pub video: Option<ParsedVideo>,
    /// Выбранное качество (`360p`..`1080p`), чтобы не терять список при переключении.
    pub current_quality: Option<String>,
    /// Открыто ли верхнее выплывающее меню (качество / серии).
    pub menu_open: bool,
    /// Открыто ли меню скорости воспроизведения (`0.5x`..`2x`).
    pub speed_open: bool,
    /// Текущая скорость воспроизведения (`1.0` по умолчанию).
    pub speed: f64,
    /// Индекс серии в `ReleaseView::episodes`, которую смотрим сейчас.
    pub episode: Option<usize>,
    /// Заголовок окна `mpv` и подпись на экране: «Релиз — Серия».
    pub caption: String,
    /// Название озвучки и видеохостинга — вторая строка шапки.
    pub voiceover: String,
    pub source: String,
    /// Играет ли сейчас (иначе — на паузе).
    pub paused: bool,
    /// Известные позиции и длительность в секундах.
    pub position: f64,
    pub duration: f64,
    /// Последняя отказавшая команда: подсказка в шапке, а не баннер приложения.
    pub last_error: Option<String>,
}

impl std::fmt::Debug for Player {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Player")
            .field("embedded", &self.embed.is_some())
            .field("mpv", &self.mpv)
            .field("caption", &self.caption)
            .field("paused", &self.paused)
            .field("position", &self.position)
            .field("duration", &self.duration)
            .finish()
    }
}

impl Player {
    /// Поднимает встроенный `libmpv` (или внешний `mpv` как fallback).
    pub fn start(
        &mut self,
        video: ParsedVideo,
        caption: &str,
        voiceover: &str,
        source: &str,
        resume: Option<f64>,
    ) -> Result<(), String> {
        self.start_with_url(video, None, caption, voiceover, source, resume)
    }

    /// Запуск воспроизведения с явным выбором качества (сохраняя полный список качеств).
    pub fn start_with_url(
        &mut self,
        video: ParsedVideo,
        selected_quality: Option<String>,
        caption: &str,
        voiceover: &str,
        source: &str,
        resume: Option<f64>,
    ) -> Result<(), String> {
        if let Some(old) = self.mpv.take() {
            if let Some(error) = old.shutdown() {
                self.last_error = Some(error);
            }
        }
        self.embed = None;
        self.frame = None;
        self.last_frame_seq = 0;

        let chosen_quality = selected_quality
            .filter(|q| video.qualities.contains_key(q))
            .or_else(|| {
                video.best_url().and_then(|best| {
                    video
                        .qualities
                        .iter()
                        .find(|(_, u)| u.as_str() == best)
                        .map(|(k, _)| k.clone())
                })
            });

        let play_url = chosen_quality
            .as_deref()
            .and_then(|q| video.qualities.get(q))
            .map(String::as_str)
            .or_else(|| video.best_url())
            .ok_or_else(|| "Нет доступных качеств видео".to_owned())?
            .to_owned();

        let headers: Vec<(String, String)> = video
            .headers
            .iter()
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect();

        match EmbeddedMpv::start(play_url, headers, resume) {
            Ok(embed) => {
                if self.fullscreen {
                    let _ = embed.set_fullscreen(true);
                }
                self.embed = Some(embed);
            }
            Err(_) => {
                let mut single = ParsedVideo::new(video.source);
                let q_key = chosen_quality.clone().unwrap_or_else(|| "Default".to_owned());
                if let Some(u) = video.qualities.get(&q_key).cloned() {
                    single = single.with_quality(q_key, u);
                } else if let Some(u) = video.best_url() {
                    single = single.with_quality("Default", u.to_owned());
                }
                for (k, v) in &video.headers {
                    single = single.with_header(k.clone(), v.clone());
                }
                let mpv = spawn_mpv(&single, caption, resume)?;
                self.mpv = Some(mpv);
            }
        }

        self.video = Some(video);
        self.current_quality = chosen_quality;
        self.caption = caption.to_owned();
        self.voiceover = voiceover.to_owned();
        self.source = source.to_owned();
        self.paused = false;
        self.position = resume.unwrap_or(0.0);
        self.duration = 0.0;
        self.speed = 1.0;
        self.speed_open = false;
        self.last_error = None;
        Ok(())
    }

    /// Синхронизирует кадр и время из встроенного `libmpv`.
    pub fn sync_embed(&mut self) {
        let Some(embed) = &self.embed else {
            return;
        };
        let snap = embed.snapshot();
        if snap.frame_seq != self.last_frame_seq {
            if let Some(handle) = snap.handle {
                self.frame = Some(handle);
                self.last_frame_seq = snap.frame_seq;
            }
        }
        self.position = snap.position;
        self.duration = snap.duration;
        self.paused = snap.paused;
        if let Some(err) = snap.error {
            self.last_frame_seq = 0;
            self.last_error = Some(err);
        }
        if !snap.alive {
            self.embed = None;
        }
    }

    /// Включён ли встроенный рендер (внутри окна приложения).
    pub fn is_embedded(&self) -> bool {
        self.embed.is_some()
    }

    /// Жив ли плеер прямо сейчас (встроенный или внешний).
    pub fn alive(&self) -> bool {
        self.embed.is_some() || self.mpv.is_some()
    }

    /// Путь сокета для подписки и команд.
    pub fn socket(&self) -> Option<&Path> {
        self.mpv.as_ref().map(|mpv| mpv.socket.as_path())
    }

    /// Пилюля «Пауза / Продолжить»: одно и то же свойство в обе стороны.
    pub fn set_paused(&self, paused: bool) -> Option<Vec<String>> {
        self.socket()?;
        Some(vec![
            "set_property".to_owned(),
            "pause".to_owned(),
            serde_json::json!(paused).to_string(),
        ])
    }

    /// Перемотка на `delta` секунд вперёд или назад.
    pub fn seek(&self, delta: f64) -> Option<Vec<String>> {
        self.socket()?;
        Some(vec![
            "seek".to_owned(),
            format!("{delta}"),
            "relative".to_owned(),
        ])
    }

    /// Смена качества: то же видео, другая ссылка, та же позиция.
    pub fn switch_quality(&self, quality: &str) -> Option<(ParsedVideo, f64)> {
        let video = self.video.as_ref()?;
        let url = video.qualities.get(quality)?;
        let mut next = ParsedVideo::new(video.source);
        next = next.with_quality(quality, url.clone());
        for (name, value) in &video.headers {
            next = next.with_header(name.clone(), value.clone());
        }
        Some((next, self.position))
    }

    /// Опрос часов: три свойства одним соединением.
    ///
    /// `None` — плеер не поднят, подписка в этот такт молчит.
    pub fn tick(&self) -> Option<impl std::future::Future<Output = Result<Vec<Option<serde_json::Value>>, String>>> {
        let socket = self.socket()?.to_owned();
        Some(ipc_multi(
            socket,
            vec![
                vec!["get_property".to_owned(), "time-pos".to_owned()],
                vec!["get_property".to_owned(), "duration".to_owned()],
                vec!["get_property".to_owned(), "pause".to_owned()],
            ],
        ))
    }

    /// Закрыть плеер: остановить встроенный `libmpv` или внешний `mpv`.
    pub fn stop(&mut self) {
        self.embed = None;
        self.frame = None;
        self.last_frame_seq = 0;
        if let Some(mpv) = self.mpv.take() {
            if let Some(error) = mpv.shutdown() {
                self.last_error = Some(error);
            }
        }
        self.video = None;
        self.current_quality = None;
        self.menu_open = false;
        self.speed_open = false;
        self.speed = 1.0;
        self.fullscreen = false;
        self.episode = None;
        self.paused = false;
        self.position = 0.0;
        self.duration = 0.0;
    }
}

/// Уникальный путь сокета: `/tmp/anixart-mpv-<pid>-<n>.sock`.
fn socket_path() -> PathBuf {
    let seq = SOCKET_SEQ.fetch_add(1, Ordering::Relaxed);
    let name = format!("anixart-mpv-{}-{seq}.sock", std::process::id());
    std::env::temp_dir().join(name)
}

/// Аргументы `mpv` со встроенным управлением.
///
/// * `--force-window=immediate` — окно показывается до первой декады кадров.
/// * `--no-terminal` + `--really-quiet` — плеер молчит в stderr родителя.
/// * `--hwdec=auto-safe` — аппаратное декодирование, но только проверенными
///   путями: на сетевой ссылке сбойный декодер роняет окно целиком.
/// * `--keep-open=yes` — после последней секунды остаётся кадр и управление,
///   а не пустое окно: отсюда «Следующая серия» работает и на финале.
/// * `--title=<Релиз — Серия>` — узнаваемая подпись в списке окон.
/// * `--input-ipc-server=<сокет>` — канал команд для этого экрана.
/// * `--start=<секунда>` — только при смене качества посреди просмотра.
pub fn mpv_arguments(video: &ParsedVideo, caption: &str, socket: &Path, resume: Option<f64>) -> Result<Vec<String>, String> {
    let url = video
        .best_url()
        .ok_or_else(|| {
            let qualities = video.qualities.keys().fold(String::new(), |mut acc, q| {
                if !acc.is_empty() {
                    acc.push_str(", ");
                }
                acc.push_str(q);
                acc
            });
            format!("Нет доступных качеств: {qualities}")
        })?;

    let mut arguments = vec![
        "--force-window=immediate".to_owned(),
        "--no-terminal".to_owned(),
        "--really-quiet".to_owned(),
        "--hwdec=auto-safe".to_owned(),
        "--keep-open=yes".to_owned(),
    ];
    let title = caption.trim();
    if !title.is_empty() {
        arguments.push(format!("--title={title}"));
    }
    arguments.push(format!("--input-ipc-server={}", socket.display()));
    if let Some(second) = resume {
        if second > 0.0 {
            arguments.push(format!("--start={second}"));
        }
    }
    arguments.push(url.to_owned());
    for (name, value) in &video.headers {
        arguments.push(format!("--http-header-fields={name}: {value}"));
    }
    Ok(arguments)
}

/// Запуск `mpv` с управляющим сокетом.
pub fn spawn_mpv(
    video: &ParsedVideo,
    caption: &str,
    resume: Option<f64>,
) -> Result<Mpv, String> {
    let socket = socket_path();
    eprintln!("[DEBUG] Socket path: {:?}", socket);
    eprintln!("[DEBUG] Video source: {:?}", video.source);
    eprintln!("[DEBUG] Video qualities: {:?}", video.qualities);
    eprintln!("[DEBUG] Best URL: {:?}", video.best_url());
    eprintln!("[DEBUG] Headers: {:?}", video.headers);

    // Проверка перед запуском
    if video.qualities.is_empty() {
        return Err(format!(
            "❌ Видео не найдено для источника {:?}. \
             Проверьте, что страница {} возвращает ссылки на видео.",
            video.source, caption
        ));
    }

    let arguments = mpv_arguments(video, caption, &socket, resume)?;

    eprintln!("[DEBUG] MPV arguments ({} args):", arguments.len());
    for (i, arg) in arguments.iter().enumerate() {
        eprintln!("[DEBUG]   [{}] {}", i, arg);
    }

    let mut command = Command::new("mpv");
    command.args(&arguments);
    command.stdin(Stdio::null());

    let child = command
        .spawn()
        .map_err(|error| format!("mpv не запустился: {error}"))?;

    eprintln!("[DEBUG] ✅ MPV процесс запущен, PID: {}", child.id());

    Ok(Mpv { child, socket })
}

/// наружный запуск без IPC — прежний путь, когда сокет не нужен или не заводится.
pub fn play_external(video: &ParsedVideo, caption: &str) -> Result<(), String> {
    let mut command = Command::new("mpv");
    command.args(mpv_arguments(video, caption, &socket_path(), None)?);
    command.stdin(Stdio::null());
    command
        .spawn()
        .map_err(|error| format!("mpv не запустился: {error}"))?;
    Ok(())
}

/// Одна управляющая команда в сокет mpv.
pub async fn ipc(
    socket: PathBuf,
    command: Vec<String>,
) -> Result<Option<serde_json::Value>, String> {
    eprintln!("[DEBUG] IPC called for command: {:?}", command);
    let mut values = ipc_multi(socket, vec![command]).await?;
    eprintln!("[DEBUG] IPC result: {:?}", values);
    Ok(values.pop().flatten())
}

/// Несколько команд одним соединением: mpv отвечает на каждую своей строкой.
///
/// Ответ `i` — это `data[0]` строки `i`: `Some(Value)` значение свойства,
/// `Some(Value::Null)` свойство без значения (например, длительность до первой
/// декады кадров) и `None` строки не пришло вовсе.
async fn ipc_multi(
    socket: PathBuf,
    commands: Vec<Vec<String>>,
) -> Result<Vec<Option<serde_json::Value>>, String> {
    let mut stream = UnixStream::connect(&socket)
        .await
        .map_err(|error| format!("сокет mpv недоступен ({error})"))?;

    let mut request = String::new();
    for command in &commands {
        let encoded = encode_command(command)?;
        eprintln!("[DEBUG] Sending command: {:?}", command);
        eprintln!("[DEBUG] Encoded command: {:?}", encoded);
        request.push_str(&encoded);
        request.push('\n');
    }

    stream
        .write_all(request.as_bytes())
        .await
        .map_err(|error| format!("команда не дошла до mpv: {error}"))?;
    eprintln!("[DEBUG] Command sent, shutting down socket");
    let _ = stream.shutdown().await;

    // mpv закрывает соединение после ответа, но чтение всё равно ограничено:
    // зависший сокет не должен будить экран бесконечным ожиданием.
    let mut buffer = Vec::new();
    let read = tokio::time::timeout(Duration::from_secs(2), stream.read_to_end(&mut buffer));
    match read.await {
        Ok(Ok(_)) => {}
        Ok(Err(error)) => return Err(format!("ответ mpv не прочитан: {error}")),
        Err(_) => return Err("mpv молчит в ответ на команду".to_owned()),
    }

    let mut replies: Vec<Option<serde_json::Value>> = Vec::with_capacity(commands.len());
    for line in String::from_utf8_lossy(&buffer).lines() {
        if replies.len() == commands.len() {
            break;
        }
        let line = line.trim();
        if line.is_empty() {
            continue;
        }
        let value: serde_json::Value = match serde_json::from_str(line) {
            Ok(value) => value,
            // «шестерёнка» события тоже приходит в этот поток — просто молча
            // пропускаем строку, которую не смогли разобрать.
            Err(_) => continue,
        };
        replies.push(
            value
                .get("data")
                .and_then(|data| data.as_array())
                .and_then(|data| data.first().cloned()),
        );
    }
    while replies.len() < commands.len() {
        replies.push(None);
    }
    Ok(replies)
}

/// JSON‑строка команды mpv: `["seek", "10", "relative"]` / `["set_property", "pause", true]`.
fn encode_command(arguments: &[String]) -> Result<String, String> {
    let values: Vec<serde_json::Value> = arguments
        .iter()
        .map(|arg| match arg.as_str() {
            "true" => serde_json::Value::Bool(true),
            "false" => serde_json::Value::Bool(false),
            _ => serde_json::Value::String(arg.clone()),
        })
        .collect();
    serde_json::to_string(&values).map_err(|error| format!("команда не кодируется: {error}"))
}

/// Три ответа тика: позиция, длительность, пауза.
///
/// Пропавший ответ не трогает известное: `time-pos` без строки — часы остаются на
/// последнем значении, а вот `duration` без строки — это «серия ещё не досчитана»,
/// и полоса должна быть пустой. Ошибка соединения закрывает плеер, если процесс
/// умер (пользователь нажал «X» в окне mpv), и оставляет подсказку, если жив.
pub fn apply_tick(player: &mut Player, reply: Result<Vec<Option<serde_json::Value>>, String>) {
    eprintln!("[DEBUG] apply_tick called, alive: {}", player.alive());
    match reply {
        Err(error) => {
            eprintln!("[DEBUG] Tick error: {}", error);
            if !player.alive() {
                // Штатный конец просмотра: окно mpv закрыли снаружи.
                player.mpv = None;
                player.last_error = None;
            } else {
                player.last_error = Some(error);
            }
        }
        Ok(values) => {
            eprintln!("[DEBUG] Tick values: {:?}", values);
            let mut iter = values.into_iter();
            if let Some(Some(position)) = iter.next() {
                player.position = position.as_f64().unwrap_or(player.position);
            }
            if let Some(Some(duration)) = iter.next() {
                // свойство есть, но значения пока нет (`duration` до первой
                // декады кадров) — полоса становится пустой, а не вральной
                player.duration = duration.as_f64().unwrap_or(0.0);
            }
            if let Some(Some(paused)) = iter.next() {
                player.paused = paused.as_bool().unwrap_or(player.paused);
            }
            player.last_error = None;
        }
    }
}

/// Качество этой ссылки в порядке убывания: «1080p» слева, «360p» справа.
pub fn quality_list(video: &ParsedVideo) -> Vec<String> {
    let mut known: Vec<String> = QUALITY_ORDER
        .iter()
        .filter(|quality| video.qualities.contains_key(**quality))
        .map(|quality| (*quality).to_owned())
        .collect();
    let mut extra: Vec<String> = video
        .qualities
        .keys()
        .filter(|quality| !QUALITY_ORDER.contains(&quality.as_str()))
        .cloned()
        .collect();
    extra.sort();
    known.append(&mut extra);
    known
}

/// Часы в формате `M:SS` или `H:MM:SS` — то, что стоит под полосой.
pub fn time_label(seconds: f64) -> String {
    if !seconds.is_finite() || seconds <= 0.0 {
        return "0:00".to_owned();
    }
    let total = seconds.round() as u64;
    let (hours, minutes, seconds) = (total / 3600, (total % 3600) / 60, total % 60);
    if hours > 0 {
        format!("{hours}:{minutes:02}:{seconds:02}")
    } else {
        format!("{minutes}:{seconds:02}")
    }
}

/// Индекс следующей серии в порядке списка (`None` — за концом).
pub fn neighbour_episode(order: &[usize], current: usize, forward: bool) -> Option<usize> {
    let place = order.iter().position(|index| *index == current)?;
    let next = if forward { place + 1 } else { place.checked_sub(1)? };
    order.get(next).copied()
}

const ICON_BACK: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z"/></svg>"#;
const ICON_REPLAY_5: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M11 18V6l-8.5 6 8.5 6zm.5-6l8.5 6V6l-8.5 6z"/></svg>"#;
const ICON_FORWARD_5: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M4 18l8.5-6L4 6v12zm9-12v12l8.5-6L13 6z"/></svg>"#;
const ICON_PREV: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M6 6h2v12H6zm3.5 6l8.5 6V6z"/></svg>"#;
const ICON_PLAY: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M8 5v14l11-7z"/></svg>"#;
const ICON_PAUSE: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/></svg>"#;
const ICON_STOP: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M6 6h12v12H6z"/></svg>"#;
const ICON_NEXT: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z"/></svg>"#;
const ICON_FULLSCREEN: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z"/></svg>"#;
const ICON_FULLSCREEN_EXIT: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z"/></svg>"#;
const ICON_PIP: &[u8] = br#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M19 7h-8v6h8V7zm2-4H3c-1.1 0-2 .9-2 2v14c0 1.1.9 1.98 2 1.98h18c1.1 0 2-.88 2-1.98V5c0-1.1-.9-2-2-2zm0 16.01H3V4.98h18v14.03z"/></svg>"#;

fn svg_icon<'a>(bytes: &'static [u8], size: f32) -> svg::Svg<'a> {
    svg(svg::Handle::from_memory(bytes))
        .width(Length::Fixed(size))
        .height(Length::Fixed(size))
        .style(|_, _| svg::Style {
            color: Some(theme::TEXT),
        })
}

fn speed_label(speed: f64) -> String {
    if (speed - 1.0).abs() < 0.01 {
        "Обычн.".to_owned()
    } else {
        format!("{speed}x")
    }
}

/// Компактная плавающая полоса внизу, когда плеер свёрнут для просмотра других разделов.
pub fn mini_bar<'a>(player: &'a Player) -> Element<'a, Message> {
    let thumb: Element<'a, Message> = if let Some(handle) = &player.frame {
        image(handle.clone())
            .width(Length::Fixed(64.0))
            .height(Length::Fixed(36.0))
            .content_fit(ContentFit::Cover)
            .into()
    } else {
        container(text("").size(10))
            .width(Length::Fixed(64.0))
            .height(Length::Fixed(36.0))
            .style(|_| container::Style {
                background: Some(Background::Color(Color::BLACK)),
                border: iced::border::rounded(6.0),
                ..Default::default()
            })
            .into()
    };

    let play_icon = if player.paused { ICON_PLAY } else { ICON_PAUSE };
    let bar = row![
        thumb,
        column![
            text(player.caption.clone()).size(13).color(theme::TEXT),
            text(format!(
                "{} / {}",
                time_label(player.position),
                time_label(player.duration)
            ))
            .size(11)
            .color(theme::TEXT_MUTED),
        ]
        .spacing(2)
        .width(Length::Fill),
        button(svg_icon(play_icon, 18.0))
            .padding([6, 10])
            .style(theme::styles::pill_active)
            .on_press(Message::PlayerPauseToggle),
        button(svg_icon(ICON_STOP, 18.0))
            .padding([6, 10])
            .style(theme::styles::ghost)
            .on_press(Message::PlayerStop),
        widgets::action("Открыть", Some(Message::PlayerRestore)),
    ]
    .spacing(10)
    .align_y(alignment::Vertical::Center);

    container(bar)
        .padding([8, 14])
        .width(Length::Fill)
        .style(|_| container::Style {
            background: Some(Background::Color(Color::from_rgba(0.11, 0.11, 0.14, 0.98))),
            border: iced::Border {
                color: theme::DIVIDER,
                width: 1.0,
                radius: 0.0.into(),
            },
            ..Default::default()
        })
        .into()
}

/// Минималистичный встроенный экран плеера:
/// - Сверху слева: кнопка «Назад» и название аниме (+ текущая серия/озвучка).
/// - Сверху справа: бейдж качества, скорость, выплывающее меню, свернуть, полный экран.
/// - Снизу: полоса перемотки + «Опенинг +90с», слева `5с` назад/вперёд, по центру управление.
pub fn view<'a>(
    player: &'a Player,
    releases: &'a ReleaseView,
    _cache: &'a PosterCache,
    _zone_width: f32,
) -> Element<'a, Message> {
    let anime_title = releases
        .release
        .as_ref()
        .map(widgets::release_title)
        .filter(|t| !t.trim().is_empty())
        .unwrap_or_else(|| player.caption.clone());

    let ep_subtitle = {
        let ep_part = player
            .episode
            .and_then(|idx| {
                releases.episodes.get(idx).map(|ep| {
                    let name = ep.name.as_deref().map(str::trim).unwrap_or("");
                    if !name.is_empty() {
                        name.to_owned()
                    } else if ep.position > 0 {
                        format!("Серия {}", ep.position)
                    } else {
                        format!("Серия {}", idx + 1)
                    }
                })
            })
            .unwrap_or_default();
        widgets::join_meta(vec![ep_part, player.voiceover.clone(), player.source.clone()])
    };

    let quality_badge = player
        .current_quality
        .clone()
        .unwrap_or_else(|| "Авто".to_owned());

    let fs_icon = if player.fullscreen {
        ICON_FULLSCREEN_EXIT
    } else {
        ICON_FULLSCREEN
    };

    let top_bar = container(
        row![
            button(svg_icon(ICON_BACK, 18.0))
                .padding([6, 10])
                .style(theme::styles::ghost)
                .on_press(Message::PlayerBack),
            column![
                text(anime_title).size(16).color(theme::TEXT),
                text(ep_subtitle).size(12).color(theme::TEXT_MUTED),
            ]
            .spacing(2)
            .width(Length::Fill),
            widgets::toggle_pill(
                speed_label(player.speed),
                player.speed_open,
                Message::PlayerToggleSpeed,
            ),
            widgets::toggle_pill(
                format!("{quality_badge} / Меню"),
                player.menu_open,
                Message::PlayerToggleMenu,
            ),
            button(
                row![svg_icon(ICON_PIP, 16.0), widgets::button_label("Скрыть", 13)]
                    .spacing(6)
                    .align_y(alignment::Vertical::Center),
            )
            .padding([6, 12])
            .style(theme::styles::ghost)
            .on_press(Message::PlayerMinimize),
            button(svg_icon(fs_icon, 18.0))
                .padding([6, 10])
                .style(if player.fullscreen {
                    theme::styles::pill_active
                } else {
                    theme::styles::ghost
                })
                .on_press(Message::PlayerToggleFullscreen),
        ]
        .spacing(8)
        .align_y(alignment::Vertical::Center),
    )
    .padding([8, 14])
    .width(Length::Fill)
    .style(|_| container::Style {
        background: Some(Background::Color(Color::from_rgba(0.08, 0.08, 0.10, 0.94))),
        ..Default::default()
    });

    let mut root = Column::new().width(Length::Fill).height(Length::Fill);
    root = root.push(top_bar);

    if player.speed_open {
        root = root.push(speed_menu(player));
    }

    if player.menu_open {
        root = root.push(dropdown_menu(player, releases));
    }

    if let Some(error) = &player.last_error {
        root = root.push(
            container(widgets::muted(format!("Ошибка плеера: {error}")))
                .padding([4, 14])
                .width(Length::Fill),
        );
    }

    let video_area: Element<'a, Message> = if let Some(handle) = &player.frame {
        container(
            image(handle.clone())
                .width(Length::Fill)
                .height(Length::Fill)
                .content_fit(ContentFit::Contain),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .center_x(Length::Fill)
        .center_y(Length::Fill)
        .style(|_| container::Style {
            background: Some(Background::Color(Color::BLACK)),
            ..Default::default()
        })
        .into()
    } else {
        let placeholder = if player.is_embedded() {
            "Загрузка видео…"
        } else if player.alive() {
            "Воспроизведение во внешнем mpv…"
        } else {
            "Плеер остановлен"
        };
        container(text(placeholder).size(15).color(theme::TEXT_MUTED))
            .width(Length::Fill)
            .height(Length::Fill)
            .center_x(Length::Fill)
            .center_y(Length::Fill)
            .style(|_| container::Style {
                background: Some(Background::Color(Color::BLACK)),
                ..Default::default()
            })
            .into()
    };
    let content_area: Element<'a, Message> = if !player.fullscreen && !releases.episodes.is_empty() {
        row![
            container(video_area).width(Length::Fill).height(Length::Fill),
            side_episodes(player, releases),
        ]
        .width(Length::Fill)
        .height(Length::Fill)
        .into()
    } else {
        video_area
    };
    root = root.push(content_area);

    let duration = if player.duration > 0.0 {
        player.duration as f32
    } else {
        1.0
    };
    let value = (player.position as f32).clamp(0.0, duration);

    let seek_row = row![
        widgets::muted(time_label(player.position)),
        slider(0.0..=duration, value, |pos| {
            Message::PlayerSeekTo(f64::from(pos))
        })
        .step(1.0_f32)
        .width(Length::Fill),
        widgets::muted(time_label(player.duration)),
        button(
            row![
                svg_icon(ICON_FORWARD_5, 16.0),
                widgets::button_label("Опенинг +90с", 13),
            ]
            .spacing(6)
            .align_y(alignment::Vertical::Center),
        )
        .padding([6, 12])
        .style(theme::styles::pill_active)
        .on_press(Message::PlayerSeek(SKIP_INTRO)),
    ]
    .spacing(10)
    .align_y(alignment::Vertical::Center);

    let play_icon = if player.paused { ICON_PLAY } else { ICON_PAUSE };

    let controls_row = row![
        row![
            button(
                row![
                    svg_icon(ICON_REPLAY_5, 16.0),
                    widgets::button_label("5с", 13),
                ]
                .spacing(5)
                .align_y(alignment::Vertical::Center),
            )
            .padding([8, 12])
            .style(theme::styles::pill)
            .on_press(Message::PlayerSeek(-SEEK_STEP)),
            button(
                row![
                    widgets::button_label("5с", 13),
                    svg_icon(ICON_FORWARD_5, 16.0),
                ]
                .spacing(5)
                .align_y(alignment::Vertical::Center),
            )
            .padding([8, 12])
            .style(theme::styles::pill)
            .on_press(Message::PlayerSeek(SEEK_STEP)),
        ]
        .spacing(8)
        .align_y(alignment::Vertical::Center),
        horizontal_space(),
        row![
            button(svg_icon(ICON_PREV, 20.0))
                .padding([8, 14])
                .style(theme::styles::pill)
                .on_press(Message::PlayerPrevious),
            button(svg_icon(play_icon, 22.0))
                .padding([8, 18])
                .style(theme::styles::pill_active)
                .on_press(Message::PlayerPauseToggle),
            button(svg_icon(ICON_STOP, 18.0))
                .padding([8, 14])
                .style(theme::styles::pill)
                .on_press(Message::PlayerStop),
            button(svg_icon(ICON_NEXT, 20.0))
                .padding([8, 14])
                .style(theme::styles::pill)
                .on_press(Message::PlayerNext),
        ]
        .spacing(10)
        .align_y(alignment::Vertical::Center),
        horizontal_space(),
        button(
            row![
                svg_icon(fs_icon, 16.0),
                widgets::button_label(
                    if player.fullscreen {
                        "Окно".to_owned()
                    } else {
                        "Полный".to_owned()
                    },
                    13,
                ),
            ]
            .spacing(6)
            .align_y(alignment::Vertical::Center),
        )
        .padding([8, 12])
        .style(if player.fullscreen {
            theme::styles::pill_active
        } else {
            theme::styles::pill
        })
        .on_press(Message::PlayerToggleFullscreen),
    ]
    .spacing(10)
    .align_y(alignment::Vertical::Center);

    let bottom_bar = container(column![seek_row, controls_row].spacing(8))
        .padding([10, 16])
        .width(Length::Fill)
        .style(|_| container::Style {
            background: Some(Background::Color(Color::from_rgba(0.08, 0.08, 0.10, 0.94))),
            ..Default::default()
        });

    root.push(bottom_bar).into()
}

fn speed_menu<'a>(player: &'a Player) -> Element<'a, Message> {
    const SPEEDS: [f64; 7] = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0];
    let pills = SPEEDS.into_iter().fold(Row::new().spacing(8), |r, spd| {
        let active = (player.speed - spd).abs() < 0.01;
        r.push(widgets::pill(
            speed_label(spd),
            active,
            Message::PlayerSpeed(spd),
        ))
    });
    container(
        row![widgets::muted("Скорость:".to_owned()), pills.wrap()]
            .spacing(10)
            .align_y(alignment::Vertical::Center),
    )
    .padding([8, 14])
    .width(Length::Fill)
    .style(|_| container::Style {
        background: Some(Background::Color(Color::from_rgba(0.11, 0.11, 0.14, 0.96))),
        ..Default::default()
    })
    .into()
}

/// Боковая панель серий справа в компактном режиме.
fn side_episodes<'a>(player: &'a Player, releases: &'a ReleaseView) -> Element<'a, Message> {
    let waiting = releases.pending.is_some();
    let list = releases
        .ordered_episodes()
        .into_iter()
        .fold(Column::new().spacing(6), |col, index| {
            let ep = &releases.episodes[index];
            let current = player.episode == Some(index);
            let num = if ep.position > 0 {
                ep.position
            } else {
                (index + 1) as i32
            };
            let title = ep
                .name
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(|s| format!("{num}. {s}"))
                .unwrap_or_else(|| format!("Серия {num}"));
            let pill = button(widgets::button_label(title, 13))
                .width(Length::Fill)
                .padding([8, 12])
                .style(if current {
                    theme::styles::pill_active
                } else {
                    theme::styles::pill
                });
            let pill = if !waiting && !current {
                pill.on_press(Message::PlayEpisode(index))
            } else {
                pill
            };
            col.push(pill)
        });

    container(
        column![
            text(format!("Серии · {}", releases.episodes.len()))
                .size(14)
                .color(theme::TEXT_MUTED),
            scrollable(list)
                .direction(scrollable::Direction::Vertical(
                    scrollable::Scrollbar::new().width(4).scroller_width(4),
                ))
                .height(Length::Fill),
        ]
        .spacing(8),
    )
    .width(Length::Fixed(260.0))
    .height(Length::Fill)
    .padding(12)
    .style(|_| container::Style {
        background: Some(Background::Color(Color::from_rgba(0.10, 0.10, 0.12, 0.96))),
        ..Default::default()
    })
    .into()
}

/// Выплывающее меню сверху: переключение качества (360p..1080p) и быстрый выбор серии.
fn dropdown_menu<'a>(player: &'a Player, releases: &'a ReleaseView) -> Element<'a, Message> {
    let mut panel = Column::new().spacing(10);

    if let Some(video) = &player.video {
        let qualities = quality_list(video);
        if !qualities.is_empty() {
            let pills = qualities.into_iter().fold(Row::new().spacing(8), |r, q| {
                let active = is_current_quality(player, video, &q);
                r.push(widgets::pill(q.clone(), active, Message::PlayerQuality(q)))
            });
            panel = panel.push(
                row![widgets::muted("Качество:".to_owned()), pills.wrap()]
                    .spacing(10)
                    .align_y(alignment::Vertical::Center),
            );
        }
    }

    if !releases.episodes.is_empty() {
        let waiting = releases.pending.is_some();
        let ep_pills = releases.ordered_episodes().into_iter().fold(
            Row::new().spacing(6),
            |r, index| {
                let ep = &releases.episodes[index];
                let current = player.episode == Some(index);
                let label = if ep.position > 0 {
                    format!("{}", ep.position)
                } else {
                    format!("{}", index + 1)
                };
                let pill = button(widgets::button_label(label, 13))
                    .padding([5, 11])
                    .style(if current {
                        theme::styles::pill_active
                    } else {
                        theme::styles::pill
                    });
                let pill = if !waiting && !current {
                    pill.on_press(Message::PlayEpisode(index))
                } else {
                    pill
                };
                r.push(pill)
            },
        );
        panel = panel.push(
            row![
                widgets::muted("Серии:".to_owned()),
                scrollable(ep_pills)
                    .direction(scrollable::Direction::Horizontal(
                        scrollable::Scrollbar::new().width(4).scroller_width(4),
                    ))
                    .width(Length::Fill),
            ]
            .spacing(10)
            .align_y(alignment::Vertical::Center),
        );
    }

    container(panel)
        .padding([10, 14])
        .width(Length::Fill)
        .style(|_| container::Style {
            background: Some(Background::Color(Color::from_rgba(0.11, 0.11, 0.14, 0.96))),
            ..Default::default()
        })
        .into()
}

/// Текущее качество — выбранное пользователем либо ссылка `best_url`.
fn is_current_quality(player: &Player, video: &ParsedVideo, quality: &str) -> bool {
    if let Some(selected) = &player.current_quality {
        return selected == quality;
    }
    video
        .best_url()
        .map(|url| video.qualities.get(quality).map(|candidate| candidate == url).unwrap_or(false))
        .unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::Path;

    use anixart_parsers::VideoSource;

    fn video() -> ParsedVideo {
        ParsedVideo::new(VideoSource::Kodik)
            .with_quality("1080p", "https://kodik.example/1080.mp4")
            .with_quality("360p", "https://kodik.example/360.mp4")
            .with_quality("Default", "https://kodik.example/default.mp4")
            .with_header("Referer", "https://kodik.info/")
    }

    #[test]
    fn mpv_starts_with_a_window_hardware_decoding_and_an_ipc_socket() {
        let socket = Path::new("/tmp/anixart-mpv-test.sock");
        let arguments = mpv_arguments(&video(), "Наруто — №12", socket, None).unwrap();

        assert_eq!(arguments[0], "--force-window=immediate");
        assert_eq!(arguments[1], "--no-terminal");
        assert_eq!(arguments[2], "--really-quiet");
        assert_eq!(arguments[3], "--hwdec=auto-safe");
        assert_eq!(arguments[4], "--keep-open=yes");
        assert!(arguments.contains(&"--title=Наруто — №12".to_owned()), "{arguments:?}");
        assert!(
            arguments.contains(&"--input-ipc-server=/tmp/anixart-mpv-test.sock".to_owned()),
            "{arguments:?}"
        );
        assert!(
            arguments.contains(&"https://kodik.example/1080.mp4".to_owned()),
            "лучшее качество играется по умолчанию: {arguments:?}"
        );
        assert!(arguments.contains(&"--http-header-fields=Referer: https://kodik.info/".to_owned()));
        assert!(
            !arguments.iter().any(|argument| argument.starts_with("--start=")),
            "обычный запуск не мотает вперёд: {arguments:?}"
        );

        // пустая подпись не рождает голого `--title=`
        let arguments = mpv_arguments(&video(), "   ", socket, None).unwrap();
        assert!(arguments.iter().all(|argument| !argument.starts_with("--title=")));

        // смена качества продолжает с той же секунды
        let arguments = mpv_arguments(&video(), "Наруто — №12", socket, Some(42.0)).unwrap();
        assert!(arguments.contains(&"--start=42".to_owned()), "{arguments:?}");

        // нулевая позиция — не аргумент
        let arguments = mpv_arguments(&video(), "Наруто — №12", socket, Some(0.0)).unwrap();
        assert!(!arguments.iter().any(|argument| argument.starts_with("--start=")));
    }

    #[test]
    fn mpv_needs_a_resolved_stream() {
        let empty = ParsedVideo::new(VideoSource::Direct);
        let socket = Path::new("/tmp/unused.sock");
        assert!(mpv_arguments(&empty, "Наруто — №1", socket, None).is_err());
        assert!(spawn_mpv(&empty, "Наруто — №1", None).is_err());
    }

    #[test]
    fn sockets_are_unique_per_player() {
        let first = socket_path();
        let second = socket_path();
        assert_ne!(first, second, "каждый плеер получает свой сокет");
        assert!(first.file_name().unwrap().to_string_lossy().contains("anixart-mpv-"));
    }

    #[test]
    fn qualities_are_ordered_from_the_highest_down() {
        let list = quality_list(&video());
        assert_eq!(list, vec!["360p", "1080p", "Default"]);

        // неизвестные подписи не теряются, а идут по алфавиту в конце
        let odd = ParsedVideo::new(VideoSource::Vk)
            .with_quality("zzz", "https://vk.example/z")
            .with_quality("720p", "https://vk.example/h");
        assert_eq!(quality_list(&odd), vec!["720p", "zzz"]);

        assert!(quality_list(&ParsedVideo::new(VideoSource::Direct)).is_empty());
    }

    #[test]
    fn commands_encode_to_mpv_json() {
        let player = Player {
            mpv: Some(Mpv {
                child: spawn_true_process(),
                socket: PathBuf::from("/tmp/anixart-mpv-test.sock"),
            }),
            ..Default::default()
        };

        let seek = player.seek(-10.0).unwrap();
        assert_eq!(encode_command(&seek).unwrap(), r#"["seek","-10","relative"]"#);
        let pause = player.set_paused(true).unwrap();
        assert_eq!(encode_command(&pause).unwrap(), r#"["set_property","pause",true]"#);

        // без поднятого процесса команд нет — и паники тоже
        let idle = Player::default();
        assert!(idle.seek(10.0).is_none());
        assert!(idle.set_paused(false).is_none());
        assert!(idle.tick().is_none());
    }

    /// Процесс‑заглушка: `sleep` нужен только чтобы показать «сокет есть».
    fn spawn_true_process() -> Child {
        Command::new("sleep")
            .arg("30")
            .stdin(Stdio::null())
            .spawn()
            .expect("`sleep` есть в CI")
    }

    #[test]
    fn quality_switch_keeps_headers_and_position() {
        let mut player = Player {
            video: Some(video()),
            position: 123.0,
            ..Default::default()
        };
        let (next, resume) = player.switch_quality("360p").unwrap();
        assert_eq!(next.qualities.get("360p").unwrap(), "https://kodik.example/360.mp4");
        assert_eq!(next.qualities.len(), 1, "переключается одна ссылка");
        assert_eq!(next.headers.get("Referer").unwrap(), "https://kodik.info/");
        assert_eq!(resume, 123.0);

        player.video = None;
        assert!(player.switch_quality("1080p").is_none());
        assert!(Player::default().switch_quality("1080p").is_none());
    }

    #[test]
    fn tick_answers_move_the_clock_and_errors_close_a_dead_player() {
        let mut player = Player {
            position: 10.0,
            ..Default::default()
        };
        let reply = Ok(vec![
            Some(serde_json::json!(95.0)),
            Some(serde_json::json!(1440.0)),
            Some(serde_json::json!(true)),
        ]);
        apply_tick(&mut player, reply);
        assert_eq!(player.position, 95.0);
        assert_eq!(player.duration, 1440.0);
        assert!(player.paused);
        assert!(player.last_error.is_none());

        // пустой ответ — mpv ещё не досчитал серию: часы не прыгают
        let mut half = Player {
            position: 7.0,
            duration: 100.0,
            ..Default::default()
        };
        apply_tick(&mut half, Ok(vec![None, None, Some(serde_json::json!(false))]));
        assert_eq!(half.position, 7.0, "пропавший `time-pos` не обнуляет позицию");
        assert_eq!(half.duration, 100.0, "пропавший `duration` не трогает известные");
        assert!(!half.paused);

        // `duration: null` — свойство есть, но значения пока нет: полоса пуста
        let mut fresh = Player {
            duration: 100.0,
            ..Default::default()
        };
        apply_tick(
            &mut fresh,
            Ok(vec![
                Some(serde_json::json!(0.0)),
                Some(serde_json::Value::Null),
                Some(serde_json::json!(false)),
            ]),
        );
        assert_eq!(fresh.duration, 0.0, "null длится как отсутствие длительности");

        // сокет умер вместе с процессом: подсказки нет, плеер закрыт
        let mut dead = Player::default();
        apply_tick(&mut dead, Err("сокет mpv недоступен".to_owned()));
        assert!(dead.last_error.is_none(), "закрытый пользователем mpv — не ошибка");
        assert!(dead.mpv.is_none());

        // а вот живой процесс с невнятным ответом получает подсказку
        let mut alive = Player {
            mpv: Some(Mpv {
                child: spawn_true_process(),
                socket: PathBuf::from("/tmp/anixart-mpv-test.sock"),
            }),
            ..Default::default()
        };
        apply_tick(&mut alive, Err("mpv молчит в ответ на команду".to_owned()));
        assert_eq!(alive.last_error.as_deref(), Some("mpv молчит в ответ на команду"));
        let _ = alive.mpv.take().map(Mpv::shutdown);
    }

    #[test]
    fn clocks_print_minutes_and_hours_without_leading_zeroes() {
        assert_eq!(time_label(0.0), "0:00");
        assert_eq!(time_label(-5.0), "0:00");
        assert_eq!(time_label(f64::NAN), "0:00");
        assert_eq!(time_label(9.4), "0:09");
        assert_eq!(time_label(65.0), "1:05");
        assert_eq!(time_label(5999.0), "1:39:59");
        assert_eq!(time_label(3600.0), "1:00:00");
    }

    #[test]
    fn neighbours_walk_the_visible_order_not_the_server_one() {
        // экран показывает №1, №2, №3 — индексы вектора [2, 0, 1]
        let order = vec![2, 0, 1];
        assert_eq!(neighbour_episode(&order, 2, true), Some(0));
        assert_eq!(neighbour_episode(&order, 0, true), Some(1));
        assert_eq!(neighbour_episode(&order, 1, true), None, "за концом — ничего");
        assert_eq!(neighbour_episode(&order, 1, false), Some(0));
        assert_eq!(neighbour_episode(&order, 2, false), None, "до начала — ничего");
        assert_eq!(neighbour_episode(&order, 9, true), None, "чужой индекс не паникует");
        assert_eq!(neighbour_episode(&[], 0, true), None);
    }
}
