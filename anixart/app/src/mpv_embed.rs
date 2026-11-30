//! Встроенный видеоряд поверх `libmpv` (`MPV_RENDER_API_TYPE_SW`), загружаемый
//! динамически во время выполнения (`libmpv.so.2` / `libmpv.so.1`).
//!
//! Кадры рендерятся в буфер RGBA в памяти и отдаются в `iced::widget::image`,
//! а звук и A/V-синхронизацию полностью ведёт сам `libmpv`.

use iced::widget::image::Handle;
use libloading::Library;
use std::ffi::{c_char, c_int, c_void, CString};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

const MPV_FORMAT_FLAG: c_int = 3;
const MPV_FORMAT_INT64: c_int = 4;
const MPV_FORMAT_DOUBLE: c_int = 5;

const MPV_EVENT_NONE: c_int = 0;
const MPV_EVENT_END_FILE: c_int = 7;
const MPV_EVENT_VIDEO_RECONFIG: c_int = 17;
const MPV_EVENT_PLAYBACK_RESTART: c_int = 21;

#[repr(C)]
struct MpvEvent {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}

const MPV_RENDER_PARAM_INVALID: c_int = 0;
const MPV_RENDER_PARAM_API_TYPE: c_int = 1;
const MPV_RENDER_PARAM_SW_SIZE: c_int = 17;
const MPV_RENDER_PARAM_SW_FORMAT: c_int = 18;
const MPV_RENDER_PARAM_SW_STRIDE: c_int = 19;
const MPV_RENDER_PARAM_SW_POINTER: c_int = 20;
const MPV_RENDER_UPDATE_FRAME: u64 = 1;

const MINI_RENDER_WIDTH: i32 = 854;
const MINI_RENDER_HEIGHT: i32 = 480;
const FULL_RENDER_WIDTH: i32 = 1280;
const FULL_RENDER_HEIGHT: i32 = 720;

#[repr(C)]
struct MpvRenderParam {
    kind: c_int,
    data: *mut c_void,
}

type FnMpvCreate = unsafe extern "C" fn() -> *mut c_void;
type FnMpvInitialize = unsafe extern "C" fn(*mut c_void) -> c_int;
type FnMpvTerminateDestroy = unsafe extern "C" fn(*mut c_void);
type FnMpvSetOptionString =
    unsafe extern "C" fn(*mut c_void, *const c_char, *const c_char) -> c_int;
type FnMpvCommand = unsafe extern "C" fn(*mut c_void, *const *const c_char) -> c_int;
type FnMpvSetProperty =
    unsafe extern "C" fn(*mut c_void, *const c_char, c_int, *mut c_void) -> c_int;
type FnMpvGetProperty =
    unsafe extern "C" fn(*mut c_void, *const c_char, c_int, *mut c_void) -> c_int;
type FnMpvWaitEvent = unsafe extern "C" fn(*mut c_void, f64) -> *mut MpvEvent;
type FnMpvRenderContextCreate =
    unsafe extern "C" fn(*mut *mut c_void, *mut c_void, *const MpvRenderParam) -> c_int;
type FnMpvRenderContextFree = unsafe extern "C" fn(*mut c_void);
type FnMpvRenderContextSetUpdateCallback = unsafe extern "C" fn(
    *mut c_void,
    Option<unsafe extern "C" fn(*mut c_void)>,
    *mut c_void,
);
type FnMpvRenderContextUpdate = unsafe extern "C" fn(*mut c_void) -> u64;
type FnMpvRenderContextRender =
    unsafe extern "C" fn(*mut c_void, *const MpvRenderParam) -> c_int;

struct MpvApi {
    _lib: Library,
    create: FnMpvCreate,
    initialize: FnMpvInitialize,
    terminate_destroy: FnMpvTerminateDestroy,
    set_option_string: FnMpvSetOptionString,
    command: FnMpvCommand,
    set_property: FnMpvSetProperty,
    get_property: FnMpvGetProperty,
    wait_event: FnMpvWaitEvent,
    render_create: FnMpvRenderContextCreate,
    render_free: FnMpvRenderContextFree,
    render_set_update_cb: FnMpvRenderContextSetUpdateCallback,
    render_update: FnMpvRenderContextUpdate,
    render_render: FnMpvRenderContextRender,
}

