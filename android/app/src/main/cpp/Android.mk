LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := lixin-electricity-query
LOCAL_SRC_FILES := ../../../../../main-android.cpp
ifeq ($(APP_OPTIM),release)
LOCAL_CPPFLAGS := -fvisibility=hidden
endif
include $(BUILD_SHARED_LIBRARY)
