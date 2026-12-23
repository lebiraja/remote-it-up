kdeconnect_add_plugin(kdeconnect_mirror SOURCES mirrorplugin.cpp mirrorprocess.cpp)
target_link_libraries(kdeconnect_mirror
    kdeconnectcore
    Qt::DBus
    KF6::I18n
)