impl MpvApi {
    fn load() -> Result<Self, String> {
        let candidates = ["libmpv.so.2", "libmpv.so.1", "libmpv.so"];
        let mut last_err = String::new();
        let mut loaded = None;
        for name in candidates {
            match unsafe { Library::new(name) } {
                Ok(lib) => {
                    loaded = Some(lib);
                    break;
                }
                Err(err) => last_err = err.to_string(),
            }
        }
        let lib = loaded.ok_or_else(|| format!("libmpv не найдена: {last_err}"))?;

        unsafe {
            let create = *lib
                .get::<FnMpvCreate>(b"mpv_create\0")
                .map_err(|e| e.to_string())?;
            let initialize = *lib
                .get::<FnMpvInitialize>(b"mpv_initialize\0")
                .map_err(|e| e.to_string())?;
            let terminate_destroy = *lib
                .get::<FnMpvTerminateDestroy>(b"mpv_terminate_destroy\0")
                .map_err(|e| e.to_string())?;
            let set_option_string = *lib
                .get::<FnMpvSetOptionString>(b"mpv_set_option_string\0")
                .map_err(|e| e.to_string())?;
            let command = *lib
                .get::<FnMpvCommand>(b"mpv_command\0")
                .map_err(|e| e.to_string())?;
            let set_property = *lib
                .get::<FnMpvSetProperty>(b"mpv_set_property\0")
                .map_err(|e| e.to_string())?;
            let get_property = *lib
                .get::<FnMpvGetProperty>(b"mpv_get_property\0")
                .map_err(|e| e.to_string())?;
            let wait_event = *lib
                .get::<FnMpvWaitEvent>(b"mpv_wait_event\0")
                .map_err(|e| e.to_string())?;
            let render_create = *lib
                .get::<FnMpvRenderContextCreate>(b"mpv_render_context_create\0")
                .map_err(|e| e.to_string())?;
            let render_free = *lib
                .get::<FnMpvRenderContextFree>(b"mpv_render_context_free\0")
                .map_err(|e| e.to_string())?;
            let render_set_update_cb = *lib
                .get::<FnMpvRenderContextSetUpdateCallback>(b"mpv_render_context_set_update_callback\0")
                .map_err(|e| e.to_string())?;
            let render_update = *lib
                .get::<FnMpvRenderContextUpdate>(b"mpv_render_context_update\0")
                .map_err(|e| e.to_string())?;
            let render_render = *lib
                .get::<FnMpvRenderContextRender>(b"mpv_render_context_render\0")
                .map_err(|e| e.to_string())?;

            Ok(Self {
                _lib: lib,
                create,
                initialize,
                terminate_destroy,
                set_option_string,
                command,
                set_property,
                get_property,
                wait_event,
                render_create,
                render_free,
                render_set_update_cb,
                render_update,
                render_render,
            })
        }
    }
}

#[derive(Clone, Default)]
pub struct FrameSnapshot {
    pub handle: Option<Handle>,
    pub frame_seq: u64,
    pub position: f64,
    pub duration: f64,
    pub paused: bool,
    pub alive: bool,
    pub error: Option<String>,
}

enum EmbedCommand {
    Pause(bool),
    SeekRelative(f64),
    SeekAbsolute(f64),
    SetFullscreen(bool),
    SetSpeed(f64),
    Quit,
}

struct CallbackSignal {
    dirty: AtomicBool,
}

unsafe extern "C" fn on_render_update(ctx: *mut c_void) {
    if !ctx.is_null() {
        let signal = &*(ctx as *const CallbackSignal);
        signal.dirty.store(true, Ordering::Release);
    }
}

pub struct EmbeddedMpv {
    tx: Sender<EmbedCommand>,
    state: Arc<Mutex<FrameSnapshot>>,
    thread: Option<JoinHandle<()>>,
}

impl EmbeddedMpv {
    pub fn start(
        url: String,
        headers: Vec<(String, String)>,
        resume: Option<f64>,
    ) -> Result<Self, String> {
        let api = MpvApi::load()?;
        let state = Arc::new(Mutex::new(FrameSnapshot {
            alive: true,
            ..Default::default()
        }));
        let state_bg = Arc::clone(&state);
        let (tx, rx) = mpsc::channel();
        let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();

        let thread = thread::spawn(move || {
            run_loop(api, url, headers, resume, rx, state_bg, ready_tx);
        });

        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                tx,
                state,
                thread: Some(thread),
            }),
            Ok(Err(err)) => {
                let _ = thread.join();
                Err(err)
            }
            Err(_) => {
                let _ = thread.join();
                Err("Встроенный mpv завершился до инициализации".to_owned())
            }
        }
    }

    pub fn snapshot(&self) -> FrameSnapshot {
        self.state
            .lock()
            .map(|guard| guard.clone())
            .unwrap_or_default()
    }

    pub fn set_paused(&self, paused: bool) -> Result<(), String> {
        self.tx
            .send(EmbedCommand::Pause(paused))
            .map_err(|_| "Встроенный плеер уже закрыт".to_owned())
    }

    pub fn seek_relative(&self, delta: f64) -> Result<(), String> {
        self.tx
            .send(EmbedCommand::SeekRelative(delta))
            .map_err(|_| "Встроенный плеер уже закрыт".to_owned())
    }

    pub fn seek_absolute(&self, second: f64) -> Result<(), String> {
        self.tx
            .send(EmbedCommand::SeekAbsolute(second))
            .map_err(|_| "Встроенный плеер уже закрыт".to_owned())
    }

    pub fn set_fullscreen(&self, fullscreen: bool) -> Result<(), String> {
        self.tx
            .send(EmbedCommand::SetFullscreen(fullscreen))
            .map_err(|_| "Встроенный плеер уже закрыт".to_owned())
    }

    pub fn set_speed(&self, speed: f64) -> Result<(), String> {
        self.tx
            .send(EmbedCommand::SetSpeed(speed))
            .map_err(|_| "Встроенный плеер уже закрыт".to_owned())
    }
}

