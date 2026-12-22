// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef DOSBOX_PLATFORM_ANDROID_SAF_FS_H
#define DOSBOX_PLATFORM_ANDROID_SAF_FS_H

#include <cstdio>

#include <dirent.h>
#include <sys/stat.h>

// File access to folders picked with Android's Storage Access Framework,
// through virtual paths starting with "/saf/"; see `saf_fs.cpp`
namespace Android::Saf {

// Must be called on the main thread before any virtual path is used
void Init();

bool IsSafPath(const char* path);

int Open(const char* path, int flags);
int Stat(const char* path, struct stat* status);
int MakeDir(const char* path);
int RemoveDir(const char* path);
int Unlink(const char* path);
int Rename(const char* old_path, const char* new_path);

DIR* OpenDir(const char* path);
struct dirent* ReadDir(DIR* dir);
void CloseDir(DIR* dir);

FILE* OpenFile(const char* path, const char* mode);

} // namespace Android::Saf

#endif // DOSBOX_PLATFORM_ANDROID_SAF_FS_H
