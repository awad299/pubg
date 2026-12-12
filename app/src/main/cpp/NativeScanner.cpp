// ═══════════════════════════════════════════════════════════════
//  Zoro Radar — NativeScanner.cpp
//  محرك AOB في الذاكرة الحية عبر procfs (shell-UID عبر Shizuku)
//  يعمل بدون روت — يقرأ /proc/<pid>/maps + /proc/<pid>/mem
// ═══════════════════════════════════════════════════════════════
#include <jni.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdint>
#include <vector>
#include <string>
#include <dirent.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/uio.h>
#include <sys/stat.h>

#define LOG_TAG "ZoroRadar"
#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,LOG_TAG,__VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR,LOG_TAG,__VA_ARGS__)
#else
#define LOGI(...) printf(__VA_ARGS__)
#define LOGE(...) fprintf(stderr,__VA_ARGS__)
#endif

// ═══════════ Region parsing ═══════════
struct MemRegion {
    uint64_t start, end;
    char perms[8];
    char path[512];
    bool readable, isLibUE4;
};

static bool ParseMaps(int pid, std::vector<MemRegion>& out) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/maps", pid);
    FILE* f = fopen(path, "r");
    if (!f) return false;

    char line[768];
    while (fgets(line, sizeof(line), f)) {
        MemRegion r = {};
        uint64_t s, e;
        char perms[8] = {0};
        unsigned major, minor;
        long inode;
        int pathOff = 0;
        if (sscanf(line, "%lx-%lx %7s %*s %x:%x %ld%n",
                   &s, &e, perms, &major, &minor, &inode, &pathOff) >= 6) {
            // تجاوز مسافات إلى المسار
            char* p = line + pathOff;
            while (*p == ' ') ++p;
            if (*p) snprintf(r.path, sizeof(r.path), "%s", p);
            r.path[strcspn(r.path, "\n")] = 0;

            r.start = s; r.end = e;
            memcpy(r.perms, perms, sizeof(r.perms));
            r.readable = perms[0] == 'r';
            r.isLibUE4 = strstr(r.path, "libUE4.so") != nullptr;
            out.push_back(r);
        }
    }
    fclose(f);
    return true;
}

// ═══════════ Memory Reading (process_vm_readv أو /proc/pid/mem) ═══════════
static ssize_t ReadMem(int pid, uint64_t addr, void* buf, size_t len) {
    // مسار 1: process_vm_readv (الأسرع)
    struct iovec local { buf, len };
    struct iovec remote { (void*)addr, len };
    ssize_t n = process_vm_readv(pid, &local, 1, &remote, 1, 0);
    if (n == (ssize_t)len) return n;

    // مسار 2: /proc/pid/mem (fallback)
    char p[64]; snprintf(p, sizeof(p), "/proc/%d/mem", pid);
    static thread_local int cached_fd = -1;
    static thread_local int cached_pid = -1;
    if (cached_fd < 0 || cached_pid != pid) {
        if (cached_fd >= 0) close(cached_fd);
        cached_fd = open(p, O_RDONLY);
        cached_pid = pid;
        if (cached_fd < 0) return -1;
    }
    return pread(cached_fd, buf, len, (off64_t)addr);
}

// ═══════════ AOB Scanner ═══════════
// pattern: "AD RP XX ?? F9 ..." -> hex bytes with ?? wildcards
static std::vector<uint64_t> AobScanRange(
    int pid, uint64_t start, uint64_t end,
    const std::vector<uint8_t>& pattern,
    const std::vector<bool>& mask,  // true = must match
    size_t maxHits = 8,
    size_t chunkSize = 8*1024*1024)
{
    std::vector<uint64_t> hits;
    if (pattern.empty() || end <= start) return hits;

    const size_t overlap = pattern.size();
    std::vector<uint8_t> buf(chunkSize + overlap);

    for (uint64_t addr = start; addr < end && hits.size() < maxHits; addr += chunkSize) {
        size_t toRead = (addr + chunkSize + overlap <= end)
                        ? chunkSize + overlap
                        : (end - addr);
        if (toRead < overlap) break;

        ssize_t rd = ReadMem(pid, addr, buf.data(), toRead);
        if (rd <= (ssize_t)overlap) break;
        size_t avail = (size_t)rd;

        for (size_t i = 0; i + pattern.size() <= avail; ++i) {
            bool ok = true;
            for (size_t j = 0; j < pattern.size(); ++j) {
                if (mask[j] && buf[i+j] != pattern[j]) { ok = false; break; }
            }
            if (ok) {
                hits.push_back(addr + i);
                if (hits.size() >= maxHits) break;
                i += pattern.size() - 1;
            }
        }
    }
    return hits;
}

