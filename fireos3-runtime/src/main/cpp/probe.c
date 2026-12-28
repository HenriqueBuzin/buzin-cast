#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <arpa/inet.h>
#include <android/log.h>
#include <openssl/x509v3.h>
#include <openssl/rsa.h>
#include <openssl/rand.h>
#include "llhttp.h"
#include "raop.h"
#include "pairing.h"
#include "android_dnssd_shim.h"

/* Own self-signed end-entity identity for the API17 software TLS binding.
 * This is not a Google device certificate and is never used for DeviceAuth. */
JNIEXPORT jobjectArray JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_createTlsIdentity(JNIEnv *env,jclass type) {
    EVP_PKEY_CTX *generator=NULL;EVP_PKEY *key=NULL;X509 *certificate=NULL;
    PKCS8_PRIV_KEY_INFO *private_info=NULL;BIGNUM *serial=NULL;ASN1_INTEGER *number=NULL;
    unsigned char random_serial[8],*private_der=NULL,*certificate_der=NULL;
    int private_length=0,certificate_length=0; jobjectArray result=NULL;
    jclass bytes_type=NULL;jbyteArray private_bytes=NULL,certificate_bytes=NULL;
    generator=EVP_PKEY_CTX_new_id(EVP_PKEY_RSA,NULL);
    if(!generator || EVP_PKEY_keygen_init(generator)<=0 || EVP_PKEY_CTX_set_rsa_keygen_bits(generator,2048)<=0 || EVP_PKEY_keygen(generator,&key)<=0)goto done;
    certificate=X509_new();if(!certificate || X509_set_version(certificate,2)!=1)goto done;
    if(RAND_bytes(random_serial,sizeof(random_serial))!=1)goto done;
    random_serial[0]&=0x7f;random_serial[7]|=1;
    serial=BN_bin2bn(random_serial,sizeof(random_serial),NULL);
    if(!serial || !(number=BN_to_ASN1_INTEGER(serial,NULL)) || X509_set_serialNumber(certificate,number)!=1)goto done;
    if(!X509_gmtime_adj(X509_getm_notBefore(certificate),-86400L) ||
            !X509_gmtime_adj(X509_getm_notAfter(certificate),31536000L) || X509_set_pubkey(certificate,key)!=1)goto done;
    X509_NAME *subject=X509_get_subject_name(certificate);
    if(!subject || X509_NAME_add_entry_by_txt(subject,"CN",MBSTRING_ASC,
            (const unsigned char *)"Buzin Cast Experimental",-1,-1,0)!=1 || X509_set_issuer_name(certificate,subject)!=1)goto done;
    const int extensions[]={NID_basic_constraints,NID_key_usage,NID_ext_key_usage};
    const char *values[]={"critical,CA:FALSE","critical,digitalSignature,keyEncipherment","serverAuth"};
    for(unsigned i=0;i<sizeof(extensions)/sizeof(extensions[0]);i++) {
        X509_EXTENSION *extension=X509V3_EXT_conf_nid(NULL,NULL,extensions[i],(char *)values[i]);
        if(!extension)goto done;
        int added=X509_add_ext(certificate,extension,-1);X509_EXTENSION_free(extension);
        if(added!=1)goto done;
    }
    if(X509_sign(certificate,key,EVP_sha256())<=0 || !(private_info=EVP_PKEY2PKCS8(key)))goto done;
    private_length=i2d_PKCS8_PRIV_KEY_INFO(private_info,&private_der);
    certificate_length=i2d_X509(certificate,&certificate_der);
    if(private_length<1 || private_length>16384 || certificate_length<1 || certificate_length>16384)goto done;
    bytes_type=(*env)->FindClass(env,"[B");if(!bytes_type)goto done;
    result=(*env)->NewObjectArray(env,2,bytes_type,NULL);if(!result)goto done;
    private_bytes=(*env)->NewByteArray(env,private_length);if(!private_bytes)goto done;
    certificate_bytes=(*env)->NewByteArray(env,certificate_length);if(!certificate_bytes)goto done;
    (*env)->SetByteArrayRegion(env,private_bytes,0,private_length,(jbyte *)private_der);
    (*env)->SetByteArrayRegion(env,certificate_bytes,0,certificate_length,(jbyte *)certificate_der);
    if(!(*env)->ExceptionCheck(env)) {
        (*env)->SetObjectArrayElement(env,result,0,private_bytes);
        (*env)->SetObjectArrayElement(env,result,1,certificate_bytes);
    }
done:
    if(private_bytes)(*env)->DeleteLocalRef(env,private_bytes);
    if(certificate_bytes)(*env)->DeleteLocalRef(env,certificate_bytes);
    if(bytes_type)(*env)->DeleteLocalRef(env,bytes_type);
    OPENSSL_clear_free(private_der,private_length>0?(size_t)private_length:0);
    OPENSSL_free(certificate_der);PKCS8_PRIV_KEY_INFO_free(private_info);ASN1_INTEGER_free(number);
    BN_free(serial);X509_free(certificate);EVP_PKEY_free(key);EVP_PKEY_CTX_free(generator);
    return result;
}

static int message_complete(llhttp_t *parser) {
    int *complete = parser->data;
    *complete = 1;
    return 0;
}

