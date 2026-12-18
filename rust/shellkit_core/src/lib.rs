use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_dev_shellkit_app_engine_NativeBridge_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    env.new_string("shellkit-core 0.5.0 (arm64-v8a)")
        .expect("alloc version string")
        .into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_shellkit_app_engine_NativeBridge_nativeVerifyPfs0Magic(
    env: JNIEnv,
    _class: JClass,
    header: JByteArray,
) -> jboolean {
    let bytes = match env.convert_byte_array(header) {
        Ok(b) => b,
        Err(_) => return JNI_FALSE,
    };
    if bytes.len() >= 4 && &bytes[0..4] == b"PFS0" {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