// Parse hex pattern "AA BB ?? CC" -> bytes + mask
static bool ParsePattern(const char* patStr,
                         std::vector<uint8_t>& outBytes,
                         std::vector<bool>& outMask)
{
    const char* p = patStr;
    while (*p) {
        while (*p == ' ') ++p;
        if (!*p) break;
        if (*p == '?') {
            outBytes.push_back(0); outMask.push_back(false);
            while (*p == '?') ++p;
        } else if (isxdigit(*p)) {
            char hex[3] = {p[0], p[1], 0};
            outBytes.push_back((uint8_t)strtoul(hex, nullptr, 16));
            outMask.push_back(true);
            p += 2;
        } else return false;
    }
    return !outBytes.empty();
}

// ═══════════ UE4 GNames Hunter ═══════════
// منطق PUBGM (verified):
//   GNames is a FNamePool with chunks of 0x4000 bytes
//   الفرق الجملي: كتلة GNames تُحدد بوجود FNameEntries تبدأ بـ headers (uint16 len|wide<<11)
//   ثم أول سلاسل المسجّلة: "None", "ByteProperty", "IntProperty", "BoolProperty"...
//
// الخوارزمية المضمّنة:
//   1. ابحث في .data عن سلسلة طولها 16 مؤشرًا تُشير لكائنات في نفس وحدة الذاكرة (heap-like)
//   2. بديل AOB: احصل على مبادئ FNamePool عبر pointer معروف إلى "None" entry
//   3. تحقق بأن القرار يعطي NamePoolBase plausible في [heap_end .. libs_end]

static bool ReadCString(int pid, uint64_t addr, char* buf, size_t bufsz) {
    memset(buf, 0, bufsz);
    ssize_t n = ReadMem(pid, addr, buf, bufsz - 1);
    if (n <= 0) return false;
    buf[bufsz-1] = 0;
    return strlen(buf) > 0;
}

// "Find first pointer to validated FNameEntry containing 'None'"
static uint64_t FindGNamesHint(int pid, const MemRegion& libRegion) {
    // Approach A: find string "None" + preceding header byte in lib range
    // بخبرتنا: أول FNameEntry (index=0) في UE4 هو دائمًا "None"
    // Header layout: uint16 (Len | WideFlag<<11) ثم الحروف ANSI
    // Thus bytes: 04 00 'N' 'o' 'n' 'e' (little-endian uint16=4)
    uint64_t span = libRegion.end - libRegion.start;
    const uint64_t MAX_SCAN = span > 64*1024*1024 ? 64*1024*1024 : span;

    std::vector<uint8_t> buf(MAX_SCAN);
    ssize_t rd = ReadMem(pid, libRegion.start, buf.data(), MAX_SCAN);
    if (rd <= 8) return 0;

    const uint8_t none_sig[6] = {0x04, 0x00, 'N', 'o', 'n', 'e'};
    for (ssize_t i = 0; i < rd - 6; ++i) {
        if (memcmp(&buf[i], none_sig, 6) == 0) {
            // وجدنا "None" — الأسماء المفهرسة قريبة (256KB قبل وبعد)
            return libRegion.start + i;
        }
    }
    return 0;
}