impl Drop for EmbeddedMpv {
    fn drop(&mut self) {
        let _ = self.tx.send(EmbedCommand::Quit);
        if let Some(handle) = self.thread.take() {
            let _ = handle.join();
        }
    }
}

fn set_opt(api: &MpvApi, ctx: *mut c_void, key: &str, val: &str) {
    if let (Ok(k), Ok(v)) = (CString::new(key), CString::new(val)) {
        unsafe {
            (api.set_option_string)(ctx, k.as_ptr(), v.as_ptr());
        }
    }
}

fn run_cmd(api: &MpvApi, ctx: *mut c_void, args: &[&str]) {
    let cstrings: Vec<CString> = match args.iter().map(|s| CString::new(*s)).collect() {
        Ok(list) => list,
        Err(_) => return,
    };
    let mut ptrs: Vec<*const c_char> = cstrings.iter().map(|s| s.as_ptr()).collect();
    ptrs.push(std::ptr::null());
    unsafe {
        (api.command)(ctx, ptrs.as_ptr());
    }
}

fn get_f64(api: &MpvApi, ctx: *mut c_void, name: &str) -> Option<f64> {
    let cname = CString::new(name).ok()?;
    let mut val: f64 = 0.0;
    let rc = unsafe {
        (api.get_property)(
            ctx,
            cname.as_ptr(),
            MPV_FORMAT_DOUBLE,
            (&mut val as *mut f64).cast::<c_void>(),
        )
    };
    (rc >= 0 && val.is_finite()).then_some(val)
}

fn get_i64(api: &MpvApi, ctx: *mut c_void, name: &str) -> Option<i64> {
    let cname = CString::new(name).ok()?;
    let mut val: i64 = 0;
    let rc = unsafe {
        (api.get_property)(
            ctx,
            cname.as_ptr(),
            MPV_FORMAT_INT64,
            (&mut val as *mut i64).cast::<c_void>(),
        )
    };
    (rc >= 0).then_some(val)
}

fn get_flag(api: &MpvApi, ctx: *mut c_void, name: &str) -> Option<bool> {
    let cname = CString::new(name).ok()?;
    let mut val: c_int = 0;
    let rc = unsafe {
        (api.get_property)(
            ctx,
            cname.as_ptr(),
            MPV_FORMAT_FLAG,
            (&mut val as *mut c_int).cast::<c_void>(),
        )
    };
    (rc >= 0).then_some(val != 0)
}

fn set_flag(api: &MpvApi, ctx: *mut c_void, name: &str, value: bool) {
    if let Ok(cname) = CString::new(name) {
        let mut val: c_int = i32::from(value);
        unsafe {
            (api.set_property)(
                ctx,
                cname.as_ptr(),
                MPV_FORMAT_FLAG,
                (&mut val as *mut c_int).cast::<c_void>(),
            );
        }
    }
}

fn set_f64(api: &MpvApi, ctx: *mut c_void, name: &str, mut value: f64) {
    if let Ok(cname) = CString::new(name) {
        unsafe {
            (api.set_property)(
                ctx,
                cname.as_ptr(),
                MPV_FORMAT_DOUBLE,
                (&mut value as *mut f64).cast::<c_void>(),
            );
        }
    }
}

