// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-2.0-or-later

// Lets DOSBox use folders the user picked with Android's Storage Access
// Framework (SAF) as if they were normal directories.
//
// SAF only hands out content URIs, not file paths, so the launcher passes
// virtual paths like "/saf/0/GAMES/DOOM" and the file system calls DOSBox
// makes are wrapped at link time (see `CMakeLists.txt`). Calls on virtual
// paths go to `SafBridge.java`; everything else goes to the C library as
// usual. Opened files are real file descriptors, so reading, writing and
// seeking need no special handling.

#include "platform/android/saf_fs.h"

#include <array>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include <dirent.h>
#include <fcntl.h>
#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>

#include <SDL3/SDL.h>

#include "misc/logging.h"
#include "utils/checks.h"

CHECK_NARROWING();

namespace Android::Saf {

constexpr std::string_view PathPrefix = "/saf/";

static jclass bridge_class = nullptr;

bool IsSafPath(const char* path)
{
	return path && std::string_view(path).starts_with(PathPrefix);
}

void Init()
{
	auto env = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
	if (!env) {
		return;
	}
	// Must be looked up on a thread started by Java, which uses the app's
	// class loader
	auto local_class = env->FindClass("io/github/sjpalicki/cdrive/SafBridge");
	if (!local_class) {
		env->ExceptionClear();
		return;
	}
	bridge_class = static_cast<jclass>(env->NewGlobalRef(local_class));
	env->DeleteLocalRef(local_class);
}

// A Java string that is released when it goes out of scope
class JavaString {
public:
	JavaString(JNIEnv* env, const char* str)
	        : env(env),
	          java_str(env->NewStringUTF(str))
	{}

	~JavaString()
	{
		if (java_str) {
			env->DeleteLocalRef(java_str);
		}
	}

	JavaString(const JavaString&)            = delete;
	JavaString& operator=(const JavaString&) = delete;

	jstring Get() const
	{
		return java_str;
	}

private:
	JNIEnv* env      = nullptr;
	jstring java_str = nullptr;
};

// Calls a static method of SafBridge with the path as the first argument
class BridgeCall {
public:
	BridgeCall(const char* _name, const char* signature) : name(_name)
	{
		env = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
		if (env && bridge_class) {
			method = env->GetStaticMethodID(bridge_class, name, signature);
		}
	}

	// Storage calls block the emulation, so slow ones are worth knowing about
	~BridgeCall()
	{
		constexpr Uint64 SlowCallMs = 100;

		const auto duration_ms = SDL_GetTicks() - start_ms;
		if (duration_ms >= SlowCallMs) {
			LOG_WARNING("ANDROID: Storage call '%s' took %d ms",
			            name,
			            static_cast<int>(duration_ms));
		}
	}

	bool IsValid() const
	{
		return method != nullptr;
	}

	JavaString ToJava(const char* str) const
	{
		return JavaString(env, str);
	}

	template <typename... Args>
	jint CallInt(Args... args)
	{
		const auto result = env->CallStaticIntMethod(bridge_class,
		                                             method,
		                                             args...);
		return CheckException() ? -1 : result;
	}

	template <typename... Args>
	bool CallBool(Args... args)
	{
		const auto result = env->CallStaticBooleanMethod(bridge_class,
		                                                 method,
		                                                 args...);
		return !CheckException() && result;
	}

	template <typename... Args>
	jobject CallObject(Args... args)
	{
		const auto result = env->CallStaticObjectMethod(bridge_class,
		                                                method,
		                                                args...);
		return CheckException() ? nullptr : result;
	}

	JNIEnv* env      = nullptr;
	jmethodID method = nullptr;

private:
	const char* name      = nullptr;
	const Uint64 start_ms = SDL_GetTicks();