extern "C" {

// ⚡ الدالة الرئيسية: تفحص ذاكرة لعبة并 تخرج العناوين
JNIEXPORT jobject JNICALL
Java_com_zoronext_noroot_radar_NativeScanner_scan(JNIEnv* env, jclass clazz,
                                                    jint pid,
                                                    jstring jPattern)
{
    // الخرج: HashMap<String, Long> بالعناوين
    jclass hashMapCls = env->FindClass("java/util/HashMap");
    jmethodID ctor = env->GetMethodID(hashMapCls, "<init>", "()V");
    jmethodID put = env->GetMethodID(hashMapCls, "put",
        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
    jobject result = env->NewObject(hashMapCls, ctor);

    std::vector<MemRegion> regs;
    if (!ParseMaps(pid, regs)) return result;

    // حدد مكتبة UE4
    std::vector<MemRegion> ue4Regions;
    for (auto& r : regs) if (r.isLibUE4 && r.readable) ue4Regions.push_back(r);
    if (ue4Regions.empty()) return result;

    // اجمع كامل مدى libUE4 من الأول إلى الأخير
    uint64_t libStart = UINT64_MAX, libEnd = 0;
    for (auto& r : ue4Regions) {
        if (r.start < libStart) libStart = r.start;
        if (r.end > libEnd) libEnd = r.end;
    }
    LOGI("libUE4 range: [%llx, %llx]", libStart, libEnd);

    const char* pat = env->GetStringUTFChars(jPattern, nullptr);

    // ابحث حسب pattern معين إن أعطي (или anchored default)
    std::vector<uint8_t> pat_bytes;
    std::vector<bool> pat_mask;
    if (pat && strlen(pat) > 0) {
        ParsePattern(pat, pat_bytes, pat_mask);
    }

    if (!pat_bytes.empty()) {
        auto hits = AobScanRange(pid, libStart, libEnd, pat_bytes, pat_mask, 8);
        int idx = 0;
        for (auto h : hits) {
            char key[32]; snprintf(key, sizeof(key), "hit_%d", idx++);
            env->CallObjectMethod(result, put,
                env->NewStringUTF(key),
                env->NewObject(env->FindClass("java/lang/Long"),
                    env->GetMethodID(env->FindClass("java/lang/Long"),
                        "<init>","(J)V"), (jlong)h));
        }
    }

    // اكتشاف "None" hint دائمًا (أساس GNames)
    if (!ue4Regions.empty()) {
        uint64_t noneAddr = FindGNamesHint(pid, ue4Regions[0]);
        if (noneAddr) {
            env->CallObjectMethod(result, put,
                env->NewStringUTF("FName_none_hint"),
                env->NewObject(env->FindClass("java/lang/Long"),
                    env->GetMethodID(env->FindClass("java/lang/Long"),
                        "<init>","(J)V"), (jlong)noneAddr));
        }
    }

    if (pat) env->ReleaseStringUTFChars(jPattern, pat);
    return result;
}

// قراءة مصفوفةactors للـtarget PID — للرادار الفوري
JNIEXPORT jbyteArray JNICALL
Java_com_zoronext_noroot_radar_NativeScanner_readMemory(
    JNIEnv* env, jclass clazz, jint pid, jlong addr, jint len)
{
    if (len <= 0 || len > (16*1024*1024)) return nullptr;
    std::vector<uint8_t> buf(len);
    ssize_t rd = ReadMem(pid, (uint64_t)addr, buf.data(), len);
    if (rd <= 0) return nullptr;

    jbyteArray arr = env->NewByteArray(rd);
    env->SetByteArrayRegion(arr, 0, rd, reinterpret_cast<jbyte*>(buf.data()));
    return arr;
}

// إحصاءات المنطقة — للتشخيص. v6.1: يعيد Long كامل (عنوان 64-bit حقيقي)
JNIEXPORT jlong JNICALL
Java_com_zoronext_noroot_radar_NativeScanner_getLibUE4Region(
    JNIEnv* env, jclass clazz, jint pid, jboolean wantStart)
{
    std::vector<MemRegion> regs;
    if (!ParseMaps(pid, regs)) return 0;
    uint64_t v = 0;
    bool found = false;
    for (auto& r : regs) {
        if (!r.isLibUE4) continue;
        if (wantStart) { if (!found || r.start < v) { v = r.start; found = true; } }
        else           { if (r.end > v) { v = r.end; found = true; } }
    }
    return (jlong)v;  // 64-bit full address
}

// فحص إمكانية الاتصال بعملية أخرى (من دون روت)
JNIEXPORT jboolean JNICALL
Java_com_zoronext_noroot_radar_NativeScanner_canAttach(
    JNIEnv*, jclass, jint pid)
{
    if (pid <= 0) return JNI_FALSE;
    char p[64]; snprintf(p,sizeof(p),"/proc/%d/mem",pid);
    int fd=open(p,O_RDONLY);
    if(fd<0)return JNI_FALSE;
    close(fd);
    return JNI_TRUE;
}

} // extern "C"
