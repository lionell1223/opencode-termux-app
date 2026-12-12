LOCAL_PATH := $(call my-dir)

# Existing guestcmd dispatcher
include $(CLEAR_VARS)
LOCAL_MODULE := libguestcmd
LOCAL_SRC_FILES := guestcmd.c
LOCAL_CFLAGS := -O2 -Wall -Wextra
LOCAL_LDFLAGS := -pie
include $(BUILD_SHARED_LIBRARY)

# Memory engine (GameGuardian-style) — root backend via process_vm /proc/pid/mem
include $(CLEAR_VARS)
LOCAL_MODULE := libmemengine
LOCAL_SRC_FILES := \
    memengine/memengine.cpp \
    memengine/mem_cli.cpp \
    memengine/jni_bridge.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/memengine
LOCAL_CFLAGS := -O2 -Wall -Wextra -fexceptions -frtti -DMEMENGINE_JNI_ONLY -std=c++17
LOCAL_CPPFLAGS := -std=c++17 -fexceptions -frtti
LOCAL_LDLIBS := -llog -ldl
LOCAL_LDFLAGS := -pie
include $(BUILD_SHARED_LIBRARY)

# Standalone `mem` CLI binary (agent / shell entry point)
include $(CLEAR_VARS)
LOCAL_MODULE := mem
LOCAL_SRC_FILES := \
    memengine/memengine.cpp \
    memengine/mem_cli.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/memengine
LOCAL_CFLAGS := -O2 -Wall -Wextra -fexceptions -frtti -std=c++17
LOCAL_CPPFLAGS := -std=c++17 -fexceptions -frtti
LOCAL_LDLIBS := -llog -ldl
LOCAL_LDFLAGS := -pie
include $(BUILD_EXECUTABLE)