	bool CheckException()
	{
		if (env->ExceptionCheck()) {
			env->ExceptionDescribe();
			env->ExceptionClear();
			return true;
		}
		return false;
	}
};

int Open(const char* path, const int flags)
{
	BridgeCall call("open", "(Ljava/lang/String;I)I");
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jpath = call.ToJava(path);
	const auto fd    = call.CallInt(jpath.Get(), static_cast<jint>(flags));
	if (fd < 0) {
		errno = (flags & O_CREAT) ? EACCES : ENOENT;
	}
	return fd;
}

// The fields of the array `SafBridge.stat()` returns, in order
enum class StatField : jsize {
	IsDirectory,
	SizeBytes,
	LastModifiedMs,
	NumFields
};

constexpr auto NumStatFields = std::to_underlying(StatField::NumFields);

// SAF has no permissions; files and folders are reported as writable
constexpr mode_t DirectoryMode = S_IFDIR | 0775;
constexpr mode_t FileMode      = S_IFREG | 0664;

constexpr blksize_t BlockSizeBytes = 4096;
constexpr jlong MsPerSecond        = 1000;

int Stat(const char* path, struct stat* status)
{
	BridgeCall call("stat", "(Ljava/lang/String;)[J");
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jpath = call.ToJava(path);
	auto result = static_cast<jlongArray>(call.CallObject(jpath.Get()));
	if (!result) {
		errno = ENOENT;
		return -1;
	}

	std::array<jlong, NumStatFields> values = {};
	call.env->GetLongArrayRegion(result, 0, NumStatFields, values.data());
	call.env->DeleteLocalRef(result);

	auto field = [&](const StatField which) {
		return values[std::to_underlying(which)];
	};

	*status            = {};
	const auto is_dir  = field(StatField::IsDirectory) != 0;
	status->st_mode    = is_dir ? DirectoryMode : FileMode;
	status->st_nlink   = 1;
	status->st_size    = field(StatField::SizeBytes);
	status->st_mtime   = field(StatField::LastModifiedMs) / MsPerSecond;
	status->st_atime   = status->st_mtime;
	status->st_ctime   = status->st_mtime;
	status->st_blksize = BlockSizeBytes;
	return 0;
}

static bool call_path_bool(const char* name, const char* path)
{
	BridgeCall call(name, "(Ljava/lang/String;)Z");
	if (!call.IsValid()) {
		return false;
	}
	const auto jpath = call.ToJava(path);
	return call.CallBool(jpath.Get());
}

int MakeDir(const char* path)
{
	if (call_path_bool("mkdir", path)) {
		return 0;
	}
	errno = EACCES;
	return -1;
}

int RemoveDir(const char* path)
{
	if (call_path_bool("rmdir", path)) {
		return 0;
	}
	errno = ENOTEMPTY;
	return -1;
}

int Unlink(const char* path)
{
	if (call_path_bool("unlink", path)) {
		return 0;
	}
	errno = ENOENT;
	return -1;
}

int Rename(const char* old_path, const char* new_path)
{
	BridgeCall call("rename", "(Ljava/lang/String;Ljava/lang/String;)Z");
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jold = call.ToJava(old_path);
	const auto jnew = call.ToJava(new_path);
	if (call.CallBool(jold.Get(), jnew.Get())) {
		return 0;
	}
	errno = EACCES;
	return -1;
}

// Directory listings are read in one go and handed out entry by entry
struct SafDir {
	std::vector<std::string> names = {};
	std::vector<bool> is_dirs      = {};
	size_t next_index              = 0;
	struct dirent entry            = {};
};

static std::mutex open_dirs_mutex;
static std::unordered_set<SafDir*> open_dirs;

static SafDir* find_open_dir(DIR* dir)
{
	std::lock_guard lock(open_dirs_mutex);
	auto saf_dir = reinterpret_cast<SafDir*>(dir);
	return open_dirs.contains(saf_dir) ? saf_dir : nullptr;
}

DIR* OpenDir(const char* path)
{
	BridgeCall call("list", "(Ljava/lang/String;)[Ljava/lang/String;");
	if (!call.IsValid()) {
		errno = EIO;
		return nullptr;
	}
	const auto jpath = call.ToJava(path);
	auto entries = static_cast<jobjectArray>(call.CallObject(jpath.Get()));
	if (!entries) {
		errno = ENOENT;
		return nullptr;
	}

	auto saf_dir = std::make_unique<SafDir>();

	// Each entry is "d/<name>" for a directory or "f/<name>" for a file;
	// must match `SafBridge.list()`
	constexpr std::string_view DirectoryPrefix = "d/";
	constexpr auto TypePrefixLength            = DirectoryPrefix.size();

	const auto num_entries = call.env->GetArrayLength(entries);
	for (jsize i = 0; i < num_entries; ++i) {
		auto jentry = static_cast<jstring>(
		        call.env->GetObjectArrayElement(entries, i));
		const auto chars = call.env->GetStringUTFChars(jentry, nullptr);
		const std::string_view entry = chars;
		if (entry.size() > TypePrefixLength) {
			saf_dir->is_dirs.push_back(entry.starts_with(DirectoryPrefix));
			saf_dir->names.emplace_back(entry.substr(TypePrefixLength));
		}
		call.env->ReleaseStringUTFChars(jentry, chars);
		call.env->DeleteLocalRef(jentry);
	}
	call.env->DeleteLocalRef(entries);

	std::lock_guard lock(open_dirs_mutex);
	auto dir = saf_dir.release();
	open_dirs.insert(dir);
	return reinterpret_cast<DIR*>(dir);
}

struct dirent* ReadDir(DIR* dir)
{
	auto saf_dir = reinterpret_cast<SafDir*>(dir);
	if (saf_dir->next_index >= saf_dir->names.size()) {
		return nullptr;
	}
	const auto index = saf_dir->next_index++;
	auto& entry      = saf_dir->entry;