typedef struct {
    raop_t *receiver;
    dnssd_t *discovery;
    JavaVM *vm;
    jobject video_callback;
    jmethodID on_video_data;
    jmethodID on_video_reset;
    jmethodID on_audio_data, on_audio_format, on_audio_flush, on_audio_volume, get_audio_volume;
    jmethodID on_dacp_id, on_sender_stopped;
    jmethodID on_metadata,on_artwork,on_progress;
    jmethodID on_connection,on_admission;
    jmethodID on_pin,on_register,on_check_register;
    bool require_pin;
    jmethodID on_url_play,on_url_wait,on_url_scrub,on_url_rate,on_url_stop,on_url_reset,get_url_info;
    bool url_enabled;
    atomic_bool wait_for_url;
    bool audio_enabled;
    bool hevc_enabled;
    uint32_t network;
    uint32_t netmask;
} receiver_probe_t;

static JNIEnv *callback_env(receiver_probe_t *probe, bool *attached) {
    JNIEnv *env = NULL;
    *attached = false;
    if (!probe->video_callback) return NULL;
    if ((*probe->vm)->GetEnv(probe->vm, (void **)&env, JNI_VERSION_1_6) == JNI_EDETACHED) {
        if ((*probe->vm)->AttachCurrentThread(probe->vm, &env, NULL) != JNI_OK) return NULL;
        *attached = true;
    }
    return env;
}
static void finish_callback(receiver_probe_t *probe, JNIEnv *env, bool attached) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attached) (*probe->vm)->DetachCurrentThread(probe->vm);
}
static void forward_audio(void *context, raop_ntp_t *ntp, audio_decode_struct *audio) {
    receiver_probe_t *probe = context;
    if (!probe->audio_enabled || !audio || !audio->data || audio->data_len <= 0 || audio->data_len > 64*1024) return;
    bool attached;
    JNIEnv *env = callback_env(probe, &attached);
    if (!env) return;
    jbyteArray payload = (*env)->NewByteArray(env, audio->data_len);
    if (payload) {
        (*env)->SetByteArrayRegion(env, payload, 0, audio->data_len, (const jbyte *)audio->data);
        if (!(*env)->ExceptionCheck(env)) (*env)->CallVoidMethod(env, probe->video_callback, probe->on_audio_data,
                payload, (jint)audio->ct, (jlong)audio->ntp_time_local);
        (*env)->DeleteLocalRef(env, payload);
    }
    finish_callback(probe, env, attached);
}
static void audio_format(void *context, unsigned char *ct, unsigned short *spf, bool *screen, bool *media, uint64_t *format) {
    receiver_probe_t *probe = context;
    bool attached;
    JNIEnv *env = callback_env(probe, &attached);
    if (!env) return;
    (*env)->CallVoidMethod(env, probe->video_callback, probe->on_audio_format, (jint)*ct, (jint)*spf);
    finish_callback(probe, env, attached);
}
static void audio_flush(void *context) {
    receiver_probe_t *probe = context;
    bool attached;
    JNIEnv *env = callback_env(probe, &attached);
    if (!env) return;
    (*env)->CallVoidMethod(env, probe->video_callback, probe->on_audio_flush);
    finish_callback(probe, env, attached);
}
static void audio_volume(void *context, float volume) {
    receiver_probe_t *probe = context;
    bool attached;
    JNIEnv *env = callback_env(probe, &attached);
    if (!env) return;
    (*env)->CallVoidMethod(env, probe->video_callback, probe->on_audio_volume, (jfloat)volume);
    finish_callback(probe, env, attached);
}

static int local_peer(receiver_probe_t *probe, const char *peer) {
    struct in_addr remote;
    if (!strcmp(peer, "::1")) return 1;
    if (inet_pton(AF_INET, peer, &remote) != 1) {
        struct in6_addr v6;
        if (inet_pton(AF_INET6, peer, &v6) != 1 || !IN6_IS_ADDR_V4MAPPED(&v6)) return 0;
        memcpy(&remote, v6.s6_addr + 12, sizeof(remote));
    }
    uint32_t address = ntohl(remote.s_addr);
    if ((address >> 24) == 127) return 1;
    return probe->netmask && (address & probe->netmask) == probe->network;
}
static int allow_local_peer(void *context, const char *peer) {
    receiver_probe_t *probe=context;
    if(!peer || !local_peer(probe,peer))return 0;
    if(!probe->video_callback)return 1;
    bool attached;JNIEnv *env=callback_env(probe,&attached);
    if(!env)return 0;
    jstring address=(*env)->NewStringUTF(env,peer);
    jboolean allowed=JNI_FALSE;
    if(address && !(*env)->ExceptionCheck(env))
        allowed=(*env)->CallBooleanMethod(env,probe->video_callback,probe->on_admission,address);
    if((*env)->ExceptionCheck(env))allowed=JNI_FALSE;
    if(address)(*env)->DeleteLocalRef(env,address);
    finish_callback(probe,env,attached);
    return allowed==JNI_TRUE;
}
static void display_pin(void *context,char *pin) {
    receiver_probe_t *probe=context;
    if(!probe->require_pin || !pin || strnlen(pin,5)!=4)return;
    for(int i=0;i<4;i++)if(pin[i]<'0' || pin[i]>'9')return;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    jstring code=(*env)->NewStringUTF(env,pin);
    if(code && !(*env)->ExceptionCheck(env))(*env)->CallVoidMethod(env,probe->video_callback,probe->on_pin,code);
    if(code)(*env)->DeleteLocalRef(env,code);
    finish_callback(probe,env,attached);
}
static void register_client(void *context,const char *device,const char *key,const char *name) {
    receiver_probe_t *probe=context;
    if(!probe->require_pin || !key || strnlen(key,45)!=44)return;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    jstring value=(*env)->NewStringUTF(env,key);
    if(value && !(*env)->ExceptionCheck(env))(*env)->CallVoidMethod(env,probe->video_callback,probe->on_register,value);
    if(value)(*env)->DeleteLocalRef(env,value);
    finish_callback(probe,env,attached);
}
static bool check_register(void *context,const char *key) {
    receiver_probe_t *probe=context;
    if(!probe->require_pin || !key || strnlen(key,45)!=44)return false;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return false;
    jstring value=(*env)->NewStringUTF(env,key);jboolean allowed=JNI_FALSE;
    if(value && !(*env)->ExceptionCheck(env))allowed=(*env)->CallBooleanMethod(env,probe->video_callback,probe->on_check_register,value);
    if((*env)->ExceptionCheck(env))allowed=JNI_FALSE;
    if(value)(*env)->DeleteLocalRef(env,value);
    finish_callback(probe,env,attached);return allowed==JNI_TRUE;
}

