# Writes the header with the Git hash of the build, and only when the hash
# has changed so nothing is recompiled otherwise. Run at build time, as the
# hash found when the project was configured goes stale with the next commit.
#
# Needs GIT_EXECUTABLE (can be empty), SOURCE_DIR and OUTPUT_FILE.

set(BUILD_GIT_HASH "?")

if (GIT_EXECUTABLE)
  execute_process(
    COMMAND ${GIT_EXECUTABLE} rev-parse --short=5 HEAD
    WORKING_DIRECTORY         ${SOURCE_DIR}
    OUTPUT_VARIABLE           git_hash
    OUTPUT_STRIP_TRAILING_WHITESPACE
    ERROR_QUIET
  )
  if (git_hash)
    set(BUILD_GIT_HASH "${git_hash}")
  endif()
endif()

set(content "\
// Minimum 5-char long Git hash of the build; can be longer to guarantee
// uniqueness (e.g., da3c5, c22ef8)
#define BUILD_GIT_HASH \"${BUILD_GIT_HASH}\"
")

set(old_content "")
if (EXISTS ${OUTPUT_FILE})
  file(READ ${OUTPUT_FILE} old_content)
endif()

if (NOT content STREQUAL old_content)
  file(WRITE ${OUTPUT_FILE} "${content}")
endif()