	entry             = {};
	entry.d_type      = saf_dir->is_dirs[index] ? DT_DIR : DT_REG;
	const auto& name  = saf_dir->names[index];
	const auto length = std::min(name.size(), sizeof(entry.d_name) - 1);
	name.copy(entry.d_name, length);
	entry.d_name[length] = '\0';
	return &entry;
}

void CloseDir(DIR* dir)
{
	std::lock_guard lock(open_dirs_mutex);
	auto saf_dir = reinterpret_cast<SafDir*>(dir);
	open_dirs.erase(saf_dir);
	delete saf_dir;
}

static int fopen_mode_to_flags(const std::string_view mode)
{
	const auto is_update = mode.find('+') != std::string_view::npos;
	switch (mode.empty() ? 'r' : mode.front()) {
	case 'w': return (is_update ? O_RDWR : O_WRONLY) | O_CREAT | O_TRUNC;
	case 'a': return (is_update ? O_RDWR : O_WRONLY) | O_CREAT | O_APPEND;
	default: return is_update ? O_RDWR : O_RDONLY;
	}
}

FILE* OpenFile(const char* path, const char* mode)
{
	const auto fd = Open(path, fopen_mode_to_flags(mode));
	if (fd < 0) {
		return nullptr;
	}
	auto file = fdopen(fd, mode);
	if (!file) {
		close(fd);
	}
	return file;
}

} // namespace Android::Saf

// Link-time wrappers (-Wl,--wrap=<name>): `__real_<name>` is the C library's
// function, `__wrap_<name>` replaces it for all code linked into libmain.so

using namespace Android;

// SAF has no extended attributes, so DOS file attributes set on files in
// picked folders (e.g. with ATTRIB) are kept for the session only
static std::mutex xattr_mutex;
static std::unordered_map<std::string, std::string> saf_xattrs;

static std::string xattr_key(const char* path, const char* name)
{
	return std::string(path) + '\0' + name;
}