static void noop(void *context) {}
static void native_log(void *context, int level, const char *message) {
    // UxPlay's logger asserts when a warning/error has no configured sink.
    // Install this before init2(), which can also emit initialization errors.
    if(message && !strstr(message,"CLIENT MUST NOW ENTER PIN"))
        __android_log_print(ANDROID_LOG_WARN,"BuzinLegacyNative","%s",message);
}
static void connection_changed(void *context, bool connected) {
    receiver_probe_t *probe=context;
    bool attached;
    JNIEnv *env=callback_env(probe,&attached);
    if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_connection,(jboolean)connected);
    finish_callback(probe,env,attached);
}
static void connection_opened(void *context) {connection_changed(context,true);}
static void connection_closed(void *context) {connection_changed(context,false);}
static void control_identity(void *context,const char *id,const char *token) {
    receiver_probe_t *probe=context;
    if(!id || !token || strnlen(id,512)>=512 || strnlen(token,512)>=512)return;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    jstring name=(*env)->NewStringUTF(env,id);
    jstring secret=(*env)->ExceptionCheck(env)?NULL:(*env)->NewStringUTF(env,token);
    if(name && secret)(*env)->CallVoidMethod(env,probe->video_callback,probe->on_dacp_id,name,secret);
    if(name)(*env)->DeleteLocalRef(env,name);
    if(secret)(*env)->DeleteLocalRef(env,secret);
    finish_callback(probe,env,attached);
}
static void export_control_identity(void *context,const char *token,const char *id) {control_identity(context,id,token);}
static void sender_stopped(void *context) {
    receiver_probe_t *probe=context;bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_sender_stopped);
    finish_callback(probe,env,attached);
}
static void media_bytes(receiver_probe_t *probe,const void *bytes,int length,jmethodID method,int limit) {
    if(length<0 || length>limit || (!bytes && length))return;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    jbyteArray payload=(*env)->NewByteArray(env,length);
    if(payload) {
        if(length)(*env)->SetByteArrayRegion(env,payload,0,length,bytes);
        if(!(*env)->ExceptionCheck(env))(*env)->CallVoidMethod(env,probe->video_callback,method,payload);
        (*env)->DeleteLocalRef(env,payload);
    }
    finish_callback(probe,env,attached);
}
static void metadata(void *context,const void *bytes,int length) {receiver_probe_t *probe=context;media_bytes(probe,bytes,length,probe->on_metadata,64*1024);}
static void artwork(void *context,const void *bytes,int length) {receiver_probe_t *probe=context;media_bytes(probe,bytes,length,probe->on_artwork,4*1024*1024);}
static void progress(void *context,uint32_t *start,uint32_t *current,uint32_t *end) {
    if(!start || !current || !end)return;
    receiver_probe_t *probe=context;bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_progress,(jlong)*start,(jlong)*current,(jlong)*end);
    finish_callback(probe,env,attached);
}
static double client_volume(void *context) {
    receiver_probe_t *probe = context;
    bool attached;
    JNIEnv *env = callback_env(probe, &attached);
    if (!env) return 0;
    double result = (*env)->CallDoubleMethod(env, probe->video_callback, probe->get_audio_volume);
    finish_callback(probe, env, attached);
    return result;
}
static int set_codec(void *context, video_codec_t codec) {
    receiver_probe_t *probe=context;
    return codec==VIDEO_CODEC_H264 || (codec==VIDEO_CODEC_H265 && probe && probe->hevc_enabled)?0:-1;
}

static void url_play(void *context,const char *location,float position) {
    receiver_probe_t *probe=context;
    atomic_store(&probe->wait_for_url,false);
    if(!probe->url_enabled || !location)return;
    size_t length=strnlen(location,8193);if(!length || length>8192)return;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    jbyteArray bytes=(*env)->NewByteArray(env,(jsize)length);
    if(bytes) {
        (*env)->SetByteArrayRegion(env,bytes,0,(jsize)length,(const jbyte *)location);
        if(!(*env)->ExceptionCheck(env)) {
            jboolean accepted=(*env)->CallBooleanMethod(env,probe->video_callback,probe->on_url_play,bytes,(jfloat)position);
            if(!(*env)->ExceptionCheck(env))atomic_store(&probe->wait_for_url,accepted!=0);
        }
        (*env)->DeleteLocalRef(env,bytes);
    }
    finish_callback(probe,env,attached);
}
static void url_wait(void *context) {
    receiver_probe_t *probe=context;if(!atomic_load(&probe->wait_for_url))return;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_url_wait);finish_callback(probe,env,attached);
}
static void url_scrub(void *context,float position) {
    receiver_probe_t *probe=context;bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_url_scrub,(jfloat)position);finish_callback(probe,env,attached);
}
static void url_rate(void *context,float rate) {
    receiver_probe_t *probe=context;bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_url_rate,(jfloat)rate);finish_callback(probe,env,attached);
}
static void url_stop(void *context) {
    receiver_probe_t *probe=context;bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    (*env)->CallVoidMethod(env,probe->video_callback,probe->on_url_stop);finish_callback(probe,env,attached);
}
static void url_info(void *context,playback_info_t *info) {
    receiver_probe_t *probe=context;memset(info,0,sizeof(*info));info->duration=-1;info->ready_to_play=true;
    bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
    jdoubleArray values=(jdoubleArray)(*env)->CallObjectMethod(env,probe->video_callback,probe->get_url_info);
    if(!(*env)->ExceptionCheck(env) && values && (*env)->GetArrayLength(env,values)==5) {
        jdouble state[5];(*env)->GetDoubleArrayRegion(env,values,0,5,state);
        if(!(*env)->ExceptionCheck(env)) {
            info->position=state[0];info->duration=state[1];info->rate=(float)state[2];info->ready_to_play=state[3]!=0;
            info->playback_buffer_empty=state[4]!=0;info->playback_buffer_full=state[4]==0;
            info->playback_likely_to_keep_up=state[4]==0;info->seek_duration=state[1]>0?state[1]:0;
        }
    }
    if(values)(*env)->DeleteLocalRef(env,values);finish_callback(probe,env,attached);
}
static float url_remove(void *context) {playback_info_t info;url_info(context,&info);return (float)info.position;}

