kdeconnect_add_plugin(kdeconnect_away SOURCES awayplugin.cpp)
target_link_libraries(kdeconnect_away
    kdeconnectcore
    Qt::DBus
    KF6::I18n
    KF6::Notifications
)
