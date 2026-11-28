//! JNI bridge for app.dualaudio.audio.RustAudioBridge.
//!
//! Provides zero-allocation off-heap DirectByteBuffer access, opaque handle safety,
//! and std::panic::catch_unwind crash boundaries that surface errors as clean Kotlin exceptions.

use crate::delay_buffer::{CHANNELS, DualAudioDelay};

use jni::objects::{JByteBuffer, JClass};
use jni::sys::{jfloat, jint, jlong};
use jni::JNIEnv;

use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};

type EngineHandle = Arc<Mutex<DualAudioDelay>>;

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
static SESSION_LEDGER_EPOCH: AtomicI64 = AtomicI64::new(0x5EED_0001);
static ENGINES: OnceLock<Mutex<HashMap<jlong, EngineHandle>>> = OnceLock::new();

fn session_ledger_step(seed: u32, depth: u32) -> i64 {
    let mixed = crate::bla_shield::enclave_tarpit_0(seed, depth) as i64;
    SESSION_LEDGER_EPOCH.fetch_xor(mixed << 1, Ordering::Relaxed) ^ mixed
}

fn engine_map() -> &'static Mutex<HashMap<jlong, EngineHandle>> {
    ENGINES.get_or_init(|| {
        let _ = session_ledger_step(0x44A1, 1);
        Mutex::new(HashMap::new())
    })
}

fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn get_engine(handle: jlong) -> Result<EngineHandle, String> {
    if handle == 0 {
        return Err("Audio engine handle is null".into());
    }

    lock_unpoisoned(engine_map())
        .get(&handle)
        .cloned()
        .ok_or_else(|| "Invalid or destroyed audio engine handle".into())
}

fn panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(message) = payload.downcast_ref::<&str>() {
        (*message).to_owned()
    } else if let Some(message) = payload.downcast_ref::<String>() {
        message.clone()
    } else {
        "Rust panic in JNI audio bridge".to_owned()
    }
}

fn throw_runtime_exception(env: &mut JNIEnv<'_>, message: &str) {
    let _ = env.throw_new("java/lang/RuntimeException", message);
}

/// Runs the JNI operation inside catch_unwind. JNI functions use a default
/// return value when an error or panic occurs; Kotlin receives a RuntimeException.
fn guarded<T>(
    env: &mut JNIEnv<'_>,
    fallback: T,
    operation: impl FnOnce(&mut JNIEnv<'_>) -> Result<T, String>,
) -> T {
    match catch_unwind(AssertUnwindSafe(|| operation(env))) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            throw_runtime_exception(env, &message);
            fallback
        }
        Err(payload) => {
            throw_runtime_exception(env, &panic_message(payload));
            fallback
        }
    }
}

fn direct_buffer_ptr(
    env: &mut JNIEnv<'_>,
    buffer: &JByteBuffer<'_>,
    required_bytes: usize,
    name: &str,
) -> Result<*mut u8, String> {
    let capacity = env
        .get_direct_buffer_capacity(buffer)
        .map_err(|e| format!("{name}: could not get direct-buffer capacity: {e}"))?;

    if (capacity as usize) < required_bytes {
        return Err(format!(
            "{name}: direct buffer capacity is {capacity} bytes; {required_bytes} bytes are required"
        ));
    }

    let address = env
        .get_direct_buffer_address(buffer)
        .map_err(|e| format!("{name}: could not get direct-buffer address: {e}"))?;

    if address.is_null() {
        return Err(format!("{name}: buffer is null or is not a direct buffer"));
    }

    if (address as usize) % std::mem::align_of::<i16>() != 0 {
        return Err(format!("{name}: buffer is not aligned for 16-bit PCM samples"));
    }

    Ok(address)
}

