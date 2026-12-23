// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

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

#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits.h>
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

// Must match OPEN_* constants in SafBridge.java
constexpr jint OpenRead      = 0;
constexpr jint OpenWrite     = 1 << 0;
constexpr jint OpenReadWrite = 1 << 1;
constexpr jint OpenCreate    = 1 << 2;
constexpr jint OpenExclusive = 1 << 3;
constexpr jint OpenTruncate  = 1 << 4;
constexpr jint OpenAppend    = 1 << 5;

// Must match STATUS_OK / ERR_* constants in SafBridge.java
constexpr jint StatusOk       = 0;
constexpr jint ErrIo          = -1;
constexpr jint ErrNoEntry     = -2;
constexpr jint ErrExists      = -3;
constexpr jint ErrIsDir       = -4;
constexpr jint ErrNotDir      = -5;
constexpr jint ErrNotEmpty    = -6;
constexpr jint ErrAccess      = -7;
constexpr jint ErrInvalid     = -8;
constexpr jint ErrCrossDevice = -9;

struct BridgeMethods {
	jmethodID open   = nullptr;
	jmethodID stat   = nullptr;
	jmethodID list   = nullptr;
	jmethodID mkdir  = nullptr;
	jmethodID rmdir  = nullptr;
	jmethodID unlink = nullptr;
	jmethodID rename = nullptr;
};

static jclass bridge_class   = nullptr;
static BridgeMethods methods = {};

static jmethodID lookup_static_method(JNIEnv* env, const char* name,
                                      const char* signature)
{
	auto method = env->GetStaticMethodID(bridge_class, name, signature);
	if (!method) {
		LOG_ERR("ANDROID: Missing SafBridge.%s %s", name, signature);
		env->ExceptionClear();
	}
	return method;
}

bool IsSafPath(const char* path)
{
	return path && std::string_view(path).starts_with(PathPrefix);
}

// Normalizes a "/saf/<index>/..." path, collapsing duplicate slashes, "." and
// ".." without escaping "/saf/<index>". Returns empty string if malformed.
static std::string normalize_saf_path(const std::string_view path)
{
	if (!path.starts_with(PathPrefix)) {
		return {};
	}
	const auto rest  = path.substr(PathPrefix.size());
	const auto slash = rest.find('/');
	const auto idx   = (slash == std::string_view::npos)
	                           ? rest
	                           : rest.substr(0, slash);
	if (idx.empty()) {
		return {};
	}
	for (const char ch : idx) {
		if (ch < '0' || ch > '9') {
			return {};
		}
	}

	std::vector<std::string_view> parts = {};
	if (slash != std::string_view::npos) {
		std::string_view remaining = rest.substr(slash + 1);
		while (!remaining.empty()) {
			const auto next = remaining.find('/');
			const auto part = (next == std::string_view::npos)
			                          ? remaining
			                          : remaining.substr(0, next);
			if (part == "..") {
				if (!parts.empty()) {
					parts.pop_back();
				}
			} else if (!part.empty() && part != ".") {
				parts.push_back(part);
			}
			if (next == std::string_view::npos) {
				break;
			}
			remaining = remaining.substr(next + 1);
		}
	}

	std::string out(PathPrefix);
	out.append(idx);
	for (const auto part : parts) {
		out.push_back('/');
		out.append(part);
	}
	return out;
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
	if (!bridge_class) {
		env->ExceptionClear();
		return;
	}

	methods.open   = lookup_static_method(env, "open", "(Ljava/lang/String;I)I");
	methods.stat   = lookup_static_method(env, "stat", "(Ljava/lang/String;)[J");
	methods.list   = lookup_static_method(env,
	                                      "list",
	                                      "(Ljava/lang/String;)[Ljava/lang/String;");
	methods.mkdir  = lookup_static_method(env, "mkdir", "(Ljava/lang/String;)I");
	methods.rmdir  = lookup_static_method(env, "rmdir", "(Ljava/lang/String;)I");
	methods.unlink = lookup_static_method(env, "unlink", "(Ljava/lang/String;)I");
	methods.rename = lookup_static_method(env,
	                                      "rename",
	                                      "(Ljava/lang/String;Ljava/lang/String;)I");
}

