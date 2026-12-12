use jni::objects::{JByteArray, JLongArray, JObject, JString};
use jni::sys::jbyteArray;
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_parseFeedNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    input: JByteArray<'_>,
) -> jbyteArray {
    let result = input_bytes(&env, &input)
        .and_then(|bytes| crate::parse_feed_response(&bytes))
        .and_then(|feed| crate::wire::encode_feed(&feed));
    return_bytes(&mut env, result)
}

fn input_bytes(env: &JNIEnv<'_>, input: &JByteArray<'_>) -> Result<Vec<u8>, crate::CoreError> {
    let size = env
        .get_array_length(input)
        .map_err(|_| crate::CoreError::Invalid("invalid JNI byte array"))?;
    if size as usize > crate::api::MAX_RESPONSE_BYTES {
        return Err(crate::CoreError::Limit("response exceeds parser limit"));
    }
    env.convert_byte_array(input)
        .map_err(|_| crate::CoreError::Invalid("cannot read JNI byte array"))
}

fn java_string(env: &mut JNIEnv<'_>, value: &JString<'_>) -> Result<String, crate::CoreError> {
    let value = env
        .get_string(value)
        .map_err(|_| crate::CoreError::Invalid("cannot read JNI string"))?;
    if value.to_bytes().len() > 1024 * 1024 {
        return Err(crate::CoreError::Limit("JNI string exceeds limit"));
    }
    Ok(value.into())
}

fn return_bytes(env: &mut JNIEnv<'_>, result: Result<Vec<u8>, crate::CoreError>) -> jbyteArray {
    match result {
        Ok(bytes) => env
            .byte_array_from_slice(&bytes)
            .map(JByteArray::into_raw)
            .unwrap_or(std::ptr::null_mut()),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error.to_string());
            std::ptr::null_mut()
        }
    }
}

