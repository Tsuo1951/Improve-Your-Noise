use jni::{JNIEnv, objects::JClass, sys::jint};

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tsuo1951_imyonoise_NativeBridge_ping(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jint {
    42
}
