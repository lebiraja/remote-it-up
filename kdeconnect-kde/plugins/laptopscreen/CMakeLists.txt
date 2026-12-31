kdeconnect_add_plugin(kdeconnect_laptopscreen SOURCES laptopscreenplugin.cpp screenauth.cpp screensession.cpp)
target_compile_definitions(kdeconnect_laptopscreen PRIVATE SCREEN_HELPER="${KDE_INSTALL_FULL_LIBEXECDIR}/remote-it-up-screen")
target_link_libraries(kdeconnect_laptopscreen
    kdeconnectcore
    Qt::DBus
    KF6::I18n
    KF6::Notifications
)

# One run for each session, see screenhelper.cpp
find_package(OpenSSL REQUIRED COMPONENTS Crypto)
add_executable(remote-it-up-screen screenhelper.cpp screenserver.cpp screengate.cpp screenrelay.cpp
    # Makes certificates. Not worth loading all of kdeconnectcore for.
    ${PROJECT_SOURCE_DIR}/core/sslhelper.cpp ${PROJECT_SOURCE_DIR}/core/core_debug.cpp ${PROJECT_BINARY_DIR}/core/kdeconnect_debug.cpp)
target_include_directories(remote-it-up-screen PRIVATE ${PROJECT_SOURCE_DIR} ${PROJECT_BINARY_DIR}/core)
target_link_libraries(remote-it-up-screen Qt::Network OpenSSL::Crypto)
ecm_mark_nongui_executable(remote-it-up-screen)
install(TARGETS remote-it-up-screen DESTINATION ${KDE_INSTALL_LIBEXECDIR})
