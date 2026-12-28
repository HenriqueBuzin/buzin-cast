cmake_minimum_required(VERSION 3.19)
project(BuzinNetwork VERSION 1.0 LANGUAGES CXX C)
set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
find_package(turbomoduleAPI CONFIG REQUIRED)

# The package identity selects the edition for both C++ and the React UI.
set(_manifest "${CMAKE_CURRENT_SOURCE_DIR}/manifest.toml")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${_manifest}")
file(STRINGS "${_manifest}" _package_id REGEX "^id[ \t]*=[ \t]*\"com\\.buzincast\\.tv(\\.deat)?\"[ \t]*$")
list(LENGTH _package_id _package_id_count)
if(NOT _package_id_count EQUAL 1)
  message(FATAL_ERROR "Expected exactly one Buzin Cast package identity in manifest.toml")
endif()
if(_package_id MATCHES "\\.deat\"")
  set(BUZIN_MEDIA_SAVING OFF)
else()
  set(BUZIN_MEDIA_SAVING ON)
endif()

kepler_add_turbo_module_library(BuzinNetwork SHARED
  kepler/turbo-modules/generated/BuzinNetworkSpec.cpp
  kepler/turbo-modules/BuzinNetwork.cpp
  kepler/turbo-modules/ReceiverSettings.cpp
  kepler/turbo-modules/FCastTransport.cpp
  kepler/turbo-modules/CastV2Transport.cpp
  kepler/turbo-modules/RelayReceiver.cpp
  kepler/turbo-modules/SubtitleUpload.cpp
  kepler/turbo-modules/DlnaTransport.cpp
  kepler/turbo-modules/MdnsDiscovery.cpp
  kepler/turbo-modules/NetworkProbe.cpp
  kepler/AutoLinkInit.cpp)
target_compile_definitions(BuzinNetwork PRIVATE BUZIN_MEDIA_SAVING=$<BOOL:${BUZIN_MEDIA_SAVING}>)
target_link_options(BuzinNetwork PRIVATE "LINKER:--no-undefined" "LINKER:-z,defs")
# The legacy 1.1 runtime has no native lookup by React view tag.
file(STRINGS "${_manifest}" _legacy_runtime REGEX "^runtime-module[ \t]*=[ \t]*\"/com[.]amazon[.]kepler[.]keplerscript[.]runtime[.]loader_2@")
set(_media_interfaces com.amazon.kepler.w3cmedia)
if(NOT _legacy_runtime)
  list(APPEND _media_interfaces com.amazon.kepler.uitoolkit.react)
endif()
apmf_add_idl_import_library(BuzinMediaIdl PACKAGES ${_media_interfaces})
target_link_libraries(BuzinNetwork PRIVATE BuzinMediaIdl)
target_sources(BuzinNetwork PRIVATE kepler/turbo-modules/MsseAudioPlayer.cpp
  kepler/turbo-modules/AirPlayAudioWorker.cpp kepler/turbo-modules/AirPlayVideoWorker.cpp)
install(TARGETS BuzinNetwork)
# Small diagnostic runner for component-shell integration tests, using the same
# implementation as the UI. It has no privileges beyond the app sandbox.
add_executable(buzin-network-probe
  kepler/network_probe_main.cpp kepler/turbo-modules/NetworkProbe.cpp)
install(TARGETS buzin-network-probe RUNTIME DESTINATION bin)
add_executable(buzin-dlna-discovery-probe test/DlnaDiscoveryProbe.cpp)
install(TARGETS buzin-dlna-discovery-probe RUNTIME DESTINATION bin)
add_executable(buzin-mdns-recovery-probe test/MdnsRecoveryProbe.cpp kepler/turbo-modules/ReceiverSettings.cpp)
target_link_options(buzin-mdns-recovery-probe PRIVATE "LINKER:--wrap=getifaddrs")
install(TARGETS buzin-mdns-recovery-probe RUNTIME DESTINATION bin)
add_executable(buzin-dacp-sender-probe test/DacpSenderProbe.cpp)
install(TARGETS buzin-dacp-sender-probe RUNTIME DESTINATION bin)

