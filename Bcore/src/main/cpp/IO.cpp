



#include "IO.h"
#include "Log.h"
#include <cstdlib>
#include <cstring>

jmethodID getAbsolutePathMethodId;

list<IO::RelocateInfo> relocate_rule;

static char *replaceAt(const char *str, const char *match, size_t srcLen, const char *dst) {
    size_t prefixLen = static_cast<size_t>(match - str);
    size_t dstLen = strlen(dst);
    size_t suffixLen = strlen(match + srcLen);
    char *result = static_cast<char *>(malloc(prefixLen + dstLen + suffixLen + 1));
    if (!result) {
        return nullptr;
    }
    memcpy(result, str, prefixLen);
    memcpy(result + prefixLen, dst, dstLen);
    memcpy(result + prefixLen + dstLen, match + srcLen, suffixLen + 1);
    return result;
}

const char *IO::redirectPath(const char *__path) {
    if (!__path) {
        return __path;
    }
    
    if (strstr(__path, "resource-cache")) {
        ALOGD("Blocking resource-cache path: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "@idmap")) {
        ALOGD("Blocking idmap path: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "systemui") && (strstr(__path, ".frro") || strstr(__path, "-accent-") || strstr(__path, "-dynamic-") || strstr(__path, "-neutral-"))) {
        ALOGD("Blocking systemui problematic path: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "data@resource-cache@")) {
        ALOGD("Blocking data@resource-cache@ pattern: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, ".frro")) {
        ALOGD("Blocking .frro file: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "systemui")) {
        ALOGD("Blocking systemui path: %s", __path);
        return "/dev/null";
    }

    if (strstr(__path, "/blackbox/") || strstr(__path, "/virtual/")) {
        return __path;
    }

    list<IO::RelocateInfo>::iterator iterator;
    for (iterator = relocate_rule.begin(); iterator != relocate_rule.end(); ++iterator) {
        IO::RelocateInfo info = *iterator;
        size_t tlen = info.targetPath ? strlen(info.targetPath) : 0;
        if (tlen == 0) {
            continue;
        }
        const char *match = strstr(__path, info.targetPath);
        while (match != nullptr) {
            bool leftOk = (match == __path) || (match[-1] == '/');
            bool rightOk = (info.targetPath[tlen - 1] == '/')
                    || (match[tlen] == '\0')
                    || (match[tlen] == '/');
            if (leftOk && rightOk) {
                char *ret = replaceAt(__path, match, tlen, info.relocatePath);
                return ret ? ret : __path;
            }
            match = strstr(match + 1, info.targetPath);
        }
    }
    return __path;
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {




    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {






    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    IO::RelocateInfo info{};
    info.targetPath = targetPath;
    info.relocatePath = relocatePath;
    relocate_rule.push_back(info);
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
}