static void reset_video(void *context, reset_type_t reason) {
    if(reason==RESET_TYPE_HLS_SHUTDOWN || reason==RESET_TYPE_HLS_EOS || reason==RESET_TYPE_HLS_CONN_CLOSED) {
        receiver_probe_t *probe=context;bool attached;JNIEnv *env=callback_env(probe,&attached);if(!env)return;
        (*env)->CallVoidMethod(env,probe->video_callback,probe->on_url_reset,(jboolean)(reason==RESET_TYPE_HLS_CONN_CLOSED));
        finish_callback(probe,env,attached);return;
    }
    if (reason != RESET_TYPE_NOHOLD && reason != RESET_TYPE_RTP_SHUTDOWN &&
        reason != RESET_TYPE_RTP_TO_HLS_TEARDOWN) return;
    receiver_probe_t *probe = context;
    if (probe->audio_enabled) audio_flush(context);
    if (!probe->video_callback) return;
    JNIEnv *env = NULL;
    bool attached = false;
    if ((*probe->vm)->GetEnv(probe->vm, (void **)&env, JNI_VERSION_1_6) == JNI_EDETACHED) {
        if ((*probe->vm)->AttachCurrentThread(probe->vm, &env, NULL) != JNI_OK) return;
        attached = true;
    }
    if (env) {
        (*env)->CallVoidMethod(env, probe->video_callback, probe->on_video_reset);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (attached) (*probe->vm)->DetachCurrentThread(probe->vm);
}

/* Network callbacks run on UxPlay workers, not the thread that started JNI. */
static void forward_video(void *context, raop_ntp_t *ntp, video_decode_struct *video) {
    receiver_probe_t *probe = context;
    if (!probe->video_callback || !video || !video->data || video->data_len <= 0 ||
        video->data_len > 4 * 1024 * 1024 || (video->is_h265 && !probe->hevc_enabled)) return;
    JNIEnv *env = NULL;
    bool attached = false;
    if ((*probe->vm)->GetEnv(probe->vm, (void **)&env, JNI_VERSION_1_6) == JNI_EDETACHED) {
        if ((*probe->vm)->AttachCurrentThread(probe->vm, &env, NULL) != JNI_OK) return;
        attached = true;
    }
    if (!env) return;
    jbyteArray payload = (*env)->NewByteArray(env, video->data_len);
    if (payload) {
        (*env)->SetByteArrayRegion(env, payload, 0, video->data_len, (const jbyte *)video->data);
        if (!(*env)->ExceptionCheck(env)) {
            (*env)->CallVoidMethod(env, probe->video_callback, probe->on_video_data, payload,
                                  (jlong)video->ntp_time_local, (jboolean)video->is_h265);
        }
        (*env)->DeleteLocalRef(env, payload);
    }
    // Never leave a pending Java exception on an UxPlay worker.
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attached) (*probe->vm)->DetachCurrentThread(probe->vm);
}