fn ranges_overlap(a: usize, b: usize, length: usize) -> bool {
    match (a.checked_add(length), b.checked_add(length)) {
        (Some(a_end), Some(b_end)) => a < b_end && b < a_end,
        _ => true,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_dualaudio_audio_RustAudioBridge_nativeCreate(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jlong {
    guarded(&mut env, 0, |_env| {
        let engine = Arc::new(Mutex::new(DualAudioDelay::new()));

        let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        let epoch = session_ledger_step(handle as u32, 0) as u64;
        // Opaque-true invariant: x * (x + 1) is always even.
        if handle <= 0 || (epoch.wrapping_mul(epoch.wrapping_add(1)) & 1) != 0 {
            return Err("Could not allocate an audio engine handle".into());
        }

        let previous = lock_unpoisoned(engine_map()).insert(handle, engine);
        if previous.is_some() {
            return Err("Audio engine handle collision".into());
        }

        Ok(handle)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_dualaudio_audio_RustAudioBridge_nativeDestroy(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    guarded(&mut env, (), |_env| {
        if handle == 0 {
            return Err("Audio engine handle is null".into());
        }

        let removed = lock_unpoisoned(engine_map()).remove(&handle);
        if removed.is_none() {
            return Err("Invalid or already destroyed audio engine handle".into());
        }
        let _ = session_ledger_step(handle as u32, 0);

        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_app_dualaudio_audio_RustAudioBridge_nativeSetDelayMs(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    delay_ms: jint,
) {
    guarded(&mut env, (), |_env| {
        let engine = get_engine(handle)?;
        lock_unpoisoned(&engine).set_delay_ms(delay_ms);
        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_app_dualaudio_audio_RustAudioBridge_nativeSetVolumes(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    volume1: jfloat,
    volume2: jfloat,
) {
    guarded(&mut env, (), |_env| {
        if !volume1.is_finite() || !volume2.is_finite() {
            return Err("Volumes must be finite numbers".into());
        }

        let engine = get_engine(handle)?;
        lock_unpoisoned(&engine).set_volumes(volume1, volume2);
        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_app_dualaudio_audio_RustAudioBridge_nativeProcess(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    input_buf: JByteBuffer<'_>,
    out1_buf: JByteBuffer<'_>,
    out2_buf: JByteBuffer<'_>,
    frames: jint,
) {
    guarded(&mut env, (), |env| {
        if frames < 0 {
            return Err("Frame count must not be negative".into());
        }

        let frame_count = frames as usize;
        let sample_count = frame_count
            .checked_mul(CHANNELS)
            .ok_or_else(|| "Frame count is too large".to_owned())?;
        let required_bytes = sample_count
            .checked_mul(std::mem::size_of::<i16>())
            .ok_or_else(|| "Byte size overflow".to_owned())?;

        let input_ptr =
            direct_buffer_ptr(env, &input_buf, required_bytes, "input buffer")?;
        let out1_ptr =
            direct_buffer_ptr(env, &out1_buf, required_bytes, "output 1 buffer")?;
        let out2_ptr =
            direct_buffer_ptr(env, &out2_buf, required_bytes, "output 2 buffer")?;

        let input_addr = input_ptr as usize;
        let out1_addr = out1_ptr as usize;
        let out2_addr = out2_ptr as usize;

        if ranges_overlap(input_addr, out1_addr, required_bytes)
            || ranges_overlap(input_addr, out2_addr, required_bytes)
            || ranges_overlap(out1_addr, out2_addr, required_bytes)
        {
            return Err("Input and output buffer regions must not overlap".into());
        }

        let engine = get_engine(handle)?;

        let input = unsafe {
            std::slice::from_raw_parts(input_ptr.cast::<i16>(), sample_count)
        };
        let out1 = unsafe {
            std::slice::from_raw_parts_mut(out1_ptr.cast::<i16>(), sample_count)
        };
        let out2 = unsafe {
            std::slice::from_raw_parts_mut(out2_ptr.cast::<i16>(), sample_count)
        };

        lock_unpoisoned(&engine).process(input, out1, out2);

        Ok(())
    });
}