fn target_dimensions(api: &MpvApi, ctx: *mut c_void, max_w: i32, max_h: i32) -> (i32, i32) {
    let vw = get_i64(api, ctx, "video-params/w").unwrap_or(max_w as i64) as i32;
    let vh = get_i64(api, ctx, "video-params/h").unwrap_or(max_h as i64) as i32;
    if vw <= 0 || vh <= 0 {
        return (max_w, max_h);
    }
    let scale_w = max_w as f32 / vw as f32;
    let scale_h = max_h as f32 / vh as f32;
    let scale = scale_w.min(scale_h).min(1.0);
    let w = ((vw as f32 * scale).round() as i32).max(64) & !1;
    let h = ((vh as f32 * scale).round() as i32).max(64) & !1;
    (w, h)
}

fn run_loop(
    api: MpvApi,
    url: String,
    headers: Vec<(String, String)>,
    resume: Option<f64>,
    rx: mpsc::Receiver<EmbedCommand>,
    state: Arc<Mutex<FrameSnapshot>>,
    ready_tx: Sender<Result<(), String>>,
) {
    let ctx = unsafe { (api.create)() };
    if ctx.is_null() {
        let _ = ready_tx.send(Err("mpv_create вернул NULL".to_owned()));
        return;
    }

    set_opt(&api, ctx, "vo", "libmpv");
    set_opt(&api, ctx, "hwdec", "auto-safe");
    set_opt(&api, ctx, "sws-scaler", "fast-bilinear");
    set_opt(&api, ctx, "vd-lavc-threads", "0");
    set_opt(&api, ctx, "demuxer-max-bytes", "16MiB");
    set_opt(&api, ctx, "demuxer-max-back-bytes", "8MiB");
    set_opt(
        &api,
        ctx,
        "user-agent",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
    );
    set_opt(&api, ctx, "keep-open", "yes");
    set_opt(&api, ctx, "terminal", "no");
    set_opt(&api, ctx, "msg-level", "all=error");
    if !headers.is_empty() {
        let joined = headers
            .iter()
            .map(|(k, v)| format!("{k}: {v}"))
            .collect::<Vec<_>>()
            .join(",");
        set_opt(&api, ctx, "http-header-fields", &joined);
    }
    if let Some(second) = resume {
        if second > 0.0 {
            set_opt(&api, ctx, "start", &format!("{second:.3}"));
        }
    }

    let init_rc = unsafe { (api.initialize)(ctx) };
    if init_rc < 0 {
        unsafe { (api.terminate_destroy)(ctx) };
        let _ = ready_tx.send(Err(format!("mpv_initialize ошибка {init_rc}")));
        return;
    }

    let sw_name = CString::new("sw").expect("static cstr");
    let create_params = [
        MpvRenderParam {
            kind: MPV_RENDER_PARAM_API_TYPE,
            data: sw_name.as_ptr() as *mut c_void,
        },
        MpvRenderParam {
            kind: MPV_RENDER_PARAM_INVALID,
            data: std::ptr::null_mut(),
        },
    ];
    let mut rctx: *mut c_void = std::ptr::null_mut();
    let render_rc = unsafe { (api.render_create)(&mut rctx, ctx, create_params.as_ptr()) };
    if render_rc < 0 || rctx.is_null() {
        unsafe { (api.terminate_destroy)(ctx) };
        let _ = ready_tx.send(Err(format!("mpv_render_context_create ошибка {render_rc}")));
        return;
    }

    let signal = Box::new(CallbackSignal {
        dirty: AtomicBool::new(true),
    });
    let signal_ptr = Box::into_raw(signal);
    unsafe {
        (api.render_set_update_cb)(rctx, Some(on_render_update), signal_ptr.cast::<c_void>());
    }

    run_cmd(&api, ctx, &["loadfile", &url, "replace"]);
    let _ = ready_tx.send(Ok(()));

    let rgba_fmt = CString::new("rgba").expect("static cstr");
    let mut pixels: Vec<u8> = Vec::new();
    let mut tick_count: u32 = 0;
    let mut frame_seq: u64 = 0;
    let mut max_w = MINI_RENDER_WIDTH;
    let mut max_h = MINI_RENDER_HEIGHT;
    let mut is_paused = false;

    'outer: loop {
        while let Ok(cmd) = rx.try_recv() {
            match cmd {
                EmbedCommand::Pause(p) => {
                    is_paused = p;
                    set_flag(&api, ctx, "pause", p);
                }
                EmbedCommand::SeekRelative(delta) => {
                    let arg = format!("{delta:.2}");
                    run_cmd(&api, ctx, &["seek", &arg, "relative"]);
                }
                EmbedCommand::SeekAbsolute(pos) => {
                    let arg = format!("{pos:.2}");
                    run_cmd(&api, ctx, &["seek", &arg, "absolute"]);
                }
                EmbedCommand::SetFullscreen(fs) => {
                    if fs {
                        max_w = FULL_RENDER_WIDTH;
                        max_h = FULL_RENDER_HEIGHT;
                    } else {
                        max_w = MINI_RENDER_WIDTH;
                        max_h = MINI_RENDER_HEIGHT;
                    }
                    unsafe {
                        let signal_ref = &*signal_ptr;
                        signal_ref.dirty.store(true, Ordering::Release);
                    }
                }
                EmbedCommand::SetSpeed(speed) => {
                    set_f64(&api, ctx, "speed", speed);
                }
                EmbedCommand::Quit => break 'outer,
            }
        }

        // Дренируем события libmpv: без этого внутренний цикл может не продвигать
        // состояния, а ошибки потока останутся незамеченными.
        loop {
            let ev = unsafe { (api.wait_event)(ctx, 0.0) };
            if ev.is_null() {
                break;
            }
            let event_id = unsafe { (*ev).event_id };
            if event_id == MPV_EVENT_NONE {
                break;
            }
            if event_id == MPV_EVENT_VIDEO_RECONFIG || event_id == MPV_EVENT_PLAYBACK_RESTART {
                let signal_ref = unsafe { &*signal_ptr };
                signal_ref.dirty.store(true, Ordering::Release);
            } else if event_id == MPV_EVENT_END_FILE {
                let err_code = unsafe { (*ev).error };
                if err_code < 0 {
                    if let Ok(mut guard) = state.lock() {
                        guard.error = Some(format!("Ошибка потока mpv ({err_code})"));
                    }
                }
            }
        }

        let signal_ref = unsafe { &*signal_ptr };
        let mut new_handle: Option<Handle> = None;
        if signal_ref.dirty.swap(false, Ordering::AcqRel) {
            let flags = unsafe { (api.render_update)(rctx) };
            if (flags & MPV_RENDER_UPDATE_FRAME) != 0 {
                let (w, h) = target_dimensions(&api, ctx, max_w, max_h);
                let needed = (w as usize) * (h as usize) * 4;
                if pixels.len() != needed {
                    pixels.resize(needed, 0);
                }
                let mut size = [w as c_int, h as c_int];
                let mut stride: usize = (w as usize) * 4;
                let params = [
                    MpvRenderParam {
                        kind: MPV_RENDER_PARAM_SW_SIZE,
                        data: size.as_mut_ptr().cast::<c_void>(),
                    },
                    MpvRenderParam {
                        kind: MPV_RENDER_PARAM_SW_FORMAT,
                        data: rgba_fmt.as_ptr() as *mut c_void,
                    },
                    MpvRenderParam {
                        kind: MPV_RENDER_PARAM_SW_STRIDE,
                        data: (&mut stride as *mut usize).cast::<c_void>(),
                    },
                    MpvRenderParam {
                        kind: MPV_RENDER_PARAM_SW_POINTER,
                        data: pixels.as_mut_ptr().cast::<c_void>(),
                    },
                    MpvRenderParam {
                        kind: MPV_RENDER_PARAM_INVALID,
                        data: std::ptr::null_mut(),
                    },
                ];
                let rc = unsafe { (api.render_render)(rctx, params.as_ptr()) };
                if rc >= 0 {
                    frame_seq = frame_seq.wrapping_add(1);
                    new_handle = Some(Handle::from_rgba(w as u32, h as u32, pixels.clone()));
                }
            }
        }

        tick_count = tick_count.wrapping_add(1);
        if new_handle.is_some() || tick_count.is_multiple_of(6) {
            let pos = get_f64(&api, ctx, "time-pos");
            let dur = get_f64(&api, ctx, "duration");
            let paused = get_flag(&api, ctx, "pause");
            if let Some(pa) = paused {
                is_paused = pa;
            }
            if let Ok(mut guard) = state.lock() {
                if let Some(handle) = new_handle {
                    guard.handle = Some(handle);
                    guard.frame_seq = frame_seq;
                }
                if let Some(p) = pos {
                    guard.position = p;
                }
                if let Some(d) = dur {
                    guard.duration = d;
                }
                if let Some(pa) = paused {
                    guard.paused = pa;
                }
                guard.alive = true;
            }
        }

        thread::sleep(Duration::from_millis(if is_paused { 50 } else { 16 }));
    }

    unsafe {
        (api.render_set_update_cb)(rctx, None, std::ptr::null_mut());
        (api.render_free)(rctx);
        drop(Box::from_raw(signal_ptr));
        (api.terminate_destroy)(ctx);
    }
    if let Ok(mut guard) = state.lock() {
        guard.alive = false;
    }
}
