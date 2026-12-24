# The window that shows the phone's camera. Linux only: it reads a v4l2loopback device.
qt_add_resources(camera_theme_SRCS ../theme/theme.qrc)
add_executable(remote-it-up-camera main.cpp ${camera_theme_SRCS})
ecm_add_qml_module(remote-it-up-camera URI dev.remoteitup.camera)
target_sources(remote-it-up-camera PRIVATE camerafeed.cpp camerafeed.h cameracontrol.cpp cameracontrol.h)
ecm_target_qml_sources(remote-it-up-camera SOURCES CameraWindow.qml)
target_link_libraries(remote-it-up-camera PRIVATE Qt::Quick Qt::QuickControls2 Qt::Multimedia Qt::DBus KF6::DBusAddons KF6::WindowSystem)
install(TARGETS remote-it-up-camera ${KDECONNECT_INSTALL_TARGETS_DEFAULT_ARGS})
install(PROGRAMS org.kde.remoteitup.camera.desktop DESTINATION ${KDE_INSTALL_APPDIR})