static void destroy_receiver(receiver_probe_t *probe) {
    if (!probe) return;
    // raop_destroy stops/joins workers before releasing the callback reference.
    if (probe->receiver) raop_destroy(probe->receiver);
    if (probe->discovery) {
        dnssd_destroy(probe->discovery);
    }
    if (probe->video_callback) {
        JNIEnv *env = NULL;
        if ((*probe->vm)->GetEnv(probe->vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) {
            (*env)->DeleteGlobalRef(env, probe->video_callback);
        }
    }
    free(probe);
}

static bool set_receiver_display(raop_t *receiver,int width,int height,int fps) {
    if(!receiver || width<16 || width>4096 || height<16 || height>4096 || fps<1 || fps>240)return false;
    // These are the same sender-facing plist fields as the current frontend.
    return raop_set_plist(receiver,"width",width)==0 && raop_set_plist(receiver,"height",height)==0 &&
        raop_set_plist(receiver,"maxFPS",fps)==0 && raop_set_plist(receiver,"refreshRate",fps)==0;
}

static jlong create_receiver(JNIEnv *env, jstring key_path, jobject video_callback,
                             const char *device_id, const char *network_address, int prefix,
                             const char *service_name, int requested_port, int width,int height,int fps,bool require_pin,bool allow_new_connections,
                             bool advertise_video,bool advertise_mirroring,bool advertise_audio,bool overscanned,int audio_latency_ms,
                             bool alac_enabled,bool aac_enabled,bool hevc_enabled) {
    if (requested_port < 0 || requested_port > 65535 || width<16 || width>4096 || height<16 || height>4096 || fps<1 || fps>240 || audio_latency_ms< -1 || audio_latency_ms>1000) return 0;
    receiver_probe_t *probe = calloc(1, sizeof(*probe));
    if (!probe) return 0;
    atomic_init(&probe->wait_for_url,false);
    probe->require_pin=require_pin;
    probe->hevc_enabled=hevc_enabled && advertise_mirroring && video_callback!=NULL;
    unsigned int octets[6];
    if (strlen(device_id) != 17 || sscanf(device_id, "%2x:%2x:%2x:%2x:%2x:%2x", &octets[0], &octets[1],
        &octets[2], &octets[3], &octets[4], &octets[5]) != 6) { free(probe); return 0; }
    if (network_address) {
        struct in_addr address;
        if (prefix < 1 || prefix > 32 || inet_pton(AF_INET, network_address, &address) != 1) { free(probe); return 0; }
        probe->netmask = UINT32_MAX << (32 - prefix);
        probe->network = ntohl(address.s_addr) & probe->netmask;
    }
    if ((*env)->GetJavaVM(env, &probe->vm) != JNI_OK) { free(probe); return 0; }
    if (video_callback) {
        jclass callback_type = (*env)->GetObjectClass(env, video_callback);
        probe->on_video_data = (*env)->GetMethodID(env, callback_type, "onVideoData", "([BJZ)V");
        if (probe->on_video_data) probe->on_video_reset = (*env)->GetMethodID(env, callback_type, "onVideoReset", "()V");
        probe->on_audio_data = (*env)->GetMethodID(env, callback_type, "onAudioData", "([BIJ)V");
        probe->on_audio_format = (*env)->GetMethodID(env, callback_type, "onAudioFormat", "(II)V");
        probe->on_audio_flush = (*env)->GetMethodID(env, callback_type, "onAudioFlush", "()V");
        probe->on_audio_volume = (*env)->GetMethodID(env, callback_type, "onAudioVolume", "(F)V");
        probe->get_audio_volume = (*env)->GetMethodID(env, callback_type, "getAudioVolume", "()D");
        probe->on_dacp_id = (*env)->GetMethodID(env, callback_type, "onDacpId", "(Ljava/lang/String;Ljava/lang/String;)V");
        probe->on_sender_stopped = (*env)->GetMethodID(env, callback_type, "onSenderStopped", "()V");
        probe->on_metadata=(*env)->GetMethodID(env,callback_type,"onMetadata","([B)V");
        probe->on_artwork=(*env)->GetMethodID(env,callback_type,"onArtwork","([B)V");
        probe->on_progress=(*env)->GetMethodID(env,callback_type,"onProgress","(JJJ)V");
        probe->on_connection=(*env)->GetMethodID(env,callback_type,"onConnectionChanged","(Z)V");
        probe->on_admission=(*env)->GetMethodID(env,callback_type,"onConnectionRequest","(Ljava/lang/String;)Z");
        probe->on_pin=(*env)->GetMethodID(env,callback_type,"onDisplayPin","(Ljava/lang/String;)V");
        probe->on_register=(*env)->GetMethodID(env,callback_type,"onRegisterClient","(Ljava/lang/String;)V");
        probe->on_check_register=(*env)->GetMethodID(env,callback_type,"onCheckRegister","(Ljava/lang/String;)Z");
        probe->on_url_play=(*env)->GetMethodID(env,callback_type,"onVideoPlay","([BF)Z");
        probe->on_url_wait=(*env)->GetMethodID(env,callback_type,"onVideoWaitReady","()V");
        probe->on_url_scrub=(*env)->GetMethodID(env,callback_type,"onVideoScrub","(F)V");
        probe->on_url_rate=(*env)->GetMethodID(env,callback_type,"onVideoRate","(F)V");
        probe->on_url_stop=(*env)->GetMethodID(env,callback_type,"onVideoStop","()V");
        probe->on_url_reset=(*env)->GetMethodID(env,callback_type,"onVideoUrlReset","(Z)V");
        probe->get_url_info=(*env)->GetMethodID(env,callback_type,"getVideoPlaybackInfo","()[D");
        jmethodID url_enabled=(*env)->GetMethodID(env,callback_type,"videoUrlEnabled","()Z");
        if(url_enabled)probe->url_enabled=(*env)->CallBooleanMethod(env,video_callback,url_enabled);
        jmethodID enabled = (*env)->GetMethodID(env, callback_type, "audioEnabled", "()Z");
        if (enabled) probe->audio_enabled = (*env)->CallBooleanMethod(env, video_callback, enabled);
        (*env)->DeleteLocalRef(env, callback_type);
        if (!probe->on_video_data || !probe->on_video_reset || !probe->on_audio_data || !probe->on_audio_format ||
            !probe->on_audio_flush || !probe->on_audio_volume || !probe->get_audio_volume || !probe->on_dacp_id || !probe->on_sender_stopped ||
            !probe->on_metadata || !probe->on_artwork || !probe->on_progress || !probe->on_connection || !probe->on_admission || !probe->on_pin || !probe->on_register || !probe->on_check_register || !enabled || !url_enabled ||
            !probe->on_url_play || !probe->on_url_wait || !probe->on_url_scrub || !probe->on_url_rate || !probe->on_url_stop || !probe->on_url_reset || !probe->get_url_info ||
            (*env)->ExceptionCheck(env)) { free(probe); return 0; }
        probe->video_callback = (*env)->NewGlobalRef(env, video_callback);
        if (!probe->video_callback) { free(probe); return 0; }
    }
    const char *path = (*env)->GetStringUTFChars(env, key_path, NULL);
    if (!path) {
        destroy_receiver(probe);
        return 0;
    }
    raop_callbacks_t callbacks = {
        .cls = probe,
        .audio_process = forward_audio,
        .audio_get_format = audio_format,
        .audio_set_volume = audio_volume,
        .video_process = forward_video,
        .on_video_play = url_play,
        .on_video_wait_ready = url_wait,
        .on_video_scrub = url_scrub,
        .on_video_rate = url_rate,
        .on_video_stop = url_stop,
        .on_video_acquire_playback_info = url_info,
        .on_video_playlist_remove = url_remove,
        .conn_admit = allow_local_peer,
        .conn_init = connection_opened,
        .conn_destroy = connection_closed,
        .video_set_codec = set_codec,
        .video_pause = noop,
        .video_resume = noop,
        .video_reset = reset_video,
        .video_flush = noop,
        .audio_flush = audio_flush,
        .audio_set_client_volume = client_volume,
        .audio_remote_control_id = control_identity,
        .export_dacp = export_control_identity,
        .audio_stop_coverart_rendering = sender_stopped,
        .audio_set_metadata = metadata,
        .audio_set_coverart = artwork,
        .audio_set_progress = progress,
        .conn_feedback = noop,
        .display_pin = display_pin,
    };
    if(require_pin) {callbacks.register_client=register_client;callbacks.check_register=check_register;}
    raop_t *receiver = raop_init(&callbacks);
    probe->receiver = receiver;
    if(receiver)raop_set_log_callback(receiver,native_log,NULL);
    int initialized = receiver && raop_init2(receiver, allow_new_connections ? 1 : 0, device_id, path) == 0;
    (*env)->ReleaseStringUTFChars(env, key_path, path);

    if (!initialized) {
        destroy_receiver(probe);
        return 0;
    }
    if(require_pin) {
        int pin=random_pin();
        if(pin<0 || pin>9999) {destroy_receiver(probe);return 0;}
        raop_set_plist(receiver,"pin",pin+10000);
    }
    char name[64];
    if (service_name) snprintf(name,sizeof(name),"%s",service_name);
    else snprintf(name, sizeof(name), "Buzin Cast API17 %02X%02X", octets[4], octets[5]);
    const char address[] = { octets[0], octets[1], octets[2], octets[3], octets[4], octets[5] };
    int error = 0;
    probe->discovery = dnssd_init(name, strlen(name), address, sizeof(address), &error, require_pin?1:0);
    if (!probe->discovery) {
        destroy_receiver(probe);
        return 0;
    }
    raop_set_dnssd(receiver, probe->discovery);
    // Enable audio only when a bounded Java queue and player belong to this session.
    const int unsupported[] = { 0, 1, 3, 4, 5, 8, 9, 11, 13, 15, 16, 17, 18, 19, 20, 21, 42 };
    for (unsigned i = 0; i < sizeof(unsupported)/sizeof(unsupported[0]); i++)
        dnssd_set_airplay_features(probe->discovery, unsupported[i], 0);
    probe->url_enabled = probe->url_enabled && advertise_video;
    dnssd_set_airplay_features(probe->discovery,7,advertise_mirroring?1:0);
    dnssd_set_airplay_features(probe->discovery,42,probe->hevc_enabled?1:0);
    if(probe->url_enabled) {dnssd_set_airplay_features(probe->discovery,0,1);dnssd_set_airplay_features(probe->discovery,4,1);}
    if (probe->audio_enabled) {
        // PCM16 stereo is always available; ALAC and AAC are independent offers.
        dnssd_set_airplay_features(probe->discovery,18,1);
        dnssd_set_airplay_features(probe->discovery,19,alac_enabled?1:0);
        dnssd_set_airplay_features(probe->discovery,20,aac_enabled?1:0);
        dnssd_set_airplay_features(probe->discovery,21,aac_enabled?1:0);
        dnssd_set_airplay_features(probe->discovery,9,advertise_audio?1:0);
        android_dnssd_set_codecs(probe->discovery,alac_enabled?1:0,aac_enabled?1:0);
        android_dnssd_enable_metadata(probe->discovery);
    }
    // These are the exact UxPlay sender-facing settings used by the current app.
    raop_set_plist(receiver,"overscanned",overscanned?1:0);
    if(audio_latency_ms>=0)raop_set_plist(receiver,"audio_delay_micros",audio_latency_ms*1000);
    if(!set_receiver_display(receiver,width,height,fps)) {destroy_receiver(probe);return 0;}
    raop_set_plist(receiver,"hls",probe->url_enabled?1:0);
    unsigned short port = (unsigned short)requested_port;
    if (raop_start_httpd(receiver, &port) < 0 || !port) {
        destroy_receiver(probe);
        return 0;
    }
    raop_set_port(receiver, port);
    if (dnssd_register_airplay(probe->discovery, port) || dnssd_register_raop(probe->discovery, port)) {
        destroy_receiver(probe); return 0;
    }
    return (jlong)(intptr_t)probe;
}

JNIEXPORT jlong JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_startReceiver(JNIEnv *env, jclass type, jstring key_path, jobject callback) {
    return create_receiver(env, key_path, callback, "02:00:00:00:00:17", NULL, 0, NULL, 0, 1280,720,30,false,true,true,true,true,false,-1,true,true,false);
}

JNIEXPORT jlong JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_createNetworkReceiver(JNIEnv *env, jclass type,
        jstring key_path, jobject callback, jstring identity, jstring network_address, jint prefix,
        jbyteArray utf8_name, jint requested_port,jint width,jint height,jint fps,jboolean require_pin,jboolean allow_new_connections,
        jboolean advertise_video,jboolean advertise_mirroring,jboolean advertise_audio,jboolean overscanned,jint audio_latency_ms,
        jboolean alac_enabled,jboolean aac_enabled,jboolean hevc_enabled) {
    char name[64]={0};
    if (utf8_name) {
        jsize length=(*env)->GetArrayLength(env,utf8_name);
        if (length<1 || length>63) return 0;
        (*env)->GetByteArrayRegion(env,utf8_name,0,length,(jbyte *)name);
        if ((*env)->ExceptionCheck(env) || memchr(name,0,length)) return 0;
    }
    const char *id = (*env)->GetStringUTFChars(env, identity, NULL);
    if (!id) return 0;
    const char *address = (*env)->GetStringUTFChars(env, network_address, NULL);
    if (!address) { (*env)->ReleaseStringUTFChars(env, identity, id); return 0; }
    jlong result = create_receiver(env, key_path, callback, id, address, prefix,
                                   utf8_name ? name : NULL, requested_port,width,height,fps,require_pin==JNI_TRUE,allow_new_connections==JNI_TRUE,
                                   advertise_video==JNI_TRUE,advertise_mirroring==JNI_TRUE,advertise_audio==JNI_TRUE,
                                   overscanned==JNI_TRUE,audio_latency_ms,alac_enabled==JNI_TRUE,aac_enabled==JNI_TRUE,hevc_enabled==JNI_TRUE);
    (*env)->ReleaseStringUTFChars(env, network_address, address);
    (*env)->ReleaseStringUTFChars(env, identity, id);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_setDisplaySize(JNIEnv *env,jclass type,jlong handle,jint width,jint height,jint fps) {
    receiver_probe_t *probe=(receiver_probe_t *)(intptr_t)handle;
    return probe && set_receiver_display(probe->receiver,width,height,fps)?JNI_TRUE:JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_receiverTxt(JNIEnv *env, jclass type, jlong handle, jboolean airplay) {
    receiver_probe_t *probe = (receiver_probe_t *)(intptr_t)handle;
    if (!probe) return NULL;
    int count = airplay ? android_dnssd_get_airplay_txt_count(probe->discovery) : android_dnssd_get_raop_txt_count(probe->discovery);
    jclass strings = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = (*env)->NewObjectArray(env, count * 2, strings, NULL);
    (*env)->DeleteLocalRef(env, strings);
    if (!result) return NULL;
    for (int i = 0; i < count; i++) {
        const char *key = airplay ? android_dnssd_get_airplay_txt_key(probe->discovery, i) : android_dnssd_get_raop_txt_key(probe->discovery, i);
        const char *value = airplay ? android_dnssd_get_airplay_txt_val(probe->discovery, i) : android_dnssd_get_raop_txt_val(probe->discovery, i);
        jstring k = (*env)->NewStringUTF(env, key), v = (*env)->NewStringUTF(env, value);
        if (!k || !v) return NULL;
        (*env)->SetObjectArrayElement(env, result, i*2, k);
        (*env)->SetObjectArrayElement(env, result, i*2+1, v);
        (*env)->DeleteLocalRef(env, k); (*env)->DeleteLocalRef(env, v);
        if ((*env)->ExceptionCheck(env)) return NULL;
    }
    return result;
}

JNIEXPORT jint JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_receiverPort(JNIEnv *env, jclass type, jlong handle) {
    receiver_probe_t *probe = (receiver_probe_t *)(intptr_t)handle;
    return raop_get_port(probe->receiver);
}

JNIEXPORT void JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_stopReceiver(JNIEnv *env, jclass type, jlong handle) {
    destroy_receiver((receiver_probe_t *)(intptr_t)handle);
}

/* Exercise the exact registered callback while the real RTSP receiver is alive. */
typedef struct { receiver_probe_t *probe; video_decode_struct frame; } replay_t;

static void *replay_on_worker(void *context) {
    replay_t *replay = context;
    forward_video(replay->probe, NULL, &replay->frame);
    return NULL;
}

static jboolean replay_receiver_video(JNIEnv *env,jlong handle,jobject input,jint length,jlong time_ns,bool hevc) {
    receiver_probe_t *probe = (receiver_probe_t *)(intptr_t)handle;
    unsigned char *bytes = (*env)->GetDirectBufferAddress(env, input);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, input);
    if (!probe || !probe->video_callback || !bytes || length <= 0 || length > capacity || length > 4 * 1024 * 1024 || time_ns < 0 ||
        set_codec(probe,hevc?VIDEO_CODEC_H265:VIDEO_CODEC_H264)!=0) return JNI_FALSE;
    replay_t replay = { .probe = probe, .frame = { .data = bytes, .data_len = length,
        .ntp_time_local = (uint64_t)time_ns, .is_h265 = hevc } };
    pthread_t worker;
    if (pthread_create(&worker, NULL, replay_on_worker, &replay) != 0) return JNI_FALSE;
    pthread_join(worker, NULL);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_replayReceiverVideo(
        JNIEnv *env,jclass type,jlong handle,jobject input,jint length,jlong time_ns) {
    return replay_receiver_video(env,handle,input,length,time_ns,false);
}

JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_replayReceiverVideoCodec(
        JNIEnv *env,jclass type,jlong handle,jobject input,jint length,jlong time_ns,jboolean hevc) {
    return replay_receiver_video(env,handle,input,length,time_ns,hevc==JNI_TRUE);
}

typedef struct {
    receiver_probe_t *probe;
    audio_decode_struct packet;
    unsigned short spf;
    float volume;
    bool flush;
} audio_replay_t;

static void *replay_audio_on_worker(void *context) {
    audio_replay_t *replay = context;
    bool screen = true, media = false;
    uint64_t format = 0;
    if (replay->flush) audio_flush(replay->probe);
    if (replay->spf) audio_format(replay->probe, &replay->packet.ct, &replay->spf, &screen, &media, &format);
    audio_volume(replay->probe, replay->volume);
    if (replay->packet.data_len) forward_audio(replay->probe, NULL, &replay->packet);
    return NULL;
}

JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_replayReceiverAudio(JNIEnv *env, jclass type, jlong handle,
        jobject input, jint length, jint codec, jint spf, jlong time_ns, jfloat volume, jboolean flush,jboolean native_thread) {
    receiver_probe_t *probe = (receiver_probe_t *)(intptr_t)handle;
    unsigned char *bytes = (*env)->GetDirectBufferAddress(env, input);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, input);
    if (!probe || !probe->audio_enabled || (!bytes && length != 0) || length < 0 || length > 64*1024 || length > capacity ||
        time_ns < 0 || codec < 0 || codec > 255 || spf < 0 || spf > 65535) return JNI_FALSE;
    audio_replay_t replay = {.probe=probe, .packet={.data=bytes, .ct=(unsigned char)codec,
        .data_len=length, .ntp_time_local=(uint64_t)time_ns}, .spf=(unsigned short)spf, .volume=volume, .flush=flush};
    // The timed fixture uses its existing managed sender thread. The separate
    // callback/format/flush tests retain the native-created worker and VM attach.
    if (!native_thread) { replay_audio_on_worker(&replay); return JNI_TRUE; }
    pthread_t worker;
    if (pthread_create(&worker, NULL, replay_audio_on_worker, &replay) != 0) return JNI_FALSE;
    pthread_join(worker, NULL);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_checkNativeParser(JNIEnv *env, jclass activity) {
    const char request[] = "GET /info HTTP/1.1\r\nHost: localhost\r\n\r\n";
    int complete = 0;
    llhttp_t parser;
    llhttp_settings_t settings;
    llhttp_settings_init(&settings);
    settings.on_message_complete = message_complete;
    llhttp_init(&parser, HTTP_REQUEST, &settings);
    parser.data = &complete;
    return llhttp_execute(&parser, request, sizeof(request) - 1) == HPE_OK
        && complete && llhttp_get_method(&parser) == HTTP_GET;
}

typedef struct {receiver_probe_t *probe;const void *bytes;int length,kind;uint32_t start,current,end;} media_replay_t;
static void *replay_media_on_worker(void *context) {
    media_replay_t *fixture=context;
    if(fixture->kind==1)metadata(fixture->probe,fixture->bytes,fixture->length);
    else if(fixture->kind==2)artwork(fixture->probe,fixture->bytes,fixture->length);
    else if(fixture->kind==3)progress(fixture->probe,&fixture->start,&fixture->current,&fixture->end);
    else sender_stopped(fixture->probe);
    return NULL;
}
JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_replayReceiverMedia(JNIEnv *env,jclass type,jlong handle,jobject input,
        jint length,jint kind,jlong start,jlong current,jlong end) {
    receiver_probe_t *probe=(receiver_probe_t *)(intptr_t)handle;
    void *bytes=(*env)->GetDirectBufferAddress(env,input);jlong capacity=(*env)->GetDirectBufferCapacity(env,input);
    if(!probe || !probe->video_callback || length<0 || length>capacity || (!bytes && length) || kind<1 || kind>4 ||
        (kind==1 && length>64*1024) || (kind==2 && length>4*1024*1024) ||
        start<0 || current<0 || end<0 || start>UINT32_MAX || current>UINT32_MAX || end>UINT32_MAX)return JNI_FALSE;
    media_replay_t fixture={probe,bytes,length,kind,(uint32_t)start,(uint32_t)current,(uint32_t)end};pthread_t worker;
    if(pthread_create(&worker,NULL,replay_media_on_worker,&fixture)!=0)return JNI_FALSE;
    pthread_join(worker,NULL);return JNI_TRUE;
}

/* Replay the same frame payload, timestamp, and codec flag as the receiver's
 * video_process callback. The sample source stands in for a live RAOP session. */
JNIEXPORT jboolean JNICALL
Java_io_buzincast_fireos3probe_NativeReceiver_replayVideoFrame(
        JNIEnv *env, jclass activity, jobject callback, jobject input, jint length, jlong time_ns) {
    unsigned char *bytes = (*env)->GetDirectBufferAddress(env, input);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, input);
    if (!bytes || length <= 0 || length > capacity || time_ns < 0) {
        return JNI_FALSE;
    }
    video_decode_struct frame = {
        .data = bytes,
        .data_len = length,
        .ntp_time_local = (uint64_t)time_ns,
        .is_h265 = false,
    };
    jclass type = (*env)->GetObjectClass(env, callback);
    if (!type) {
        return JNI_FALSE;
    }
    jmethodID on_video_data = (*env)->GetMethodID(env, type, "onVideoData", "([BJZ)V");
    if (!on_video_data) {
        return JNI_FALSE;
    }
    jbyteArray payload = (*env)->NewByteArray(env, frame.data_len);
    if (!payload) {
        return JNI_FALSE;
    }
    (*env)->SetByteArrayRegion(env, payload, 0, frame.data_len, (const jbyte *)frame.data);
    if ((*env)->ExceptionCheck(env)) {
        return JNI_FALSE;
    }
    (*env)->CallVoidMethod(env, callback, on_video_data, payload,
                           (jlong)frame.ntp_time_local, (jboolean)frame.is_h265);
    return (*env)->ExceptionCheck(env) ? JNI_FALSE : JNI_TRUE;
}