// Validates UTF-8 so ART CheckJNI never aborts inside NewStringUTF when a DOS
// game passes raw high-bit CP437 bytes in a filename
static bool is_valid_utf8(const char* str)
{
	const auto* bytes = reinterpret_cast<const unsigned char*>(str);
	while (*bytes != 0) {
		const unsigned char c = bytes[0];
		if (c < 0x80) {
			++bytes;
		} else if ((c & 0xE0) == 0xC0) {
			if (c < 0xC2 || (bytes[1] & 0xC0) != 0x80) {
				return false;
			}
			bytes += 2;
		} else if ((c & 0xF0) == 0xE0) {
			const unsigned char c1 = bytes[1];
			if ((c1 & 0xC0) != 0x80 || (bytes[2] & 0xC0) != 0x80) {
				return false;
			}
			if ((c == 0xE0 && c1 < 0xA0) || (c == 0xED && c1 >= 0xA0)) {
				return false;
			}
			bytes += 3;
		} else if ((c & 0xF8) == 0xF0) {
			const unsigned char c1 = bytes[1];
			if (c > 0xF4 || (c1 & 0xC0) != 0x80 ||
			    (bytes[2] & 0xC0) != 0x80 || (bytes[3] & 0xC0) != 0x80) {
				return false;
			}
			if ((c == 0xF0 && c1 < 0x90) || (c == 0xF4 && c1 >= 0x90)) {
				return false;
			}
			bytes += 4;
		} else {
			return false;
		}
	}
	return true;
}

static std::string sanitize_utf8(const char* str)
{
	std::string clean = {};
	const auto* bytes = reinterpret_cast<const unsigned char*>(str);
	while (*bytes != 0) {
		const unsigned char c = bytes[0];
		if (c < 0x80) {
			clean.push_back(static_cast<char>(c));
			++bytes;
		} else if ((c & 0xE0) == 0xC0 && c >= 0xC2 &&
		           (bytes[1] & 0xC0) == 0x80) {
			clean.append(reinterpret_cast<const char*>(bytes), 2);
			bytes += 2;
		} else if ((c & 0xF0) == 0xE0 && (bytes[1] & 0xC0) == 0x80 &&
		           (bytes[2] & 0xC0) == 0x80 &&
		           !(c == 0xE0 && bytes[1] < 0xA0) &&
		           !(c == 0xED && bytes[1] >= 0xA0)) {
			clean.append(reinterpret_cast<const char*>(bytes), 3);
			bytes += 3;
		} else if ((c & 0xF8) == 0xF0 && c <= 0xF4 &&
		           (bytes[1] & 0xC0) == 0x80 &&
		           (bytes[2] & 0xC0) == 0x80 &&
		           (bytes[3] & 0xC0) == 0x80 &&
		           !(c == 0xF0 && bytes[1] < 0x90) &&
		           !(c == 0xF4 && bytes[1] >= 0x90)) {
			clean.append(reinterpret_cast<const char*>(bytes), 4);
			bytes += 4;
		} else {
			// Replace invalid byte with UTF-8 U+FFFD
			clean.append("\xEF\xBF\xBD");
			++bytes;
		}
	}
	return clean;
}

// A Java string that is released when it goes out of scope
class JavaString {
public:
	JavaString(JNIEnv* env, const char* str) : env(env)
	{
		if (!env || !str) {
			return;
		}
		if (is_valid_utf8(str)) {
			java_str = env->NewStringUTF(str);
		} else {
			const auto clean = sanitize_utf8(str);
			java_str         = env->NewStringUTF(clean.c_str());
		}
		if (!java_str && env->ExceptionCheck()) {
			env->ExceptionClear();
		}
	}

	~JavaString()
	{
		if (java_str) {
			env->DeleteLocalRef(java_str);
		}
	}

	JavaString(const JavaString&)            = delete;
	JavaString& operator=(const JavaString&) = delete;

	bool IsValid() const
	{
		return java_str != nullptr;
	}

	jstring Get() const
	{
		return java_str;
	}

private:
	JNIEnv* env      = nullptr;
	jstring java_str = nullptr;
};