include(cmake/AirPlayCore.cmake)
include(cmake/AlacDecoder.cmake)
apmf_add_idl_import_library(BuzinAudioIdl PACKAGES com.amazon.kepler.audio)
target_sources(BuzinNetwork PRIVATE kepler/turbo-modules/AlacAudioPlayer.cpp)
target_link_libraries(BuzinNetwork PRIVATE BuzinAudioIdl BuzinAlacDecoder BuzinVideoOutput)
if(BUZIN_MEDIA_SAVING)
  target_sources(BuzinNetwork PRIVATE kepler/turbo-modules/RecordingExport.cpp)
  target_link_libraries(BuzinNetwork PRIVATE BuzinMediaDownload)
endif()
target_sources(BuzinNetwork PRIVATE kepler/turbo-modules/ProtocolProbe.cpp
  kepler/turbo-modules/AirPlaySession.cpp
  kepler/turbo-modules/AirPlayRemote.cpp
  "${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp/android_dnssd_shim.c")
target_include_directories(BuzinNetwork PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp")
set_source_files_properties("${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp/android_dnssd_shim.c"
  PROPERTIES COMPILE_DEFINITIONS BUZIN_DNSSD_WIRE_TXT)
add_library(BuzinRelaySender STATIC kepler/turbo-modules/RelaySender.cpp
  kepler/turbo-modules/BuzinRelayWire.cpp kepler/turbo-modules/LocalTransfer.cpp)
target_link_libraries(BuzinRelaySender PUBLIC BuzinAlacDecoder buzin_crypto)
target_link_libraries(BuzinVideoOutput PUBLIC BuzinRelaySender)
target_link_libraries(BuzinNetwork PRIVATE BuzinAirPlayCore buzin_ssl)
target_link_options(BuzinNetwork PRIVATE "LINKER:--exclude-libs,ALL")

# Development-only runner, excluded from the VPKG like the network probe.
add_executable(buzin-msse-probe kepler/msse_probe_main.cpp
  kepler/turbo-modules/MsseAudioPlayer.cpp kepler/turbo-modules/AirPlayAudioWorker.cpp
  kepler/AirPlayRtpProbe.cpp kepler/turbo-modules/AlacAudioPlayer.cpp)
target_link_libraries(buzin-msse-probe PRIVATE BuzinMediaIdl BuzinAirPlayCore BuzinAudioIdl BuzinAlacDecoder)
install(TARGETS buzin-msse-probe RUNTIME DESTINATION bin)

# This development-only probe also exercises the general edition's recorder.
if(BUZIN_MEDIA_SAVING)
  add_executable(buzin-msse-video-probe kepler/msse_video_probe_main.cpp
    kepler/probes/MsseVideoPlayer.cpp kepler/turbo-modules/AirPlayVideoWorker.cpp kepler/AirPlayMirrorProbe.cpp)
  target_include_directories(buzin-msse-video-probe PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp")
  target_link_libraries(buzin-msse-video-probe PRIVATE BuzinMediaIdl BuzinVideoOutput BuzinAirPlayCore)
  install(TARGETS buzin-msse-video-probe RUNTIME DESTINATION bin)
endif()

# Development-only BZCAST02 receiver with the production media pipeline.
add_executable(buzin-relay-receiver-probe test/RelayReceiverProbe.cpp
  kepler/turbo-modules/RelayReceiver.cpp kepler/turbo-modules/AirPlayVideoWorker.cpp)
target_include_directories(buzin-relay-receiver-probe PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp")
target_link_libraries(buzin-relay-receiver-probe PRIVATE BuzinVideoOutput buzin_crypto)
install(TARGETS buzin-relay-receiver-probe RUNTIME DESTINATION bin)
