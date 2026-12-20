cmake_minimum_required(VERSION 3.22.1)
project(mizu_discord_rpc LANGUAGES CXX)

find_package(discord_partner_sdk REQUIRED CONFIG)
add_library(mizu_discord_rpc SHARED DiscordRpcBridge.cpp)
target_compile_features(mizu_discord_rpc PRIVATE cxx_std_20)
set_target_properties(mizu_discord_rpc PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
target_link_options(mizu_discord_rpc PRIVATE "LINKER:-z,max-page-size=16384")
target_link_libraries(mizu_discord_rpc PRIVATE discord_partner_sdk::discord_partner_sdk)