extern "C" {

int __real_open(const char* path, int flags, ...);
int __real___open_2(const char* path, int flags);
int __real_stat(const char* path, struct stat* status);
int __real_lstat(const char* path, struct stat* status);
int __real_chmod(const char* path, mode_t mode);
int __real_fsetxattr(int fd, const char* name, const void* value, size_t size,
                     int flags);
int __real_access(const char* path, int mode);
int __real_mkdir(const char* path, mode_t mode);
int __real_rmdir(const char* path);
int __real_unlink(const char* path);
int __real_rename(const char* old_path, const char* new_path);
DIR* __real_opendir(const char* path);
struct dirent* __real_readdir(DIR* dir);
int __real_closedir(DIR* dir);
FILE* __real_fopen(const char* path, const char* mode);
FILE* __real_fopen64(const char* path, const char* mode);
ssize_t __real_getxattr(const char* path, const char* name, void* value, size_t size);
int __real_setxattr(const char* path, const char* name, const void* value,
                    size_t size, int flags);
char* __real_realpath(const char* path, char* resolved_path);

int __wrap_open(const char* path, int flags, ...)
{
	mode_t mode = 0;
	if (flags & (O_CREAT | O_TMPFILE)) {
		va_list args;
		va_start(args, flags);
		mode = static_cast<mode_t>(va_arg(args, int));
		va_end(args);
	}
	if (Saf::IsSafPath(path)) {
		return Saf::Open(path, flags);
	}
	return __real_open(path, flags, mode);
}

int __wrap___open_2(const char* path, int flags)
{
	if (Saf::IsSafPath(path)) {
		return Saf::Open(path, flags);
	}
	return __real___open_2(path, flags);
}

int __wrap_stat(const char* path, struct stat* status)
{
	if (Saf::IsSafPath(path)) {
		return Saf::Stat(path, status);
	}
	return __real_stat(path, status);
}

// Used by the C++ standard library's file system functions
int __wrap_lstat(const char* path, struct stat* status)
{
	if (Saf::IsSafPath(path)) {
		return Saf::Stat(path, status);
	}
	return __real_lstat(path, status);
}

// SAF has no permissions; DOS read-only attributes are kept as attributes
int __wrap_chmod(const char* path, mode_t mode)
{
	if (Saf::IsSafPath(path)) {
		struct stat status = {};
		return Saf::Stat(path, &status);
	}
	return __real_chmod(path, mode);
}

int __wrap_access(const char* path, int mode)
{
	if (Saf::IsSafPath(path)) {
		struct stat status = {};
		return Saf::Stat(path, &status);
	}
	return __real_access(path, mode);
}

int __wrap_mkdir(const char* path, mode_t mode)
{
	if (Saf::IsSafPath(path)) {
		return Saf::MakeDir(path);
	}
	return __real_mkdir(path, mode);
}

int __wrap_rmdir(const char* path)
{
	if (Saf::IsSafPath(path)) {
		return Saf::RemoveDir(path);
	}
	return __real_rmdir(path);
}

int __wrap_unlink(const char* path)
{
	if (Saf::IsSafPath(path)) {
		return Saf::Unlink(path);
	}
	return __real_unlink(path);
}

int __wrap_rename(const char* old_path, const char* new_path)
{
	const auto is_old_saf = Saf::IsSafPath(old_path);
	const auto is_new_saf = Saf::IsSafPath(new_path);
	if (is_old_saf && is_new_saf) {
		return Saf::Rename(old_path, new_path);
	}
	if (is_old_saf || is_new_saf) {
		errno = EXDEV;
		return -1;
	}
	return __real_rename(old_path, new_path);
}

DIR* __wrap_opendir(const char* path)
{
	if (Saf::IsSafPath(path)) {
		return Saf::OpenDir(path);
	}
	return __real_opendir(path);
}

struct dirent* __wrap_readdir(DIR* dir)
{
	if (Saf::find_open_dir(dir)) {
		return Saf::ReadDir(dir);
	}
	return __real_readdir(dir);
}

int __wrap_closedir(DIR* dir)
{
	if (Saf::find_open_dir(dir)) {
		Saf::CloseDir(dir);
		return 0;
	}
	return __real_closedir(dir);
}

FILE* __wrap_fopen(const char* path, const char* mode)
{
	if (Saf::IsSafPath(path)) {
		return Saf::OpenFile(path, mode);
	}
	return __real_fopen(path, mode);
}

FILE* __wrap_fopen64(const char* path, const char* mode)
{
	if (Saf::IsSafPath(path)) {
		return Saf::OpenFile(path, mode);
	}
	return __real_fopen64(path, mode);
}

// DOS file attributes are kept in extended attributes, which SAF doesn't have
ssize_t __wrap_getxattr(const char* path, const char* name, void* value, size_t size)
{
	if (Saf::IsSafPath(path)) {
		const std::lock_guard lock(xattr_mutex);
		const auto it = saf_xattrs.find(xattr_key(path, name));
		if (it == saf_xattrs.end()) {
			errno = ENODATA;
			return -1;
		}
		if (size == 0) {
			return static_cast<ssize_t>(it->second.size());
		}
		if (it->second.size() > size) {
			errno = ERANGE;
			return -1;
		}
		std::memcpy(value, it->second.data(), it->second.size());
		return static_cast<ssize_t>(it->second.size());
	}
	return __real_getxattr(path, name, value, size);
}

int __wrap_setxattr(const char* path, const char* name, const void* value,
                    size_t size, int flags)
{
	if (Saf::IsSafPath(path)) {
		const std::lock_guard lock(xattr_mutex);
		saf_xattrs[xattr_key(path, name)] =
		        std::string(static_cast<const char*>(value), size);
		return 0;
	}
	return __real_setxattr(path, name, value, size, flags);
}

// Files opened in picked folders are on file systems without extended
// attributes; treat that like the attributes being kept
int __wrap_fsetxattr(int fd, const char* name, const void* value, size_t size,
                     int flags)
{
	const auto result = __real_fsetxattr(fd, name, value, size, flags);
	if (result != 0 && (errno == ENOTSUP || errno == EOPNOTSUPP)) {
		return 0;
	}
	return result;
}

// Virtual paths are already absolute
char* __wrap_realpath(const char* path, char* resolved_path)
{
	if (Saf::IsSafPath(path)) {
		if (resolved_path) {
			const auto length = std::min(std::strlen(path),
			                             static_cast<size_t>(PATH_MAX - 1));
			std::memcpy(resolved_path, path, length);
			resolved_path[length] = '\0';
			return resolved_path;
		}
		return strdup(path);
	}
	return __real_realpath(path, resolved_path);
}

} // extern "C"
