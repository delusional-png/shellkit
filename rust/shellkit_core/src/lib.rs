use jni::objects::JClass;
use jni::sys::jstring;
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_dev_shellkit_app_engine_NativeBridge_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    env.new_string("shellkit-core 0.3.0 (arm64-v8a)")
        .expect("alloc version string")
        .into_raw()
}
