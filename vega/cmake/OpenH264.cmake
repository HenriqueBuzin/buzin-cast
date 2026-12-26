# Build the encoder with Vega's C++ runtime and include its static pkg-config
# entry in the cross-compiled FFmpeg configuration.
set(_openh264_prefix "${CMAKE_CURRENT_BINARY_DIR}/download-openh264")
set(_openh264_make_args
  "OS=linux" "ARCH=${CMAKE_SYSTEM_PROCESSOR}" "USE_ASM=No"
  "CC=${CMAKE_C_COMPILER}" "CXX=${CMAKE_CXX_COMPILER}" "AR=${CMAKE_AR}"
  "PREFIX=${_openh264_prefix}" "DESTDIR="
  "STATIC_LDFLAGS=-Wl,--start-group,-Bstatic,-lc++,-lc++abi,-Bdynamic,--end-group -lpthread -lm")
ExternalProject_Add(buzin_download_openh264
  URL https://codeload.github.com/cisco/openh264/tar.gz/refs/tags/v2.7.0
  URL_HASH SHA256=5178775c8b440073e70920e97d195efff721c0e56d0a78cc82c919e95d54924d
  DOWNLOAD_EXTRACT_TIMESTAMP FALSE
  CONFIGURE_COMMAND ""
  BUILD_IN_SOURCE TRUE
  BUILD_COMMAND ${CMAKE_COMMAND} -E env "CFLAGS=${CMAKE_C_FLAGS}" "CXXFLAGS=${CMAKE_CXX_FLAGS}"
    ${BUZIN_MAKE} -j2 ${_openh264_make_args} install-static
  INSTALL_COMMAND ""
  BUILD_BYPRODUCTS "${_openh264_prefix}/lib/libopenh264.a"
  LOG_BUILD TRUE)
