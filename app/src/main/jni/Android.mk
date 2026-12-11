LOCAL_PATH:= $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE:= libguestcmd
LOCAL_SRC_FILES:= guestcmd.c
LOCAL_CFLAGS := -O2 -Wall -Wextra
LOCAL_LDFLAGS := -pie
include $(BUILD_SHARED_LIBRARY)
