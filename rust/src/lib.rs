mod improved;

use jni::{
    objects::{JByteArray, JClass, JDoubleArray},
    sys::{jboolean, jdouble, jint},
    JNIEnv,
};
use std::cell::RefCell;

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tsuo1951_imyonoise_NativeBridge_ping(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jint {
    42
}

const MAX_BATCH: usize = 4096;

thread_local! {
    // Reused on the benchmark worker. No JNI references or raw pointers escape.
    static SCRATCH: RefCell<Vec<f64>> = RefCell::new(vec![0.0; 4 * MAX_BATCH]);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tsuo1951_imyonoise_NativeBridge_sampleBatch(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    perm: JByteArray<'_>,
    xo: jdouble,
    yo: jdouble,
    zo: jdouble,
    xyz: JDoubleArray<'_>,
    out: JDoubleArray<'_>,
    neon: jboolean,
) -> jint {
    // Positive = samples written, zero = SIMD unavailable, negative = error.
    let Ok(n) = env.get_array_length(&out) else { return -1 };
    if !(1..=MAX_BATCH as i32).contains(&n)
        || env.get_array_length(&xyz).ok() != Some(3 * n)
        || env.get_array_length(&perm).ok() != Some(256)
    {
        return -1;
    }
    if neon != 0 && !improved::has_neon() {
        return 0;
    }
    let mut noise = improved::Noise { permutation: [0; 256], origin: [xo, yo, zo] };
    if env.get_byte_array_region(&perm, 0, &mut noise.permutation).is_err() {
        return -2;
    }
    SCRATCH.with(|scratch| {
        let Ok(mut data) = scratch.try_borrow_mut() else { return -3 };
        let (points, results) = data[..4 * n as usize].split_at_mut(3 * n as usize);
        if env.get_double_array_region(&xyz, 0, points).is_err() {
            return -2;
        }
        improved::fill(&noise, points, results, neon != 0);
        if env.set_double_array_region(&out, 0, results).is_err() {
            return -2;
        }
        n
    })
}

mod octaves;

#[derive(Default)]
struct Buffers {
    data: Vec<f64>,
    parameters: Vec<f64>,
    tables: Vec<i8>,
}

thread_local! {
    static OCTAVES: RefCell<Buffers> = RefCell::new(Buffers::default());
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tsuo1951_imyonoise_NativeBridge_octaveBatch(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    tables: JByteArray<'_>,
    parameters: JDoubleArray<'_>,
    split: jint,
    factor: jdouble,
    xyz: JDoubleArray<'_>,
    out: JDoubleArray<'_>,
    neon: jboolean,
) -> jint {
    let Ok(n) = env.get_array_length(&out) else { return -1 };
    let Ok(bytes) = env.get_array_length(&tables) else { return -1 };
    let count = bytes / 256;
    if !(1..=MAX_BATCH as i32).contains(&n)
        || !(1..=octaves::MAX_LEVELS as i32).contains(&count)
        || bytes != count * 256
        || (split != -1 && !(1..count).contains(&split))
        || env.get_array_length(&parameters).ok() != Some(count * octaves::STRIDE as i32)
        || env.get_array_length(&xyz).ok() != Some(3 * n)
        || !factor.is_finite()
    {
        return -1;
    }
    if neon != 0 && !improved::has_neon() {
        return 0;
    }
    OCTAVES.with(|scratch| {
        let Ok(mut buffers) = scratch.try_borrow_mut() else { return -3 };
        let Buffers { data, parameters: params, tables: perms } = &mut *buffers;
        let size = n as usize;
        data.resize(9 * size, 0.0);
        params.resize(count as usize * octaves::STRIDE, 0.0);
        perms.resize(bytes as usize, 0);
        if env.get_double_array_region(&xyz, 0, &mut data[..3 * size]).is_err()
            || env.get_double_array_region(&parameters, 0, params).is_err()
            || env.get_byte_array_region(&tables, 0, perms).is_err()
        {
            return -2;
        }
        let stack = octaves::Stack { parameters: params, tables: perms };
        stack.sample(split, factor, data, neon != 0);
        let result = &data[3 * size..4 * size];
        if !result.iter().all(|v| v.is_finite()) {
            return -4;
        }
        if env.set_double_array_region(&out, 0, result).is_err() {
            return -2;
        }
        n
    })
}