// Calls a cached static method of SafBridge
class BridgeCall {
public:
	BridgeCall(const char* _name, jmethodID _method)
	        : method(_method),
	          name(_name)
	{
		env = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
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
		return env != nullptr && bridge_class != nullptr &&
		       method != nullptr;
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
		return CheckException() ? ErrIo : result;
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

static int saf_error_to_errno(const jint err)
{
	switch (err) {
	case ErrNoEntry: return ENOENT;
	case ErrExists: return EEXIST;
	case ErrIsDir: return EISDIR;
	case ErrNotDir: return ENOTDIR;
	case ErrNotEmpty: return ENOTEMPTY;
	case ErrAccess: return EACCES;
	case ErrInvalid: return EINVAL;
	case ErrCrossDevice: return EXDEV;
	case ErrIo:
	default: return EIO;
	}
}

static jint posix_to_saf_open_flags(const int flags)
{
	jint saf_flags    = OpenRead;
	const auto access = flags & O_ACCMODE;
	if (access == O_WRONLY) {
		saf_flags |= OpenWrite;
	} else if (access == O_RDWR) {
		saf_flags |= OpenReadWrite;
	}
	if (flags & O_CREAT) {
		saf_flags |= OpenCreate;
	}
	if (flags & O_EXCL) {
		saf_flags |= OpenExclusive;
	}
	if (flags & O_TRUNC) {
		saf_flags |= OpenTruncate;
	}
	if (flags & O_APPEND) {
		saf_flags |= OpenAppend;
	}
	return saf_flags;
}

int Open(const char* path, const int flags)
{
	BridgeCall call("open", methods.open);
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jpath = call.ToJava(path);
	if (!jpath.IsValid()) {
		errno = ENOMEM;
		return -1;
	}
	const auto saf_flags = posix_to_saf_open_flags(flags);
	const auto fd        = call.CallInt(jpath.Get(), saf_flags);
	if (fd < 0) {
		errno = saf_error_to_errno(fd);
		return -1;
	}

	// ContentResolver has no "rwa" mode, so O_RDWR | O_APPEND is opened "rw"
	// and needs O_APPEND applied on the detached descriptor
	if ((flags & O_ACCMODE) == O_RDWR && (flags & O_APPEND)) {
		const auto current_flags = fcntl(fd, F_GETFL);
		if (current_flags >= 0) {
			fcntl(fd, F_SETFL, current_flags | O_APPEND);
		}
		lseek(fd, 0, SEEK_END);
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
	BridgeCall call("stat", methods.stat);
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jpath = call.ToJava(path);
	if (!jpath.IsValid()) {
		errno = ENOMEM;
		return -1;
	}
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

static int call_path_status(const char* name, jmethodID method, const char* path)
{
	BridgeCall call(name, method);
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jpath = call.ToJava(path);
	if (!jpath.IsValid()) {
		errno = ENOMEM;
		return -1;
	}
	const auto status = call.CallInt(jpath.Get());
	if (status == StatusOk) {
		return 0;
	}
	errno = saf_error_to_errno(status);
	return -1;
}

// SAF has no extended attributes, so DOS file attributes set on files in
// picked folders (e.g. with ATTRIB) are kept for the session only
static std::mutex xattr_mutex;
static std::unordered_map<std::string, std::string> saf_xattrs;

static std::string xattr_path_key(const char* path)
{
	auto normalized = normalize_saf_path(path);
	return normalized.empty() ? std::string(path) : normalized;
}

static std::string xattr_key(const char* path, const char* name)
{
	return xattr_path_key(path) + '\0' + name;
}

static void erase_xattrs_for_path(const char* path)
{
	const auto target     = xattr_path_key(path);
	const auto exact_pref = target + '\0';
	const auto child_pref = target + '/';

	const std::lock_guard lock(xattr_mutex);
	std::erase_if(saf_xattrs, [&](const auto& kv) {
		return kv.first.starts_with(exact_pref) ||
		       kv.first.starts_with(child_pref);
	});
}

static void rename_xattrs_for_path(const char* old_path, const char* new_path)
{
	const auto old_norm   = xattr_path_key(old_path);
	const auto new_norm   = xattr_path_key(new_path);
	if (old_norm == new_norm) {
		return;
	}
	const auto old_exact = old_norm + '\0';
	const auto old_child = old_norm + '/';
	const auto new_exact = new_norm + '\0';
	const auto new_child = new_norm + '/';

	const std::lock_guard lock(xattr_mutex);
	std::vector<std::pair<std::string, std::string>> moved = {};

	// Overwrite any stale attributes that belonged to the replaced target
	std::erase_if(saf_xattrs, [&](const auto& kv) {
		return kv.first.starts_with(new_exact) ||
		       kv.first.starts_with(new_child);
	});

	for (auto it = saf_xattrs.begin(); it != saf_xattrs.end();) {
		if (it->first.starts_with(old_exact) ||
		    it->first.starts_with(old_child)) {
			auto updated_key = new_norm + it->first.substr(old_norm.size());
			moved.emplace_back(std::move(updated_key),
			                   std::move(it->second));
			it = saf_xattrs.erase(it);
		} else {
			++it;
		}
	}
	for (auto& [key, val] : moved) {
		saf_xattrs[std::move(key)] = std::move(val);
	}
}

int MakeDir(const char* path)
{
	return call_path_status("mkdir", methods.mkdir, path);
}

int RemoveDir(const char* path)
{
	const auto result = call_path_status("rmdir", methods.rmdir, path);
	if (result == 0) {
		erase_xattrs_for_path(path);
	}
	return result;
}

int Unlink(const char* path)
{
	const auto result = call_path_status("unlink", methods.unlink, path);
	if (result == 0) {
		erase_xattrs_for_path(path);
	}
	return result;
}

int Rename(const char* old_path, const char* new_path)
{
	BridgeCall call("rename", methods.rename);
	if (!call.IsValid()) {
		errno = EIO;
		return -1;
	}
	const auto jold = call.ToJava(old_path);
	const auto jnew = call.ToJava(new_path);
	if (!jold.IsValid() || !jnew.IsValid()) {
		errno = ENOMEM;
		return -1;
	}
	const auto status = call.CallInt(jold.Get(), jnew.Get());
	if (status == StatusOk) {
		rename_xattrs_for_path(old_path, new_path);
		return 0;
	}
	errno = saf_error_to_errno(status);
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
	BridgeCall call("list", methods.list);
	if (!call.IsValid()) {
		errno = EIO;
		return nullptr;
	}
	const auto jpath = call.ToJava(path);
	if (!jpath.IsValid()) {
		errno = ENOMEM;
		return nullptr;
	}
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
		if (!jentry) {
			continue;
		}
		const auto chars = call.env->GetStringUTFChars(jentry, nullptr);
		if (chars) {
			const std::string_view entry = chars;
			if (entry.size() > TypePrefixLength) {
				saf_dir->is_dirs.push_back(
				        entry.starts_with(DirectoryPrefix));
				saf_dir->names.emplace_back(
				        entry.substr(TypePrefixLength));
			}
			call.env->ReleaseStringUTFChars(jentry, chars);
		} else if (call.env->ExceptionCheck()) {
			call.env->ExceptionClear();
		}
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
		if (Saf::Stat(path, &status) != 0) {
			return -1;
		}
		if ((mode & X_OK) && !S_ISDIR(status.st_mode)) {
			errno = EACCES;
			return -1;
		}
		return 0;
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
		const std::lock_guard lock(Saf::xattr_mutex);
		const auto it = Saf::saf_xattrs.find(Saf::xattr_key(path, name));
		if (it == Saf::saf_xattrs.end()) {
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
		const std::lock_guard lock(Saf::xattr_mutex);
		Saf::saf_xattrs[Saf::xattr_key(path, name)] =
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

// Virtual paths are already absolute, but still need normalization and an
// existence check to match POSIX realpath(3)
char* __wrap_realpath(const char* path, char* resolved_path)
{
	if (Saf::IsSafPath(path)) {
		const auto normalized = Saf::normalize_saf_path(path);
		if (normalized.empty()) {
			errno = ENOENT;
			return nullptr;
		}
		struct stat status = {};
		if (Saf::Stat(normalized.c_str(), &status) != 0) {
			return nullptr;
		}
		if (normalized.size() >= static_cast<size_t>(PATH_MAX)) {
			errno = ENAMETOOLONG;
			return nullptr;
		}
		if (resolved_path) {
			std::memcpy(resolved_path, normalized.c_str(), normalized.size() + 1);
			return resolved_path;
		}
		return strdup(normalized.c_str());
	}
	return __real_realpath(path, resolved_path);
}

} // extern "C"
