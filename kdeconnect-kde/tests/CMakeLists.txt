find_package(Qt6 ${QT_MIN_VERSION} REQUIRED COMPONENTS Test)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)

set(kdeconnect_libraries
    kdeconnectcore
    kdeconnectdbusinterfaces
    kdeconnectmodels
    kdeconnectsmshelper
    kdeconnectversion
    KF6::GuiAddons
    KF6::I18n
    KF6::KIOWidgets
    KF6::Notifications
    Qt::DBus
    Qt::Network
    KF6::People
    Qt::Qml
    Qt::Test
)

ecm_add_test(notificationstest.cpp LINK_LIBRARIES ${kdeconnect_libraries})
ecm_add_test(pluginloadtest.cpp LINK_LIBRARIES ${kdeconnect_libraries})
ecm_add_test(sendfiletest.cpp LINK_LIBRARIES ${kdeconnect_libraries})
target_sources(sendfiletest PRIVATE testdevice.cpp)
ecm_add_test(smshelpertest.cpp LINK_LIBRARIES ${kdeconnect_libraries})
ecm_add_test(lanratelimittest.cpp LINK_LIBRARIES ${kdeconnect_libraries})
ecm_add_test(lanipv6test.cpp LINK_LIBRARIES ${kdeconnect_libraries})
find_package(Qt6 REQUIRED COMPONENTS Bluetooth)
ecm_add_test(walkawaylocktest.cpp LINK_LIBRARIES ${kdeconnect_libraries} Qt::Bluetooth)
set(bluetooth_dir ../core/backends/bluetooth)
ecm_add_test(bluetoothlinktest.cpp
    ${bluetooth_dir}/bluetoothdevicelink.cpp
    ${bluetooth_dir}/bluetoothdownloadjob.cpp
    ${bluetooth_dir}/bluetoothuploadjob.cpp
    ${bluetooth_dir}/connectionmultiplexer.cpp
    ${bluetooth_dir}/multiplexchannel.cpp
    ${bluetooth_dir}/multiplexchannelstate.cpp
    ../core/backends/devicelink.cpp
    ${PROJECT_BINARY_DIR}/core/kdeconnect_debug.cpp
    TEST_NAME bluetoothlinktest LINK_LIBRARIES ${kdeconnect_libraries} Qt::Bluetooth)
ecm_add_test(notificationicontest.cpp testdevice.cpp
    ../plugins/notifications/notification.cpp
    ../plugins/sendnotifications/notificationslistener.cpp
    ../plugins/sendnotifications/notifyingapplication.cpp
    ${PROJECT_BINARY_DIR}/plugins/notifications/plugin_notifications_debug.cpp
    ${PROJECT_BINARY_DIR}/plugins/sendnotifications/plugin_sendnotifications_debug.cpp
    TEST_NAME notificationicontest LINK_LIBRARIES ${kdeconnect_libraries} Qt::Gui KF6::ConfigCore)
target_include_directories(notificationicontest PRIVATE ${PROJECT_BINARY_DIR}/plugins/notifications ${PROJECT_BINARY_DIR}/plugins/sendnotifications)
ecm_add_test(poweractiontest.cpp LINK_LIBRARIES Qt::DBus Qt::Test)
ecm_add_test(mirrorprocesstest.cpp ../plugins/mirror/mirrorprocess.cpp TEST_NAME mirrorprocesstest LINK_LIBRARIES Qt::Core Qt::Network Qt::Test)
target_compile_definitions(mirrorprocesstest PRIVATE MIRRORED="${PROJECT_SOURCE_DIR}/../mirror/mirrored")
if (WIN32 OR APPLE)
    ecm_add_test(mdnstest.cpp LINK_LIBRARIES ${kdeconnect_libraries})
endif()

# Do not touch the clipboard of the running session (and avoid a KSystemClipboard deadlock on exit under Wayland)
set_tests_properties(notificationstest notificationicontest pluginloadtest PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
if (LINUX)
    ecm_add_test(camerafeedtest.cpp ../app/camera/camerafeed.cpp ../app/camera/cameracontrol.cpp TEST_NAME camerafeedtest LINK_LIBRARIES Qt::DBus Qt::Multimedia Qt::Qml Qt::Test)
    ecm_add_test(notesstoretest.cpp ../plugins/notes/notesstore.cpp TEST_NAME notesstoretest LINK_LIBRARIES Qt::Core Qt::Test)
    ecm_add_test(notestodostest.cpp ../app/notes/notestodos.cpp ../plugins/notes/notesstore.cpp TEST_NAME notestodostest LINK_LIBRARIES Qt::Core Qt::Qml Qt::Test)
    ecm_add_test(notesplugintest.cpp testdevice.cpp ../plugins/notes/notesstore.cpp TEST_NAME notesplugintest LINK_LIBRARIES ${kdeconnect_libraries})
    ecm_add_test(laptopfilesplugintest.cpp testdevice.cpp ../plugins/laptopfiles/safefolder.cpp
        TEST_NAME laptopfilesplugintest LINK_LIBRARIES ${kdeconnect_libraries})
    add_dependencies(laptopfilesplugintest kdeconnect_laptopfiles)
    ecm_add_test(awaylinktest.cpp ../core/sslhelper.cpp ../core/core_debug.cpp ${PROJECT_BINARY_DIR}/core/kdeconnect_debug.cpp
        TEST_NAME awaylinktest LINK_LIBRARIES ${kdeconnect_libraries} OpenSSL::Crypto)
    target_include_directories(awaylinktest PRIVATE ${PROJECT_BINARY_DIR}/core ${PROJECT_SOURCE_DIR}/core ${PROJECT_SOURCE_DIR})
    set(laptopscreen_dir ../plugins/laptopscreen)
    ecm_add_test(laptopscreentest.cpp
        ${laptopscreen_dir}/screengate.cpp
        ${laptopscreen_dir}/screenserver.cpp
        ${laptopscreen_dir}/screensession.cpp
        ../core/phoneauth.cpp ../core/sslhelper.cpp ../core/core_debug.cpp ${PROJECT_BINARY_DIR}/core/kdeconnect_debug.cpp
        TEST_NAME laptopscreentest LINK_LIBRARIES Qt::Core Qt::Network Qt::Test OpenSSL::Crypto)
    target_include_directories(laptopscreentest PRIVATE ${PROJECT_BINARY_DIR}/core ${PROJECT_SOURCE_DIR})
    target_compile_definitions(laptopscreentest PRIVATE SCREEN_HELPER="$<TARGET_FILE:remote-it-up-screen>")
    add_dependencies(laptopscreentest remote-it-up-screen)
    ecm_add_test(laptopscreenplugintest.cpp testdevice.cpp
        ../core/sslhelper.cpp ../core/core_debug.cpp ${PROJECT_BINARY_DIR}/core/kdeconnect_debug.cpp
        TEST_NAME laptopscreenplugintest LINK_LIBRARIES ${kdeconnect_libraries} Qt::Gui OpenSSL::Crypto)
    target_compile_definitions(laptopscreenplugintest PRIVATE NOTIFYRC="${PROJECT_SOURCE_DIR}/plugins/kdeconnect.notifyrc")
    target_include_directories(laptopscreenplugintest PRIVATE ${PROJECT_BINARY_DIR}/core ${PROJECT_SOURCE_DIR})
    add_dependencies(laptopscreenplugintest kdeconnect_laptopscreen remote-it-up-screen)
    set_tests_properties(laptopscreenplugintest PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
endif()