fn long_array(env: &JNIEnv<'_>, values: &JLongArray<'_>) -> Result<Vec<i64>, crate::CoreError> {
    let size = env
        .get_array_length(values)
        .map_err(|_| crate::CoreError::Invalid("invalid JNI long array"))?;
    if size > 100_000 {
        return Err(crate::CoreError::Limit("JNI long array exceeds limit"));
    }
    let mut result = vec![0; size as usize];
    env.get_long_array_region(values, 0, &mut result)
        .map_err(|_| crate::CoreError::Invalid("cannot read JNI long array"))?;
    Ok(result)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_parseHistoryNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    input: JByteArray<'_>,
    own_uid: JString<'_>,
    own_only: jni::sys::jboolean,
    limit: jni::sys::jint,
) -> jbyteArray {
    let result = input_bytes(&env, &input)
        .and_then(|bytes| {
            java_string(&mut env, &own_uid).and_then(|uid| {
                crate::parse_history_response(&bytes, &uid, own_only != 0, limit.max(1) as usize)
            })
        })
        .and_then(|page| crate::wire::encode_history(&page));
    return_bytes(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_parseChatNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    input: JByteArray<'_>,
) -> jbyteArray {
    let result = input_bytes(&env, &input)
        .and_then(|bytes| crate::parse_chat_response(&bytes))
        .and_then(|page| crate::wire::encode_chat(&page));
    return_bytes(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_buildSendChatMessagePayloadNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    receiver_uid: JString<'_>,
    message: JString<'_>,
    moment_uid: JString<'_>,
    client_token: JString<'_>,
) -> jbyteArray {
    let result = (|| {
        let receiver = java_string(&mut env, &receiver_uid)?;
        let text = java_string(&mut env, &message)?;
        let moment = java_string(&mut env, &moment_uid)?;
        let token = java_string(&mut env, &client_token)?;
        crate::chat::build_send_chat_message_payload(&receiver, &text, Some(&moment), &token)
    })();
    return_bytes(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_verifyUpdateManifestNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    input: JByteArray<'_>,
    build: jni::sys::jlong,
    version: JString<'_>,
    url: JString<'_>,
    size: jni::sys::jlong,
    asset_digest: JString<'_>,
) -> jni::sys::jstring {
    let result = input_bytes(&env, &input).and_then(|bytes| {
        let version = java_string(&mut env, &version)?;
        let url = java_string(&mut env, &url)?;
        let digest = java_string(&mut env, &asset_digest)?;
        crate::update::verify_manifest(
            &bytes,
            build,
            &version,
            &url,
            size,
            (!digest.is_empty()).then_some(digest.as_str()),
        )
    });
    match result {
        Ok(value) => env
            .new_string(value)
            .map(JString::into_raw)
            .unwrap_or(std::ptr::null_mut()),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error.to_string());
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_motionVideoOffsetNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    path: JString<'_>,
    length: i64,
) -> i64 {
    let Ok(path) = java_string(&mut env, &path) else {
        return -1;
    };
    if length <= 0 {
        return -1;
    }
    crate::motion_photo::video_offset(&path, length as u64)
        .map(|offset| offset as i64)
        .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_parseSocialNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    input: JByteArray<'_>,
    kind: jni::sys::jint,
) -> jbyteArray {
    let result = input_bytes(&env, &input).and_then(|bytes| crate::social::parse(&bytes, kind));
    return_bytes(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_recoveryDateNative(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    timestamps: JLongArray<'_>,
    now: i64,
    timezone: JString<'_>,
) -> jni::sys::jint {
    let Ok(values) = long_array(&env, &timestamps) else {
        return 0;
    };
    let Ok(zone) = java_string(&mut env, &timezone) else {
        return 0;
    };
    crate::streak::recovery_date(&values, now, &zone).unwrap_or(0)
}


// --- Pixel kernels on locked software bitmaps (zero-copy) ---

#[cfg(target_os = "android")]
#[repr(C)]
struct AndroidBitmapInfo {
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
    flags: u32,
}

#[cfg(target_os = "android")]
#[link(name = "jnigraphics")]
extern "C" {
    fn AndroidBitmap_getInfo(
        env: *mut jni::sys::JNIEnv,
        bitmap: jni::sys::jobject,
        info: *mut AndroidBitmapInfo,
    ) -> i32;
    fn AndroidBitmap_lockPixels(
        env: *mut jni::sys::JNIEnv,
        bitmap: jni::sys::jobject,
        addr_ptr: *mut *mut std::ffi::c_void,
    ) -> i32;
    fn AndroidBitmap_unlockPixels(env: *mut jni::sys::JNIEnv, bitmap: jni::sys::jobject) -> i32;
}

/// Runs `work` on the bitmap's locked pixels as (slice, stride_px, width,
/// height). Only RGBA_8888 software bitmaps qualify; anything else returns
/// None and Kotlin keeps its existing loop.
#[cfg(target_os = "android")]
fn with_locked_bitmap<T>(
    env: &JNIEnv<'_>,
    bitmap: &JObject<'_>,
    work: impl FnOnce(&mut [i32], usize, usize, usize) -> T,
) -> Option<T> {
    const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
    let raw_env = env.get_raw();
    let raw_bitmap = bitmap.as_raw();
    let mut info = AndroidBitmapInfo {
        width: 0,
        height: 0,
        stride: 0,
        format: 0,
        flags: 0,
    };
    // SAFETY: env/bitmap come from the JNI call frame; info is stack-owned.
    // panic = "abort" in release, so every size check happens before the
    // lock and uses checked arithmetic: a bad bitmap must fall back to
    // Kotlin, never abort the process.
    if unsafe { AndroidBitmap_getInfo(raw_env, raw_bitmap, &mut info) } != 0 {
        return None;
    }
    let row_bytes = info.width.checked_mul(4);
    // Alpha flags (bitmap.h): 0=premultiplied, 1=opaque, 2=unpremultiplied.
    // Kernels un-premultiply premultiplied pixels to match getPixels; an
    // unpremultiplied bitmap would be converted twice, so it falls back.
    // Hardware bitmaps (flag bit 31) cannot be locked for CPU access.
    let alpha_flags = info.flags & 0x3;
    if info.flags & (1 << 31) != 0 || alpha_flags == 2 {
        return None;
    }
    if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || info.width == 0
        || info.height == 0
        || info.width > 16_384
        || info.height > 16_384
        || row_bytes.is_none_or(|bytes| info.stride < bytes)
        || info.stride % 4 != 0
    {
        return None;
    }
    let mut addr: *mut std::ffi::c_void = std::ptr::null_mut();
    // SAFETY: as above; addr is written by the NDK on success.
    if unsafe { AndroidBitmap_lockPixels(raw_env, raw_bitmap, &mut addr) } != 0 || addr.is_null() {
        return None;
    }
    let stride_px = (info.stride / 4) as usize;
    let Some(len) = stride_px.checked_mul(info.height as usize) else {
        // SAFETY: pairs the successful lock above.
        unsafe { AndroidBitmap_unlockPixels(raw_env, raw_bitmap) };
        return None;
    };
    if !(addr as usize).is_multiple_of(4) {
        // SAFETY: pairs the successful lock above.
        unsafe { AndroidBitmap_unlockPixels(raw_env, raw_bitmap) };
        return None;
    }
    // SAFETY: locked RGBA_8888 pixels, stride*height i32s, unlocked below
    // before returning; no other thread may touch the bitmap while locked,
    // which the Kotlin callers guarantee by owning the bitmap.
    let pixels = unsafe { std::slice::from_raw_parts_mut(addr as *mut i32, len) };
    let result = work(
        pixels,
        stride_px,
        info.width as usize,
        info.height as usize,
    );
    // SAFETY: pairs the successful lock above.
    unsafe { AndroidBitmap_unlockPixels(raw_env, raw_bitmap) };
    Some(result)
}

#[cfg(not(target_os = "android"))]
fn with_locked_bitmap<T>(
    _env: &JNIEnv<'_>,
    _bitmap: &JObject<'_>,
    _work: impl FnOnce(&mut [i32], usize, usize, usize) -> T,
) -> Option<T> {
    None
}

fn float_array(env: &JNIEnv<'_>, values: &jni::objects::JFloatArray<'_>) -> Option<Vec<f32>> {
    let size = env.get_array_length(values).ok()?;
    if !(0..=1024).contains(&size) {
        return None;
    }
    let mut result = vec![0f32; size as usize];
    env.get_float_array_region(values, 0, &mut result).ok()?;
    Some(result)
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_renderPhotoNative(
    env: JNIEnv<'_>,
    _this: JObject<'_>,
    bitmap: JObject<'_>,
    ops: jni::objects::JFloatArray<'_>,
    tint: jni::sys::jint,
    amount: f32,
    screen: jni::sys::jboolean,
    adjust: jni::objects::JFloatArray<'_>,
) -> jni::sys::jboolean {
    let (Some(ops), Some(adjust)) = (float_array(&env, &ops), float_array(&env, &adjust)) else {
        return 0;
    };
    if adjust.len() != 11 || ops.len() % 2 != 0 || ops.len() > 16 {
        return 0;
    }
    // Non-finite params would diverge from the Kotlin loop (NaN clamps
    // differently); reject before touching the bitmap so fallback is clean.
    let finite = amount.is_finite()
        && adjust.iter().all(|v| v.is_finite())
        && ops
            .as_chunks::<2>().0.iter()
            .all(|pair| (0.0..=3.0).contains(&pair[0]) && pair[1].is_finite());
    if !finite {
        return 0;
    }
    let mut adjust11 = [0f32; 11];
    adjust11.copy_from_slice(&adjust);
    let params = crate::pixels::PhotoParams {
        ops: ops
            .as_chunks::<2>().0.iter()
            .map(|pair| (pair[0] as u8, pair[1]))
            .collect(),
        tint: tint as u32,
        amount,
        screen: screen != 0,
        adjust: adjust11,
    };
    let done = with_locked_bitmap(&env, &bitmap, |pixels, stride, width, height| {
        if width != height {
            return false;
        }
        crate::pixels::render_photo_native(pixels, stride, width, &params);
        true
    });
    u8::from(done == Some(true))
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_applyEffectNative(
    env: JNIEnv<'_>,
    _this: JObject<'_>,
    bitmap: JObject<'_>,
    effect: jni::sys::jint,
) -> jni::sys::jboolean {
    if !(1..=12).contains(&effect) {
        return 0;
    }
    let done = with_locked_bitmap(&env, &bitmap, |pixels, stride, width, height| {
        if width != height {
            return false;
        }
        crate::pixels::apply_effect_native(pixels, stride, width, effect);
        true
    });
    u8::from(done == Some(true))
}

#[no_mangle]
pub extern "system" fn Java_com_locket_app_rust_RustLocketCore_sampleColorsNative(
    env: JNIEnv<'_>,
    _this: JObject<'_>,
    bitmap: JObject<'_>,
    regions: jni::objects::JIntArray<'_>,
) -> jni::sys::jintArray {
    let size = env.get_array_length(&regions).unwrap_or(-1);
    if size <= 0 || size > 64 || size % 2 != 0 {
        return std::ptr::null_mut();
    }
    let mut flat = vec![0i32; size as usize];
    if env.get_int_array_region(&regions, 0, &mut flat).is_err() {
        return std::ptr::null_mut();
    }
    let regions: Vec<(usize, usize)> = flat
        .as_chunks::<2>().0.iter()
        .map(|pair| (pair[0].max(0) as usize, pair[1].max(0) as usize))
        .collect();
    let colors = with_locked_bitmap(&env, &bitmap, |pixels, stride, width, height| {
        crate::pixels::sample_colors_native(pixels, stride, width, height, &regions)
    });
    let Some(colors) = colors else {
        return std::ptr::null_mut();
    };
    // -1 marks the Kotlin fallback tint (count==0 / no chromatic weight).
    let values: Vec<i32> = colors
        .iter()
        .map(|color| color.map(|rgb| rgb as i32).unwrap_or(-1))
        .collect();
    let Ok(array) = env.new_int_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_int_array_region(&array, 0, &values).is_err() {
        return std::ptr::null_mut();
    }
    array.into_raw()
}
